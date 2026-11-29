# 渡口 Ferry · S3 模拟面试改造 PRD

| 项 | 值 |
|---|---|
| 阶段 | S3 |
| 文档版本 | v1.0（2026-11-29） |
| 产品 | 渡口 Ferry（学习与求职平台） |
| 负责人 | 产品经理 许清楚 |
| 上游输入 | 用户与团队 lead 已锁定的六项决策、五个默认项（见附录 A） |
| 交付物 | 本文档一份；不含代码 |
| 前端栈 | Vue 3.4 + Vite 5 + Pinia + MUI/Tailwind（沿用现状） |
| 后端栈 | Java 21 + Spring Boot 3.3.4 + MyBatis-Plus 3.5.8 + MySQL 8 + Redis Stack + Spring AI 1.0 + 硅基流动 |

---

## 0. 实施期决策变更（v1.1，以本节为准）

以下 4 条是端到端验收中由实测数据推翻的原有设计，**覆盖正文对应段落**，正文保留原样以便追溯。

| # | 原设计 | 变更后 | 依据 |
|---|---|---|---|
| C1 | 出题与评分都用 `Qwen/Qwen2.5-7B-Instruct` | 两者都用 `THUDM/GLM-4-9B-0414`，助教仍用 Qwen2.5 | 4 个免费模型同题横评：GLM 在好/差答案上都稳定出合法 JSON，证据逐字出自原文；Qwen2.5 在短答案上解析失败。Qwen3-8B 默认思考模式 40s 超时，Spring AI 1.0 传不了 `enable_thinking:false` |
| C2 | 评分输出含 `missing`、`reason`、1~2 条 advice，`grade-max-tokens=1200`、超时 6s | `missing` 服务端推导、删 `reason`、advice 1 条 ≤30 字、`grade-max-tokens=500`、answer 超时 10s、补评 15s | 实测完整输出 269 token / 6.19s，正好卡在 6s 超时线上，导致 70% 评分失败；压缩后 212 token / 5.9s，且 10s 有余量 |
| C3 | `grade_status=2` 不重试；失败轮次 > 1/3 时不生成报告，返回 `GRADE_INCOMPLETE` | `needsGrading` 认 0 与 2；**任何失败比例都生成报告**，失败轮次不计入三维分，报告标 `incomplete="grade_incomplete"` | QA 缺陷 D1：模型变慢时形成死锁——超时→补评也超时→写 2→守门拒绝→之后 `total=0` 无事可补，连打 3 次报告都一样，学员白答一场 |
| C4 | `counts.turns` 数「这一场发生了几轮」（含 pending） | 只数已答轮次，等于 `items.length` 与详情 `turnCount` | 报告写 8 轮却只有 7 张卡片，同一字段两个含义 |

连带：`incomplete` 增加取值 `grade_incomplete`；`§5.7` 的 `GRADE_INCOMPLETE` 错误码不再由失败比例触发；`§5.10` 的错误码表按此理解。验收以 `docs/s3/qa-report.md` 与 `test/s3/qa_retest.py` 的实际断言为准。

---

## 1. 一页需求卡

### 1.1 一句话定位

**把「模拟面试」从一张前端写死 5 题、按已答题数算分的假表单，改成一场由 LLM 依据目标岗位动态出题、会追问、结束才给逐题证据报告的练习。**

### 1.2 目标用户

| 用户 | 场景 | 现有阻碍 |
|---|---|---|
| 在校生 / 应届生（role=0） | 投递前想练一遍本岗位会被问什么 | 现在题目固定 5 道通用题，与岗位无关；分数只是「填了几道」，答「你好」和答 500 字同分 |
| 转行 / 实习求职者（role=0） | 想知道自己哪一块答不到点上 | 现在没有任何反馈，只有总分，没有「你漏了哪个考察点」 |

讲师 / 企业（role=1）与管理员（role=2）**不是**本次目标用户，反而是要被「减去功能」的一方（见 1.4）。

### 1.3 核心价值

1. **题对得上岗位**：题目由该岗位的 `job_name / job_category / city / education / experience / description` 生成，不再是通用模板。
2. **反馈可核对**：每个考察点判定「命中 / 部分命中 / 未命中」，且必须引用回答原句作证据，学员能自己复核 AI 有没有瞎说。
3. **练得下去**：一次一题、流式出题、可断线续答，不给「一屏 5 个空 textarea」的压迫感。

### 1.4 不做什么（Out of Scope）

| 不做 | 原因 |
|---|---|
| PDF 简历解析 | 简历表只有 `file_name/file_url`，上传只校验后缀不解析，`pom.xml` 无 PDFBox/POI。为作品集引入 PDF 版式兼容性问题是负收益；粘贴文本能拿到同样的输入质量。 |
| 语音 / 视频面试 | 需 ASR/TTS、摄像头、媒体存储与审核，成本远超本阶段收益。 |
| 企业端查看面试报告 / 分数 | 与「练习工具」定位直接冲突：一旦招聘方能看到，学员就会刷分、会不敢练。**企业端整列撤掉**。 |
| 参考答案 / 范文 | 会诱导背模板；7B 生成的范文本身错误率不低，等于给学员灌错知识。只给「缺失考察点 + 改进方向」。 |
| 跨设备同步草稿 | 轮次已经落库（服务端唯一真相），换设备重新登录即恢复，无需另做本地草稿同步。 |
| 面试成绩与投递挂钩 | 练习与投递解耦：投递流程（`job_apply`）不读 `ai_interview` 任何字段。 |
| 多轮自由对话（学员随时插话反问） | 与「一次一题、可逐题出报告」的可控结构冲突；自由对话会让报告结构不可预期。 |

---

## 2. 用户故事

> 角色统一为「学员」（role=0）。每条都对应 §8 的可验收断言。

| # | 故事 |
|---|---|
| US-1 | **作为有简历的学员**，我要在开始前把简历文本粘进一个输入框（可跳过），以便 AI 针对我简历里的项目经历追问细节，而不是问网上抄来的通用题。 |
| US-2 | **作为没有简历 / 懒得整理的学员**，我要能直接按岗位开练，以便 30 秒内就能答上第一题。 |
| US-3 | **作为面试到一半被叫走的学员**，我要重新打开页面时停在「上次没答的那一题」并看到已答过的题，以便不用从头再答一遍。 |
| US-4 | **作为只答了两行就交的学员**，我要被 AI 追问一次「你刚才说的 XX 具体怎么做的」，以便意识到自己没答到点上。 |
| US-5 | **作为练完一轮的学员**，我要对同一岗位再练一次并看到两场的分数并列，以便判断自己有没有进步。 |
| US-6 | **作为练过好几个岗位的学员**，我要在「我的面试」看到每个岗位的最高分和最近一次时间，以便决定今天练哪个。 |
| US-7 | **作为马上要投这家公司的学员**，我要确认招聘方看不到我的练习分，以便我敢在投递前放开练。 |
| US-8 | **作为看完报告不知道下一步做什么的学员**，我要看到每道题「哪个考察点没答到、我原话是怎么说的、下次该补什么」，以便下一场有针对性地改。 |

---

## 3. 需求池

> 优先级：**P0** 完整版必须交付；**P1** 可延后但有明确触发条件；**P2** 明确不做，记录原因。每条都带判定条件。

### 3.1 P0（必须交付，共 14 条）

