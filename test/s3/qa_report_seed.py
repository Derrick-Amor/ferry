# -*- coding: utf-8 -*-
"""S3 报告聚合造数验收（A14 / A17 / A4 / counts / partial / insufficient）。

为什么需要造数：当前环境模型评分超时率 ~70%（缺陷 D1），真实作答拿不到报告。
报告聚合与降级逻辑本身是纯计算，可以脱离模型验证——这里按
`docs/s3/architecture.md` §6.11.3 的 78.4 样例逐轮写库，再 `POST /report` 复算。

**只操作本脚本自己新建的面试行**，结束会 DELETE（turn 级联删）。
绝不触碰 id<=4 的真实旧记录（A11 要用它们的 result 做逐字节比对）。

用法：

    set -a && source .env && set +a
    export S3_TOKEN_STUDENT=$(python test/s3/mint_token.py 5 0)
    python test/s3/qa_report_seed.py
"""

import json
import os
import subprocess
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from qa_interview_e2e import http, sse, sse_events, record, RESULTS, log  # noqa: E402

DB = os.getenv("DB_NAME", "ferry")
DOCKER = os.getenv("S3_DOCKER", "docker")
TOK = os.environ.get("S3_TOKEN_STUDENT", "")

CREATED = []


def mysql(sql):
    """在 ferry-mysql 里执行 SQL，口令走 MYSQL_PWD（不回显）。"""
    cmd = [DOCKER, "exec", "-i", "-e", "MYSQL_PWD=" + os.environ.get("MYSQL_ROOT_PASSWORD", ""),
           "ferry-mysql", "mysql", "-uroot", "-N", "-B", "--default-character-set=utf8mb4", DB]
    p = subprocess.run(cmd, input=sql.encode("utf-8"), capture_output=True)
    if p.returncode != 0:
        raise RuntimeError(p.stderr.decode("utf-8", "replace")[:800])
    return p.stdout.decode("utf-8", "replace")


def q(v):
    """SQL 字符串字面量。"""
    return "'" + str(v).replace("\\", "\\\\").replace("'", "''") + "'"


def rubric(points):
    return json.dumps([{"code": c, "point": p, "weight": w} for c, p, w in points], ensure_ascii=False)


def grade(verdicts, structure, match, advice):
    doc = {
        "verdicts": [{"code": c, "point": p, "weight": w, "verdict": v, "evidence": e}
                     for c, p, w, v, e in verdicts],
        "structure": {"score": structure, "evidence": "结构清晰，先背景后做法"},
        "match": {"score": match, "evidence": "与岗位交易链路要求匹配"},
        "missing": [p for c, p, w, v, e in verdicts if v != "hit"],
        "advice": advice,
    }
    return json.dumps(doc, ensure_ascii=False)


A2 = ("我在订单中心负责重构，先做基线测量确认瓶颈在数据库连接池，"
      "然后把下单与库存拆成两个服务，用消息队列削峰，最后用乐观锁加幂等表保证重复请求只生效一次。")
A3 = ("具体做法是把库存预扣与回滚补偿做成两个阶段，每个阶段都加了超时与告警，"
      "失败时按业务键回查状态再决定重试还是补偿。")
A4 = ("Spring Boot 的自动配置基于条件注解，启动时读取自动配置类清单，"
      "再按类路径与配置条件决定是否装配对应 Bean。")
A5 = ("我认为自己的分布式系统经验与岗位的交易链路要求高度匹配，"
      "做过高并发与一致性治理，也能承担线上排障。")
A1 = ("我做过三年 Java 后端，主要负责订单与支付相关服务，平时也会参与压测与线上值班。")
A6 = "我想了解团队的技术栈与代码评审流程，以及新人前三个月的目标。"


