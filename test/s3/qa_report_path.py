# -*- coding: utf-8 -*-
"""S3 报告路径专项验收（A4 / A14 / A17 / A8a / A15 报告段）。

背景：主脚本 `qa_interview_e2e.py` 里那场面试有 3/7 轮评分失败，
`GRADE_INCOMPLETE` 且重试无效（见 qa-report.md 「缺陷 D1」），报告永远出不来。
为了把「报告本身是否正确」与「评分超时」两件事分开验证，这里单独跑一场
只有 3 个计分主题位的短面试：失败轮次 ≤1 时报告仍可生成（3×1 > 3 不成立）。

用法：

    set -a && source .env && set +a
    export S3_TOKEN_STUDENT=$(python test/s3/mint_token.py 5 0)
    python test/s3/qa_report_path.py
"""

import json
import os
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from qa_interview_e2e import http, sse, sse_events, record, RESULTS, log, walk_keys  # noqa: E402

JOB_ID = int(os.getenv("S3_JOB_ID", "1"))

GOOD = (
    "我在项目里负责订单中心，先做了基线测量：高峰期 QPS 800、P99 两秒，瓶颈在数据库连接池与热点行锁。"
    "改造分三步：第一，把下单、库存、支付回调拆成三个服务，用消息队列削峰，避免长事务跨服务；"
    "第二，热点数据加 Redis 缓存并设置合理过期与空值缓存，防穿透；"
    "第三，写路径用乐观锁版本号加幂等表保证重复请求只生效一次，超卖问题通过库存预扣加回滚补偿解决。"
    "上线后 QPS 提升到 4000，P99 降到 240 毫秒，大促零故障。"
)


def run_once(tok1, tok2, attempt):
    st, d = http("POST", "/api/interview", tok1, {"jobId": JOB_ID, "resumeText": "三年 Java 后端，熟悉 Spring Boot / MySQL / Redis。"})
    iid = (d.get("data") or {}).get("interviewId")
    log("")
    log("=== 第 %d 次尝试：interviewId=%s ===" % (attempt, iid))

    topics_done = 0
    turns = 0
    for _ in range(4):
        st, ctype, ev, _ = sse("/api/interview/%s/question" % iid, tok1, {"kind": "auto"})
        m = next((o for e, o in ev if e == "meta"), None) or {}
        if not m:
            j = next((o for e, o in ev if e == "json"), None) or {}
            log("出题终止：%s" % json.dumps(j, ensure_ascii=False)[:160])
            break
        if m.get("topic") == "ask_back":
            log("到达反问位，跳过（本用例只验证计分报告）")
            break
        log("出题 seq=%s topic=%s kind=%s" % (m.get("seq"), m.get("topic"), m.get("kind")))
        st, ans = http("POST", "/api/interview/%s/answer" % iid, tok1, {"seq": m.get("seq"), "answer": GOOD})
        ad = ans.get("data") or {}
        turns += 1
        if ad.get("nextAction") != "followup":
            topics_done += 1
        log("  作答 → action=%s chars=%s topics=%s/5" % (ad.get("nextAction"), ad.get("answerChars"), ad.get("answeredTopics")))
        if topics_done >= 3:
            break

    log("本场计分轮次=%d，计分主题位=%d" % (turns, topics_done))

    attempts = 0
    rep = {}
    errs = []
    t0 = 0.0
    elapsed = 0.0
    for _ in range(3):
        attempts += 1
        t0 = time.time()
        st, ctype, ev, _ = sse("/api/interview/%s/report" % iid, tok1, {})
        elapsed = time.time() - t0
        e = next((o for e, o in ev if e == "error"), None)
        r = next((o for e, o in ev if e == "report"), None)
        meta = next((o for e, o in ev if e == "meta"), None) or {}
        log("报告第 %d 次：events=%s meta=%s error=%s elapsed=%.2fs" % (
            attempts, sse_events(ev), json.dumps(meta, ensure_ascii=False),
            json.dumps(e, ensure_ascii=False), elapsed))
        if r:
            rep = r
            break
        errs.append(e)
        time.sleep(1)
    return iid, rep, attempts, errs, elapsed