| ID | 需求 | 判定条件 |
|---|---|---|
| P0-1 | **创建面试会话**：必须绑定 `job_id`（NOT NULL + 现有外键 `fk_ai_interview_job` 保留）；岗位 `status` 必须为 1；`resume_text` 可选，服务端截断/拒绝超 8000 字；`status` 初始化为 **0**。 | 传不存在的 jobId 返回 400「职位不存在或已下架」；传 9000 字简历文本返回 400 并提示上限；创建成功返回的 `status===0`。 |
| P0-2 | **5 个主题位按固定顺序出题**：自我介绍 → 项目深挖 → 技术基础 → 岗位匹配 → 反问。一次只出一题，SSE 流式推。 | 完整走完一场，落库轮次中 5 个 `topic` 各至少出现 1 次，且首次出现顺序与上述一致。 |
| P0-3 | **同源生成 rubric**：出题与 rubric 在同一次模型调用中产出，每题 3~4 个考察点，带权重（合计 1.0），随轮次落库。 | 抽 20 道题，`rubric` 点数全部落在 [3,4] 且权重和在 [0.99,1.01]。 |
| P0-4 | **逐点核验回答**：提交回答后对该题 rubric 逐点判定 `hit / partial / miss`，并给出 evidence（必须是回答原文子串）。无法引用则强制判 `miss`。 | 报告里每条 hit/partial 的 evidence 都通过服务端子串校验（不一致自动降为 miss）；校验通过与展示一致率 100%。 |
| P0-5 | **追问硬门槛**：仅当「回答 < 80 字」或「该题权重最高的 2 个考察点全 miss」时允许追问；**每个主题位最多 1 次，整场最多 3 次**（`max-followup-per-topic=1`、`max-followup-total=3`）；已追问过的主题位不再追问，直接进下一主题位。 | 回答 ≥200 字且命中 ≥2 个考察点时，出题响应 `meta.kind` 必为 `main`（3 次采样 100%）；回答 <80 字时必为 `followup`；同一主题位第 2 次提交不得再返回 `followup`；整场追问轮次 ≤3。 |
| P0-6 | **换一题**：当前未答题可换 1 次（整场 1 次），原题作废但保留记录（`voided=1`），重新出同主题位的新题。 | 第 2 次换题返回 400「换题次数已用完」；被换掉的题不出现在报告卡片里，但库中仍可查到 `voided=1`。 |
| P0-7 | **结束出报告**：学员可随时结束（已答 ≥1 个计分轮次即可出报告；计分主题位 < 3 时不出总分）。SSE 逐题进度（如「正在评估第 3/7 题」，**仅在需要补评时出现**；正常路径评分已在提交回答时完成）+ 三维分 + 逐题卡片。面试过程中任何接口不得返回分数或 rubric 结果。 | `status=1` 时 `GET /api/interview/{id}` 响应体不含 `score`/`techScore`/`verdicts` 任一键；报告生成后 `status` 变 2；正常路径 `POST /report` 只有 `meta{total:0} → report → done` 三个事件；只答 2 个主题位时 `totals.score===null` 且 `incomplete==="insufficient"` |
| P0-8 | **三态状态机与断线续答**：0 待开始 / 1 进行中 / 2 已完成；刷新页面能从「最后一条 `answer` 为空的轮次」恢复。 | 答题中途刷新，页面展示同一 `seq` 与同一题干；`status=2` 时提交回答返回 400「面试已结束，无法继续作答」。 |
| P0-9 | **「我的面试」列表**：分页列出本用户所有会话（岗位名/公司/状态/总分/轮次数/时间），页头显示「最高分」与「最近一次」。 | 有 3 场记录时，列表 3 条且顺序按 `create_time` 倒序；`bestScore` 等于 3 场中最大的 `score`。 |
| P0-10 | **企业端与投递页全面脱钩**：`GET /api/job/my/applicants/{jobId}` 不再返回 `interviewStatus / interviewScore / interviewResult`；`JobApplicants.vue` 删除「面试」列；`MyApplications.vue` **整块撤掉面试相关内容**（不保留「已练习 N 次」这类替代展示，统计卡回到「累计投递 / 面试邀请 / 已录用」）；`GET /api/job/my/applications` 响应不得出现任何 `interview*` key。 | 两个接口响应 JSON 中**不存在**任何以 `interview` 开头的 key（递归遍历断言，不是只看 null）；`JobApplicants.vue` 渲染后不含面试列；`MyApplications.vue` 渲染后不含**任何面试相关文本**（含「面试」二字除「面试邀请」这一投递状态外不出现）与字段引用。 |
| P0-11 | **数据变更 + 增量迁移**：新增 `ai_interview_turn` 表、`ai_interview` 扩列、状态语义重定义、旧数据**按 `result` 是否为空分流迁移**（`status=1 AND result IS NULL → 0`；`status=1 AND result IS NOT NULL → 2`；`status=2` 保持）；同步 `schema.sql` 的建表与 DROP 顺序（`ai_interview_turn` 必须早于 `ai_interview` 被 DROP）。 | 全新 `docker compose down -v && up -d` 后 `information_schema` 统计表数为 **18**；增量脚本在已有 17 表的库上执行两次不报错；迁移后 `COUNT(status=2 AND report_json IS NULL)` = 迁移前 `COUNT(status=2)` + `COUNT(status=1 AND result IS NOT NULL)`，`COUNT(status=0)` = 迁移前 `COUNT(status=0)` + `COUNT(status=1 AND result IS NULL)`。 |
| P0-12 | **模型输出兜底**：JSON 解析失败重试 1 次；再失败降级到每个主题位的预置备用题，保证面试一定开得了场。 | 把 `SILICONFLOW_API_KEY` 置空重启后，`POST /question` 仍返回一道题且 `meta.fallbackUsed=true`，能走完 5 个主题位。 |
| P0-13 | **免责声明与隐私口径**：报告页与报告 JSON 内固定文案「本报告由 AI 依据你的回答生成，仅用于个人练习，不构成任何招聘结论；招聘方看不到本页内容。」 | 文案在两处一致出现；企业端接口与页面均不出现该文案对应数据。 |
| P0-14 | **文档同步**：README、HANDOFF 的表数/外键数/CHECK 数/索引数与新 DDL 实测一致；HANDOFF 第 0 节「下一步」改为 S4；`db/data.sql:430` 的 `status` 注释与 `utils/status.js` 的 interview 三态文案统一到 §4.1 口径。 | 三处数字与 `information_schema` 查询结果逐项相同；HANDOFF 不再写「模拟面试是前端固定 5 题」；`data.sql` 注释为「0待开始 1进行中 2已完成」与 §4.1 **逐字一致**。 |

### 3.2 P1（可延后，附触发条件）

| ID | 需求 | 触发条件 |
|---|---|---|
| P1-1 | 超时会话自动收口：`status=1` 且 7 天无更新的会话由定时任务置 2，`report_json.incomplete="expired"`。 | 库中 `status=1` 且超 30 天未更新的记录 > 50 条。 |
| P1-2 | 落库 `grade_model` 与 `grade_elapsed_ms`，便于换模型做 A/B 溯源。 | 需要对比两个评分模型的效果（例如试 `Xing4.0-29B`）。 |
| P1-3 | 报告导出 Markdown / PDF。 | 用户明确提出「想把报告发给别人看」。 |
| P1-4 | `scripts/eval_interview.py`：面试题与评分的黄金集评测（沿用 `eval_assistant.py` 的思路）。 | **改 prompt 或换评分模型之前必须补上**；在此之前每次改 prompt 都要人工抽检 ≥10 题。 |
| P1-5 | 岗位下架后的历史报告标注「该职位已下架」。 | 出现第一例「岗位下架后学员找不到自己的报告」。 |
| P1-6 | 作答倒计时（压力练习模式，如每题 3 分钟）。 | 有学员反馈「自己练没有时间压力，练不出节奏」。 |

### 3.3 P2（明确不做，记录原因）

| 需求 | 不做的原因 |
|---|---|
| PDF 简历解析 | 见 §1.4。用户可直接粘贴文本，收益/成本倒挂。 |
| 语音 / 视频面试 | 见 §1.4。 |
| 企业端报告与分数 | 见 §1.4，且会诱导刷分、污染投递数据。 |
| 参考答案 / 范文 | 见 §1.4。 |
| 跨设备草稿同步 | 轮次已服务端落库，天然跨设备。 |
| 成绩与投递挂钩 | 定位冲突，且会让 `job_apply` 与 `ai_interview` 产生隐式耦合。 |
| 自由对话式面试 | 见 §1.4，会让报告结构不可预期。 |
| 在面试中实时给分 | 会诱导学员边答边看分、反复重答，破坏「一次一题」的节奏；且 7B 单点打分波动大，逐题给分反而误导。 |

---

## 4. 状态机

### 4.1 三态定义（唯一口径，以此为准）

| status | 含义 | 判定依据 |
|---|---|---|
| **0** | 待开始 | 会话已创建，尚无任何轮次落库 |
| **1** | 进行中 | 已有至少一条轮次落库，报告尚未生成 |
| **2** | 已完成 | `report_json` 已写入（含降级生成的报告） |

> **必须写进 DDL 注释与代码注释**：`0待开始 1进行中 2已完成`。历史 DDL 注释写的「0待作答 1进行中 2已完成」与代码「提交后置 1、从未置 2」互相矛盾，S3 起以本表为准。

### 4.2 状态转移表

| 从 | 到 | 触发 | 说明 |
|---|---|---|---|
| ∅ | 0 | `POST /api/interview` 成功 | 绑定在架岗位；同岗位允许多条（重面 = 新建） |
| 0 | 1 | 第一道题成功落库（`POST /question` 收到 `done` 且 turn 落库） | 出题流中断、turn 未落库时不转移 |
| 1 | 1 | 提交回答 / 追问 / 换题 | 只追加轮次 |
| 1 | 2 | `POST /report` 报告生成成功 | 写入三维分、总分、`report_json`、`finish_time` |
| 1 | 2 | （P1）定时任务收口 | 7 天无更新，`report_json.incomplete="expired"` |
| 2 | 2 | 重复 `POST /report` 或 `GET /report` | 幂等，返回缓存，`meta.cached=true` |
| 2 | — | 任何写入操作 | **禁止**：不追加轮次、不改分、不改报告 |
| 2 | 0（新记录） | 学员点「再练一次」 | 新建一条 `ai_interview`，**不复用旧 id、不复制旧轮次** |

