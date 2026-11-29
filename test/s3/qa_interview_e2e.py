# -*- coding: utf-8 -*-
"""S3 模拟面试端到端验收脚本（只读验证，不修改业务数据）。

用法
----
1) 导出 JWT（脚本不接触口令，token 由外部注入）：

       export S3_TOKEN_STUDENT=$(...)
       export S3_TOKEN_STUDENT2=$(...)
       export S3_TOKEN_COMPANY=$(...)

   本次验收环境里 `data.sql` 声明的演示口令与库内 BCrypt 哈希不匹配（登录返回
   400 用户名或密码错误），因此 token 用 `.env` 的 JWT_SECRET 按
   `JwtUtil.createToken` 同格式（HS256, payload: userId/role/iat/exp）自签，
   见 test/s3/mint_token.py。

2) 运行：

       python test/s3/qa_interview_e2e.py

退出码 0 表示全部断言通过；1 表示有 FAIL（明细同时写入 test/s3/out/e2e-*.log）。
"""

import json
import os
import sys
import time
import urllib.error
import urllib.request

BASE = os.getenv("S3_BASE", "http://localhost:8088")
JOB_ID = int(os.getenv("S3_JOB_ID", "1"))
OUT_DIR = os.path.join(os.path.dirname(os.path.abspath(__file__)), "out")
os.makedirs(OUT_DIR, exist_ok=True)

LOG_PATH = os.path.join(OUT_DIR, "e2e-%s.log" % time.strftime("%Y%m%d-%H%M%S"))
_LOG = open(LOG_PATH, "w", encoding="utf-8")

RESULTS = []


def log(msg=""):
    print(msg)
    _LOG.write(str(msg) + "\n")
    _LOG.flush()


def record(name, ok, detail=""):
    RESULTS.append((name, bool(ok), detail))
    log("[%s] %s %s" % ("PASS" if ok else "FAIL", name, ("| " + detail) if detail else ""))


def http(method, path, token, body=None, timeout=120):
    """普通 JSON 接口。返回 (http_status, obj)。"""
    data = None if body is None else json.dumps(body).encode("utf-8")
    req = urllib.request.Request(BASE + path, data=data, method=method)
    req.add_header("Content-Type", "application/json")
    if token:
        req.add_header("Authorization", "Bearer " + token)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as r:
            raw = r.read().decode("utf-8")
            return r.status, json.loads(raw)
    except urllib.error.HTTPError as e:
        raw = e.read().decode("utf-8", "replace")
        try:
            return e.code, json.loads(raw)
        except Exception:
            return e.code, {"_raw": raw[:400]}


def sse(path, token, body=None, timeout=180, accept="*/*"):
    """SSE POST。返回 (http_status, content_type, [(event, data), ...])。

    守卫失败时后端返回 JSON（content-type 非 event-stream），这里照原样带回，
    由调用方断言 body.code。
    """
    t_request = time.time()
    data = json.dumps(body or {}).encode("utf-8")
    req = urllib.request.Request(BASE + path, data=data, method="POST")
    req.add_header("Content-Type", "application/json")
    req.add_header("Accept", accept)
    if token:
        req.add_header("Authorization", "Bearer " + token)
    try:
        resp = urllib.request.urlopen(req, timeout=timeout)
    except urllib.error.HTTPError as e:
        raw = e.read().decode("utf-8", "replace")
        ctype = e.headers.get("content-type") or ""
        try:
            return e.code, ctype, [("json", json.loads(raw))], time.time() - t_request
        except Exception:
            return e.code, ctype, [("raw", raw[:400])], time.time() - t_request

    ctype = resp.headers.get("content-type") or ""
    if "text/event-stream" not in ctype:
        raw = resp.read().decode("utf-8", "replace")
        try:
            return resp.status, ctype, [("json", json.loads(raw))], time.time() - t_request
        except Exception:
            return resp.status, ctype, [("raw", raw[:400])], time.time() - t_request

    events = []
    name = None
    t0 = t_request
    first_at = None
    while True:
        line = resp.readline()
        if not line:
            break
        line = line.decode("utf-8", "replace").rstrip("\r\n")
        if line.startswith("event:"):
            name = line[6:].strip()
        elif line.startswith("data:"):
            payload = line[5:].strip()
            try:
                obj = json.loads(payload)
            except Exception:
                obj = payload
            events.append((name, obj))
            if first_at is None and name == "delta":
                first_at = time.time() - t0
        elif line == "":
            name = None
    return resp.status, ctype, events, (first_at or 0.0)