def seed_case_a(iid):
    """§6.11.3 的 6 轮样例：4 计入 + 1 评分失败 + 1 ask_back。"""
    rows = [
        # seq, topic, parent, question, rubric, answer, counted, grade_status, grade_json
        (1, "self_intro", None, "请先做个自我介绍。", rubric([("c1", "经历", 1.0)]), A1, 1, 2, None),
        (2, "project", None, "讲讲订单系统重构里你做了什么。",
         rubric([("p1", "基线测量", 0.40), ("p2", "服务拆分", 0.30), ("p3", "幂等设计", 0.30)]),
         A2, 1, 1, grade([
             ("p1", "基线测量", 0.40, "hit", "先做基线测量确认瓶颈在数据库连接池"),
             ("p2", "服务拆分", 0.30, "partial", "把下单与库存拆成两个服务"),
             ("p3", "幂等设计", 0.30, "hit", "用乐观锁加幂等表保证重复请求只生效一次"),
         ], 74.0, 76.0, ["补充压测数据"])),
        (3, "project", 2, "那库存一致性怎么保证的？",
         rubric([("p1", "基线测量", 0.40), ("p2", "服务拆分", 0.30), ("p3", "幂等设计", 0.30)]),
         A3, 1, 1, grade([
             ("p1", "基线测量", 0.40, "hit", "把库存预扣与回滚补偿做成两个阶段"),
             ("p2", "服务拆分", 0.30, "hit", "每个阶段都加了超时与告警"),
             ("p3", "幂等设计", 0.30, "miss", None),
         ], 78.0, 79.0, ["补充失败重试的幂等键设计"])),
        (4, "tech", None, "Spring Boot 自动配置是怎么工作的？",
         rubric([("t1", "条件注解", 0.30), ("t2", "自动配置类清单", 0.30),
                 ("t3", "类路径条件", 0.20), ("t4", "装配顺序", 0.20)]),
         A4, 1, 1, grade([
             ("t1", "条件注解", 0.30, "hit", "基于条件注解"),
             ("t2", "自动配置类清单", 0.30, "hit", "启动时读取自动配置类清单"),
             ("t3", "类路径条件", 0.20, "hit", "按类路径与配置条件决定"),
             ("t4", "装配顺序", 0.20, "miss", None),
         ], 76.0, 81.0, ["补充装配顺序"])),
        (5, "match", None, "为什么觉得自己适合这个岗位？",
         rubric([("m1", "经验匹配", 0.35), ("m2", "并发能力", 0.25),
                 ("m3", "排障能力", 0.20), ("m4", "业务理解", 0.20)]),
         A5, 1, 1, grade([
             ("m1", "经验匹配", 0.35, "hit", "与岗位的交易链路要求高度匹配"),
             ("m2", "并发能力", 0.25, "hit", "做过高并发与一致性治理"),
             ("m3", "排障能力", 0.20, "hit", "也能承担线上排障"),
             ("m4", "业务理解", 0.20, "miss", None),
         ], 77.0, 75.0, ["补充业务指标"])),
        (6, "ask_back", None, "你有什么想问这家公司或这个岗位的？", "[]", A6, 0, 0, None),
    ]
    values = []
    for seq, topic, parent, question, rub, answer, counted, gs, gj in rows:
        chars = len("".join(answer.split()))
        values.append("(%s,%d,%s,%s,%s,%s,%s,%d,%d,%d,%d,%s,NOW())" % (
            iid, seq, q(topic), "NULL" if parent is None else str(parent), q(question), q(rub),
            q(answer), chars, counted, 0, gs, "NULL" if gj is None else q(gj)))
    mysql("INSERT INTO ai_interview_turn "
          "(interview_id,seq,topic,parent_seq,question,rubric,answer,answer_chars,counted,voided,grade_status,grade_json,answer_time) "
          "VALUES " + ",".join(values) + ";\n"
          "UPDATE ai_interview SET status=1, report_json=NULL WHERE id=%d;\n" % iid)