**禁止的转移**：0 → 2（没有轮次就出报告）、2 → 1（已完成回退）、任何跨用户操作（`userId` 不匹配一律 403）。

### 4.3 各状态允许的操作

| 操作 \ 状态 | 0 | 1 | 2 |
|---|---|---|---|
| 出第一题 / 出下一题 | ✅ | ✅ | ❌ 400「面试已结束」 |
| 提交回答 | ❌ 400「还没有可回答的题目」 | ✅ | ❌ 400「面试已结束，无法继续作答」 |
| 换一题 | — | ✅（整场 1 次） | ❌ |
| 生成报告 | ❌ 400「还没开始作答，无法生成报告」 | ✅（至少 1 个计分轮次已作答） | ✅ 幂等返回缓存 |
| 查看报告 | ❌ | ❌ 前端只显示「进行中」 | ✅ 只读 |
| 断线续答（`GET /api/interview/{id}`） | ✅ 返回「待开始」 | ✅ 返回未答轮次 | ✅ 返回全部轮次（只读态） |
| 重面（新建） | ✅ | ✅（旧的留在进行中，P1 收口） | ✅ |

### 4.4 断线续答规则

- 「当前待答题」= 该会话中 `answer IS NULL AND voided = 0` 且 `seq` 最大的那条轮次。
- 存在待答题 → 前端直接渲染该题（不重新调模型出题）；不存在 → 前端调 `POST /question`。
- 页面刷新、关标签页、换设备，行为一致（状态全在服务端）。
- 已答轮次在面试页可折叠查看（自己的回答可以回看，但**不显示** rubric 与得分）。

### 4.5 历史数据迁移口径

`data.sql:432-441` 实测种了 3 条 `ai_interview`，`result` 有**三种形态**（JSON / `||` 拼接 / NULL），迁移必须按形态分流：

| 旧数据（种子里对应的行） | 迁移后 | 展示口径 |
|---|---|---|
| `status=0`（任意 `result`） | 保持 **0** | 「未开始」，可继续练 |
| `status=1 AND result IS NULL`（种子 id=2：**从未作答**） | 置 **0** | 「未开始」；岗位仍在架时可正常开始练 |
| `status=1 AND result IS NOT NULL`（旧代码提交后置 1，实际已完成） | 置 **2** | `legacy=true`：「本次是旧版记录，只有总分，没有逐题报告」 |
| `status=2`（种子 id=1、id=3，本来就是完成态） | 保持 **2** | 同上，`legacy=true` |
| `score`（旧口径 = 非空答案数 / 总题数 × 100） | 原值保留 | 列表显示原分数 +「旧版计分」标签，不参与 `bestScore` |
| `result`（JSON / `||` 拼接 / NULL 三种形态） | 原值保留，字段**冻结** | legacy 报告页**原样展示 `result` 文本**（等宽字体、保留换行），**不做格式嗅探、不做拆分** |

> 三条必须记住的口径：
> 1. **迁移不伪造轮次**。旧记录没有轮次，无法续答也无法补 rubric，一律只读；**不要**为旧数据生成假的三维分。
> 2. **不要按 `||` 拆分 `result`**。种子里 2 条是 JSON（`{summary, answers[], suggestion}`），1 条是 NULL，只有现代码写的是 `||` 拼接——任何格式判断都会把其中两种渲染成一坨。原样展示是唯一不会翻车的做法。
> 3. **`status=1 AND result IS NULL` 不能置 2**。那会得到一条「已完成但无分、无报告、无回答」的空记录，列表和报告页都是空壳。它其实是「开了会话没答题」，置 0 让学员能接着练。

---

## 5. 接口契约

### 5.1 约定

- 前缀 `/api`；统一响应体 `Result{code, message, data}`，`code=200` 为成功（沿用 `seb.common.Result`）。
- 鉴权：`Authorization: Bearer <token>`（沿用现状）；role 必须为 0（学员），否则 403。
- SSE 接口：`Content-Type: text/event-stream`，响应头 `X-Accel-Buffering: no`、`Cache-Control: no-cache`（沿用 `AssistantController` 的做法，**不要省略**，否则 Nginx 会缓冲）。
- SSE 的 `data` **全部是 JSON**，不允许裸文本（答案里的换行会破坏 SSE 行协议）。
- 超时：SSE emitter 180s；单次出题模型调用 30s；单题核验 6s（前者见 §5.5、后者见 §5.6，配置项见 §5.11）。
- 事件名与顺序**固定**，前端按事件名分派。

### 5.2 接口清单

| # | 方法 | 路径 | 类型 | 说明 | 替代 |
|---|---|---|---|---|---|
| 1 | POST | `/api/interview` | JSON | 创建会话 | 替代 `POST /api/job/ai-interview/{id}` |
| 2 | GET | `/api/interview/{id}` | JSON | 详情 / 断线续答 | 替代 `GET /api/job/interview/report/{id}` 的「读取」职责 |
| 3 | POST | `/api/interview/{id}/question` | **SSE** | 出题 / 追问 / 换题 | 新 |
| 4 | POST | `/api/interview/{id}/answer` | JSON | 提交回答 | 替代 `POST /api/job/interview/submit` |
| 5 | POST | `/api/interview/{id}/report` | **SSE** | 生成报告（幂等） | 新 |
| 6 | GET | `/api/interview/{id}/report` | JSON | 读取已完成报告 | 新 |
| 7 | GET | `/api/interview/my` | JSON | 我的面试列表 | 新 |
| 8 | GET | `/api/job/my/applicants/{jobId}` | JSON | **改**：删三个 interview 字段 | 复用 |
| 9 | GET | `/api/job/my/applications` | JSON | **改**：删掉第 275-285 行写入的三个 `interview*` 字段 | 复用 |

**要删除的旧接口**：`POST /api/job/ai-interview/{id}`、`POST /api/job/interview/submit`、`GET /api/job/interview/report/{id}`；对应 `AiInterviewSubmitDTO` 一并删除，`frontend/src/api/job.js` 里三行同步移除，新建 `frontend/src/api/interview.js`。

存放位置建议：`seb/ai/controller/InterviewController`（与 `AssistantController` 同包，便于复用 SSE 的 `send/dispose` 工具方法与统一超时策略）。`seb/ai/service/InterviewService` + `impl`。

### 5.3 `POST /api/interview` 创建会话

请求：
```json
{ "jobId": 7, "resumeText": "（可选）简历原文，≤8000 字" }
```
响应 `data`：
```json
{ "interviewId": 12, "status": 0, "jobName": "Java 后端开发", "companyName": "某某科技", "city": "杭州" }
```
规则：`jobId` 必填、必须存在且 `job.status=1`；`resumeText` 可为空，超 8000 字直接 400（不做静默截断，截断会让学员以为自己粘成功了）。

### 5.4 `GET /api/interview/{id}` 详情 / 断线续答

响应 `data`：
```json
{
  "id": 12,
  "jobId": 7,
  "jobName": "Java 后端开发",
  "companyName": "某某科技",
  "status": 1,
  "hasResume": true,
  "resumeChars": 1420,
  "turnCount": 3,
  "pending": { "seq": 4, "topic": "tech", "topicLabel": "技术基础", "question": "…" },
  "turns": [
    { "seq": 1, "topic": "self_intro", "topicLabel": "自我介绍", "isFollowup": false,
      "question": "…", "answer": "…", "answerChars": 380, "voided": false }
  ],
  "swapRemaining": 1,
  "reportReady": false
}
```
**硬约束**：`status=1` 时响应体中**不得出现** `score / techScore / structureScore / matchScore / verdicts / rubric` 任何键。`status=2` 时额外返回 `reportReady:true`，但仍不返回报告内容（报告走 #6）。

### 5.5 `POST /api/interview/{id}/question` 出题（SSE）

请求：
```json
{ "kind": "auto" }                      // auto：服务端按硬门槛决定追问或下一主题（默认）
{ "kind": "swap", "seq": 4 }            // 显式换题，作废 seq=4 的未答轮次
```
（`kind` 缺省按 `auto`。前端不传 `topic`：主题位由服务端按固定顺序推进，避免前端篡改出题顺序。）

事件顺序（固定）：

