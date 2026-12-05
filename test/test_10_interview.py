# -*- coding: utf-8 -*-
"""面试模块（/api/interview）：创建 / 详情 / 出题 / 回答 / 报告 / 我的面试。

数据来自 test_case.xlsx 的 interview sheet。这批用例是从 job sheet 迁移来的：
面试能力已从 /api/job/ai-interview/*、/api/job/interview/* 拆成独立模块，
旧路径已下线（访问会 404），所以按新契约重写。

刻意不覆盖的部分：/question 与 /report 的 SSE 成功流。
出题要调大模型、报告要补评，pytest 里等 SSE 容易挂住且不稳定；
这两条只测「守卫失败立刻返回 JSON」的分支（未登录 401 / 面试不存在 400），
成功流由前端联调与 InterviewServiceImpl 的单元测试覆盖。
"""

import pytest
from helpers import load_cases, run_case

CASES = load_cases("interview")


@pytest.mark.parametrize("case", CASES, ids=lambda c: f"{c.get('case_id')}-{c.get('title')}")
def test_interview(case, base_url, tokens):
    run_case(case, base_url, tokens)
