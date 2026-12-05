# -*- coding: utf-8 -*-
"""业务规则正确性用例（不是「异常路径堆砌」）。

原有 196 条里正常路径与异常路径约 1:3 —— 参数校验、404、未登录全覆盖，
但「这条业务规则本身对不对」几乎没测。本文件补的就是后者，每条用例
头部都写清它在验证哪条规则。

两类写法：
- 静态可判定的 → test_case.xlsx 的 business sheet，走 Excel 驱动（本文件上半部分）；
- 需要「操作前后对比」的 → 代码用例（本文件下半部分）。
  Excel 的 expect_field 只能写死值，表达不了「收藏数 +1」「审核后 1→2」。

数据纪律：凡是会改库的用例都在 finally 里把状态改回去；无法用接口复原的
记录（apply 行、orders 行、测试新建的课程）在交付报告里逐条列出了清理方式。

用到的演示数据（backend/src/main/resources/db/migration/V1__ferry_schema.sql）：
  课程 1/2/5    → teacher01(id=2) 所有；课程 3/4/6 → teacher02(id=3) 所有
  职位 48/49/50 → status=1（在架）
  测试账号：student01(id=5) / teacher01(id=2) / admin(id=1)
"""

import time

import pytest
import requests

from helpers import load_cases, run_case

CASES = load_cases("business")

# —— 演示数据常量（改 seed 时这些数字要一起改） ——
COURSE_OF_TEACHER1 = 5      # B1：申请下架 → 审核通过 → 下架
COURSE_TEACHER1_KEEP = 1    # B5：申请下架 → 审核驳回 → 仍在架
COURSE_OF_TEACHER2 = 3      # B4：越权目标（属 teacher02）
COURSE_COLLECT = 3          # B3：课程收藏 toggle（student01 未收藏）
JOB_COLLECT = 49            # B3：职位收藏 toggle（student01 未收藏）
JOB_OF_COMPANY1 = 50        # B4：越权目标（发布者是企业账号 company01）

PUBLIC_PAGE = {"page": 1, "size": 100}


# ----------------------------------------------------------------------
# 基础工具
# ----------------------------------------------------------------------

def _get(url, token=None, params=None):
    headers = {"Authorization": f"Bearer {token}"} if token else {}
    return requests.get(url, params=params, headers=headers, timeout=20).json()


def _post(url, token=None, params=None, body=None):
    headers = {"Authorization": f"Bearer {token}"} if token else {}
    return requests.post(url, params=params, json=body, headers=headers, timeout=30).json()


def _put(url, token=None, params=None, body=None):
    headers = {"Authorization": f"Bearer {token}"} if token else {}
    return requests.put(url, params=params, json=body, headers=headers, timeout=20).json()


def _pending_applies(base_url, admin_token):
    r = _get(f"{base_url}/api/apply/pending", admin_token, {"page": 1, "size": 200})
    assert r["code"] == 200, f"待审列表应可读：{r}"
    return r["data"]["list"]


def _find_pending_apply(base_url, admin_token, apply_type, target_id):
    """在待审列表里按 (applyType, targetId) 找申请 id。

    必须按 targetId 精确定位：待审列表里同时会有别的用例留下的申请
    （比如越权用例造出来的 applyType=3），只按类型取最新会拿错人。
    """
    hits = [a for a in _pending_applies(base_url, admin_token)
            if a["applyType"] == apply_type and a["targetId"] == target_id]
    assert hits, f"待审列表里找不到 applyType={apply_type}、targetId={target_id} 的申请"
    return max(a["id"] for a in hits)


def _audit(base_url, admin_token, apply_id, passed):
    r = _post(f"{base_url}/api/apply/audit", admin_token, body={"id": apply_id, "pass": passed})
    assert r["code"] == 200, f"审核应成功：{r}"


def _my_published(base_url, teacher_token):
    r = _get(f"{base_url}/api/course/my-published", teacher_token)
    assert r["code"] == 200, f"我发布的课程应可读：{r}"
    return r["data"]