| 顺序 | 事件 | data | 说明 |
|---|---|---|---|
| 1 | `meta` | `{seq, topic, topicLabel, kind:"main"\|"followup", parentSeq, followupReason, fallbackUsed, resumed}` | 先于任何文本。`kind` 由服务端判定，不由前端猜 |
| 2..n | `delta` | `{"text":"…"}` | 逐段题干文本，前端做打字机效果 |
| n+1 | `done` | `{seq, saved:true, elapsedMs, model, fallbackUsed}` | `saved:true` 表示轮次已落库；出题才算成功 |
| 异常 | `error` | `{code, message, retryable}` | 见 §5.10 |

`meta.kind=followup` 时 `followupReason` ∈ `too_short`（<80 字）/ `all_miss`（核心考察点全 miss）。

`meta.resumed` 的触发条件（唯一定义）：**客户端确实调了本接口，而服务端发现该会话已存在未答轮次（`answer IS NULL AND voided=0`）时**，原样返回该题、`resumed=true`、**不落新轮次**（`done.saved=true` 但 `turnCount` 不变）。正常路径不会触发——按 §4.4，前端进入页面先 `GET` 拿 `pending`，有就直接渲染、不调本接口。保留这份兜底只为多标签页 / 刷新竞态：避免同一主题位被出成两条未答题。

并发保护：同一 `interviewId` 同时到达两个出题请求时，第二个返回 400「有一道题尚未作答，请先回答」（锁 `ai_interview` 行，避免产生两条未答轮次）。判定：并发打两次，落库未答轮次增量为 1。

### 5.6 `POST /api/interview/{id}/answer` 提交回答（JSON）

请求：
```json
{ "seq": 4, "answer": "…" }
```
响应 `data`：
```json
{
  "seq": 4,
  "answerChars": 380,
  "nextAction": "followup",
  "followupReason": "too_short",
  "answeredTopics": 2,
  "totalTopics": 5,
  "aiReply": null
}
```
- `nextAction` ∈ `followup`（可再被问一次）/ `next`（进入下一主题位）/ `finish`（5 个主题位已完成，可出报告）。
- 回答上限由 `ferry.ai.interview.max-answer-chars`（默认 **3000**）控制：真人正常回答 80~800 字，3000 是保护线而非产品限制，超限提示「回答超过 3000 字，请精简后再提交」（不做静默截断）。
- `seq` 对应的轮次必须属于本会话且 `answer IS NULL AND voided=0`，否则见 §5.10。
- **本接口同步完成该题评分并落库**：调用 `grade-model` 对该题 rubric 逐点核验，结果写入 `grade_json`，`grade_status` 置 1；超过 `grade-timeout-ms`（6s）未完成则置 2（评估失败），**不在报告阶段重试**。评分结果**不返回前端**（响应体不含任何分数），只用于算 `nextAction` 与后续聚合。
- **反问轮（`ask_back`）特殊处理**：该轮 `rubric=[]`，不做评分（`counted=0`、`grade_status` 保持 0）。改为调用模型依据该岗位 JD 生成一段回答，写入 `ai_reply`，并在本次响应里通过 `aiReply` 字段返回（不额外开接口、不计入报告 `total`、不进三维分）。`aiReply` 为 `null` 表示本轮不是反问环节。

### 5.7 `POST /api/interview/{id}/report` 生成报告（SSE）

前置：`status=1` 且至少 1 个计分轮次已作答（`counted=1 AND voided=0 AND answer IS NOT NULL`）。

**本接口不做重复评分**。逐题 rubric 核验已在 `POST /answer` 内完成并落库（§5.6）。报告阶段只做两件事：① 对 `grade_status=0` 的轮次（同步评分被跳过的异常路径）补评一次；② 聚合三维分、写 `report_json`、置 `status=2`。所以「全量已评」的正常路径**只有三个事件**：`meta{total:0} → report → done`，耗时应在 1s 内。

事件顺序（固定）：

| 顺序 | 事件 | data | 说明 |
|---|---|---|---|
| 1 | `meta` | `{total, cached, incomplete, estimatedMs}` | `total` = **需要补评**的轮次数（`grade_status=0` 且已作答、`counted=1`）。正常路径 `total=0`；`cached=true` 时后续只剩 `report`+`done` |
| 2..n | `progress` | `{done, total, seq, topic, topicLabel, phase:"grading"}` | **仅当 `total>0` 时出现**，如「正在评估第 3/7 题」 |
| n+1 | `report` | 完整报告 JSON（见 §6.2） | 一次性下发，前端直接渲染，不依赖前面的 progress |
| n+2 | `done` | `{interviewId, status:2, cached, elapsedMs}` | `status:2` 表示落库完成 |
| 异常 | `error` | `{code, message, retryable, graded, total}` | `graded` 让前端能提示「已评估 4/7，可重试」 |

幂等：`status=2` 时立即返回 `meta{cached:true}` → `report` → `done`，不重新调模型；两次调用总分必须完全相同。

**评估失败的处理规则**：单题核验失败（重试 1 次后仍无法解析 JSON）→ 该轮次 `grade_status=2`，不参与三维分，报告卡片显示「本题评估未完成」，**不在报告阶段重试**（否则耗时不可控）。若 `grade_status=2` 的轮次 > 计分轮次的 1/3，则**不生成报告、不置 2**，返回 `error{code:"GRADE_INCOMPLETE", retryable:true}`，允许重试。

### 5.8 `GET /api/interview/{id}/report` 读取报告（JSON）

已完成且新报告返回 `data`：`{ "legacy": false, "report": { …§6.2… } }`；
旧记录返回 `{ "legacy": true, "score": 80.0, "rawResult": "…result 字段的原始文本（可能是 JSON、`||` 拼接或 null）…", "createTime": "…" }`——前端**不做 JSON.parse、不按 `||` 拆分**，用等宽字体原样展示（`white-space: pre-wrap`）。
未完成返回 400「面试尚未结束，无法查看报告」。

### 5.9 `GET /api/interview/my` 我的面试列表

查询参数：`page`（默认 1）、`size`（默认 10，最大 50）。

响应 `data`：
```json
{
  "total": 6,
  "bestScore": 82.5,
  "latest": { "id": 12, "jobName": "Java 后端开发", "finishTime": "2026-11-29 21:03:11" },
  "items": [
    { "id": 12, "jobId": 7, "jobName": "Java 后端开发", "companyName": "某某科技",
      "status": 2, "totalScore": 82.5, "techScore": 85.0, "structureScore": 78.0, "matchScore": 80.5,
      "turnCount": 8, "createTime": "2026-11-29 20:52:04", "finishTime": "2026-11-29 21:03:11", "legacy": false }
  ]
}
```
`bestScore` 只统计 `status=2 且 legacy=false` 的记录；**旧版计分不参与最高分**（口径不同，混在一起会误导）。列表 `items` 里旧记录照常出现但带 `legacy:true`。

### 5.10 错误码语义

沿用 `ResultCode` 的数值语义，不新增全局枚举；面试业务错误统一 `code=400` + **固定 message 文案**（前端直接展示，验收按文案断言）。

| HTTP | code | message（固定文案） | 触发场景 | 前端处置 |
|---|---|---|---|---|
| 400 | 400 | 职位不存在或已下架 | 创建时会话时 job 不存在或 `status≠1` | 提示并返回岗位列表 |
| 400 | 400 | 简历文本超过 8000 字，请精简后再提交 | `resumeText` 超限 | 输入框标红 |
| 400 | 400 | 面试不存在 | id 不存在 | 跳「我的面试」 |
| 403 | 403 | 无权访问该面试 | `userId` 不匹配 | 提示并返回 |
| 400 | 400 | 面试已结束，无法继续作答 | `status=2` 时出题/提交/换题 | 跳报告页 |
| 400 | 400 | 还没有可回答的题目 | `status=0` 时提交回答 | 先拉一次题目 |
| 400 | 400 | 有一道题尚未作答，请先回答 | 并发出题 / 已有未答轮次时再次出题 | 滚动到当前题 |
| 400 | 400 | 该题已作答，请勿重复提交 | `seq` 已有 answer | 忽略，继续下一题 |
| 400 | 400 | 回答内容为空 | 提交空串/纯空白 | 按钮置灰即可（前端先拦） |
| 400 | 400 | 回答超过 3000 字，请精简后再提交 | 超 `max-answer-chars` | 标红字数 |
| 400 | 400 | 换题次数已用完 | 第 2 次 `kind=swap` | 隐藏换题按钮 |
| 400 | 400 | 还没开始作答，无法生成报告 | `status=0` 或无可计分的已答轮次 | 隐藏「结束并出报告」 |
| 400 | 400 | 面试尚未结束，无法查看报告 | `GET /report` 且 `status≠2` | 跳面试页 |
| 500 | 500 | 出题失败，请稍后重试 | 出题链路异常且备用题也取不到 | 显示「重试」按钮 |
| 500 | 500 | 报告生成未完成，请重试 | 失败轮次 > 1/3（`GRADE_INCOMPLETE`） | 显示「重试」，保留已答内容 |