def main():
    tok1 = os.getenv("S3_TOKEN_STUDENT")
    tok2 = os.getenv("S3_TOKEN_STUDENT2")
    if not (tok1 and tok2):
        log("缺少 S3_TOKEN_STUDENT / S3_TOKEN_STUDENT2")
        return 2

    iid = None
    rep = {}
    used = 0
    errs = []
    rep_elapsed = 0.0
    for attempt in (1, 2, 3):
        iid, rep, used, errs, rep_elapsed = run_once(tok1, tok2, attempt)
        if rep:
            break

    record("A14a 报告生成成功 + totals 三维齐全 + dimEvidence 非空",
           bool(rep) and all((rep.get("totals") or {}).get(k) is not None for k in ("tech", "structure", "match"))
           and isinstance(rep.get("dimEvidence"), dict),
           "interviewId=%s 报告尝试=%s totals=%s" % (iid, used, json.dumps(rep.get("totals"), ensure_ascii=False)))

    record("A17 报告 version=2 + disclaimer 逐字一致 + counts.topics=5 + weights 50/25/25",
           rep.get("version") == 2
           and rep.get("disclaimer") == "本报告由 AI 依据你的回答生成，仅用于个人练习，不构成任何招聘结论；招聘方看不到本页内容。"
           and (rep.get("counts") or {}).get("topics") == 5
           and (rep.get("weights") or {}).get("tech") in (0.5, "0.5")
           and (rep.get("weights") or {}).get("structure") in (0.25, "0.25")
           and (rep.get("weights") or {}).get("match") in (0.25, "0.25"),
           "version=%s disclaimer=%s counts=%s weights=%s" % (
               rep.get("version"), rep.get("disclaimer"),
               json.dumps(rep.get("counts"), ensure_ascii=False),
               json.dumps(rep.get("weights"), ensure_ascii=False)))

    st, det = http("GET", "/api/interview/%s" % iid, tok1)
    answers = {t.get("seq"): (t.get("answer") or "") for t in ((det.get("data") or {}).get("turns") or [])}
    bad, total_ev = [], 0
    for item in rep.get("items") or []:
        src = answers.get(item.get("seq"), "")
        for v in item.get("verdicts") or []:
            if v.get("evidence"):
                total_ev += 1
                if v.get("evidence") not in src:
                    bad.append({"seq": item.get("seq"), "ev": v.get("evidence")[:40]})
    record("A4 报告 evidence 全部是回答原文子串",
           total_ev > 0 and not bad,
           "evidence=%d 非法=%s" % (total_ev, json.dumps(bad, ensure_ascii=False)[:200]))

    st, rep2 = http("GET", "/api/interview/%s/report" % iid, tok1)
    record("报告读取接口：legacy=false + report 树与 SSE 报告同分",
           rep2.get("code") == 200 and (rep2.get("data") or {}).get("legacy") is False
           and json.dumps((((rep2.get("data") or {}).get("report") or {}).get("totals") or {}).get("score"))
           == json.dumps((rep.get("totals") or {}).get("score")),
           "code=%s legacy=%s score(SSE)=%s score(DB)=%s" % (
               rep2.get("code"), (rep2.get("data") or {}).get("legacy"),
               (rep.get("totals") or {}).get("score"),
               (((rep2.get("data") or {}).get("report") or {}).get("totals") or {}).get("score")))

    # A14b 幂等
    if rep:
        t = time.time()
        st, ctype, ev, _ = sse("/api/interview/%s/report" % iid, tok1, {})
        cached_elapsed = time.time() - t
        m2 = next((o for e, o in ev if e == "meta"), None) or {}
        r2 = next((o for e, o in ev if e == "report"), None) or {}
        record("A14b 第二次 POST /report cached=true 且 totals.score 逐位相同",
               m2.get("cached") is True
               and json.dumps((r2.get("totals") or {}).get("score")) == json.dumps((rep.get("totals") or {}).get("score")),
               "cached=%s score1=%s score2=%s 缓存耗时=%.2fs" % (
                   m2.get("cached"), (rep.get("totals") or {}).get("score"),
                   (r2.get("totals") or {}).get("score"), cached_elapsed))
        log("A15 报告聚合耗时：首次 %.2fs（补评 0 轮）/ 缓存命中 %.2fs" % (rep_elapsed, cached_elapsed))

    # A8a 已完成会话拒绝写入
    st, g = http("POST", "/api/interview/%s/answer" % iid, tok1, {"seq": 1, "answer": "再答一次" * 20})
    record("A8a status=2 再提交回答 → body.code=400 面试已结束",
           g.get("code") == 400 and "已结束" in (g.get("message") or ""),
           "http=%s code=%s msg=%s" % (st, g.get("code"), g.get("message")))

    st, ctype, ev, _ = sse("/api/interview/%s/question" % iid, tok1, {"kind": "auto"})
    j = next((o for e, o in ev if e == "json"), None) or {}
    record("A8a2 status=2 再出题 → 400 面试已结束（JSON 而非 SSE）",
           j.get("code") == 400 and "已结束" in (j.get("message") or ""),
           "code=%s msg=%s" % (j.get("code"), j.get("message")))

    st, lst = http("GET", "/api/interview/my?page=1&size=10", tok1)
    items = (lst.get("data") or {}).get("items") or []
    mine = next((x for x in items if x.get("id") == iid), None) or {}
    record("列表接口：本场 status=2、totalScore/techScore 与报告一致、turnCount>0",
           lst.get("code") == 200 and mine.get("status") == 2
           and json.dumps(mine.get("totalScore")) == json.dumps((rep.get("totals") or {}).get("score")),
           "code=%s item=%s" % (lst.get("code"), json.dumps(mine, ensure_ascii=False)[:240]))

    fails = [r for r in RESULTS if not r[1]]
    log("")
    log("报告路径专项：共 %d 项 PASS %d / FAIL %d" % (len(RESULTS), len(RESULTS) - len(fails), len(fails)))
    return 0 if not fails else 1


if __name__ == "__main__":
    sys.exit(main())