def _published_status(base_url, teacher_token, course_id):
    row = next((c for c in _my_published(base_url, teacher_token) if c["id"] == course_id), None)
    assert row is not None, f"课程 {course_id} 应出现在讲师「我发布的课程」里"
    return row["status"]


def _public_course_ids(base_url):
    r = _get(f"{base_url}/api/course/list", params=PUBLIC_PAGE)
    assert r["code"] == 200, r
    return [c["id"] for c in r["data"]["list"]]


def _public_job_ids(base_url):
    r = _get(f"{base_url}/api/job/list", params=PUBLIC_PAGE)
    assert r["code"] == 200, r
    return [j["id"] for j in r["data"]["list"]]


def _create_course(base_url, teacher_token, name, price=99, is_free=0, reason="QA 业务用例"):
    """讲师提交开课申请（写 course + course_chapter + apply），返回新课程 id。

    applyList 不回传 id，所以从「我发布的课程」里按课程名反查——
    不能用 data[0]：同一秒内创建两门课时 create_time 精度只到秒，顺序不稳。
    课程名带时间戳，保证每次跑都是新课程，不会撞上上一次留下的同名记录。
    """
    r = _post(f"{base_url}/api/course/applyList", teacher_token, body={
        "courseName": name, "courseType": 1, "techSystem": "Java", "techDirection": "后端",
        "courseLevel": "初级", "isFree": is_free, "price": price, "reason": reason,
        "chapters": [{"chapterName": "第一章 概述", "duration": 10,
                      "videoUrl": "/uploads/video/demo.mp4"}],
    })
    assert r["code"] == 200, f"提交开课申请应成功：{r}"
    hits = [c for c in _my_published(base_url, teacher_token) if c["courseName"] == name]
    assert len(hits) == 1, f"新建课程「{name}」应在我发布的列表里出现且只出现一次，实际 {len(hits)}"
    return hits[0]["id"]


def _my_jobs(base_url, teacher_token):
    r = _get(f"{base_url}/api/job/my", teacher_token)
    assert r["code"] == 200, f"我发布的职位应可读：{r}"
    return r["data"]


def _create_job(base_url, teacher_token, name, reason="QA 业务用例"):
    """企业/讲师发布职位（写 job + apply），返回新职位 id。

    applyList 同样不回传 id，按职位名从「我发布的职位」里反查——
    不能用 data[0]，同一秒创建的职位顺序不稳。职位名带时间戳，保证每次跑都是新的。
    """
    r = _post(f"{base_url}/api/job/applyList", teacher_token, body={
        "jobName": name, "companyName": "QA 测试公司", "jobCategory": "后端开发",
        "salaryMin": 8000, "salaryMax": 15000, "city": "杭州",
        "education": "本科", "experience": "1-3年", "description": "QA 业务用例自造职位",
        "duties": ["写代码"], "reason": reason,
    })
    assert r["code"] == 200, f"提交职位上架申请应成功：{r}"
    hits = [j for j in _my_jobs(base_url, teacher_token) if j["jobName"] == name]
    assert len(hits) == 1, f"新建职位「{name}」应在我发布的列表里出现且只出现一次，实际 {len(hits)}"
    return hits[0]["id"]


def _create_published_job(base_url, tokens, name):
    """发布职位并让它上架，返回 job id。上架后才可被投递、才有下架的下一个状态。"""
    teacher_h = tokens["teacher"]
    jid = _create_job(base_url, teacher_h, name)
    _audit(base_url, tokens["admin"], _find_pending_apply(base_url, tokens["admin"], 2, jid), True)
    assert _get(f"{base_url}/api/job/{jid}")["code"] == 200, "前置：审核通过后职位应可访问"
    return jid


# ----------------------------------------------------------------------
# Excel 驱动：business sheet（静态断言）
# ----------------------------------------------------------------------

@pytest.mark.parametrize("case", CASES, ids=lambda c: f"{c.get('case_id')}-{c.get('title')}")
def test_business_case(case, base_url, tokens):
    run_case(case, base_url, tokens)