SSE `error` 事件的 `code` 取值：`MODEL_TIMEOUT`（**retryable=true**，可切备用题）、`MODEL_UNAVAILABLE`（retryable=true）、`PARSE_FAILED`（内部重试后仍失败，retryable=true）、`GRADE_INCOMPLETE`（retryable=true）、`INTERVIEW_FINISHED`（retryable=false）。

### 5.11 新增配置项

| 配置 | 默认 | 作用 |
|---|---|---|
| `ferry.ai.interview.grade-model` | `Qwen/Qwen2.5-7B-Instruct` | 评分模型，预留可切换（决策里写作 `interview.grade-model`，按现有 `ferry.ai.*` 前缀落位，与 `ferry.ai.chat-model` 并列） |
| `ferry.ai.interview.max-answer-chars` | 3000 | 单题回答上限 |
| `ferry.ai.interview.max-resume-chars` | 8000 | 简历粘贴上限 |
| `ferry.ai.interview.max-followup-per-topic` | **1** | 每个主题位追问上限；已追问过的主题位不再追问 |
| `ferry.ai.interview.max-followup-total` | **3** | 整场追问总上限，防「每个主题位都追一次」凑满 5 次。两项**同时生效**：任一上限先到即不再追问 |
| `ferry.ai.interview.max-swap` | 1 | 整场换题上限 |
| `ferry.ai.interview.answer-timeout-ms` | 30000 | 单次出题模型调用超时（超时切备用题） |
| `ferry.ai.interview.grade-timeout-ms` | 6000 | 单题核验超时（超时仅按字数门槛判追问） |
| `ferry.ai.interview.fallback-questions` | `file:./config/interview-fallback-questions.json` | 备用题库（沿用 `job-category-keywords.json` 的只读挂载方式，docker 内覆盖成 `/app/config/...`） |
| `ferry.ai.interview.min-answer-chars` | 80 | 追问的「回答太短」门槛 |

### 5.12 数据模型

#### `ai_interview`（改：扩列 + 状态语义重定义）

| 列 | 类型 | 空 | 默认 | 说明 |
|---|---|---|---|---|
| `id` | bigint unsigned | N | auto | 主键 |
| `user_id` | bigint unsigned | N | — | 学员；FK `user.id` ON DELETE CASCADE（保留） |
| `job_id` | bigint unsigned | N | — | **保持 NOT NULL + 外键**；FK `job.id` ON DELETE **RESTRICT**（Q4 已确认：岗位不做物理删除、只改 `status`，所以不会带走历史报告） |
| `status` | tinyint | N | 0 | **0 待开始 / 1 进行中 / 2 已完成**（语义重定义） |
| `score` | decimal(5,2) | Y | NULL | 总分，保留 1 位小数；旧数据为旧口径 |
| `tech_score` | decimal(5,2) | Y | NULL | 技术准确度 0~100（新） |
| `structure_score` | decimal(5,2) | Y | NULL | 表达结构 0~100（新） |
| `match_score` | decimal(5,2) | Y | NULL | 岗位匹配度 0~100（新） |
| `resume_text` | text | Y | NULL | 学员粘贴的简历原文（新） |
| `report_json` | longtext | Y | NULL | 结构化报告 JSON，v2 报告的唯一来源（新） |
| `result` | text | Y | NULL | **冻结**：仅存旧版 `||` 拼接答案，S3 起不再写入（保留列以免历史数据丢失） |
| `create_time` | datetime | N | CURRENT_TIMESTAMP | 创建时间 |
| `finish_time` | datetime | Y | NULL | 报告完成时间（新） |

约束：保留 `chk_ai_interview_status (0,1,2)`、`chk_ai_interview_score (0..100)`；新增 `chk_ai_interview_tech` / `_structure` / `_match` 三个 0..100 的 CHECK。索引保留 `idx_ai_interview_user`、`idx_ai_interview_job`，新增 `idx_ai_interview_user_time (user_id, create_time)` 支撑「我的面试」排序分页。

#### `ai_interview_turn`（新表，第 18 张）

| 列 | 类型 | 空 | 默认 | 说明 |
|---|---|---|---|---|
| `id` | bigint unsigned | N | auto | 主键 |
| `interview_id` | bigint unsigned | N | — | FK `ai_interview.id` ON DELETE CASCADE |
| `seq` | int | N | — | 本会话内轮次序号，从 1 递增；唯一键 `(interview_id, seq)` |
| `topic` | varchar(20) | N | — | `self_intro` / `project` / `tech` / `match` / `ask_back` |
| `parent_seq` | int | Y | NULL | 追问指向的主问题 seq；NULL 表示主问题 |
| `question` | text | N | — | 题干全文（追问为完整的追问句） |
| `rubric` | json | **Y** | NULL | `[{code, point, weight}]`，3~4 个考察点，weight 合计 1.0。**`topic=ask_back` 轮为 `[]`**（反问轮没有考察点，不评分） |
| `answer` | longtext | Y | NULL | 回答原文；NULL 表示未答 |
| `answer_chars` | int | N | 0 | 字数（去空白后计），用于门槛判定与展示 |
| `answer_time` | datetime | Y | NULL | 提交时间 |
| `ai_reply` | mediumtext | Y | NULL | 仅 `ask_back` 环节：AI 依据岗位描述给出的回答 |
| `counted` | tinyint | N | 1 | 1 参与评分 / 0 不参与（`ask_back` 恒为 0） |
| `voided` | tinyint | N | 0 | 1 表示被「换一题」作废，不进报告 |
| `grade_status` | tinyint | N | 0 | 0 未评估 / 1 已评估 / 2 评估失败（降级） |
| `grade_json` | json | Y | NULL | `{verdicts:[{point,weight,verdict,evidence}], missing:[…], advice:[…], scores:{tech,structure,match}}` |
| `create_time` | datetime | N | CURRENT_TIMESTAMP | 出题落库时间 |

索引：`uk_turn_interview_seq (interview_id, seq)`、`idx_turn_interview_grade (interview_id, grade_status)`。
CHECK：`seq > 0`、`topic in (5 值)`、`counted in (0,1)`、`voided in (0,1)`、`grade_status in (0,1,2)`、`answer_chars >= 0`。

**`schema.sql` 的 DROP 顺序必须同步**：`ai_interview_turn` 必须排在 `ai_interview` **之前**（子表先删）。漏了会在 `down -v` 重建时报外键依赖错误。

**增量迁移脚本**：`backend/src/main/resources/db/migration/s3-interview.sql`（项目未接 Flyway，手工执行）。执行顺序：
① 建 `ai_interview_turn` → ② 为 `ai_interview` 补 6 列 → ③ 补 CHECK 与索引 → ④ **改外键**：先 `DROP FOREIGN KEY fk_ai_interview_job`，再以 `ON DELETE RESTRICT` 重建（Q4 已确认）→ ⑤ `UPDATE ai_interview SET finish_time=create_time, status=2 WHERE status=1 AND result IS NOT NULL` → ⑥ `UPDATE ai_interview SET status=0 WHERE status=1 AND result IS NULL`（顺序不能反，先搬完成态再收空壳）→ ⑦ 校验查询（打印 `status=0/1/2` 三组条数与 `result IS NULL` 的分布）。
脚本用 `information_schema` 判断表/列/外键是否存在，**要求可重复执行不报错**（MySQL 8 不支持 `ADD COLUMN IF NOT EXISTS`）。全新环境另需同步改 `schema.sql` 里的外键定义与 DROP 顺序。

---

## 6. 报告结构

### 6.1 评分口径（必须与实现一致，才能被验收）

**单题**：
- 逐点判定系数：`hit=1.0`、`partial=0.5`、`miss=0`。
- 单题技术准确度 = `Σ(点权重 × 系数) × 100`。
- `evidence` 必须是该题回答原文的子串，长度 5~40 字；服务端做子串校验，**校验失败一律降为 `miss`**（防止模型编造原文）。
- 表达结构 / 岗位匹配度同样逐题给出，各附至少 1 条证据：表达结构看「结论先行 / 分点 / 收束」三条判据；岗位匹配度要求引用 JD 里出现过的词。