def seed_case_d(iid):
    """3 个计分轮次已评 + 1 个未答 pending（验 counts.turns 含 pending）。"""
    rows = [
        (1, "self_intro", None, "请先做个自我介绍。", rubric([("c1", "经历", 1.0)]), A1, 1, 1,
         grade([("c1", "经历", 1.0, "hit", "我做过三年 Java 后端")], 70.0, 70.0, [])),
        (2, "project", None, "讲讲你负责的项目。",
         rubric([("p1", "基线测量", 0.5), ("p2", "幂等设计", 0.5)]), A2, 1, 1,
         grade([("p1", "基线测量", 0.5, "hit", "先做基线测量确认瓶颈在数据库连接池"),
                ("p2", "幂等设计", 0.5, "hit", "用乐观锁加幂等表保证重复请求只生效一次")], 72.0, 74.0, [])),
        (3, "tech", None, "讲讲 Spring Boot 自动配置。",
         rubric([("t1", "条件注解", 0.5), ("t2", "自动配置类清单", 0.5)]), A4, 1, 1,
         grade([("t1", "条件注解", 0.5, "hit", "基于条件注解"),
                ("t2", "自动配置类清单", 0.5, "partial", "启动时读取自动配置类清单")], 75.0, 76.0, [])),
    ]
    values = []
    for seq, topic, parent, question, rub, answer, counted, gs, gj in rows:
        chars = len("".join(answer.split()))
        values.append("(%s,%d,%s,%s,%s,%s,%s,%d,%d,%d,%d,%s,NOW())" % (
            iid, seq, q(topic), "NULL", q(question), q(rub), q(answer), chars, counted, 0, gs, q(gj)))
    # 第 4 题只出题不答（pending）
    values.append("(%s,4,'match',NULL,%s,%s,NULL,0,1,0,0,NULL,NOW())" % (
        iid, q("为什么觉得自己适合这个岗位？"), q(rubric([("m1", "经验匹配", 0.5), ("m2", "业务理解", 0.5)]))))
    mysql("INSERT INTO ai_interview_turn "
          "(interview_id,seq,topic,parent_seq,question,rubric,answer,answer_chars,counted,voided,grade_status,grade_json,answer_time) "
          "VALUES " + ",".join(values) + ";\n"
          "UPDATE ai_interview SET status=1, report_json=NULL WHERE id=%d;\n" % iid)


def new_interview():
    st, d = http("POST", "/api/interview", TOK, {"jobId": 1})
    iid = (d.get("data") or {}).get("interviewId")
    if not iid:
        raise RuntimeError("创建面试失败：%s" % json.dumps(d, ensure_ascii=False))
    CREATED.append(iid)
    return iid


def post_report(iid):
    t0 = time.time()
    st, ctype, ev, _ = sse("/api/interview/%s/report" % iid, TOK, {})
    elapsed = time.time() - t0
    return {
        "status": st, "ctype": ctype, "events": sse_events(ev), "elapsed": elapsed,
        "meta": next((o for e, o in ev if e == "meta"), None) or {},
        "report": next((o for e, o in ev if e == "report"), None),
        "error": next((o for e, o in ev if e == "error"), None),
    }


DISCLAIMER = "本报告由 AI 依据你的回答生成，仅用于个人练习，不构成任何招聘结论；招聘方看不到本页内容。"