# ----------------------------------------------------------------------
# B1 下架审核全链路（课程侧）
# ----------------------------------------------------------------------

def test_course_offline_audit_pass_hides_course(base_url, tokens):
    """规则：讲师申请下架 → 管理员通过 → 课程 status 1→2 → 学员侧不再可见。

    断言的是「状态联动」这件事本身：
    1) 待审列表里确实出现 applyType=3（申请确实被受理，不是前端假成功）；
    2) 审核通过后详情接口拒绝（学员侧真的看不到，而不是列表缓存骗人）；
    3) 公开列表不含该课程；
    4) 讲师自己的「我发布的」里仍能看到，且状态是 2 —— 否则讲师会以为课程被删了。
    """
    admin, teacher = tokens["admin"], tokens["teacher"]
    sid = COURSE_OF_TEACHER1

    assert _get(f"{base_url}/api/course/{sid}")["code"] == 200, "前置：课程应在架"

    try:
        r = _post(f"{base_url}/api/course/offline", teacher,
                  params={"courseId": sid, "reason": "QA 下架链路验证"})
        assert r["code"] == 200, f"申请下架应成功：{r}"

        apply_id = _find_pending_apply(base_url, tokens["admin"], 3, sid)
        _audit(base_url, tokens["admin"], apply_id, True)

        detail = _get(f"{base_url}/api/course/{sid}")
        assert detail["code"] == 400, f"下架后详情应被拒：{detail}"
        assert "下架" in detail["message"], f"下架后详情文案应说明已下架：{detail}"

        public_ids = _public_course_ids(base_url)
        assert sid not in public_ids, f"下架课程不应出现在学员侧列表：{public_ids}"

        assert _published_status(base_url, teacher, sid) == 2, "讲师「我发布的」应显示已下架(2)"
    finally:
        # 复原：管理员直接改回上架（幂等，失败也不影响下一条用例）
        _put(f"{base_url}/api/admin/course/status/{sid}", admin, params={"status": 1})

    assert _get(f"{base_url}/api/course/{sid}")["code"] == 200, "复原后课程应重新可访问"


# ----------------------------------------------------------------------
# B5 审核驳回：状态不许动
# ----------------------------------------------------------------------

def test_course_offline_audit_reject_keeps_course_online(base_url, tokens):
    """规则：下架申请被驳回时，课程必须保持原状（status 仍为 1，仍在学员侧列表）。

    这是「驳回」最容易写错的地方：把 reject 也当成「已处理」去改状态，
    就会出现「管理员点了驳回，课程却下线了」。
    """
    sid = COURSE_TEACHER1_KEEP
    assert _get(f"{base_url}/api/course/{sid}")["code"] == 200, "前置：课程应在架"

    r = _post(f"{base_url}/api/course/offline", tokens["teacher"],
              params={"courseId": sid, "reason": "QA 驳回链路验证"})
    assert r["code"] == 200, f"申请下架应成功：{r}"

    apply_id = _find_pending_apply(base_url, tokens["admin"], 3, sid)
    _audit(base_url, tokens["admin"], apply_id, False)

    assert _get(f"{base_url}/api/course/{sid}")["code"] == 200, "驳回后课程应仍可访问"
    assert _published_status(base_url, tokens["teacher"], sid) == 1, "驳回后课程状态应仍是已上架(1)"
    # 审核会 invalidate 列表缓存，这里读到的必然是驳回后的新结果
    assert sid in _public_course_ids(base_url), "驳回后课程应仍在学员侧列表里"


# ----------------------------------------------------------------------
# B1 下架审核全链路（职位侧）+ B6 下架职位不可投递
# ----------------------------------------------------------------------