**整场**：
- 只统计 `counted=1 AND voided=0 AND answer 非空 AND grade_status=1` 的轮次；`ask_back` 恒不计分，`grade_status=2`（评估失败）不参与三维分。
- **样本不足保护（Q2 已确认）**：已作答的计分主题位 < 3 个时**不出总分**，`totals.score=null`，`incomplete="insufficient"`，前端显示「样本不足，本次不计算总分」。
- 加权：主问题权重 `1.0`，追问权重 `0.5`。三维分 = `Σ(w_i × 分_i) / Σ(w_i)`。
- 总分 = `0.5 × 技术准确度 + 0.25 × 表达结构 + 0.25 × 岗位匹配度`，四舍五入到 1 位小数。
- 「你有什么想问的」：学员提问，AI 用该岗位 JD 回答，**不计分、不进三维分**，报告里单独展示，并标注「以下内容来自该职位的岗位描述」。

### 6.2 报告 JSON（`report_json` 与 `report` 事件同结构）

```json
{
  "version": 2,
  "interviewId": 12,
  "job": { "id": 7, "jobName": "Java 后端开发", "companyName": "某某科技", "city": "杭州" },
  "hasResume": true,
  "generatedAt": "2026-11-29 21:03:11",
  "model": "Qwen/Qwen2.5-7B-Instruct",
  "totals": { "score": 78.4, "tech": 82.0, "structure": 75.0, "match": 74.0 },
  "weights": { "tech": 0.5, "structure": 0.25, "match": 0.25 },
  "counts": { "topics": 5, "turns": 7, "graded": 7, "failed": 0, "followups": 2 },
  "incomplete": null,
  "disclaimer": "本报告由 AI 依据你的回答生成，仅用于个人练习，不构成任何招聘结论；招聘方看不到本页内容。",
  "items": [
    {
      "seq": 3, "topic": "tech", "topicLabel": "技术基础", "isFollowup": false, "counted": true,
      "question": "…",
      "answerSummary": "…（前 120 字摘要）",
      "verdicts": [
        { "point": "能说明索引失效的常见场景", "weight": 0.35, "verdict": "hit",
          "evidence": "比如在索引列上用函数、或者前导模糊匹配" },
        { "point": "能给出一条优化后的 SQL", "weight": 0.35, "verdict": "miss", "evidence": null }
      ],
      "missing": ["能给出一条优化后的 SQL"],
      "advice": ["下次回答 SQL 优化时，把改前/改后的语句各写一句，比只讲思路更有说服力"],
      "scores": { "tech": 65.0, "structure": 72.0, "match": 70.0 }
    }
  ]
}
```

字段口径：
- `totals.score` 可为 `null`（样本不足，见 §6.1）；`totals.tech/structure/match` 同样可为 `null`。
- `incomplete` ∈ `null` / `"expired"`（7 天收口）/ `"insufficient"`（计分主题位 < 3）。
- `counts.graded` 只统计 `grade_status=1`；`counts.failed` 统计 `grade_status=2`。
- **反问轮（`ask_back`）的 item 形状不同**：`counted=false`、`verdicts=[]`、`missing=[]`、`scores=null`，改为 `"myQuestion": "…"` 与 `"aiReply": "…（来自岗位描述）"`，且**不计入 `counts.graded`**。

### 6.3 报告页信息层级

1. **顶部**：岗位名 + 完成时间 + 总分（大号）。总分下方一行小字标注权重口径；`totals.score=null` 时该位置显示「样本不足，本次不计算总分」。
2. **三维分**：技术准确度 / 表达结构 / 岗位匹配度 三个条形（0~100），每条下方一行「依据」——取该维度得分最高与最低各一条 evidence。
3. **逐题卡片**（按 seq 升序）：题干 → 我的回答（折叠，可展开全文）→ 考察点清单（命中✅ / 部分◐ / 未命中❌ + 引用原句）→ 改进方向 1~2 条。
4. **反问环节卡片**：我的问题 + AI 依据 JD 的回答 + 「以下内容来自该职位的岗位描述」。
5. **降级/异常标注**：`incomplete="expired"` → 「这场面试没答完就超时了，分数仅供参考」；`incomplete="insufficient"` → 「样本不足，本次不计算总分，再答两个主题位就能拿到完整报告」；单题 `grade_status=2` → 该卡片显示「本题评估未完成」。
6. **免责声明**（固定文案，原文见 P0-13 / §6.2 `disclaimer`），**必须在首屏可见，不需要滚动**。
7. **底部**：`再练一次（同一岗位）` / `换个岗位练`。

**禁止出现**：参考答案、范文、与其他学员的对比、百分位排名、「你已被录用/淘汰」类结论性表述。

**卡片数量上限**：5 个主题位（含反问轮 1 张）+ 最多 3 次追问 = **单场上限 8 张卡片**，**不做折叠**，一次平铺。这是 Q1 把追问收敛到「每主题位 1 次、整场 3 次」的直接原因——上限确定，前端不需要任何折叠/分页逻辑。

---

## 7. 页面与交互稿（文字线框）

### 7.1 岗位详情页入口（改 `views/job/JobDetail.vue`）

```
┌─ 岗位详情 ────────────────────────────────┬─ 侧栏 ──────────────┐
│ [Java 后端] [本科] [3-5年]                │ 15–25K              │
│ Java 后端开发                             │ ┌─────────────────┐ │
│ 某某科技 · 杭州 · 32 人已投递              │ │ 模拟面试练习      │ │
│                                           │ │ AI 出题，只给你   │ │
│ 职位描述                                   │ │ 自己看            │ │
│ ……                                        │ └─────────────────┘ │
│                                           │ [ 投递简历 ]        │
│                                           │ [ 收藏 ]            │
└───────────────────────────────────────────┴─────────────────────┘
```
- 按钮文案从「参加 AI 面试」改为「**模拟面试练习**」，副文案「AI 出题，只给你自己看」。
- 点击 → 弹「开始前（可跳过）」对话框：

```
┌─ 开始前 ─────────────────────────────────┐
│ 岗位：Java 后端开发 · 某某科技            │
│                                          │
│ 粘贴简历文本（可选，≤8000 字）             │
│ ┌──────────────────────────────────────┐ │
│ │                                      │ │
│ └──────────────────────────────────────┘ │
│ 贴上简历，AI 会更针对你的项目经历提问。    │
│ 120/8000                                 │
│                                          │
│ [ 跳过，直接开始 ]      [ 开始面试 ]       │
└──────────────────────────────────────────┘
```
- 未登录 → 跳 `/login`；role≠0 → toast「仅学生可参加模拟面试」（沿用现有判断）。
- 「开始面试」成功 → `router.push('/interview/${interviewId}')`。

### 7.2 面试会话页（新 `views/interview/InterviewSession.vue`，路由 `/interview/:id`）

```
┌─ 模拟面试 · Java 后端开发 ──────────────────────── 00:42 ─┐
│ ● 自我介绍  ● 项目深挖  ◉ 技术基础  ○ 岗位匹配  ○ 反问     │
│ 第 3/5 题 · 技术基础                       已答 2 题      │
├──────────────────────────────────────────────────────────┤
│ AI 追问（你刚才的回答较短）：                              │
│ 你提到用到了 Redis 缓存，能说说缓存穿透你是怎么处理的吗？    │
│ ▌（流式打字中…）                                          │
├──────────────────────────────────────────────────────────┤
│ ┌──────────────────────────────────────────────────────┐ │
│ │                                                      │ │
│ └──────────────────────────────────────────────────────┘ │
│                                       380/3000 字         │
│ [ 换一题（剩 1 次） ]              [ 提交回答 ]            │
└──────────────────────────────────────────────────────────┘
```
状态与交互：
- **出题中**：题干区域显示打字机效果 + 「停止」按钮（停止 = 中断 SSE，本轮不落库，可重试）。
- **追问态**：题干前加标签「AI 追问」，并显示原因（「你刚才的回答较短」/「这个点还没答到」），不做羞辱性措辞。
- **已答轮次**：左侧（或顶部折叠）显示序号列表，可点开回看自己的回答；**不显示任何分数**。
- **回答为空**：提交按钮置灰。
- **提交中**：按钮文案变「正在记录…」并禁用（本接口同步完成该题评分，正常 2~4s，上限 6s）；期间不允许再点，避免重复提交。评分结果不在页面出现，只决定下一步是追问还是下一题。
- **第 5 题（反问）**：输入框占位符改为「写下你想问这家公司的问题，AI 会依据岗位描述回答」，提交后直接在本页展示 `aiReply` 文本 + 「以下内容来自该职位的岗位描述」（本轮不评分、不显示分数）。
- **答完 5 个主题位**：提交后 `nextAction=finish`，按钮变为「生成报告」，点击跳报告页（正常路径评分已完成，报告 1s 内出）。
- **断线恢复**（进入页面时 `GET /api/interview/{id}`）：
```
┌─────────────────────────────────────────┐
│ 你上次停在第 3 题（技术基础），已答 2 题。 │
│ 题干已恢复，接着答就行。    [ 知道了 ]    │
└─────────────────────────────────────────┘
```
- `status=2` 进入本页 → 直接跳 `/interview/:id/report`。
- 中途离开：不加阻止弹窗（状态在服务端，回来还在）；只提示「可以随时离开，进度会保留」。