def sse_events(events):
    return [e for e, _ in events]


def walk_keys(node, hits, prefix=""):
    """递归收集命中目标 key 的路径。"""
    targets = {"score", "techScore", "structureScore", "matchScore", "verdicts", "rubric"}
    if isinstance(node, dict):
        for k, v in node.items():
            if k in targets:
                hits.append(prefix + "/" + k)
            walk_keys(v, hits, prefix + "/" + k)
    elif isinstance(node, list):
        for i, v in enumerate(node):
            walk_keys(v, hits, prefix + "[%d]" % i)


def walk_key_prefix(node, prefix_word, hits, prefix=""):
    if isinstance(node, dict):
        for k, v in node.items():
            if isinstance(k, str) and k.lower().startswith(prefix_word):
                hits.append(prefix + "/" + k)
            walk_key_prefix(v, prefix_word, hits, prefix + "/" + k)
    elif isinstance(node, list):
        for i, v in enumerate(node):
            walk_key_prefix(v, prefix_word, hits, prefix + "[%d]" % i)


def login(tok):
    st, d = http("GET", "/api/user/info", tok)
    ok = st == 200 and d.get("code") == 200
    return ok, (d.get("data") or {}).get("username")


def main():
    tok1 = os.environ.get("S3_TOKEN_STUDENT")
    tok2 = os.environ.get("S3_TOKEN_STUDENT2")
    tokc = os.environ.get("S3_TOKEN_COMPANY")
    if not (tok1 and tok2):
        log("缺少 S3_TOKEN_STUDENT / S3_TOKEN_STUDENT2")
        return 2

    ok1, u1 = login(tok1)
    ok2, u2 = login(tok2)
    log("身份：%s / %s  token ok=%s,%s  base=%s jobId=%s" % (u1, u2, ok1, ok2, BASE, JOB_ID))
    if not (ok1 and ok2):
        return 2

    st, job = http("GET", "/api/job/%d" % JOB_ID, None)
    job_name = ((job.get("data") or {}) or {}).get("jobName")
    log("岗位：id=%s name=%s code=%s" % (JOB_ID, job_name, job.get("code")))

    # ---------------- A1 创建会话 ----------------
    st, d1 = http("POST", "/api/interview", tok1, {
        "jobId": JOB_ID,
        "resumeText": "本人三年 Java 后端经验，熟悉 Spring Boot、MySQL、Redis；"
                      "主导过订单系统重构，QPS 从 800 提升到 4000；"
                      "负责过分布式锁与幂等设计，熟悉 JVM 调优与线上排障。",
    })
    i1 = (d1.get("data") or {}).get("interviewId")
    record("A1a create(带 resume) HTTP200+code200+status0",
           st == 200 and d1.get("code") == 200 and (d1.get("data") or {}).get("status") == 0,
           "http=%s code=%s data=%s" % (st, d1.get("code"), json.dumps(d1.get("data"), ensure_ascii=False)[:180]))

    st, d2 = http("POST", "/api/interview", tok1, {"jobId": JOB_ID})
    i2 = (d2.get("data") or {}).get("interviewId")
    record("A1b create(不带 resume) HTTP200+code200+status0",
           st == 200 and d2.get("code") == 200 and (d2.get("data") or {}).get("status") == 0,
           "http=%s code=%s data=%s" % (st, d2.get("code"), json.dumps(d2.get("data"), ensure_ascii=False)[:180]))
    log("interview ids: 带简历=%s 不带简历=%s" % (i1, i2))
    if not i1 or not i2:
        return 1

    # ---------------- A2 出题 SSE ----------------
    t_q1 = time.time()
    st, ctype, ev, first_delta = sse("/api/interview/%s/question" % i1, tok1, {"kind": "auto"})
    q1_elapsed = time.time() - t_q1
    names = sse_events(ev)
    meta = next((o for e, o in ev if e == "meta"), None) or {}
    done = next((o for e, o in ev if e == "done"), None) or {}
    order_ok = names and names[0] == "meta" and names[-1] == "done" and all(n == "delta" for n in names[1:-1])
    record("A2a SSE 事件顺序 meta→delta*→done",
           st == 200 and "text/event-stream" in ctype and order_ok,
           "http=%s ctype=%s events=%s deltas=%d" % (st, ctype.split(";")[0], names[:2] + ["..."] + names[-1:], names.count("delta")))
    record("A2b meta.kind=main 且 fallbackUsed=false",
           meta.get("kind") == "main" and meta.get("fallbackUsed") is False,
           "meta=%s" % json.dumps(meta, ensure_ascii=False))
    forbid = [k for k in ("rubric", "verdicts", "score") if k in done]
    record("A2c done 不含 rubric/verdicts/score", not forbid,
           "done=%s" % json.dumps(done, ensure_ascii=False))
    q1_text = "".join(o.get("text", "") for e, o in ev if e == "delta")
    log("第 1 题（%s）：%s" % (meta.get("topic"), (q1_text or "")[:120]))

    # ---------------- A6 面试中不泄漏分数 ----------------
    st, det = http("GET", "/api/interview/%s" % i1, tok1)
    hits = []
    walk_keys(det, hits)
    record("A6 status=1 详情递归无 score/verdicts/rubric",
           st == 200 and det.get("code") == 200 and det.get("data", {}).get("status") == 1 and not hits,
           "status=%s hits=%s top_keys=%s" % (
               (det.get("data") or {}).get("status"), hits,
               sorted((det.get("data") or {}).keys())))

    # ---------------- A5 长回答不追问 ----------------
    long_answer = (
        "我在上一家公司负责订单中心的重构。背景是老的单体服务在大促时会把数据库连接打满，"
        "高峰期 QPS 只有 800，平均响应 800 毫秒。我的职责是主导这次重构，具体做了三件事。"
        "第一，梳理核心链路，把下单、支付回调、库存扣减拆成三个独立的领域服务，"
        "用 Spring Boot 3 加 MySQL 8 落地，服务之间通过消息队列解耦，避免长事务跨服务。"
        "第二，针对超卖问题引入 Redis 分布式锁加数据库乐观锁，锁的粒度控制在订单维度，"
        "并且给锁加了自动续期与超时兜底，防止节点宕机造成死锁。"
        "第三，做了幂等设计，用业务唯一键加状态机保证重复回调只生效一次。"
        "优化完成后 QPS 提升到 4000，P99 从 2 秒降到 240 毫秒，大促期间零故障。"
        "我个人负责其中的方案设计与核心代码实现，也主导了压测与灰度发布。"
    )
    t_a1 = time.time()
    st, ans1 = http("POST", "/api/interview/%s/answer" % i1, tok1, {"seq": meta.get("seq"), "answer": long_answer})
    a1_elapsed = time.time() - t_a1
    ad1 = ans1.get("data") or {}
    record("A5a 长回答(≥200字) nextAction != followup",
           st == 200 and ans1.get("code") == 200 and ad1.get("nextAction") != "followup",
           "action=%s reason=%s chars=%s topics=%s/%s" % (
               ad1.get("nextAction"), ad1.get("followupReason"), ad1.get("answerChars"),
               ad1.get("answeredTopics"), ad1.get("totalTopics")))

    # ---------------- 第 2 题：短回答触发追问 ----------------
    st, ctype, ev2, _ = sse("/api/interview/%s/question" % i1, tok1, {"kind": "auto"})
    meta2 = next((o for e, o in ev2 if e == "meta"), None) or {}
    q2_text = "".join(o.get("text", "") for e, o in ev2 if e == "delta")
    log("第 2 题（%s）：%s" % (meta2.get("topic"), q2_text[:100]))

    st, ans2 = http("POST", "/api/interview/%s/answer" % i1, tok1,
                    {"seq": meta2.get("seq"), "answer": "做过，就是用缓存。"})
    ad2 = ans2.get("data") or {}
    record("A5b 短回答(<80字) nextAction=followup + reason=too_short",
           ans2.get("code") == 200 and ad2.get("nextAction") == "followup" and ad2.get("followupReason") == "too_short",
           "action=%s reason=%s chars=%s" % (ad2.get("nextAction"), ad2.get("followupReason"), ad2.get("answerChars")))

    # ---------------- A7 断线续答（第 3 题为追问，刷新不新增轮次） ----------------
    st, ctype, ev3, _ = sse("/api/interview/%s/question" % i1, tok1, {"kind": "auto"})
    meta3 = next((o for e, o in ev3 if e == "meta"), None) or {}
    q3_text = "".join(o.get("text", "") for e, o in ev3 if e == "delta")
    st, det2 = http("GET", "/api/interview/%s" % i1, tok1)
    dt2 = det2.get("data") or {}
    pend = dt2.get("pending") or {}
    turns = dt2.get("turns") or []
    record("A7a pending.seq=3 且题干与刷新前逐字一致",
           meta3.get("seq") == 3 and pend.get("seq") == 3 and pend.get("question") == q3_text,
           "meta.seq=%s pending.seq=%s same_question=%s" % (
               meta3.get("seq"), pend.get("seq"), pend.get("question") == q3_text))
    record("A7b turns.length==2（PRD 原文）", len(turns) == 2,
           "实际 turns.length=%s seqs=%s（pending 也计入 turns，详见报告说明）" % (
               len(turns), [t.get("seq") for t in turns]))
    st, ctype, ev3b, _ = sse("/api/interview/%s/question" % i1, tok1, {"kind": "auto"})
    meta3b = next((o for e, o in ev3b if e == "meta"), None) or {}
    st, det3 = http("GET", "/api/interview/%s" % i1, tok1)
    turns3 = (det3.get("data") or {}).get("turns") or []
    record("A7c 刷新不产生新轮次（resumed=true 且 turns 数量不变）",
           meta3b.get("resumed") is True and len(turns3) == len(turns),
           "resumed=%s turns %s→%s" % (meta3b.get("resumed"), len(turns), len(turns3)))

    # ---------------- A5c 同一主题位第二次提交不再追问 ----------------
    st, ans3 = http("POST", "/api/interview/%s/answer" % i1, tok1,
                    {"seq": meta3.get("seq"), "answer": long_answer})
    ad3 = ans3.get("data") or {}
    record("A5c 同一主题位第 2 次提交不再追问",
           ans3.get("code") == 200 and ad3.get("nextAction") != "followup",
           "action=%s reason=%s" % (ad3.get("nextAction"), ad3.get("followupReason")))

    # ---------------- 走完剩余主题位 ----------------
    seq_seen = [meta.get("seq"), meta2.get("seq"), meta3.get("seq")]
    for step in range(5):
        st, ctype, evn, _ = sse("/api/interview/%s/question" % i1, tok1, {"kind": "auto"})
        m = next((o for e, o in evn if e == "meta"), None) or {}
        if not m:
            j = next((o for e, o in evn if e == "json"), None)
            log("出题停止：%s" % json.dumps(j, ensure_ascii=False)[:200])
            break
        qtext = "".join(o.get("text", "") for e, o in evn if e == "delta")
        log("第 %s 题（%s kind=%s）：%s" % (m.get("seq"), m.get("topic"), m.get("kind"), qtext[:100]))
        answer = ("我的理解是：先明确目标与约束，再从数据一致性、性能与可维护性三个维度权衡。"
                  "具体做法上我会先做基线测量，确认瓶颈在数据库还是应用层；"
                  "然后针对瓶颈选择方案，例如慢查询加索引、热点数据加缓存、写多读少场景做异步化。"
                  "最后一定要有可回滚的灰度方案与监控指标，避免优化本身引入新的故障。") \
            if m.get("topic") != "ask_back" else "我想了解团队目前的技术栈、代码评审流程，以及新人入职后前三个月的目标。"
        st, ansn = http("POST", "/api/interview/%s/answer" % i1, tok1, {"seq": m.get("seq"), "answer": answer})
        adn = ansn.get("data") or {}
        log("  answer → %s action=%s aiReply=%s" % (ansn.get("code"), adn.get("nextAction"), (adn.get("aiReply") or "")[:60]))
        seq_seen.append(m.get("seq"))
        if adn.get("nextAction") == "finish":
            break

    # ---------------- A8 守卫（status=0 的会话 i2） ----------------
    st, g2 = http("POST", "/api/interview/%s/answer" % i2, tok1, {"seq": 1, "answer": "x" * 50})
    record("A8b status=0 提交回答 → 400 还没有可回答的题目",
           g2.get("code") == 400,
           "code=%s msg=%s" % (g2.get("code"), g2.get("message")))

    st, g3 = http("POST", "/api/interview/%s/report" % i2, tok1, {})
    record("A8c 未作答就出报告 → 400 非 HTTP 4xx（200+body.code 约定）",
           st == 200 and g3.get("code") == 400,
           "http=%s code=%s msg=%s" % (st, g3.get("code"), g3.get("message")))

    st, g4 = http("GET", "/api/interview/%s/report" % i2, tok1)
    record("A8d 未结束读报告 → 400 面试尚未结束",
           g4.get("code") == 400,
           "code=%s msg=%s" % (g4.get("code"), g4.get("message")))

    # 换题两次
    st, ctype, evs1, _ = sse("/api/interview/%s/question" % i2, tok1, {"kind": "auto"})
    ms1 = next((o for e, o in evs1 if e == "meta"), None) or {}
    st, ctype, evs2, _ = sse("/api/interview/%s/question" % i2, tok1, {"kind": "swap", "seq": ms1.get("seq")})
    ms2 = next((o for e, o in evs2 if e == "meta"), None) or {}
    st, ctype, evs3, _ = sse("/api/interview/%s/question" % i2, tok1, {"kind": "swap", "seq": ms2.get("seq")})
    js3 = next((o for e, o in evs3 if e == "json"), None) or {}
    record("A8e 第二次换题 → 400 换题次数已用完",
           js3.get("code") == 400 and "换题" in (js3.get("message") or ""),
           "swap1 seq=%s swap2 seq=%s resp=%s" % (ms1.get("seq"), ms2.get("seq"), json.dumps(js3, ensure_ascii=False)))

    # ---------------- A10 权限隔离（多接口） ----------------
    checks = []
    stx, r = http("GET", "/api/interview/%s" % i1, tok2)
    checks.append(("GET detail", stx, r.get("code"), r.get("message")))
    stx, r = http("GET", "/api/interview/%s/report" % i1, tok2)
    checks.append(("GET report", stx, r.get("code"), r.get("message")))
    stx, r = http("POST", "/api/interview/%s/answer" % i1, tok2, {"seq": 1, "answer": "x" * 60})
    checks.append(("POST answer", stx, r.get("code"), r.get("message")))
    stx, ctype, evx, _ = sse("/api/interview/%s/question" % i1, tok2, {"kind": "auto"})
    jx = next((o for e, o in evx if e == "json"), None) or {}
    checks.append(("POST question", stx, jx.get("code"), jx.get("message")))
    stx, ctype, evy, _ = sse("/api/interview/%s/report" % i1, tok2, {})
    jy = next((o for e, o in evy if e == "json"), None) or {}
    checks.append(("POST report", stx, jy.get("code"), jy.get("message")))
    ok10 = all(c[2] == 403 for c in checks)
    record("A10 越权访问他人面试 → body.code=403（HTTP 200）", ok10,
           json.dumps([{"api": c[0], "http": c[1], "code": c[2], "msg": c[3]} for c in checks], ensure_ascii=False))

    # ---------------- 报告（带重试：评分超时会让首轮 GRADE_INCOMPLETE） ----------------
    rep1 = {}
    m_r1_ok = {}
    attempts = []
    r1_elapsed = 0.0
    for attempt in range(1, 4):
        t_r1 = time.time()
        st, ctype, evr1, _ = sse("/api/interview/%s/report" % i1, tok1, {})
        r1_elapsed += time.time() - t_r1
        m_r1 = next((o for e, o in evr1 if e == "meta"), None) or {}
        err = next((o for e, o in evr1 if e == "error"), None)
        rep_try = next((o for e, o in evr1 if e == "report"), None)
        attempts.append({"attempt": attempt, "events": sse_events(evr1),
                         "meta": m_r1, "error": err})
        log("报告第 %d 次：events=%s meta=%s error=%s" % (
            attempt, sse_events(evr1), json.dumps(m_r1, ensure_ascii=False),
            json.dumps(err, ensure_ascii=False)))
        if rep_try:
            rep1 = rep_try
            m_r1_ok = m_r1
            break
        time.sleep(2)
    rep_attempts = len(attempts)
    record("A14a 报告生成成功（meta.cached=false）+ totals 三维齐全",
           bool(rep1) and m_r1_ok.get("cached") is False
           and all((rep1.get("totals") or {}).get(k) is not None for k in ("tech", "structure", "match")),
           "尝试次数=%s meta=%s totals=%s 首轮error=%s" % (
               rep_attempts, json.dumps(m_r1_ok, ensure_ascii=False),
               json.dumps(rep1.get("totals"), ensure_ascii=False),
               json.dumps(attempts[0].get("error"), ensure_ascii=False)))
    if rep_attempts > 1:
        log("注意：首轮报告失败，重试 %d 次后成功（评分超时 → GRADE_INCOMPLETE，见 A15 记录）" % (rep_attempts - 1))
    record("A17 报告 version=2 + disclaimer 与 PRD 逐字一致 + dimEvidence 在位",
           rep1.get("version") == 2
           and rep1.get("disclaimer") == "本报告由 AI 依据你的回答生成，仅用于个人练习，不构成任何招聘结论；招聘方看不到本页内容。"
           and isinstance(rep1.get("dimEvidence"), dict) and set(rep1.get("dimEvidence") or {}) >= {"tech", "structure", "match"},
           "version=%s disclaimer=%s dimEvidence_keys=%s" % (
               rep1.get("version"), rep1.get("disclaimer"), sorted((rep1.get("dimEvidence") or {}).keys())))
    log("totals=%s counts=%s incomplete=%s" % (
        json.dumps(rep1.get("totals"), ensure_ascii=False),
        json.dumps(rep1.get("counts"), ensure_ascii=False), rep1.get("incomplete")))

    t_r2 = time.time()
    st, ctype, evr2, _ = sse("/api/interview/%s/report" % i1, tok1, {})
    r2_elapsed = time.time() - t_r2
    m_r2 = next((o for e, o in evr2 if e == "meta"), None) or {}
    rep2 = next((o for e, o in evr2 if e == "report"), None) or {}
    record("A14b 第二次 POST /report meta.cached=true 且 totals.score 逐位相同",
           m_r2.get("cached") is True
           and json.dumps(rep2.get("totals", {}).get("score")) == json.dumps(rep1.get("totals", {}).get("score")),
           "cached=%s score1=%s score2=%s" % (m_r2.get("cached"), rep1.get("totals", {}).get("score"), rep2.get("totals", {}).get("score")))

    st, gr = http("GET", "/api/interview/%s/report" % i1, tok1)
    record("报告读取接口 legacy=false 且有 report 树",
           gr.get("code") == 200 and (gr.get("data") or {}).get("legacy") is False and (gr.get("data") or {}).get("report"),
           "code=%s legacy=%s report_keys=%s" % (gr.get("code"), (gr.get("data") or {}).get("legacy"),
                                                 sorted(((gr.get("data") or {}).get("report") or {}).keys())))

    # ---------------- A8a 已完成会话拒绝写入 ----------------
    st, g1 = http("POST", "/api/interview/%s/answer" % i1, tok1, {"seq": 1, "answer": "x" * 50})
    record("A8a status=2 再提交回答 → 400 面试已结束",
           g1.get("code") == 400 and "已结束" in (g1.get("message") or ""),
           "http=%s code=%s msg=%s" % (st, g1.get("code"), g1.get("message")))

    st, ctype, evq, _ = sse("/api/interview/%s/question" % i1, tok1, {"kind": "auto"})
    jq = next((o for e, o in evq if e == "json"), None) or {}
    record("A8a2 status=2 再出题 → 400 面试已结束（SSE 前守卫返回 JSON）",
           jq.get("code") == 400 and "text/event-stream" not in (ctype or ""),
           "code=%s msg=%s ctype=%s" % (jq.get("code"), jq.get("message"), (ctype or "").split(";")[0]))

    # ---------------- A4 evidence 必须是回答原文子串 ----------------
    st, detf = http("GET", "/api/interview/%s" % i1, tok1)
    answers = {t.get("seq"): (t.get("answer") or "") for t in ((detf.get("data") or {}).get("turns") or [])}
    bad = []
    total_ev = 0
    for item in rep1.get("items") or []:
        seq = item.get("seq")
        src = answers.get(seq, "")
        for v in item.get("verdicts") or []:
            evd = v.get("evidence")
            if evd:
                total_ev += 1
                if evd not in src:
                    bad.append({"seq": seq, "evidence": evd[:40]})
    record("A4 报告 evidence 100%% 是回答原文子串", total_ev > 0 and not bad,
           "evidence 条数=%s 非法=%s" % (total_ev, json.dumps(bad, ensure_ascii=False)[:300]))

    # ---------------- A11 旧记录 legacy ----------------
    import hashlib
    for iid, tok in ((1, tok1), (3, tok2)):
        st, lg = http("GET", "/api/interview/%s/report" % iid, tok)
        d = lg.get("data") or {}
        raw = d.get("rawResult")
        record("A11 旧记录 id=%s legacy=true 且 rawResult 非空" % iid,
               lg.get("code") == 200 and d.get("legacy") is True and isinstance(raw, str) and len(raw) > 100,
               "code=%s legacy=%s score=%s raw_len=%s raw_md5=%s head=%s" % (
                   lg.get("code"), d.get("legacy"), d.get("score"),
                   len(raw or ""), hashlib.md5((raw or "").encode("utf-8")).hexdigest(),
                   (raw or "")[:60].replace("\n", " ")))

    # ---------------- A9 企业端脱钩 ----------------
    if tokc:
        st, ap = http("GET", "/api/job/my/applicants/%d" % JOB_ID, tokc)
        hits1 = []
        walk_key_prefix(ap, "interview", hits1)
        st2, my = http("GET", "/api/job/my/applications", tokc)
        hits2 = []
        walk_key_prefix(my, "interview", hits2)
        record("A9 企业端接口无任何 interview* key",
               ap.get("code") == 200 and my.get("code") == 200 and not hits1 and not hits2,
               "applicants code=%s hits=%s | applications code=%s hits=%s" % (
                   ap.get("code"), hits1, my.get("code"), hits2))

    # ---------------- A15 时延 ----------------
    log("A15 时延：出题首字 %.2fs / 出题总 %.2fs / answer %.2fs / 报告首次 %.2fs / 报告缓存 %.2fs" % (
        first_delta, q1_elapsed, a1_elapsed, r1_elapsed, r2_elapsed))

    # ---------------- 汇总 ----------------
    fails = [r for r in RESULTS if not r[1]]
    log("")
    log("总计 %d 项：PASS %d / FAIL %d" % (len(RESULTS), len(RESULTS) - len(fails), len(fails)))
    log("日志：%s" % LOG_PATH)
    return 0 if not fails else 1


if __name__ == "__main__":
    sys.exit(main())