def test_job_offline_audit_pass_hides_job_and_blocks_apply(base_url, tokens):
    """规则：职位下架申请通过 → 职位 status 1→2 → 学员侧看不到、也投不进去。

    顺带把 B6 的「下架职位不能投递」落实成断言：
    JobServiceImpl#apply 里确实有 status != 1 的校验，属于后端已有的约束。

    为什么不用种子里的职位 50：JobServiceImpl#offline 补上 publisher_id 归属校验后，
    只有发布者本人能申请下架，而种子职位的发布者是企业账号 company01 ——
    conftest 的 ACCOUNTS 里没有企业角色，硬用 teacher01 会拿到「无权操作该职位」。
    本用例改为自造数据：teacher01 自己发布职位（自己就是 publisher），
    再走「申请下架 → 审核通过 → 断言」全链路。不依赖种子数据，因此可重复执行。
    """
    admin, teacher, student = tokens["admin"], tokens["teacher"], tokens["student"]
    jid = _create_published_job(base_url, tokens, f"QA-下架链路-{int(time.time())}")

    try:
        # 归属正向：发布者本人可以申请下架
        r = _post(f"{base_url}/api/job/offline", teacher, params={"jobId": jid, "reason": "QA 下架链路验证"})
        assert r["code"] == 200, f"发布者申请下架自己的职位应成功：{r}"

        apply_id = _find_pending_apply(base_url, tokens["admin"], 4, jid)
        _audit(base_url, tokens["admin"], apply_id, True)

        detail = _get(f"{base_url}/api/job/{jid}")
        assert detail["code"] == 400, f"下架后职位详情应被拒：{detail}"
        assert jid not in _public_job_ids(base_url), "下架职位不应出现在学员侧列表"

        blocked = _post(f"{base_url}/api/job/apply/{jid}", student)
        assert blocked["code"] == 400, f"下架职位不应可投递：{blocked}"
        assert "下架" in blocked["message"], f"投递被拒的文案应说明已下架：{blocked}"
    finally:
        # 自造的职位没有「原来的状态」可回，保持已下架(2) 状态即可：
        # 它不在学员侧列表里，也不影响任何种子数据。这里显式写一次，防止中途失败留下在架职位。
        _put(f"{base_url}/api/admin/job/status/{jid}", admin, params={"status": 2})

    assert _get(f"{base_url}/api/job/{jid}")["code"] == 400, "用例结束该职位应保持已下架"


# ----------------------------------------------------------------------
# B2 「我发布的课程」四态
# ----------------------------------------------------------------------

def test_my_published_shows_all_four_statuses(base_url, tokens):
    """规则：讲师工作台必须能看到自己课程的全部四种状态：
    0 待审核 / 1 已上架 / 2 已下架 / 3 已驳回。

    为什么必须写成代码：四态要一路走「申请 → 审核 → 下架」才能凑齐，
    Excel 的静态 expect_field 表达不了状态迁移，也造不出四种状态的数据。

    做法：建两门课，A 走「通过 → 上架 → 通过下架」，B 走「驳回」，
    每一步都断言同一门课在 my-published 里的 status 与学员侧可见性同步。
    """
    teacher_h = tokens["teacher"]
    stamp = int(time.time())
    name_a = f"QA-四态-A-{stamp}"
    name_b = f"QA-四态-B-{stamp}"

    # —— A：待审核 → 已上架 → 已下架 ——
    cid_a = _create_course(base_url, teacher_h, name_a)
    assert _published_status(base_url, teacher_h, cid_a) == 0, "刚提交的课程应是待审核(0)"
    assert cid_a not in _public_course_ids(base_url), "待审核课程不应出现在学员侧列表"

    _audit(base_url, tokens["admin"], _find_pending_apply(base_url, tokens["admin"], 1, cid_a), True)
    assert _published_status(base_url, teacher_h, cid_a) == 1, "审核通过后应是已上架(1)"
    assert cid_a in _public_course_ids(base_url), "已上架课程应出现在学员侧列表"

    r = _post(f"{base_url}/api/course/offline", teacher_h,
              params={"courseId": cid_a, "reason": "QA 四态验证-下架"})
    assert r["code"] == 200, f"申请下架应成功：{r}"
    _audit(base_url, tokens["admin"], _find_pending_apply(base_url, tokens["admin"], 3, cid_a), True)
    assert _published_status(base_url, teacher_h, cid_a) == 2, "下架通过后应是已下架(2)"
    assert cid_a not in _public_course_ids(base_url), "已下架课程不应出现在学员侧列表"
    assert _get(f"{base_url}/api/course/{cid_a}")["code"] == 400, "已下架课程详情应被拒"

    # —— B：待审核 → 已驳回 ——
    cid_b = _create_course(base_url, teacher_h, name_b)
    _audit(base_url, tokens["admin"], _find_pending_apply(base_url, tokens["admin"], 1, cid_b), False)
    assert _published_status(base_url, teacher_h, cid_b) == 3, "驳回后应是已驳回(3)"
    assert cid_b not in _public_course_ids(base_url), "已驳回课程不应出现在学员侧列表"
    assert _get(f"{base_url}/api/course/{cid_b}")["code"] == 400, "已驳回课程详情应被拒"

    # 两门课的名字必须都能在同一个列表里被看到（四态可见的核心）
    visible = {c["courseName"]: c["status"] for c in _my_published(base_url, teacher_h)}
    assert visible.get(name_a) == 2 and visible.get(name_b) == 3, \
        f"同一次查询里应同时看到已下架与已驳回：{ {name_a: visible.get(name_a), name_b: visible.get(name_b)} }"