### 7.3 报告页（新 `views/interview/InterviewReport.vue`，路由 `/interview/:id/report`）

```
┌─ 面试报告 · Java 后端开发（某某科技） ── 2026-11-29 21:03 ─┐
│                                                            │
│                    78.4                                    │
│         技术 50% · 表达 25% · 匹配 25%                      │
│                                                            │
│ 本报告由 AI 依据你的回答生成，仅用于个人练习，不构成任何      │
│ 招聘结论；招聘方看不到本页内容。                             │
├────────────────────────────────────────────────────────────┤
│ 技术准确度  ████████████████░░░░  82   依据：「…索引失效…」│
│ 表达结构    ██████████████░░░░░░  75   依据：「…首先/其次…」│
│ 岗位匹配度  █████████████░░░░░░░  74   依据：「…分布式事务…」│
├────────────────────────────────────────────────────────────┤
│ 第 3 题 · 技术基础                         本题 65.0       │
│ Q：说说你项目里 Redis 是怎么用的？                           │
│ A：（展开全文）▾                                           │
│ ✅ 能说明缓存穿透的成因（0.35）  「比如查一个不存在的 id」    │
│ ◐ 能给出至少两种防护手段（0.35） 「布隆过滤器…」（只说了 1 种）│
│ ❌ 能给出一条优化后的 SQL（0.30）                            │
│ 改进：下次把改前/改后的语句各写一句。                         │
├────────────────────────────────────────────────────────────┤
│ 第 5 题 · 反问（不计分）                                     │
│ 你问：团队现在的技术栈和主要挑战是什么？                      │
│ AI 答：……（以下内容来自该职位的岗位描述）                    │
├────────────────────────────────────────────────────────────┤
│           [ 再练一次 ]        [ 换个岗位练 ]                │
└────────────────────────────────────────────────────────────┘
```
- 生成中：**正常路径评分已在提交回答时完成，进入本页 1s 内直接出结果，不出现进度条**；仅当存在待补评轮次（`meta.total>0`）时才显示「正在评估第 3/7 题…」+ 进度条；失败显示「已评估 4/7，重试」（不丢已答内容）。
- 旧记录（`legacy=true`）：不显示三维分与逐题卡片，改为提示「本次是旧版记录，只有总分，没有逐题报告」+ 当时的回答原文。

### 7.4 「我的面试」列表（新 `views/interview/InterviewList.vue`，路由 `/interview/my`）

```
┌─ 我的面试 ────────────────────────────────────────────────┐
│ 最高分 82.5（Java 后端开发）      最近一次 11-29 21:03     │
├──────────────────────────────────────────────────────────┤
│ 岗位                     公司      状态     分数   时间     │
│ Java 后端开发            某某科技   已完成   82.5   11-29  │
│ 前端开发工程师            某公司     进行中    —     11-28  │
│ 测试工程师               某公司     已完成   61.0(旧) 11-20 │
└──────────────────────────────────────────────────────────┘
```
- 状态文案由 `utils/status.js` 的 `interview` 映射改为 `0 待开始 / 1 进行中 / 2 已完成`（现为 `0 待作答 / 1 已提交`，且缺 2）。
- 点「进行中」→ 面试会话页（断线续答）；点「已完成」→ 报告页；点「待开始」→ 会话页（出第一题）。
- 该页入口：个人中心侧边导航新增「我的面试」（`/user` 页内链 + 路由 `meta:{requiresAuth:true, roles:[0]}`）。
- 页面**不出现**任何招聘方视角的信息。

### 7.5 企业端与投递页的减法

| 文件 | 改动 |
|---|---|
| `views/job/JobApplicants.vue` | 删除第 69-75 行的「面试」整列（表头 + 单元格），`StatusTag type="interview"` 引用一并移除 |
| `views/job/MyApplications.vue` | **整块删除**：第 22-24 行 `stats.avg` 的面试均分计算、第 98-103 行 `interview` 分数展示块（含 `.interview` 样式）；统计卡回到「累计投递 / 面试邀请 / 已录用」三张，不做「已练习 N 次」这类替代展示。历史练习入口统一收在「我的面试」（§7.4），投递页不出现面试痕迹 |
| `backend JobServiceImpl.myApplicants` | 删除第 237-247 行查询 `aiInterview` 与三个 `interview*` 字段的写入 |
| `backend JobServiceImpl.myApplications` | 删除第 **275-285** 行查询 `aiInterview` 与三个 `interview*` 字段的写入（已核实**确实存在**，不是「若存在」） |
| `utils/status.js` | `interview` 映射改为三态文案 |

---

## 8. 验收口径

> 每条都是可执行断言，不接受「看起来正常」。

| # | 断言 | 判定方法 |
|---|---|---|
| A1 | 任意在架岗位，5 个主题位都能出题，且题干与该岗位相关 | 抽 10 道题，≥8 道题干含岗位名 / `job_category` / JD 中的至少 1 个技术词 |
| A2 | rubric 结构完整 | 20 道题（**剔除 `topic=ask_back` 的轮次**，该轮为 `[]`）全部断言点数 ∈ [3,4]、权重和 ∈ [0.99,1.01] |
| A3 | **分数有区分度** | 同一岗位同一题，分别用「高质量回答（≥400 字且含 3 个考察点原词）」与「低质量回答（<80 字且无考察点词）」各跑 3 次：高质量三维分均值 − 低质量三维分均值 ≥ 25 分，且 6 次中不存在「低质量分 ≥ 高质量分」的情况 |
| A4 | 证据不可伪造 | 报告 JSON 中所有 `evidence` 都通过「是回答原文子串」校验，通过率 100%；人为把 evidence 改成原文没有的句子时，服务端应自动降为 `miss` |
| A5 | 追问门槛成立 | 回答 ≥200 字且命中 ≥2 个考察点 → `meta.kind==="main"`（3 次采样 100%）；回答 <80 字 → `meta.kind==="followup"` 且 `followupReason==="too_short"`；**同一主题位第 2 次提交不得再返回 `followup`**（只追 1 次）；整场追问轮次 ≤3 |
| A6 | 面试中不泄漏分数 | `status=1` 时 `GET /api/interview/{id}` 响应 JSON 中不存在 `score / techScore / structureScore / matchScore / verdicts / rubric` 任一 key（用递归遍历断言，不是只看顶层） |
| A7 | 断线可恢复 | 答到第 3 题刷新页面，`GET` 返回 `pending.seq===3` 且题干与刷新前完全一致，`turns.length===2` |
| A8 | 状态机守卫齐全 | 逐条打：`status=2` 提交回答 → 400「面试已结束，无法继续作答」；`status=0` 提交回答 → 400「还没有可回答的题目」；第二次换题 → 400「换题次数已用完」；并发两次出题 → 只增 1 条未答轮次，另一个 400 |
| A9 | 企业端与投递页彻底脱钩 | `GET /api/job/my/applicants/{jobId}` 与 `GET /api/job/my/applications` 响应中**不存在任何以 `interview` 开头的 key**（递归遍历断言）；`JobApplicants.vue` 渲染后无面试列；`MyApplications.vue` 渲染后**无面试相关文本与字段**（整块撤掉，不保留分数、不保留「已练习 N 次」） |
| A10 | 权限隔离 | 用 A 账号访问 B 账号的面试 id → 403「无权访问该面试」（对所有 7 个面试接口逐个打） |
| A11 | 老数据迁移正确（**按 `result` 形态分流的并集断言**） | 迁移前记录三组快照：`A=COUNT(status=2)`、`B=COUNT(status=1 AND result IS NOT NULL)`、`C=COUNT(status=1 AND result IS NULL)`、`D=COUNT(status=0)`。迁移后断言：`COUNT(status=2 AND report_json IS NULL)=A+B`；`COUNT(status=0)=D+C`；`COUNT(status=1)=0`（种子里那条空记录也被收掉，不会留下「已完成却无任何内容」的空壳）；每条 `score` 与迁移前逐条相同；对 `A+B` 条记录 `GET /report` 返回 `legacy=true` 且 `rawResult` 与库中 `result` **逐字节相同**（不做 JSON 解析、不拆分） |
| A12 | 迁移脚本幂等 | 在已有 17 表的库上连续执行两次增量脚本，第二次不报错且数据不变 |
| A13 | 全文兜底可用 | 置空 `SILICONFLOW_API_KEY` 重启后，能连续出满 5 个主题位的题（`fallbackUsed=true`），走完流程；报告生成失败时前端给出「重试」而非白屏 |
| A14 | 报告幂等 | 连续两次 `POST /report`，第二次 `meta.cached===true`，两次 `totals.score` 完全相等 |
| A15 | 性能下限 | 出题首字 P95 ≤ 5s；单题 `answer` 接口 P95 ≤ 6s（含同步评分）；7 轮一场（不含人工打字）总耗时 ≤ 4 分钟；**报告聚合（`total=0`，无需补评）P95 ≤ 2s；需要补评时 ≤ 30s** |
| A16 | 表数与文档一致 | `information_schema` 查询表数 = 18；README、HANDOFF 的表数/外键数/CHECK 数/索引数与实测逐项相同 |
| A17 | 免责声明在位 | 报告页首屏（不滚动）可见固定文案；报告 JSON `disclaimer` 字段与页面文案完全一致 |
| A18 | 双向回归 | S2 助教链路（`/api/assistant/chat` 的 `citations→delta*→done`）行为不变：跑一遍 `scripts/eval_assistant.py`，命中 10/10、拒答 5/5、答疑 6/6 不掉 |