def main():
    if not TOK:
        log("缺少 S3_TOKEN_STUDENT")
        return 2

    # ---------- A. §6.11.3 的 78.4 样例 ----------
    iid_a = new_interview()
    seed_case_a(iid_a)
    log("=== A 用例：interview=%s（§6.11.3 的 6 轮样例） ===" % iid_a)

    r = post_report(iid_a)
    log("events=%s events_meta=%s error=%s 聚合耗时=%.3fs" % (
        r["events"], json.dumps(r["meta"], ensure_ascii=False), json.dumps(r["error"], ensure_ascii=False),
        r["elapsed"]))
    rep = r["report"] or {}
    totals = rep.get("totals") or {}
    counts = rep.get("counts") or {}
    log("totals=%s" % json.dumps(totals, ensure_ascii=False))
    log("counts=%s" % json.dumps(counts, ensure_ascii=False))

    record("§6.11.3 复算：tech=80.0 structure=76.0 match=77.6 score=78.4",
           str(totals.get("tech")) == "80.0" and str(totals.get("structure")) == "76.0"
           and str(totals.get("match")) == "77.6" and str(totals.get("score")) == "78.4",
           "totals=%s" % json.dumps(totals, ensure_ascii=False))

    record("counts 五字段：topics=5 turns=6 graded=4 failed=1 followups=1",
           counts.get("topics") == 5 and counts.get("turns") == 6 and counts.get("graded") == 4
           and counts.get("failed") == 1 and counts.get("followups") == 1
           and sorted(counts.keys()) == ["failed", "followups", "graded", "topics", "turns"],
           "counts=%s" % json.dumps(counts, ensure_ascii=False))

    record("items 6 张卡片（含 ask_back，counted=false、scores=null）",
           len(rep.get("items") or []) == 6
           and [i.get("seq") for i in rep.get("items") or []] == [1, 2, 3, 4, 5, 6]
           and (rep["items"][5].get("counted") is False and rep["items"][5].get("scores") is None),
           "items=%s" % json.dumps([[i.get("seq"), i.get("counted"), i.get("scores")] for i in rep.get("items") or []],
                                   ensure_ascii=False))

    dbev = rep.get("dimEvidence") or {}
    record("dimEvidence 三维都有 high/low 且 seq 可追溯",
           all(isinstance(dbev.get(k), dict) and dbev[k].get("high", {}).get("seq")
               and dbev[k].get("low", {}).get("seq") for k in ("tech", "structure", "match")),
           "dimEvidence=%s" % json.dumps(dbev, ensure_ascii=False))

    record("A17 version=2 + disclaimer 逐字一致",
           rep.get("version") == 2 and rep.get("disclaimer") == DISCLAIMER,
           "version=%s disclaimer=%s" % (rep.get("version"), rep.get("disclaimer")))

    dbrow = mysql("SELECT status, score, tech_score, structure_score, match_score, "
                  "LENGTH(report_json) FROM ai_interview WHERE id=%d;" % iid_a).strip()
    log("库内：%s" % dbrow)
    record("写库：status=2 且 score/三维与报告一致（decimal 两位）",
           dbrow.split("\t")[:5] == ["2", "78.40", "80.00", "76.00", "77.60"],
           "row=%s" % dbrow.replace("\t", " | "))

    r2 = post_report(iid_a)
    rep2 = r2["report"] or {}
    record("A14b 第二次 POST /report cached=true 且 totals 逐位相同",
           r2["meta"].get("cached") is True
           and json.dumps(rep2.get("totals"), sort_keys=True) == json.dumps(totals, sort_keys=True),
           "cached=%s totals2=%s" % (r2["meta"].get("cached"), json.dumps(rep2.get("totals"), ensure_ascii=False)))

    # A4：所有 evidence 是回答原文子串
    ans = {}
    for line in mysql("SELECT seq, answer FROM ai_interview_turn WHERE interview_id=%d;" % iid_a).splitlines():
        if "\t" in line:
            s, a = line.split("\t", 1)
            ans[int(s)] = a
    bad, total_ev = [], 0
    for item in rep.get("items") or []:
        src = ans.get(item.get("seq"), "")
        for v in item.get("verdicts") or []:
            if v.get("evidence"):
                total_ev += 1
                if v.get("evidence") not in src:
                    bad.append({"seq": item.get("seq"), "ev": v["evidence"]})
    record("A4 报告 evidence 全部为回答原文子串", total_ev > 0 and not bad,
           "evidence=%d 非法=%s" % (total_ev, json.dumps(bad, ensure_ascii=False)[:200]))

    # ---------- B. partial：去掉 structure ----------
    mysql("UPDATE ai_interview_turn SET grade_json=JSON_REMOVE(grade_json,'$.structure') "
          "WHERE interview_id=%d AND counted=1 AND grade_status=1;\n"
          "UPDATE ai_interview SET status=1, report_json=NULL, score=NULL, tech_score=NULL, "
          "structure_score=NULL, match_score=NULL WHERE id=%d;" % (iid_a, iid_a))
    r = post_report(iid_a)
    rep = r["report"] or {}
    totals = rep.get("totals") or {}
    dbev = rep.get("dimEvidence") or {}
    log("partial: totals=%s incomplete=%s dimEvidence.structure=%s" % (
        json.dumps(totals, ensure_ascii=False), rep.get("incomplete"),
        json.dumps(dbev.get("structure"), ensure_ascii=False)))
    record("partial：structure=null 且 score=null、incomplete=partial、dimEvidence.structure=null",
           totals.get("structure") is None and totals.get("score") is None
           and rep.get("incomplete") == "partial" and dbev.get("structure") is None,
           "totals=%s incomplete=%s" % (json.dumps(totals, ensure_ascii=False), rep.get("incomplete")))

    # ---------- C. insufficient：只剩 2 个计分主题位 ----------
    mysql("DELETE FROM ai_interview_turn WHERE interview_id=%d AND seq IN (4,5);\n"
          "UPDATE ai_interview SET status=1, report_json=NULL, score=NULL, tech_score=NULL, "
          "structure_score=NULL, match_score=NULL WHERE id=%d;" % (iid_a, iid_a))
    r = post_report(iid_a)
    rep = r["report"] or {}
    totals = rep.get("totals") or {}
    dbev = rep.get("dimEvidence") or {}
    dbrow = mysql("SELECT status, score, LENGTH(report_json), report_json IS NULL FROM ai_interview WHERE id=%d;" % iid_a).strip()
    log("insufficient: totals=%s incomplete=%s dimEvidence=%s" % (
        json.dumps(totals, ensure_ascii=False), rep.get("incomplete"),
        json.dumps(dbev, ensure_ascii=False)))
    record("insufficient：三维与总分全 null、dimEvidence 仍为对象（三子项 null）、status=2 且 report_json 已写库",
           all(totals.get(k) is None for k in ("tech", "structure", "match", "score"))
           and rep.get("incomplete") == "insufficient"
           and isinstance(dbev, dict) and all(dbev.get(k) is None for k in ("tech", "structure", "match"))
           and dbrow.split("\t")[0] == "2" and dbrow.split("\t")[2] != "0",
           "totals=%s incomplete=%s db=%s" % (json.dumps(totals, ensure_ascii=False),
                                              rep.get("incomplete"), dbrow.replace("\t", " | ")))

    # ---------- D. counts.turns 含 pending ----------
    iid_d = new_interview()
    seed_case_d(iid_d)
    log("=== D 用例：interview=%s（3 已评 + 1 未答 pending） ===" % iid_d)
    r = post_report(iid_d)
    rep = r["report"] or {}
    counts = rep.get("counts") or {}
    log("counts=%s totals=%s" % (json.dumps(counts, ensure_ascii=False),
                                 json.dumps(rep.get("totals"), ensure_ascii=False)))
    record("counts.turns 含 pending：turns=4、graded=3、failed=0、items=3",
           counts.get("turns") == 4 and counts.get("graded") == 3 and counts.get("failed") == 0
           and len(rep.get("items") or []) == 3,
           "counts=%s items=%d" % (json.dumps(counts, ensure_ascii=False), len(rep.get("items") or [])))

    fails = [x for x in RESULTS if not x[1]]
    log("")
    log("造数验收：共 %d 项 PASS %d / FAIL %d" % (len(RESULTS), len(RESULTS) - len(fails), len(fails)))
    return 0 if not fails else 1


if __name__ == "__main__":
    code = 2
    try:
        code = main()
    finally:
        if CREATED:
            ids = ",".join(str(i) for i in CREATED)
            try:
                mysql("DELETE FROM ai_interview WHERE id IN (%s);" % ids)
                log("已清理测试面试 id=%s（turn 级联删除）" % ids)
            except Exception as e:  # noqa: BLE001
                log("清理失败（请手工删除 id=%s）：%s" % (ids, e))
    sys.exit(code)