# ----------------------------------------------------------------------
# B3 收藏计数联动（toggle）
# ----------------------------------------------------------------------

def test_job_collect_count_toggles(base_url, tokens):
    """规则：职位收藏是 toggle —— 点一次 collect_count +1，再点一次 -1，且 collected 同步翻转。

    计数与收藏表分属两张表，只动一边就会出现「按钮变灰了但数字没变」。
    校验方式：取基准 → 切一次 → 再取 → 断言差值为 ±1 → 切回原状。
    """
    stu_h = tokens["student"]

    def snapshot():
        d = _get(f"{base_url}/api/job/{JOB_COLLECT}", tokens["student"])
        assert d["code"] == 200, d
        return d["data"]["collectCount"], d["data"]["collected"]

    base_count, base_collected = snapshot()
    assert base_collected is False, f"前置：student01 不应已收藏职位 {JOB_COLLECT}"

    try:
        r = _post(f"{base_url}/api/job/collect/{JOB_COLLECT}", stu_h)
        assert r["code"] == 200, f"收藏应成功：{r}"
        count, collected = snapshot()
        assert collected is True, "第一次点击后 collected 应为 true"
        assert count == base_count + 1, f"收藏数应 +1：基准 {base_count}，点击后 {count}"

        r = _post(f"{base_url}/api/job/collect/{JOB_COLLECT}", stu_h)
        assert r["code"] == 200, f"再次点击应成功：{r}"
        count, collected = snapshot()
        assert collected is False, "第二次点击后 collected 应回到 false"
        assert count == base_count, f"取消收藏后计数应回到基准：基准 {base_count}，点击后 {count}"
    finally:
        count, collected = snapshot()
        if collected:
            _post(f"{base_url}/api/job/collect/{JOB_COLLECT}", stu_h)

    assert snapshot() == (base_count, base_collected), "用例结束必须回到基准状态"