---

## 9. 决策记录（5 条全部已确认，无待定项）

| 编号 | 议题 | 结论 | 落在哪 |
|---|---|---|---|
| Q1 | 追问与换题的配额粒度 | **每个主题位最多 1 次追问、整场最多 3 次**；换题整场 1 次。已追问过的主题位不再追问，直接进下一主题位。报告卡片因此**上限 8 张、不做折叠** | P0-5、P0-6、§5.11、§6.3 |
| Q2 | 「进行中」的保留期与主动结束 | 保留 **7 天**，超时由定时任务置 2 并标 `incomplete="expired"`（定时任务本身仍列 **P1-1**，本次不交付）；允许随时「结束并出报告」，但**作答的计分主题位 < 3 个时不出总分** | §3.2 P1-1、§6.1、§6.3、P0-7 |
| Q3 | 旧记录 `score` 的展示口径 | 照常显示 + 「旧版计分」标签，**不参与 `bestScore`**；报告页显示「本次是旧版记录，只有总分，没有逐题报告」+ `result` 原文 | §4.5、§5.8、§5.9 |
| Q4 | 岗位下架 / 被删后的历史面试 | `ai_interview.job_id` 外键改 **`ON DELETE RESTRICT`**；「岗位只改 `status`、不做物理删除」写进 HANDOFF 约束；已下架岗位禁止开新面试（现有代码已校验）；历史报告仍可看 | §5.12、P0-14 |
| Q5 | 学员投递页是否保留面试信息 | **整块撤掉**，不保留「已练习 N 次」这类替代展示；统计卡回到「累计投递 / 面试邀请 / 已录用」；历史练习入口统一收在「我的面试」 | P0-10、§7.4、§7.5 |

**Q1 的取舍依据**：评分在 `POST /answer` 内同步完成（每次 2~4s）。若允许每题追 2 次，一场最多 15 轮，学员要多等 30~60s 等评分，报告也会变成 15 张卡片。收敛到「1 + 3」后，卡片上限确定在 8 张，前端不需要任何折叠/分页逻辑。

**Q5 的取舍依据**：练习与投递解耦是本阶段的产品定位。投递页保留任何面试痕迹（哪怕是「已练习 N 次」）都会让学员把练习分与投递进度联系起来，而招聘方已经看不到分数——两边不对称，只会制造误解。历史入口统一放在「我的面试」。

---

## 附录 A · 已锁定的决策与默认项（本文档不得推翻）

**六项决策**：① 定位为练习工具，分数只给学员自己看，企业端撤列；② 必须绑岗位（`job_id` NOT NULL + 外键），简历可选、以粘贴文本存 `resume_text`，S3 不做 PDF 解析；③ 一次一题、SSE 流式出题，5 个主题位，最多 2 次追问（**Q1 已细化为每主题位 1 次、整场 3 次**），可换一题 1 次，面试中不给分；④ 出题时同源生成 rubric（3~4 个考察点），答完逐题核验并引用原句，汇总三维分，结束才出报告，SSE 逐题进度；⑤ 新增 `ai_interview_turn` 表 + `ai_interview` 扩列 + 状态机重定义，表数 17→18 并同步文档；⑥ 交付边界为完整版（会话式面试 + 追问 + 逐题 rubric 报告 + 我的面试列表 + 企业端撤分数 + 增量迁移 SQL + 文档同步）。

**五个默认**：三维权重 50/25/25；反问环节不计分、AI 用 JD 回答；评分模型先 Qwen2.5-7B-Instruct 且预留 `grade-model` 可切换；不给参考答案只给缺失点与改进方向；报告生成走 SSE 逐题进度。

## 附录 B · 现网事实核对（写方案前逐项看过代码）

| 事实 | 位置 |
|---|---|
| 前端 5 道题写死 | `frontend/src/views/job/Interview.vue:12-18` |
| 后端评分 = 非空答案数 / 总题数 × 100 | `backend/.../service/impl/JobServiceImpl.java:122-136` |
| 提交后 `status=1`，**从未置 2** | `JobServiceImpl.java:136`；DDL 注释 `schema.sql:368` 却写「0待作答 1进行中 2已完成」 |
| 前端以 `status===1` 判断「已结束」 | `Interview.vue:24`、`Interview.vue:45` |
| `ai_interview` 仅 6 列；**种子 3 条记录里 `result` 有三种形态**（2 条 JSON `{summary,answers,suggestion}`、1 条 NULL），现代码写入的是 `||` 拼接 | `schema.sql:364-379`、`data.sql:432-441`、`JobServiceImpl.java:125-133` |
| 种子里 `status` 已出现 2（id=1、id=3），且 id=2 是 `status=1` + `result=NULL`（开了会话没答题） | `data.sql:435-441` |
| 企业端展示面试状态与分数 | `JobApplicants.vue:69-75`、`JobServiceImpl.myApplicants:237-247` |
| 学员投递页也算面试均分 | `MyApplications.vue:22-24`、`98-103` |
| 页面文案「招聘方将据此评估」 | `Interview.vue:48` |
| 简历只存 `file_name/file_url`，只校验后缀不解析，无 PDFBox | `schema.sql:193-202`、`ResumeServiceImpl.java:28-65` |
| 助教 SSE 协议 `citations → delta* → done`，data 全 JSON，带 `X-Accel-Buffering: no` | `ai/controller/AssistantController.java:23-42` |
| 岗位字段可用于出题：`job_name/job_category/city/education/experience/description` | `schema.sql:159-188` |
| 无删除岗位接口（只有 `PUT /api/admin/job/status/{id}`） | `AdminController.java:57` |
| 前端 SSE 用 fetch + ReadableStream 手写解析，axios 拿不到增量 | `frontend/src/api/assistant.js:3-15` |
| 统一响应体 `Result{code,message,data}`，`code=200` 成功 | `seb/common/Result.java`、`frontend/src/utils/request.js:13-20` |
| 运行期可改配置的挂载范式 | `config/job-category-keywords.json` + `ferry.ai.job-keywords` |

## 附录 C · 四个风险与兜底（需求条目化）

| 风险 | 兜底设计 | 落在哪条需求 | 如何验收 |
|---|---|---|---|
| R1 7B 输出 JSON 不稳定 | 解析前先裁「第一个 `{` 到最后一个 `}`」；失败重试 1 次（温度 0 + 只输出 JSON 的强约束）；再失败降级到 `config/interview-fallback-questions.json` 里每个主题位的 2 道备用题，保证面试一定开得了场 | P0-12 | A13 |
| R2 追问变成为追问而追问 | 硬门槛：仅「< 80 字」或「核心考察点全 miss」才追问；**每主题位最多 1 次、整场最多 3 次**（Q1）；`meta.followupReason` 落库可审计 | P0-5 | A5 |
| R3 老数据卷迁移 | 提供增量脚本（可重复执行）；`docker compose down -v` 会一并删掉 `uploads-data` 卷里的 11 个旧 PDF（多数是空壳文件），**执行前必须让用户知情并确认**；旧记录只读、不补造轮次，并按 `result` 是否为空分流迁移（空 → 0，非空 → 2） | P0-11、§4.5 | A11、A12 |
| R4 状态机语义历史混乱（1 同时表示进行中与已完成） | 本文 §4.1 给出唯一三态定义、§4.2 给出唯一转移表；迁移按 `result` 分流（`status=1 AND result IS NOT NULL → 2`、`=NULL → 0`），不搞「全部置 2」；DDL 注释、`data.sql:430` 注释、`utils/status.js`、HANDOFF 四处同步为同一口径 | P0-11、P0-8、P0-14 | A8、A11、A16 |