def test_course_collect_toggles(base_url, tokens):
    """规则：课程收藏同样是 toggle，且「我的收藏」列表与详情 collected 一致。

    课程表没有 collect_count 列（计数只存在于 job），所以这里断言的是
    三处一致性：详情 collected / 我的收藏是否包含 / 再点回去能否复原。
    """
    stu_h = tokens["student"]

    def detail_collected():
        d = _get(f"{base_url}/api/course/{COURSE_COLLECT}", tokens["student"])
        assert d["code"] == 200, d
        return d["data"]["collected"]

    def in_collections():
        r = _get(f"{base_url}/api/course/my/collections", tokens["student"])
        assert r["code"] == 200, r
        return any(c["id"] == COURSE_COLLECT for c in r["data"])

    assert detail_collected() is False, f"前置：student01 不应已收藏课程 {COURSE_COLLECT}"

    try:
        _post(f"{base_url}/api/course/collect/{COURSE_COLLECT}", stu_h)
        assert detail_collected() is True, "收藏后详情 collected 应为 true"
        assert in_collections() is True, "收藏后应出现在我的收藏列表"

        _post(f"{base_url}/api/course/collect/{COURSE_COLLECT}", stu_h)
        assert detail_collected() is False, "取消收藏后详情 collected 应为 false"
        assert in_collections() is False, "取消收藏后不应出现在我的收藏列表"
    finally:
        if detail_collected():
            _post(f"{base_url}/api/course/collect/{COURSE_COLLECT}", stu_h)

    assert detail_collected() is False, "用例结束必须回到未收藏状态"


# ----------------------------------------------------------------------
# B7 付费课：购买 → 学习权限贯通
# ----------------------------------------------------------------------

def test_paid_course_study_after_purchase(base_url, tokens):
    """规则：付费课未购买时 study 被拒；走完「加购 → 下单 → 支付」后应能进入学习。

    这条串起了 cart / order / course 三个模块：任何一环没把「已购」写对，
    付了钱的用户都会看到「请先购买该课程」。

    为什么不用种子里的付费课 2/4：付过款就回不去了（没有退款接口），
    第二次跑「未购买应被拒」的前置就不成立。这里由用例自己造一门新的付费课，
    每次都从「未购买」开始，天然可重复；跑完把它置为已下架，不污染学员侧列表。
    """
    stu_h, teacher_h, admin_h = tokens["student"], tokens["teacher"], tokens["admin"]
    stamp = int(time.time())
    sid = _create_course(base_url, teacher_h, f"QA-付费课-{stamp}", price=129, is_free=0,
                         reason="QA 付费课学习权限验证")
    _audit(base_url, tokens["admin"], _find_pending_apply(base_url, admin_h, 1, sid), True)

    try:
        before = _get(f"{base_url}/api/course/study/{sid}", tokens["student"])
        assert before["code"] == 400, f"未购买时 study 应被拒：{before}"
        assert "购买" in before["message"], f"未购买文案应提示购买：{before}"

        r = _post(f"{base_url}/api/cart/add", stu_h, body={"courseId": sid})
        assert r["code"] == 200, f"加购应成功：{r}"
        cart = _get(f"{base_url}/api/cart/list", tokens["student"])
        assert cart["code"] == 200, cart
        item = next((c for c in cart["data"] if c["courseId"] == sid), None)
        assert item is not None, f"购物车里应有课程 {sid}"

        order = _post(f"{base_url}/api/order/create", stu_h, body={"cartIds": [item["cartId"]]})
        assert order["code"] == 200, f"下单应成功：{order}"
        order_id = order["data"]

        pay = _post(f"{base_url}/api/order/pay/{order_id}", stu_h)
        assert pay["code"] == 200, f"支付应成功：{pay}"

        after = _get(f"{base_url}/api/course/study/{sid}", tokens["student"])
        assert after["code"] == 200, f"支付后应能进入学习：{after}"
        assert after["data"]["course"]["id"] == sid, "返回的应是同一门课程"
        assert after["data"]["chapters"], "学习页应带章节目录"
    finally:
        # 订单与 order_item 没有删除接口，只能把它从学员侧列表里摘掉；
        # 记录清理见交付报告的「数据恢复」一节（用演示数据快照整体回滚）
        _put(f"{base_url}/api/admin/course/status/{sid}", admin_h, params={"status": 2})


# ----------------------------------------------------------------------
# B4 越权：讲师 A 不能操作讲师 B 的课程
# ----------------------------------------------------------------------

def test_teacher_cannot_offline_other_teacher_course(base_url, tokens):
    """规则：课程归属校验 —— 讲师只能对自己发布的课程申请下架，越权应 403/400。

    修复前是 200：任意登录讲师都能给别人的课程挂一条待审下架申请。
    影响面：申请本身不会立刻生效（还要管理员点通过），但管理员看到的是
    伪造来源的申请，属于权限边界缺失。修复后 CourseServiceImpl#offline 校验 teacher_id。
    """
    other = _get(f"{base_url}/api/course/{COURSE_OF_TEACHER2}")
    assert other["code"] == 200, "前置：teacher02 的课程应在架"

    r = _post(f"{base_url}/api/course/offline", tokens["teacher"],
              params={"courseId": COURSE_OF_TEACHER2, "reason": "QA 越权验证"})
    assert r["code"] in (400, 403), \
        f"讲师不应能对他人课程发起下架申请，实际 code={r['code']} message={r.get('message')}"


# ----------------------------------------------------------------------
# B4 越权：讲师不能对别人发布的职位申请下架
# ----------------------------------------------------------------------

def test_teacher_cannot_offline_other_company_job(base_url, tokens):
    """规则：职位归属校验 —— 非发布者不能申请下架。

    种子职位 50 的发布者是 company01（V2 迁移按 apply 记录/企业账号回填），
    teacher01 不是发布者，必须被拒。这条只读断言、不改任何状态，可重复执行。
    没有它就只剩「发布者能下架」的正向用例，把校验写成「谁都能下架」也能过。
    """
    detail = _get(f"{base_url}/api/job/{JOB_OF_COMPANY1}")
    assert detail["code"] == 200, "前置：company01 的职位应在架"

    r = _post(f"{base_url}/api/job/offline", tokens["teacher"],
              params={"jobId": JOB_OF_COMPANY1, "reason": "QA 越权验证"})
    assert r["code"] in (400, 403), \
        f"非发布者不应能对该职位发起下架申请，实际 code={r['code']} message={r.get('message')}"
    assert "无权" in (r.get("message") or ""), f"越权文案应说明无权操作：{r}"


# ----------------------------------------------------------------------
# B6 重复投递
# ----------------------------------------------------------------------

def test_duplicate_job_apply_should_be_rejected_or_idempotent(base_url, tokens):
    """规则：同一职位重复投递应被拒绝（或幂等），不能重复累加投递数。

    重复投递会让 HR 的候选人列表出现同一个人两次，apply_count 也不再是
    「有多少人投了」。后端 JobServiceImpl#apply 现在选的是「拒绝」。

    自造职位而不是复用种子职位：去重生效后，复用同一个职位时第二次跑
    连「首次投递应成功」的前置都不成立（那行记录上一次跑已经写进去了）。
    自己发一个职位，每次都是干净的 0 条投递记录，因此可重复执行。
    """
    admin, teacher, stu_h = tokens["admin"], tokens["teacher"], tokens["student"]
    jid = _create_published_job(base_url, tokens, f"QA-重复投递-{int(time.time())}")

    before = _get(f"{base_url}/api/job/{jid}")["data"]["applyCount"]
    assert before == 0, f"前置：新职位的投递数应为 0，实际 {before}"

    try:
        first = _post(f"{base_url}/api/job/apply/{jid}", stu_h)
        assert first["code"] == 200, f"首次投递应成功：{first}"
        assert _get(f"{base_url}/api/job/{jid}")["data"]["applyCount"] == before + 1, \
            "首次投递后 applyCount 应 +1"

        second = _post(f"{base_url}/api/job/apply/{jid}", stu_h)
        assert second["code"] == 400, f"重复投递应被拒：{second}"
        assert "已投递" in second["message"], f"重复投递文案应说明已投递过：{second}"

        after = _get(f"{base_url}/api/job/{jid}")["data"]["applyCount"]
        assert after == before + 1, f"重复投递不应再累加 applyCount：投递前 {before}，两次后 {after}"
    finally:
        _put(f"{base_url}/api/admin/job/status/{jid}", admin, params={"status": 2})

