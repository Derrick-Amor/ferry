# 渡口 Ferry · S3 模拟面试系统设计

> **历史设计文档（2026-11-29，S3 阶段）**：文中提到的 `db/schema.sql`、`db/data.sql`、
> `db/migration/s3-interview.sql` 已在 2026-11-30 的 Flyway 改造中改名/移动，
> 现行结构见 `backend/src/main/resources/db/migration/`。本文保留原样，仅作设计记录。


| 项 | 值 |
|---|---|
| 阶段 | S3 |
| 文档版本 | v1.0（2026-11-29） |
| 上游输入 | `docs/s3/prd.md` v1.0（717 行，已定稿，本文不改其任何结论） |
| 读者 | 实现工程师（T03）、QA（T04）、以及后续接手的新对话 |
| 交付物 | 本文档一份；实现代码不在本文内 |
| 结论 | 18 张表、7 个新接口（5 新 2 改）、30 个后端新类、6 个前端新文件、15 个提交批次 |

---

## 1. 方案总览

### 1.1 组件图

```mermaid
flowchart LR
  subgraph browser["浏览器（Vue 3）"]
    JL["InterviewList.vue<br/>/interview/my"]
    JS["InterviewSession.vue<br/>/interview/:id"]
    JR["InterviewReport.vue<br/>/interview/:id/report"]
    JD["JobDetail.vue<br/>开始前对话框"]
    SD["InterviewStartDialog.vue"]
  end

  subgraph fe["前端工具层"]
    API["api/interview.js"]
    SSE["utils/sse.js<br/>readSse()"]
    REQ["utils/request.js<br/>axios 拦截器"]
  end

  subgraph be["后端（Spring Boot 3.3.4）"]
    C["InterviewController<br/>7 个接口 / 2 个 SseEmitter"]
    IMPL["InterviewServiceImpl<br/>编排"]
    ST["InterviewStateService<br/>三态唯一写入口"]
    LK["InterviewLockRegistry<br/>按 interviewId 的 ReentrantLock"]
    PB["InterviewPromptBuilder<br/>三段提示词 + 预算裁剪"]
    GEN["InterviewQuestionGenerator<br/>出题 / 追问 / 换题"]
    GRD["InterviewGradingService<br/>逐点核验"]
    REP["InterviewReportService<br/>聚合 + 落库"]
    GW["InterviewModelGateway<br/>Reactor timeout + block"]
    FB["InterviewFallbackBank<br/>备用题库轮转"]
    MAP["AiInterviewMapper<br/>AiInterviewTurnMapper"]
  end

  subgraph ext["外部"]
    LLM["硅基流动<br/>GLM-4-9B-0414"]
    DB[("MySQL 8<br/>ai_interview / ai_interview_turn")]
    CFG["config/interview-fallback-questions.json<br/>只读挂载 /app/config"]
  end

  JL --> API
  JS --> API
  JR --> API
  JD --> SD --> API
  API --> SSE
  API --> REQ
  SSE -->|"POST /question  SSE"| C
  SSE -->|"POST /report  SSE"| C
  REQ -->|"JSON"| C
  C --> IMPL
  IMPL --> ST
  IMPL --> LK
  IMPL --> GEN
  IMPL --> GRD
  IMPL --> REP
  GEN --> PB
  GRD --> PB
  REP --> PB
  PB --> GW
  GEN --> GW
  GRD --> GW
  GEN --> FB
  GW --> LLM
  IMPL --> MAP
  MAP --> DB
  FB -.启动时加载.-> CFG
```

### 1.2 五条关键取舍（每条都写了放弃的方案与原因）

**取舍 1：出题不走裸 token 流，用「结构化一次取全 + 服务端打字机」。**
放弃的方案：把模型原始输出（含 `{"question":...,"points":[...]}`）直接 `delta` 给前端。
原因有三条，任意一条都足以否掉裸流：
① rubric 必然随 JSON 一起推到浏览器，直接违反 A6 的「`status=1` 期间不得出现 `rubric` 键」——前端不渲染不等于没泄漏，Network 面板一开就看见了；
② 结构化输出必须拿到完整文本才能 `parse`，一旦流到一半 JSON 断了，前端已经显示了半道题、库里却没有轮次，用户看到的是「题在，但提交不了」；
③ PRD §4.2 明确「出题流中断、turn 未落库时不转移」——裸流把这个中间态暴露给了用户。
改成：模型 `stream` 到服务端聚合 → 校验 → **先落库** → 再用 12 字/30ms 的节奏推 `delta`。代价是首个 `delta` 出现在模型调用结束（约 3~4s），但 `meta` 在 0.3s 内先到，页面从第一帧就有「正在出题」的骨架，A15 的 5s 首字仍然成立。

**取舍 2：新开 `seb/interview/` 包，只复用 `ChatClient`，不动 `AssistantController`。**
放弃的方案：把面试放进 `seb/ai/`，顺便把 `AssistantController.send/dispose`（`AssistantController.java:147-162`）抽成公共基类给两边用。
原因：A18 要求 S2 助教链路「10/10、5/5、6/6 一点都不掉」。为了复用 40 行 SSE 工具去改一条已经跑通并被评测覆盖的链路，是最差的性价比。新包复制一份 `SseWriter`（40 行），两条链路在代码上完全隔离，回归面为零。`seb.ai` 的语义是「AI 基础设施」，面试是业务域，混进去之后 `seb/ai/service` 会变成杂物间。

**取舍 3：单题评分在 `POST /answer` 内同步做完，用 Reactor `timeout` 就地取消；不做异步队列、不留到报告阶段。**
放弃的方案：`/answer` 立刻返回，评分丢进线程池，报告阶段汇总。
原因：`nextAction` 的判定依赖 verdicts（「权重最高的 2 个点全 miss」才追问），异步化之后这次请求根本不知道该不该追问，只能让前端再轮询一次，把一次交互变两次；而 PRD §5.7 又明确「报告阶段不重复评分」，如果评分全堆到报告阶段，`POST /report` 会从 1s 变成 7×3s，A15 的「补评 ≤30s」直接顶穿。
线程模型：不改 Tomcat 线程池，就在请求线程上 `.timeout(6s).block(6.8s)`。Reactor 的 `timeout` 会 cancel 上游订阅，WebClient 随之关闭连接，模型侧真的停止生成——这比 `Future.cancel(true)` 可靠（后者断不掉 HTTP 请求）。

**取舍 4：追问的 rubric 也由模型当场产出 3~4 个点，不复用主问题的点。**
放弃的方案：追问轮直接取主问题 rubric 权重最高的 2 个点、权重重归一化（1→0.5、0.5→0.25 之类）。
原因：A2 的断言是「20 道题（**剔除 `topic=ask_back`**）全部点数 ∈ [3,4]」，追问也在样本里。复用 2 个点会让 A2 必然失败。代价是追问多一次结构化调用（约 2~3s），但它发生在 `POST /question`，不在 `POST /answer` 的 6s 预算里。

**取舍 5：旧数据不伪造轮次，legacy 报告把 `result` 原样吐给前端。**
放弃的方案：迁移时按 `result` 的三种形态（JSON / `||` 拼接 / NULL）解析成 `ai_interview_turn` 的假轮次，让旧记录也能进新报告页。
原因：`data.sql:435-441` 种子里 2 条是 `{"summary","answers","suggestion"}` 形态的 JSON、1 条是 NULL，而现代码 `JobServiceImpl.java:125-133` 写的是 `||` 拼接——**同一条历史记录可能同时含 JSON 和 `||`**（用户先被种子逻辑写过、再被新代码写过）。任何格式嗅探都会把其中一类渲染成一坨。PRD §4.5 已经定死「原样展示是唯一不会翻车的做法」，本文只负责把它落到 `legacy:true` 分支上。

---

## 2. 文件清单

> 标记：**N** 新增 / **M** 修改 / **D** 删除。每个批次（B01~B15）就是一次提交的范围，单批 ≤6 个文件。

### 2.1 数据与配置（B01）

| 批次 | 类型 | 路径 | 职责 |
|---|---|---|---|
| B01 | M | `backend/src/main/resources/db/schema.sql` | 第 18 张表 `ai_interview_turn`、`ai_interview` 扩 6 列、DROP 顺序、表头注释 15→17 表改 18 |
| B01 | N | `backend/src/main/resources/db/migration/s3-interview.sql` | 增量迁移，可重复执行 |
| B01 | M | `backend/src/main/resources/db/data.sql` | 仅改第 430 行注释为「0待开始 1进行中 2已完成」，种子行不动（迁移脚本负责分流） |
| B01 | N | `config/interview-fallback-questions.json` | 备用题库（4 个主题位 × 2 题 + 3 条追问模板） |
| B01 | M | `backend/src/main/resources/application.properties` | 新增 `ferry.ai.interview.*` 全量配置（§8） |

### 2.2 后端领域骨架（B02~B06）

| 批次 | 类型 | 路径 | 职责 |
|---|---|---|---|
| B02 | M | `backend/src/main/java/seb/entity/AiInterview.java` | 补 `techScore/structureScore/matchScore/resumeText/reportJson/finishTime` 6 个字段 |
| B02 | N | `backend/src/main/java/seb/entity/AiInterviewTurn.java` | 第 18 张表的实体，`rubric/gradeJson` 用 `String` 承接 json 列 |
| B02 | M | `backend/src/main/java/seb/mapper/AiInterviewMapper.java` | 加 `selectBestScore(userId)`、`selectTurnCountMap(ids)`、`markFinished(...)`（CAS 更新） |
| B02 | N | `backend/src/main/java/seb/mapper/AiInterviewTurnMapper.java` | `selectNextSeq`、`selectPending`、`selectAnsweredTurns`、`countVoided`、`countFollowup` |
| B02 | N | `backend/src/main/java/seb/interview/config/InterviewProperties.java` | `@ConfigurationProperties("ferry.ai.interview")`，§8 全部键的 Java 侧映射 |
| B02 | N | `backend/src/main/java/seb/interview/model/InterviewTopic.java` | 五主题位枚举 + 中文标签 + 固定顺序 + `labelOf()` |
| B03 | N | `backend/src/main/java/seb/interview/config/InterviewChatClientConfig.java` | 独立 `ChatClient` Bean（`ChatClient.builder(chatModel).build()`） |
| B03 | N | `backend/src/main/java/seb/interview/service/InterviewModelGateway.java` | 统一模型调用：温度/上限/超时/取消/失败返回 null，是唯一和 `ChatClient` 打交道的地方 |
| B03 | N | `backend/src/main/java/seb/interview/support/InterviewJson.java` | 去围栏 → 截首个 `{` 到末个 `}` → `readTree`；JSON→对象；对象→JSON（单行） |
| B03 | N | `backend/src/main/java/seb/interview/model/RubricPoint.java` | `{code, point, weight}`，含 `normalize(List)` 把权重精确凑到 1.00 |
| B03 | N | `backend/src/main/java/seb/interview/model/QuestionDraft.java` | 模型出题产物 `{question, points[]}` + 校验结果 |
| B03 | N | `backend/src/main/java/seb/interview/service/InterviewPromptBuilder.java` | 出题 / 评分 / 反问三段 system prompt + 上下文预算裁剪 |
| B04 | N | `backend/src/main/java/seb/interview/service/InterviewFallbackBank.java` | 启动时加载备用题库并校验结构，按 `(interviewId+seq)` 轮转、跳过本场已用题干 |
| B04 | N | `backend/src/main/java/seb/interview/service/InterviewQuestionGenerator.java` | 出题主流程：调用→解析→校验→重试 1 次→降级；追问走同一入口 |
| B04 | N | `backend/src/main/java/seb/interview/model/GradeResult.java` | 评分产物 `{verdicts[], structure{}, match{}, tech, missing[], advice[]}`，含嵌套 record |
| B05 | N | `backend/src/main/java/seb/interview/service/InterviewGradingService.java` | 逐点核验 + evidence 子串校验 + 权重回填 + 超时降级 |
| B05 | N | `backend/src/main/java/seb/interview/model/ReportDocument.java` | 报告 JSON 的 POJO（§6.7.1 全字段，含 `LegacyItem` 与 `DimEvidence` 变体） |
| B06 | N | `backend/src/main/java/seb/interview/service/InterviewReportService.java` | 聚合三维分、判 `insufficient`、写 `report_json`、legacy 包装 |
| B06 | N | `backend/src/main/java/seb/interview/service/InterviewStateService.java` | 三态唯一写入口 + 每个转移的前置校验 + 越权判定 |
| B06 | N | `backend/src/main/java/seb/interview/service/InterviewLockRegistry.java` | `ConcurrentHashMap<Long, ReentrantLock>`，`tryLock` 失败即 400 |

### 2.3 契约层（B07~B10）

| 批次 | 类型 | 路径 | 职责 |
|---|---|---|---|
| B07 | N | `backend/src/main/java/seb/interview/dto/InterviewCreateDTO.java` | `{jobId, resumeText}` |
| B07 | N | `backend/src/main/java/seb/interview/dto/InterviewQuestionDTO.java` | `{kind, seq}`，`kind` 缺省 auto |
| B07 | N | `backend/src/main/java/seb/interview/dto/InterviewAnswerDTO.java` | `{seq, answer}` |
| B07 | N | `backend/src/main/java/seb/interview/vo/InterviewCreateVO.java` | `{interviewId,status,jobName,companyName,city}` |
| B07 | N | `backend/src/main/java/seb/interview/vo/InterviewDetailVO.java` | 含 `PendingVO/TurnVO` 嵌套；**字段白名单，永不含 rubric/score** |
| B07 | N | `backend/src/main/java/seb/interview/vo/InterviewAnswerVO.java` | `{seq,answerChars,nextAction,followupReason,answeredTopics,totalTopics,aiReply}` |
| B08 | N | `backend/src/main/java/seb/interview/vo/InterviewListVO.java` | `{total,bestScore,latest,items[]}` |
| B08 | N | `backend/src/main/java/seb/interview/vo/InterviewReportVO.java` | `{legacy,report}` / `{legacy:true,score,rawResult,createTime}` 双形态 |
| B09 | N | `backend/src/main/java/seb/interview/service/InterviewService.java` | 接口，7 个方法 |
| B09 | N | `backend/src/main/java/seb/interview/service/impl/InterviewServiceImpl.java` | 编排：加锁 → 守卫 → 调模型 → 落库 → 推流 |
| B10 | N | `backend/src/main/java/seb/interview/controller/InterviewController.java` | 7 个 endpoint；两个 SSE 建流 + 守卫前置 |
| B10 | N | `backend/src/main/java/seb/interview/support/SseWriter.java` | `send/dispose`，与 `AssistantController.java:147-162` 同语义（复制而非抽取） |
| B10 | M | `backend/src/main/java/seb/controller/JobController.java` | 删 `:49-63` 三个旧接口与 `AiInterviewSubmitDTO`/`AiInterview` 两个 import |
| B10 | M | `backend/src/main/java/seb/service/JobService.java` | 删 `aiInterview/submitInterview/getInterview` 三个方法声明（`:51-75`） |
| B10 | M | `backend/src/main/java/seb/service/impl/JobServiceImpl.java` | 删 `:104-146` 三个实现；删 `:237-247`、`:275-285` 两处 `interview*` 写入；删 `aiInterviewMapper` 字段 |
| B10 | D | `backend/src/main/java/seb/dto/AiInterviewSubmitDTO.java` | 旧提交 DTO，随接口一起下线 |

### 2.4 前端（B11~B14）

| 批次 | 类型 | 路径 | 职责 |
|---|---|---|---|
| B11 | N | `frontend/src/api/interview.js` | 5 个 JSON 接口 + `streamQuestion` + `streamReport` |
| B11 | N | `frontend/src/utils/sse.js` | `readSse(response, onEvent)`，按空行切块、`event:`/`data:` 解析；**新代码专用，不改 `api/assistant.js`** |
| B11 | M | `frontend/src/api/job.js` | 删 `:7-9` 三行 |
| B11 | M | `frontend/src/router/index.js` | 三条新路由 + 旧路由 redirect（`:18`） |
| B11 | M | `frontend/src/utils/status.js` | `:10` 改三态文案 |
| B12 | N | `frontend/src/views/interview/InterviewSession.vue` | 会话页：恢复 / 出题 / 作答 / 追问 / 反问 / 换题 |
| B12 | N | `frontend/src/components/InterviewStartDialog.vue` | 「开始前（可跳过）」对话框 + 8000 字计数 |
| B12 | M | `frontend/src/views/job/JobDetail.vue` | 按钮改「模拟面试练习」、接对话框（`:53-58`、`:80`） |
| B13 | N | `frontend/src/views/interview/InterviewReport.vue` | 报告页：生成（SSE）/ 渲染 / legacy 分支 |
| B13 | N | `frontend/src/views/interview/InterviewList.vue` | 我的面试列表 + 表头最高分/最近一次 |
| B14 | M | `frontend/src/views/job/JobApplicants.vue` | 删 `:54`、`:69-75` 面试列 |
| B14 | M | `frontend/src/views/job/MyApplications.vue` | 删 `:22-24`、`:60-63` 统计卡、`:97-105` 面试块、`:169` 样式 |
| B14 | M | `frontend/src/views/user/Profile.vue` | `:70-72` 增加「我的面试」入口 |
| B14 | D | `frontend/src/views/job/Interview.vue` | 前端写死 5 题页面，整文件下线 |

### 2.5 文档（B15）

| 批次 | 类型 | 路径 | 职责 |
|---|---|---|---|
| B15 | M | `README.md` | 表数 17→18、外键/CHECK/索引数按实测、功能描述改「动态出题 + 逐题证据」 |
| B15 | M | `HANDOFF.md` | §0 下一步 S4、§三 表数、§五 补 3 条新坑、§七、§八 已知问题、§十 速查 |

**合计 57 个文件**：N 38（后端 30 / 前端 6 / 数据 2）· M 17（后端 6 / 前端 7 / 数据与文档 4）· D 2。

---

## 3. 数据设计

### 3.1 `ai_interview` 最终定义

```sql
CREATE TABLE `ai_interview` (
  `id` bigint unsigned NOT NULL AUTO_INCREMENT COMMENT '面试ID',
  `user_id` bigint unsigned NOT NULL COMMENT '用户ID',
  `job_id` bigint unsigned NOT NULL COMMENT '职位ID',
  `status` tinyint NOT NULL DEFAULT '0' COMMENT '0待开始 1进行中 2已完成',
  `score` decimal(5,2) DEFAULT NULL COMMENT '总分(0~100)；旧数据为旧口径',
  `tech_score` decimal(5,2) DEFAULT NULL COMMENT '技术准确度(0~100)',
  `structure_score` decimal(5,2) DEFAULT NULL COMMENT '表达结构(0~100)',
  `match_score` decimal(5,2) DEFAULT NULL COMMENT '岗位匹配度(0~100)',
  `resume_text` text COMMENT '学员粘贴的简历原文(≤8000字)',
  `report_json` longtext COMMENT 'v2 报告JSON；非空即新报告',
  `result` text COMMENT '冻结列：仅旧版||拼接答案，S3起不再写入',
  `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `finish_time` datetime DEFAULT NULL COMMENT '报告完成时间',
  PRIMARY KEY (`id`),
  KEY `idx_ai_interview_user` (`user_id`),
  KEY `idx_ai_interview_job` (`job_id`),
  KEY `idx_ai_interview_user_time` (`user_id`,`create_time`),
  CONSTRAINT `fk_ai_interview_job` FOREIGN KEY (`job_id`) REFERENCES `job` (`id`) ON DELETE RESTRICT,
  CONSTRAINT `fk_ai_interview_user` FOREIGN KEY (`user_id`) REFERENCES `user` (`id`) ON DELETE CASCADE,
  CONSTRAINT `chk_ai_interview_score` CHECK (`score` between 0 and 100),
  CONSTRAINT `chk_ai_interview_tech` CHECK (`tech_score` between 0 and 100),
  CONSTRAINT `chk_ai_interview_structure` CHECK (`structure_score` between 0 and 100),
  CONSTRAINT `chk_ai_interview_match` CHECK (`match_score` between 0 and 100),
  CONSTRAINT `chk_ai_interview_status` CHECK (`status` in (0,1,2))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='AI面试表';
```

与现状（`schema.sql:364-379`）的差异只有四处：补 6 列、`status` 注释改成三态、`fk_ai_interview_job` 由 `CASCADE` 改 `RESTRICT`（Q4）、新增 `idx_ai_interview_user_time`。**`result` 列名与类型不改**，避免触碰任何历史数据。

### 3.2 `ai_interview_turn` 完整 DDL（第 18 张表）

```sql
-- ---------------------------------------------------------------------------
-- 15-b. ai_interview_turn 面试轮次表（依赖 ai_interview，级联删除）
--      seq 为本会话内序号，从 1 递增；(interview_id, seq) 唯一，是并发防重的最后一道闸
-- ---------------------------------------------------------------------------
CREATE TABLE `ai_interview_turn` (
  `id` bigint unsigned NOT NULL AUTO_INCREMENT COMMENT '轮次ID',
  `interview_id` bigint unsigned NOT NULL COMMENT '面试ID',
  `seq` int NOT NULL COMMENT '会话内轮次序号，从1递增',
  `topic` varchar(20) NOT NULL COMMENT '主题:self_intro/project/tech/match/ask_back',
  `parent_seq` int DEFAULT NULL COMMENT '追问指向的主问题seq；NULL表示主问题',
  `question` text NOT NULL COMMENT '题干全文',
  `rubric` json DEFAULT NULL COMMENT '考察点[{code,point,weight}]，3~4个，weight合计1.0；ask_back为[]',
  `answer` longtext COMMENT '回答原文；NULL表示未答',
  `answer_chars` int NOT NULL DEFAULT '0' COMMENT '去空白后的字数',
  `answer_time` datetime DEFAULT NULL COMMENT '提交时间',
  `ai_reply` mediumtext COMMENT '仅ask_back：AI依据JD给出的回答',
  `counted` tinyint NOT NULL DEFAULT '1' COMMENT '1参与评分 0不参与(ask_back恒0)',
  `voided` tinyint NOT NULL DEFAULT '0' COMMENT '1被“换一题”作废，不进报告',
  `grade_status` tinyint NOT NULL DEFAULT '0' COMMENT '0未评估 1已评估 2评估失败',
  `grade_json` json DEFAULT NULL COMMENT '逐点判定与三维分',
  `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '出题落库时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_turn_interview_seq` (`interview_id`,`seq`),
  KEY `idx_turn_interview_grade` (`interview_id`,`grade_status`),
  CONSTRAINT `fk_turn_interview` FOREIGN KEY (`interview_id`)
    REFERENCES `ai_interview` (`id`) ON DELETE CASCADE,
  CONSTRAINT `chk_turn_seq` CHECK (`seq` > 0),
  CONSTRAINT `chk_turn_topic` CHECK (`topic` in ('self_intro','project','tech','match','ask_back')),
  CONSTRAINT `chk_turn_counted` CHECK (`counted` in (0,1)),
  CONSTRAINT `chk_turn_voided` CHECK (`voided` in (0,1)),
  CONSTRAINT `chk_turn_grade_status` CHECK (`grade_status` in (0,1,2)),
  CONSTRAINT `chk_turn_answer_chars` CHECK (`answer_chars` >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='AI面试轮次表';
```

三条实现注意：

1. **`rubric`/`grade_json` 声明为 `json`，实体里用 `String` 承接**。MySQL 会对 `json` 列做合法性校验，写入非法 JSON 直接报 `3140 Invalid JSON text`——这正好是我们要的：解析器宁可抛异常降级，也不要让半截 JSON 进库。`AiInterviewTurn` 不要加 `@TableField(typeHandler = JacksonTypeHandler.class)`，避免 MyBatis-Plus 的 handler 把 `null` 写成 `"null"` 字符串。
2. **未答与「答了空」用 `answer IS NULL` 区分，不用 `answer_chars=0`**。`answer_chars` 是展示与门槛用的派生值，默认 0，不代表未答。
3. `ask_back` 轮的 `rubric` 必须是 `[]` 而不是 `NULL`（PRD §5.12）。`NULL` 与 `[]` 在 `JSON_LENGTH()` 下分别是 `NULL` 与 `0`，QA 会用这个区分。

### 3.3 `schema.sql` 的改动位置

| 位置 | 改动 |
|---|---|
| 第 40-56 行 DROP 段 | 在 `DROP TABLE IF EXISTS ai_interview;` **之前**插入 `DROP TABLE IF EXISTS ai_interview_turn;`（子表先删，否则 `down -v` 重建会报 `Cannot drop table referenced by foreign key`） |
| 第 361-379 行 | 按 §3.1 替换 `ai_interview` 建表语句 |
| 第 379 行之后 | 插入 §3.2 的 `ai_interview_turn` 建表语句，编号写 `15-b`（不重排现有 16/17，减少无关 diff） |
| 第 436 行 | 「共 17 张表、25 个外键约束、26 个 CHECK 约束」→ 按实测改成 18 张表、26 外键、35 CHECK（实现时用下方 SQL 复核，不要照抄本文数字） |

表头注释第 5 行「共 15 张业务表」也应同步为 18（这行历史遗留已过时，改「18」时顺手对齐）。

实测 SQL（B01 完成判据之一）：

```sql
SELECT COUNT(*) AS tables FROM information_schema.tables WHERE table_schema = DATABASE();
SELECT COUNT(*) AS fks FROM information_schema.table_constraints
 WHERE table_schema = DATABASE() AND constraint_type = 'FOREIGN KEY';
SELECT COUNT(*) AS checks_ FROM information_schema.table_constraints
 WHERE table_schema = DATABASE() AND constraint_type = 'CHECK';
SELECT COUNT(DISTINCT table_name, index_name) AS idx FROM information_schema.statistics
 WHERE table_schema = DATABASE();
```

### 3.4 增量脚本 `db/migration/s3-interview.sql`

MySQL 8 不支持 `ADD COLUMN IF NOT EXISTS`，全部用 `information_schema` 判存在 + `PREPARE` 执行。整体结构：

```sql
SET NAMES utf8mb4;
-- ① 建表：不存在才建
SET @t := (SELECT COUNT(*) FROM information_schema.tables
            WHERE table_schema = DATABASE() AND table_name = 'ai_interview_turn');
SET @s := IF(@t = 0, 'CREATE TABLE `ai_interview_turn` ( ...见 §3.2... ) ENGINE=InnoDB
                    DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT=''AI面试轮次表''',
                 'DO 0');
PREPARE st FROM @s; EXECUTE st; DEALLOCATE PREPARE st;

-- ② 补 6 列：每列一段，模式相同（字符串里的单引号要写成两个）
SET @c := (SELECT COUNT(*) FROM information_schema.columns
            WHERE table_schema = DATABASE() AND table_name = 'ai_interview'
              AND column_name = 'tech_score');
SET @s := IF(@c = 0, 'ALTER TABLE `ai_interview` ADD COLUMN `tech_score` decimal(5,2)
                      DEFAULT NULL COMMENT ''技术准确度(0~100)'' AFTER `score`', 'DO 0');
PREPARE st FROM @s; EXECUTE st; DEALLOCATE PREPARE st;
-- 同样处理 structure_score / match_score / resume_text / report_json / finish_time

-- ③ 补 CHECK 与索引（先查 information_schema.table_constraints / statistics）
--    新增 chk_ai_interview_tech / _structure / _match
--    新增 idx_ai_interview_user_time (user_id, create_time)

-- ④ 改外键：先看当前 delete_rule，只有 CASCADE 时才动
SET @r := (SELECT delete_rule FROM information_schema.referential_constraints
            WHERE constraint_schema = DATABASE() AND constraint_name = 'fk_ai_interview_job');
SET @s := IF(@r = 'CASCADE', 'ALTER TABLE `ai_interview` DROP FOREIGN KEY `fk_ai_interview_job`', 'DO 0');
-- 执行后用同样模式重建：ADD CONSTRAINT ... ON DELETE RESTRICT
-- 注意：DROP FOREIGN KEY 不会删索引 idx_ai_interview_job，重建时不要重复建同名索引

-- ⑤ 先搬完成态（顺序不能反）
UPDATE `ai_interview`
   SET `status` = 2, `finish_time` = `create_time`
 WHERE `status` = 1 AND `result` IS NOT NULL;

-- ⑥ 再收空壳（从未作答的会话退回待开始）
UPDATE `ai_interview` SET `status` = 0 WHERE `status` = 1 AND `result` IS NULL;

-- ⑦ 校验输出
SELECT `status`, COUNT(*) AS cnt,
       SUM(`result` IS NULL) AS result_null,
       SUM(`report_json` IS NULL) AS report_null
  FROM `ai_interview` GROUP BY `status`;
```

**幂等性来源**：①②③④ 都靠 `IF(存在, 'DO 0')` 跳过；⑤⑥ 第二次执行时 `status=1` 的行已为 0 条，天然空跑。A12 要的就是「第二次执行不报错、数据不变」，因此**禁止**写成无条件的 `ALTER TABLE ADD COLUMN`。

**执行前必须让用户确认的事**：`docker compose down -v` 会连带删掉 `ferry-uploads` 卷（11 个旧 PDF）。迁移脚本可以在不删卷的情况下执行，重建只用于验证 18 张表。PRD 附录 C R3 已写明这条，实现时不要自作主张跑 `down -v`。

---

## 4. 类图

```mermaid
classDiagram
  direction LR

  class InterviewController {
    -InterviewService interviewService
    +create(InterviewCreateDTO, Long) Result~InterviewCreateVO~
    +detail(Long id, Long userId) Result~InterviewDetailVO~
    +question(Long id, InterviewQuestionDTO, HttpServletResponse) SseEmitter
    +answer(Long id, InterviewAnswerDTO, Long userId) Result~InterviewAnswerVO~
    +report(Long id, HttpServletResponse) SseEmitter
    +getReport(Long id, Long userId) Result~InterviewReportVO~
    +my(Integer page, Integer size, Long userId) Result~InterviewListVO~
  }

  class InterviewService {
    <<interface>>
    +create(Long userId, InterviewCreateDTO dto) InterviewCreateVO
    +detail(Long userId, Long id) InterviewDetailVO
    +streamQuestion(Long userId, Long id, InterviewQuestionDTO dto) SseEmitter
    +answer(Long userId, Long id, InterviewAnswerDTO dto) InterviewAnswerVO
    +streamReport(Long userId, Long id) SseEmitter
    +getReport(Long userId, Long id) InterviewReportVO
    +list(Long userId, int page, int size) InterviewListVO
  }

  class InterviewServiceImpl {
    -InterviewStateService state
    -InterviewLockRegistry locks
    -InterviewQuestionGenerator generator
    -InterviewGradingService grading
    -InterviewReportService reports
    -InterviewFallbackBank bank
    -AiInterviewMapper interviewMapper
    -AiInterviewTurnMapper turnMapper
    -JobMapper jobMapper
  }

  class InterviewStateService {
    +loadOwned(Long userId, Long id) AiInterview
    +assertRole(Integer role) void
    +create(Long userId, Long jobId, String resumeText) AiInterview
    +requireStarted(AiInterview) void
    +requireNotFinished(AiInterview) void
    +onFirstTurnSaved(Long interviewId) void
    +finish(Long interviewId, String reportJson, BigDecimal score, BigDecimal tech, BigDecimal structure, BigDecimal match) boolean
    +isLegacy(AiInterview) boolean
  }

  class InterviewQuestionGenerator {
    -InterviewPromptBuilder prompts
    -InterviewModelGateway gateway
    -InterviewFallbackBank bank
    -InterviewJson json
    -InterviewProperties props
    +generate(QuestionContext ctx, Kind kind) QuestionDraft
    +decideFollowup(GradeResult grade, AiInterviewTurn parent, int followupUsed, int totalFollowup) NextAction
  }

  class InterviewPromptBuilder {
    -InterviewProperties props
    +questionPrompt(QuestionContext ctx) String
    +gradingPrompt(AiInterviewTurn turn, String answer, String jd) String
    +askBackPrompt(String question, String jd, String company) String
    -budgetResume(String resumeText) String
    -budgetJd(String jd) String
    -answeredSummary(List~AiInterviewTurn~) String
  }

  class InterviewGradingService {
    -InterviewPromptBuilder prompts
    -InterviewModelGateway gateway
    -InterviewJson json
    -InterviewProperties props
    +grade(AiInterviewTurn turn, String answer, String jd) GradeResult
    +verifyEvidence(String answer, GradeResult raw) GradeResult
    +techOf(List~RubricPoint~, List~Verdict~) BigDecimal
  }

  class InterviewReportService {
    -AiInterviewTurnMapper turnMapper
    -InterviewStateService state
    -InterviewJson json
    +aggregate(List~AiInterviewTurn~) ReportDocument
    +buildAndSave(AiInterview, List~AiInterviewTurn~) ReportDocument
    +legacyOf(AiInterview) InterviewReportVO
  }

  class InterviewFallbackBank {
    -InterviewProperties props
    -ObjectMapper objectMapper
    +afterPropertiesSet() void
    +pick(String topic, long seed, Set~String~ used) QuestionDraft
    +followup(String answerHead, long seed) QuestionDraft
  }

  class InterviewLockRegistry {
    -ConcurrentHashMap~Long, ReentrantLock~ locks
    +tryLock(Long interviewId) boolean
    +unlock(Long interviewId) void
  }

  class InterviewModelGateway {
    -ChatClient chatClient
    -InterviewProperties props
    +callJson(String system, String user, double temperature, int maxTokens, long timeoutMs) String
  }

  class AiInterviewTurn {
    Long id
    Long interviewId
    Integer seq
    String topic
    Integer parentSeq
    String question
    String rubric
    String answer
    Integer answerChars
    LocalDateTime answerTime
    String aiReply
    Integer counted
    Integer voided
    Integer gradeStatus
    String gradeJson
    LocalDateTime createTime
  }

  class AiInterview {
    Long id
    Long userId
    Long jobId
    Integer status
    BigDecimal score
    BigDecimal techScore
    BigDecimal structureScore
    BigDecimal matchScore
    String resumeText
    String reportJson
    String result
    LocalDateTime createTime
    LocalDateTime finishTime
  }

  class RubricPoint {
    String code
    String point
    BigDecimal weight
    +normalize(List~RubricPoint~) List~RubricPoint~
  }

  class QuestionDraft {
    String question
    List~RubricPoint~ points
    boolean fallbackUsed
    boolean followup
    Integer parentSeq
    String followupReason
  }

  class GradeResult {
    List~Verdict~ verdicts
    Dim structure
    Dim match
    BigDecimal tech
    List~String~ missing
    List~String~ advice
  }

  class ReportDocument {
    int version
    Long interviewId
    JobBrief job
    boolean hasResume
    LocalDateTime generatedAt
    String model
    Totals totals
    DimEvidence dimEvidence
    Weights weights
    Counts counts
    String incomplete
    String disclaimer
    List~Item~ items
  }

  InterviewController --> InterviewService
  InterviewServiceImpl ..|> InterviewService
  InterviewServiceImpl --> InterviewStateService
  InterviewServiceImpl --> InterviewLockRegistry
  InterviewServiceImpl --> InterviewQuestionGenerator
  InterviewServiceImpl --> InterviewGradingService
  InterviewServiceImpl --> InterviewReportService
  InterviewServiceImpl --> InterviewFallbackBank
  InterviewQuestionGenerator --> InterviewPromptBuilder
  InterviewQuestionGenerator --> InterviewModelGateway
  InterviewQuestionGenerator --> InterviewFallbackBank
  InterviewGradingService --> InterviewPromptBuilder
  InterviewGradingService --> InterviewModelGateway
  InterviewReportService --> AiInterviewTurn
  InterviewStateService --> AiInterview
  InterviewQuestionGenerator --> QuestionDraft
  InterviewGradingService --> GradeResult
  InterviewReportService --> ReportDocument
  QuestionDraft --> RubricPoint
```

关键约束（写进类注释）：

- `AiInterview.status` **只允许** `InterviewStateService` 写。`InterviewServiceImpl` 与 Controller 都不得拼 `interview.setStatus(...)` + `updateById`。状态写一律走 CAS：`UPDATE ai_interview SET status=#{to} WHERE id=#{id} AND status=#{from}`，返回影响行数判断是否抢到。
- `InterviewQuestionGenerator` 是唯一产出 `QuestionDraft` 的地方；`InterviewController` 不得直接碰 `ChatClient`。
- `InterviewJson` 是唯一做「去围栏 / 截花括号」的地方，避免三处各写一套正则。

---

## 5. 时序图

### 5.1 开始并出第一题

```mermaid
sequenceDiagram
  autonumber
  participant U as 学员浏览器
  participant JD as JobDetail.vue
  participant C as InterviewController
  participant S as InterviewServiceImpl
  participant ST as InterviewStateService
  participant LK as InterviewLockRegistry
  participant GEN as InterviewQuestionGenerator
  participant GW as InterviewModelGateway
  participant LLM as 硅基流动
  participant DB as MySQL

  U->>JD: 点「模拟面试练习」
  JD->>U: 弹「开始前（可跳过）」对话框
  U->>JD: 粘贴简历 / 点「跳过，直接开始」
  JD->>C: POST /api/interview {jobId, resumeText?}
  C->>S: create(userId, dto)
  S->>ST: assertRole(0) / 校验 job 在架
  ST->>DB: SELECT job WHERE id=? AND status=1
  ST->>DB: INSERT ai_interview(status=0, resume_text=?)
  ST-->>S: interviewId
  S-->>C: InterviewCreateVO{interviewId,status:0,...}
  C-->>JD: Result(200)
  JD->>U: router.push('/interview/12')

  Note over U,S: 会话页挂载：GET 详情 → 无 pending → 立刻出第一题
  U->>C: GET /api/interview/12
  C->>S: detail(userId, 12)
  S->>DB: SELECT ai_interview / turns / job
  S-->>C: InterviewDetailVO{status:0, pending:null, turns:[]}
  U->>C: POST /api/interview/12/question {kind:"auto"}  (SSE)
  C->>S: streamQuestion(...)
  S->>ST: requireNotFinished(status=0) / lock.tryLock(12)
  S->>GEN: generate(ctx(topic=self_intro, seq=1), MAIN)
  GEN->>GW: callJson(system, user, temp=0.2, 900, 30000ms)
  GW->>LLM: stream + Reactor timeout(30s) + block(30.8s)
  LLM-->>GW: {"question":"...","points":[3~4]}
  GW-->>GEN: 原始文本
  GEN->>GEN: InterviewJson.parse → 校验点数/权重和/长度
  alt 首次解析失败
    GEN->>GW: 重试 1 次（temp=0.0，追加「只输出JSON」）
    GW->>LLM: 第二次调用
  end
  alt 两次都失败
    GEN->>GEN: InterviewFallbackBank.pick("self_intro", seed, used)
    Note right of GEN: fallbackUsed=true，题与 rubric 都来自题库
  end
  GEN-->>S: QuestionDraft(question, points, fallbackUsed)
  S->>DB: INSERT ai_interview_turn(seq=1, topic=self_intro, rubric=..., counted=1)
  S->>ST: onFirstTurnSaved(12): UPDATE status=0→1 WHERE status=0
  S-->>C: emitter.send("meta", {seq:1,topic,kind:"main",fallbackUsed,...})
  loop 题干按 12 字/30ms 切分
    S-->>C: emitter.send("delta", {text:"请做一个..."})
    C-->>U: event: delta
  end
  S-->>C: emitter.send("done", {seq:1,saved:true,elapsedMs,model})
  S->>LK: unlock(12)
  C-->>U: event: done
  U->>U: 渲染题干，输入框可用
```

### 5.2 提交回答 + 同步评分 + 决定下一动作

```mermaid
sequenceDiagram
  autonumber
  participant U as 学员浏览器
  participant C as InterviewController
  participant S as InterviewServiceImpl
  participant ST as InterviewStateService
  participant GRD as InterviewGradingService
  participant GW as InterviewModelGateway
  participant LLM as 硅基流动
  participant DB as MySQL

  U->>C: POST /api/interview/12/answer {seq:3, answer:"..."}
  C->>S: answer(userId, 12, dto)
  S->>ST: loadOwned + requireNotFinished(status≠2)
  Note over S,DB: 事务 T1（短，≤20ms）：行锁 + 写回答，不含模型调用
  S->>DB: BEGIN; SELECT * FROM ai_interview_turn WHERE interview_id=12 AND seq=3 FOR UPDATE
  alt answer 已非空
    S-->>C: 400「该题已作答，请勿重复提交」
  else voided=1 或 seq 不存在
    S-->>C: 400「该题已作废，请重新出题」
  end
  S->>DB: UPDATE turn SET answer=?, answer_chars=?, answer_time=NOW() WHERE id=?
  S->>DB: UPDATE ai_interview SET status=1 WHERE id=12 AND status=0
  S->>DB: COMMIT
  Note over S,LLM: 事务外：模型调用，绝不持锁/持连接跨模型调用
  S->>GRD: grade(turn, answer, jd)
  GRD->>GW: callJson(评分 prompt, temp=0.0, 500, 10000ms)
  GW->>LLM: timeout(6s).block(6.8s)
  alt 正常返回
    LLM-->>GW: {"verdicts":[...],"structure":{},"match":{},"advice":[...]}
    GW-->>GRD: 原始文本
    GRD->>GRD: 回填 point/weight（按 code 对齐 rubric）
    GRD->>GRD: evidence 子串校验，失败→miss
    GRD-->>S: GradeResult(tech 由权重算出)
    S->>DB: UPDATE turn SET grade_status=1, grade_json=? WHERE id=?
  else 超时 / 解析失败（已重试 1 次）
    GRD-->>S: null
    S->>DB: UPDATE turn SET grade_status=0, grade_json=NULL WHERE id=?
    Note right of S: 写 0（未评估）而不是 2：留给报告阶段补评一次<br/>不阻塞返回；nextAction 只按字数门槛判定
  end
  S->>DB: SELECT * FROM ai_interview_turn WHERE interview_id=12 AND voided=0
  S->>S: decideNextAction(turn, grade, followupUsed, answeredTopics)
  alt 可追问（<80字 或 核心点全miss，且未超配额）
    S-->>C: nextAction="followup", followupReason="too_short"
  else 还有主题位
    S-->>C: nextAction="next"
  else 5 个主题位都答完
    S-->>C: nextAction="finish"
  end
  C-->>U: Result{seq:3,answerChars,nextAction,...}
```

### 5.3 追问

```mermaid
sequenceDiagram
  autonumber
  participant U as 学员浏览器
  participant C as InterviewController
  participant S as InterviewServiceImpl
  participant GEN as InterviewQuestionGenerator
  participant PB as InterviewPromptBuilder
  participant GW as InterviewModelGateway
  participant FB as InterviewFallbackBank
  participant DB as MySQL

  Note over U: 上一轮 answer 返回 nextAction="followup"，页面显示「AI 追问（你刚才的回答较短）」
  U->>C: POST /api/interview/12/question {kind:"auto"} (SSE)
  C->>S: streamQuestion
  S->>DB: SELECT 当前会话未答轮次 → 无
  S->>S: 读最近一条已答轮次（seq=3, topic=tech, parent_seq=null）
  S->>S: 复查配额：followup(topic=tech)=0 < 1 且 total=1 < 3
  S->>GEN: generate(ctx(kind=FOLLOWUP, parentSeq=3, reason=too_short, answer=...))
  GEN->>PB: questionPrompt(ctx)
  PB-->>GEN: system（含：只问一件事 / 指向回答里出现过的具体词 / 不重复原题 / 60~120字）
  GEN->>GW: callJson(..., 900, 30000ms)
  alt 成功
    GW-->>GEN: {"question":"你提到 Redis，能说说缓存穿透怎么处理吗？","points":[3点]}
  else 两次解析失败
    GEN->>FB: followup(回答前12字, seed)
    FB-->>GEN: 模板追问 + 3 个点（fallbackUsed=true）
  end
  S->>DB: INSERT turn(seq=4, topic=tech, parent_seq=3, parent 权重不复制)
  S-->>C: meta{seq:4, kind:"followup", parentSeq:3, followupReason:"too_short", fallbackUsed:false}
  C-->>U: delta* → done
  Note over U: 同一 topic 第二次提交不再追问：decideFollowup 里 followup(topic)≥1 直接 next
```

### 5.4 反问轮（含 `aiReply`）

```mermaid
sequenceDiagram
  autonumber
  participant U as 学员浏览器
  participant C as InterviewController
  participant S as InterviewServiceImpl
  participant GEN as InterviewQuestionGenerator
  participant PB as InterviewPromptBuilder
  participant GW as InterviewModelGateway
  participant DB as MySQL

  Note over U: 前 4 个主题位已答完，nextAction=next → 自动出第 5 题
  U->>C: POST /api/interview/12/question {kind:"auto"} (SSE)
  C->>S: streamQuestion
  S->>S: nextTopic() = ask_back
  S->>GEN: generateAskBack()  → 不调模型
  GEN-->>S: QuestionDraft("你有什么想问这家公司或这个岗位的？", points=[], counted=0)
  S->>DB: INSERT turn(seq=8, topic=ask_back, rubric='[]', counted=0, grade_status=0)
  S-->>C: meta{topic:"ask_back", kind:"main"} → delta → done
  C-->>U: 输入框占位符改为「写下你想问这家公司的问题…」

  U->>C: POST /api/interview/12/answer {seq:8, answer:"团队的技术栈和主要挑战是什么？"}
  C->>S: answer
  S->>DB: T1：行锁 + 写入 answer/answer_chars/answer_time（不评分）
  S->>S: 判定 topic=ask_back → 跳过 InterviewGradingService
  S->>GW: callJson(反问 prompt, temp=0.3, 600, 15000ms)
  alt 成功
    GW-->>S: 一段 150 字以内的回答
    S->>DB: UPDATE turn SET ai_reply=?
  else 失败 / 超时
    S->>DB: UPDATE turn SET ai_reply='这个问题在岗位描述里没有对应的信息，建议在面试中直接问招聘方。'
  end
  S-->>C: Result{seq:8, nextAction:"finish", aiReply:"...", ...}
  C-->>U: 本页展示 aiReply + 「以下内容来自该职位的岗位描述」
  U->>U: 按钮变为「生成报告」
```

### 5.5 断线重进续答

```mermaid
sequenceDiagram
  autonumber
  participant U as 学员浏览器（刷新/换设备）
  participant C as InterviewController
  participant S as InterviewServiceImpl
  participant DB as MySQL

  U->>C: GET /api/interview/12
  C->>S: detail(userId, 12)
  S->>DB: SELECT ai_interview WHERE id=12
  alt userId 不匹配
    S-->>C: 403「无权访问该面试」
  end
  S->>DB: SELECT * FROM ai_interview_turn WHERE interview_id=12 ORDER BY seq
  S->>S: pending = answer IS NULL AND voided=0 中 seq 最大那条
  S-->>C: {status:1, turnCount:3, pending:{seq:4,topic:"tech",question:"…"}, turns:[…], swapRemaining:1}
  C-->>U: Result(200)
  alt pending 非空
    U->>U: 直接渲染题干（不调 /question），弹「你上次停在第 4 题（技术基础），已答 3 题」
  else pending 为空 且 status=0 或 1
    U->>C: POST /api/interview/12/question {kind:"auto"}
    Note over C: 服务端发现无未答轮次 → 正常出下一题
  else status=2
    U->>U: router.replace('/interview/12/report')
  end

  Note over U,C: 多标签页竞态：第二个标签页也调了 /question
  U->>C: POST /api/interview/12/question (SSE)
  C->>S: streamQuestion
  S->>S: lock.tryLock(12) 失败（第一个标签页持有）
  S-->>C: 400「有一道题尚未作答，请先回答」
  C-->>U: JSON（非 event-stream）→ 前端 fetch 抛错 → toast + 重新 GET 详情
```

**`resumed` 的唯一触发点**：锁已空闲、但库里仍存在未答轮次时（例如第一个标签页出题成功后用户没答、第二个标签页又点了一次「开始」）。此时原样返回该题、`resumed=true`、**不新增轮次**。锁被占用时一律 400，不做排队——排队会让用户等 3~6s 再拿到一个 400，体验更差。

### 5.6 结束出报告（含 `total=0` 快速路径）

```mermaid
sequenceDiagram
  autonumber
  participant U as 学员浏览器
  participant RP as InterviewReport.vue
  participant C as InterviewController
  participant S as InterviewServiceImpl
  participant REP as InterviewReportService
  participant GRD as InterviewGradingService
  participant DB as MySQL

  U->>RP: 点「生成报告」→ /interview/12/report
  RP->>C: GET /api/interview/12/report
  alt status≠2
    C-->>RP: 400「面试尚未结束，无法查看报告」
    RP->>C: POST /api/interview/12/report (SSE)
    C->>S: streamReport(userId, 12)
    S->>DB: SELECT turns WHERE interview_id=12 AND voided=0
    alt status=2 且 report_json 非空（并发重复提交）
      S-->>C: meta{cached:true,total:0} → report → done
    else status=0 或 无已答计分轮次
      S-->>C: error{code:"BAD_STATE", message:"还没开始作答，无法生成报告", retryable:false}
    else status=1
      S->>S: 待补评 = grade_status=0 AND counted=1 AND answer NOT NULL AND voided=0
      S-->>C: meta{total:0, cached:false, incomplete:null, estimatedMs:800}
      Note over C: 正常路径（同步评分都成功）只有三个事件
      S->>REP: aggregate(turns)
      REP->>REP: 过滤 counted/voided/answer/grade_status → 加权（§6.11）→ 判 insufficient
      REP-->>S: ReportDocument
      S->>DB: 事务 T2：UPDATE ai_interview SET status=2, score, tech_score, structure_score,
      S->>DB:   match_score, report_json, finish_time WHERE id=12 AND status=1
      alt 影响行数=0（被别人抢先置 2）
        S->>DB: 重新读 report_json，按 cached 返回
      end
      S-->>C: emitter.send("report", ReportDocument)  （单行 JSON，无 rubric 之外的隐藏字段）
      S-->>C: emitter.send("done", {interviewId:12,status:2,cached:false,elapsedMs})
    end
  else status=2
    C-->>RP: {legacy:false, report:{...}}
    RP->>RP: 直接渲染，不发 SSE
  end

  Note over S,DB: 需要补评的分支（grade_status IN (0,2)，2 仍可重试）
  S-->>C: meta{total:2,...}
  loop 每个待补评轮次（report-grade-timeout-ms=15000，比 /answer 的 10s 宽）
    S->>GRD: grade(turn, answer, jd)
    alt 补评成功
      S->>DB: UPDATE turn SET grade_status=1, grade_json=?
    else 仍超时 / 仍不合格（重试 1 次后）
      S->>DB: UPDATE turn SET grade_status=2, grade_json=NULL
      Note right of S: 2 = 本次补评仍失败；needsGrading 仍认 2，下次重试有机会
    end
    S-->>C: progress{done:1,total:2,seq,topic,topicLabel,phase:"grading"}
  end
  S->>S: 有失败轮次也照常写报告，仅标注 incomplete="grade_incomplete"（D1：不得拒绝生成）
```

---

## 6. 接口契约

### 6.1 全局约定

- 前缀 `/api`；成功响应 `Result{code:200,message:"success",data}`（`seb/common/Result.java`）。
- **业务错误一律 `HTTP 200 + body.code`**：`GlobalExceptionHandler.java:11-14` 把 `BusinessException` 转成 `Result.fail(e.getCode(), e.getMessage())`，HTTP 状态码不参与判定。PRD §5.10 表格里写的「HTTP 400/403」在现有工程约定下应读作 `body.code=400/403`；QA 断言必须看 body（详见 §10 风险 R1）。
- 鉴权：`JwtInterceptor`（`auth/JwtInterceptor.java:19-53`）对 `/api/**` 强制 Bearer；`role` 由 Controller 层再校验（`role≠0` → `BusinessException(403, "仅学生可使用模拟面试")`），因为拦截器只硬拦 `/api/admin/`。
- SSE：`produces=text/event-stream`，响应头 `X-Accel-Buffering: no` + `Cache-Control: no-cache`，`SseEmitter` 超时 180s（与 `AssistantController.java:50,64-65,68` 一致）。所有 `data` 都是 JSON。
- 时间格式：沿用 `seb.config.JacksonConfig` 的 `yyyy-MM-dd HH:mm:ss`，接口里一律用 `LocalDateTime`，不要手动 `toString`。

### 6.2 接口一览

| # | 方法 | 路径 | 类型 | 鉴权 | 幂等性 |
|---|---|---|---|---|---|
| 1 | POST | `/api/interview` | JSON | role=0 | 否（每次新建） |
| 2 | GET | `/api/interview/{id}` | JSON | 本人 | 是 |
| 3 | POST | `/api/interview/{id}/question` | SSE | 本人 + role=0 | 部分（`resumed` 兜底） |
| 4 | POST | `/api/interview/{id}/answer` | JSON | 本人 + role=0 | 否（重复提交 400） |
| 5 | POST | `/api/interview/{id}/report` | SSE | 本人 + role=0 | 是（`cached`） |
| 6 | GET | `/api/interview/{id}/report` | JSON | 本人 | 是 |
| 7 | GET | `/api/interview/my` | JSON | role=0 | 是 |

### 6.3 `POST /api/interview`

请求：`{"jobId": 7, "resumeText": "（可选，≤8000 字）"}`

| 校验 | 失败 |
|---|---|
| `jobId` 空 | 400「职位不存在或已下架」 |
| job 不存在或 `status≠1` | 400「职位不存在或已下架」 |
| `resumeText` 去空白后长度 > 8000 | 400「简历文本超过 8000 字，请精简后再提交」 |

响应 `data`：`{"interviewId":12,"status":0,"jobName":"Java 后端开发","companyName":"某某科技","city":"杭州"}`

落库只写 `user_id/job_id/status=0/resume_text/create_time`，**不**写 `score`、不写 `result`。

### 6.4 `GET /api/interview/{id}`

```json
{
  "id": 12, "jobId": 7, "jobName": "Java 后端开发", "companyName": "某某科技",
  "status": 1, "hasResume": true, "resumeChars": 1420, "turnCount": 3,
  "pending": { "seq": 4, "topic": "tech", "topicLabel": "技术基础", "question": "…" },
  "turns": [
    { "seq": 1, "topic": "self_intro", "topicLabel": "自我介绍", "isFollowup": false,
      "question": "…", "answer": "…", "answerChars": 380, "voided": false,
      "aiReply": null, "askedAt": "2026-11-29 20:53:10" }
  ],
  "swapRemaining": 1, "reportReady": true
}
```

硬约束（A6 用递归遍历断言）：

- **任何 status 下 `turns[]` 都不含 `rubric`/`grade`/`verdicts` 字段**；VO 是显式字段类，不是 `Map`，从结构上杜绝了「顺手 put 进去」。
- `status=1` 时响应体任何层级不得出现 `score/techScore/structureScore/matchScore/verdicts/rubric` 这些 key。
- 不返回 `resumeText` 原文（只给 `hasResume`/`resumeChars`），避免每次进页面都把 8000 字回传一遍。
- `turns` 按 `seq` 升序，**只含 `answer != null` 的行**（即已作答的轮次），其中**包含 `voided=1` 的已答行**（带 `voided:true`，前端据此把被换掉的题单列）。未作答的轮次**不进 `turns`**，由 `pending` 单独返回——A7 的「续答时 `turns.length===2`」就是靠这条成立的：2 个已答 + 1 个 pending，而不是 3 条混在一起。
- `turns[].aiReply`：`String | null`，**只有 `topic='ask_back'` 的轮次非空**（该轮学员的提问与 AI 的回答是同一次交互的两半，刷新后必须能一起取回），其余主题位恒为 `null`；未答的 `ask_back` 轮也为 `null`。样例：`{"seq":8,"topic":"ask_back","question":"你有什么想问这家公司或这个岗位的？","answer":"团队的技术栈和主要挑战是什么？","aiReply":"岗位描述里提到后端以 Java 21 + Spring Boot 为主……"}`。
- `pending` = `answer IS NULL AND voided=0` 中 `seq` 最大者；没有则 `null`。
- `turnCount` = `turns.length`，与 `turns` 同口径（`answer != null` 的行数，**含 `voided=1` 的已答行**）。`swapRemaining` = `maxSwap - count(voided=1)`。
- `reportReady` = `status=2 && report_json IS NOT NULL`；legacy 记录为 `false`（它有分数但没有 v2 报告），前端据此走 legacy 分支。

### 6.5 `POST /api/interview/{id}/question`（SSE）

请求：`{"kind":"auto"}` 或 `{"kind":"swap","seq":4}`；`kind` 缺省 `auto`。

前置守卫（**在创建 `SseEmitter` 之前**执行，抛出即返回 JSON，前端 fetch 因 `content-type` 不是 `event-stream` 而抛错）：

| 条件 | 返回 |
|---|---|
| id 不存在 | 400「面试不存在」 |
| `userId` 不匹配 | 403「无权访问该面试」 |
| `status=2` | 400「面试已结束，无法继续作答」 |
| `kind=swap` 且已用满 `max-swap` | 400「换题次数已用完」 |
| `kind=swap` 且 `seq` 不是当前未答轮次 | 400「该题已作答，请勿重复提交」 |
| 锁被占用（另一请求正在出题） | 400「有一道题尚未作答，请先回答」 |

事件表：

| 顺序 | 事件 | data | 说明 |
|---|---|---|---|
| 1 | `meta` | `{seq,topic,topicLabel,kind,parentSeq,followupReason,fallbackUsed,resumed,swapRemaining}` | `kind` ∈ `main`/`followup`；`parentSeq`/`followupReason` 无值时为 `null` |
| 2..n | `delta` | `{"text":"你"}` | 题干切片，12 字/片、间隔 30ms |
| n+1 | `done` | `{seq,saved:true,elapsedMs,model,fallbackUsed,turnCount}` | `saved` 恒为 `true`（落库在推流之前） |
| 异常 | `error` | `{code,message,retryable}` | `code ∈ MODEL_TIMEOUT/MODEL_UNAVAILABLE/PARSE_FAILED/INTERVIEW_FINISHED` |

`resumed=true` 时：`meta.seq` 为已存在未答轮次的 seq，`delta` 推送的是该轮 `question` 原文，`done.saved=true`，**`turnCount` 不变**。

`meta.kind=followup` 时 `followupReason ∈ too_short / all_miss`（与 PRD §5.5 一致）。

### 6.6 `POST /api/interview/{id}/answer`

请求：`{"seq":4,"answer":"…"}`

| 校验（顺序即报错优先级） | 失败 |
|---|---|
| `answer` 空或纯空白 | 400「回答内容为空」 |
| `answer` 码点数 > `max-answer-chars`(3000) | 400「回答超过 3000 字，请精简后再提交」 |
| `status=2` | 400「面试已结束，无法继续作答」 |
| `status=0` 或该会话无任何轮次 | 400「还没有可回答的题目」 |
| `seq` 不存在或不属于本会话 | 400「面试不存在」 |
| 该轮 `answer` 已非空 | 400「该题已作答，请勿重复提交」 |
| 该轮 `voided=1` | 400「该题已作答，请勿重复提交」 |
| `seq` 不是当前待答题（有更大的未答轮次） | 400「有一道题尚未作答，请先回答」 |

响应 `data`：`{"seq":4,"answerChars":380,"nextAction":"followup","followupReason":"too_short","answeredTopics":2,"totalTopics":5,"aiReply":null}`

- `nextAction ∈ followup / next / finish`。
- `aiReply` 只有 `topic=ask_back` 轮非空，其余恒 `null`。
- 响应体不含任何分数（A6 的接口面要求）。

### 6.7 `POST /api/interview/{id}/report`（SSE）

| 顺序 | 事件 | data |
|---|---|---|
| 1 | `meta` | `{total,cached,incomplete,legacy,estimatedMs}` |
| 2..n | `progress` | `{done,total,seq,topic,topicLabel,phase:"grading"}`，**仅 `total>0`** |
| n+1 | `report` | 完整 ReportDocument（新报告）或 `{legacy:true,score,rawResult,createTime}`（旧记录）；`totals` 的算法见 **§6.11** |
| n+2 | `done` | `{interviewId,status:2,cached,elapsedMs}` |
| 异常 | `error` | `{code,message,retryable,graded,total}` |

前置：`status=0` 或「无 `counted=1 AND voided=0 AND answer NOT NULL` 的轮次」→ 400「还没开始作答，无法生成报告」（发生在建流之前，走 JSON）。
`status=2` → `meta{cached:true,total:0,legacy:?}` → `report` → `done`，不调模型，两次总分必须逐位相同（A14）。
**已废弃**：旧设计在 `countedFailed > countedAnswered/3` 时推 `error{GRADE_INCOMPLETE}` 且不写报告。实测（QA D1）在模型变慢时会形成死锁：answer 超时 → 补评也超时 → 写 2 → 守门拒绝 → 之后 `total=0` 无事可补，重打几次都一样，学员白答一场。**现在无论失败比例多高都生成报告**，失败轮次不计入三维分、卡片标注「本题评估未完成」，报告用 `incomplete="grade_incomplete"` 如实说明分数只基于已评题目。

**`grade_status` 三态与「报告阶段补评」的边界**：

| 值 | 语义 | 谁写 | 是否进三维分 |
|---|---|---|---|
| 0 | **未评估**（当场评分超时/解析失败/结构不合格，延后处理） | `POST /answer` 超时路径 | 否（等补评） |
| 1 | 已评估 | `POST /answer` 成功；`POST /report` 补评成功 | 是 |
| 2 | **补评后仍失败**（仍可重试） | 只有 `POST /report` 补评再失败时写 | 否 |

`needsGrading()` 认 `0` 与 `2`：把 2 当终态会让一次模型抖动永久不算分，叠加旧的失败比例守门就是 D1 死锁。补评超时 `report-grade-timeout-ms=15000`（`/answer` 为 `10000`），因为此时不在用户交互路径上。PRD §5.7 原本禁止「重试 grade_status=2」，实施期已按 D1 实测结论变更，见 PRD 顶部「决策变更」一节。

#### 6.7.1 `report` 事件的 ReportDocument 结构

```json
{
  "version": 2, "interviewId": 12,
  "job": { "id": 7, "jobName": "Java 后端开发", "companyName": "某某科技", "city": "杭州" },
  "hasResume": true, "generatedAt": "2026-11-29 21:03:11", "model": "THUDM/GLM-4-9B-0414",
  "totals": { "score": 78.4, "tech": 80.0, "structure": 76.0, "match": 77.6 },
  "dimEvidence": {
    "tech":      { "high": { "seq": 2, "evidence": "用联合索引把 order_id + status 走成了覆盖索引" },
                   "low":  { "seq": 3, "evidence": "我平时主要是写业务代码，这块接触得不多" } },
    "structure": { "high": { "seq": 3, "evidence": "我先说结论，再分三点说明" },
                   "low":  { "seq": 2, "evidence": "嗯……就是那个……大概是这样" } },
    "match":     { "high": { "seq": 4, "evidence": "岗位要求熟悉 JVM 调优，我在项目里做过 GC 日志分析" },
                   "low":  { "seq": 5, "evidence": "我觉得都可以，看公司安排" } }
  },
  "weights": { "tech": 0.5, "structure": 0.25, "match": 0.25 },
  "counts": { "topics": 5, "turns": 6, "graded": 4, "failed": 1, "followups": 1 },
  "incomplete": null,
  "disclaimer": "本报告由 AI 依据你的回答生成，仅用于个人练习，不构成任何招聘结论；招聘方看不到本页内容。",
  "items": [ "…见 §6.11.3 items 口径…" ]
}
```

`dimEvidence` 取数规则（PRD §6.3「每一维都要能指到原话」的落点，与 `totals` **同级**，不在 `totals` 里）：

| 维度 | 单条 evidence 的来源 | high / low 怎么取 |
|---|---|---|
| `tech` | 该轮 `grade_json.verdicts` 中**第一条** `verdict≠miss` 且 `evidence` 非空的条目，取其 `evidence` | 在 `included` 里按该轮 `tech_i` 排序（并列取 `seq` 小者） |
| `structure` | 该轮 `grade_json.structure.evidence` | 在 `included` 里按 `structure.score` 排序 |
| `match` | 该轮 `grade_json.match.evidence` | 在 `included` 里按 `match.score` 排序 |

三条边界：

1. **单样本时 `high` 与 `low` 是同一对象**（同一个 `seq`、同一段 `evidence`），不是 `low:null`。
2. **某维为 `null`（§6.11.4 的 `partial`）时，对应的 `dimEvidence.{dim}` 整体为 `null`**；`dimEvidence` 本身永远是对象，不做整体置空。
3. `tech` 那一维找不到任何「非 miss 且 evidence 非空」的 verdict 时（极端：所有点都 miss），该维 `high`/`low` 都取**该轮第一条非空 evidence**（miss 条目的 `reason` 不算 evidence，此时若全为 null，则 `dimEvidence.tech = null`）。`evidence` 必须已通过 §7.3 的子串校验，报告里不会出现模型编造的引用。

**免责声明渲染约束**：报告页首屏必须原样渲染 `report.disclaimer` 同一串（不改写、不截断、不加前后缀）；JSON 缺失时前端用同一字面量兜底；A 级验收对页面正文与 `report_json.disclaimer` 做逐字比对。

### 6.8 `GET /api/interview/{id}/report`

- `status=2 && report_json IS NOT NULL`：`{"legacy":false,"report":{…§6.7.1 结构，含 dimEvidence…}}`
- `status=2 && report_json IS NULL`：`{"legacy":true,"score":80.0,"rawResult":"…result 原值…","createTime":"2026-01-16 20:00:00"}`（**不解析、不拆分**）
- 其他：400「面试尚未结束，无法查看报告」

### 6.9 `GET /api/interview/my?page=1&size=10`

`size` 上限 50（超出按 50 处理，不报错，避免前端分页器改不动）。

```json
{
  "total": 6, "bestScore": 82.5, "bestJobName": "Java 后端开发",
  "latest": { "id": 13, "jobName": "前端开发工程师", "status": 1,
              "createTime": "2026-11-29 22:10:03", "finishTime": null },
  "items": [
    { "id": 12, "jobId": 7, "jobName": "Java 后端开发", "companyName": "某某科技",
      "status": 2, "totalScore": 82.5, "techScore": 85.0, "structureScore": 78.0, "matchScore": 80.5,
      "turnCount": 8, "createTime": "2026-11-29 20:52:04", "finishTime": "2026-11-29 21:03:11",
      "legacy": false }
  ]
}
```

- `bestScore` = `MAX(score) WHERE user_id=? AND status=2 AND report_json IS NOT NULL`；无记录时 `null`。**legacy 不参与**（Q3）。
- `bestJobName` 与 `bestScore` **同源**：取产生 `bestScore` 的那条 `ai_interview` 的 `job_id`，再查 `job_name`。实现上按 `score DESC, finish_time ASC` 排序取第一条，**不要**用「`MAX(score)` 子查询 + 再按 `job_id` 猜」。两者要么同为 `null`，要么指向同一条记录；`bestScore` 并列时取 `finish_time` 更早的那条（先达到的分数更有说服力）。
- `latest` = 按 `create_time DESC` 的第一条（不限状态），无记录时 `null`；字段 `{id, jobName, status, createTime, finishTime}`，`status` 用来让表头区分「继续练习 / 查看报告」（0/1 与 2 的跳转目标不同）。
- `items` 按 `create_time DESC` 分页；`turnCount` 用一次 `GROUP BY interview_id` 批量查，不允许 N+1。
- 列表项字段名用 `totalScore` 而不是 `score`，是为了让「旧版计分」与「新版总分」在前端一眼区分；`bestScore` 沿用同一命名语境，别名 `bestJobName` 与之成对，前端一行渲染「最高分 82.5 · Java 后端开发」。

### 6.10 越权与错误码汇总

| 场景 | body.code | message |
|---|---|---|
| 他人 interviewId（7 个接口逐个） | 403 | 无权访问该面试 |
| role≠0 | 403 | 仅学生可使用模拟面试 |
| payload 里 `interviewId` 与路径不一致 | 400 | 面试不存在 |

### 6.11 整场聚合公式（QA 复算口径）

这一节是 `InterviewReportService.aggregate(List<AiInterviewTurn>)` 的**唯一权威口径**。实现必须与本文逐字对应；QA 的复算脚本必须能只拿 `ai_interview_turn` 的原始行（`rubric` + `grade_json` + `counted` + `voided` + `parent_seq`）算出 `totals`，不得再调任何接口。

#### 6.11.1 计入集合

```
included = turns.filter(t =>
      t.counted == 1            // ask_back 恒为 0，天然排除
   && t.voided == 0             // 换题作废的排除
   && t.answer != null          // 未答的排除
   && t.gradeStatus == 1        // 只认已评估：0=未评估（可补评）、2=补评后仍失败，都不进
)
```

注意 `grade_status=0` 与 `2` 在这里表现相同（都不计入），区别只在于「还有没有补评机会」：`aggregate` 被调用时，报告阶段已经把 `0` 的轮次补评过一轮，剩下的 `0`（补评也失败但没来得及写 2 的窗口）按未评估处理、不进分母，也不会让报告报错。

命中集合之后，**每个维度各自算分母**——这一步是复算最容易写错的地方：某一轮缺 `structure` 不代表它 `structure=0`，它只是**不进 structure 的分母**。

| 维度 | 单轮取值 `d_i` | 该维度的有效轮次 |
|---|---|---|
| `tech` | 由 `grade_json.verdicts` 与 `rubric` 现算（忽略 `grade_json.tech`） | `rubric` 非空 且 `verdicts` 非空 |
| `structure` | `grade_json.structure.score`（0~100，1 位小数） | 该字段存在（非 null） |
| `match` | `grade_json.match.score`（0~100，1 位小数） | 该字段存在（非 null） |

`tech_i` 的算法（与 §7.3 的 `InterviewGradingService.techOf` 完全一致）：

```
coef(hit)=1.0   coef(partial)=0.5   coef(miss)=0.0
tech_i = round1( 100 × Σ_{p ∈ rubric} ( p.weight × coef( verdict_p ) ) )
```

#### 6.11.2 加权与四舍五入

```
w(t) = (t.parentSeq == null) ? 1.0 : 0.5          // 主问题 1.0，追问 0.5
dim  = round1( Σ_{i ∈ 有效轮次} ( w_i × d_i ) / Σ_{i ∈ 有效轮次} w_i )    // 每个维度独立算
score = round1( 0.5 × tech + 0.25 × structure + 0.25 × match )
```

`round1(x)` = `HALF_UP` 保留 1 位小数（Java 里是 `setScale(1, RoundingMode.HALF_UP)`，**不是** `String.format("%.1f")`——后者在 JDK 里对某些二进制尾数是 HALF_EVEN）。
两次四舍五入的顺序也定死：**先算三个维度并各自 `round1`，再用已舍入的三维算总分并 `round1`**。顺序反了会出现「复算差 0.1」，A14 的两次总分逐位相等会在缓存命中与首次生成之间暴露出来。

#### 6.11.3 逐步算式示例（QA 照此复算，结果必须是 78.4）

场景：一场已完成的面试，共 6 轮（`voided=0`），其中 4 轮计入、1 轮补评后仍失败（`grade_status=2`）、1 轮是 `ask_back`。

| seq | topic | 类型 | w | 计入 | `grade_status` | rubric 权重 | verdicts（按 rubric 顺序逐个写） | `tech_i` | `structure_i` | `match_i` |
|---|---|---|---|---|---|---|---|---|---|---|
| 1 | self_intro | 主 | 1.0 | ✗ 评分失败 | 2 | 0.4/0.3/0.3 | — | — | — | — |
| 2 | project | 主 | 1.0 | ✓ | 1 | 0.40/0.30/0.30 | hit / partial / hit | **85.0** | 74.0 | 76.0 |
| 3 | project | 追问 | 0.5 | ✓ | 1 | 0.40/0.30/0.30 | hit / hit / miss | **70.0** | 78.0 | 79.0 |
| 4 | tech | 主 | 1.0 | ✓ | 1 | 0.30/0.30/0.20/0.20 | hit / hit / hit / miss | **80.0** | 76.0 | 81.0 |
| 5 | match | 主 | 1.0 | ✓ | 1 | 0.35/0.25/0.20/0.20 | hit / hit / hit / miss | **80.0** | 77.0 | 75.0 |
| 6 | ask_back | 主 | — | ✗ `counted=0` | 0 | `[]` | — | — | — | — |

`tech_i` 逐行推导（QA 必须能对上）：

- seq2：`0.40×1 + 0.30×0.5 + 0.30×1 = 0.40+0.15+0.30 = 0.85` → `85.0`
- seq3：`0.40×1 + 0.30×1 + 0.30×0 = 0.70` → `70.0`
- seq4：`0.30×1 + 0.30×1 + 0.20×1 + 0.20×0 = 0.80` → `80.0`
- seq5：`0.35×1 + 0.25×1 + 0.20×1 + 0.20×0 = 0.80` → `80.0`

**Σw = 1.0 + 0.5 + 1.0 + 1.0 = 3.5**

```
tech      = (1.0×85.0 + 0.5×70.0 + 1.0×80.0 + 1.0×80.0) / 3.5
          = (85.0 + 35.0 + 80.0 + 80.0) / 3.5
          = 280.0 / 3.5 = 80.0000 → round1 = 80.0

structure = (1.0×74.0 + 0.5×78.0 + 1.0×76.0 + 1.0×77.0) / 3.5
          = (74.0 + 39.0 + 76.0 + 77.0) / 3.5
          = 266.0 / 3.5 = 76.0000 → round1 = 76.0

match     = (1.0×76.0 + 0.5×79.0 + 1.0×81.0 + 1.0×75.0) / 3.5
          = (76.0 + 39.5 + 81.0 + 75.0) / 3.5
          = 271.5 / 3.5 = 77.5714… → round1 = 77.6        ← 这一行演示了 HALF_UP 的进位

score     = 0.5×80.0 + 0.25×76.0 + 0.25×77.6
          = 40.00 + 19.00 + 19.40 = 78.40 → round1 = 78.4   ✅
```

写库值：`score=78.40`、`tech_score=80.00`、`structure_score=76.00`、`match_score=77.60`（`decimal(5,2)` 存两位，值本身只有 1 位有效小数）。

同场对应的 `counts`：

| 字段 | 值 | 精确口径 |
|---|---|---|
| `counts.topics` | 5 | 固定为主题位总数（`InterviewTopic` 枚举值个数，含 `ask_back`），**不随作答数变化**；未答完也输出 5 |
| `counts.turns` | 6 | `voided=0 AND answer IS NOT NULL` 的行数，**等于 `items.length`**，与 §6.4 `turnCount` 同口径；含 `ask_back`、含评分失败轮，但**不含未答的 pending**。示例里 6 轮均已作答，故为 6 |
| `counts.followups` | 1 | `voided=0 AND parent_seq IS NOT NULL` |
| `counts.graded` | 4 | `counted=1 AND voided=0 AND answer IS NOT NULL AND grade_status=1`；**含追问**，不含 `ask_back`，不含评分失败 |
| `counts.failed` | 1 | `counted=1 AND voided=0 AND answer IS NOT NULL AND grade_status=2`；**`2` 只由报告阶段补评写入**（`/answer` 超时写 0），所以这里数的是「补评后仍失败」；**不含 `voided=1`**，也不含未答（未答既不算 graded 也不算 failed） |

`items[]` 的口径同样收紧一次（避免把 pending 渲染成空卡片）：`items = turns.filter(t => t.voided == 0 && t.answer != null)`，按 `seq` 升序，含 `ask_back`（`counted=false`、`verdicts=[]`、`scores=null`）。

#### 6.11.4 不足与缺维的判定（两个独立条件，顺序不能换）

```
① 先判 insufficient（样本量不够，什么都不算）
   distinctAnsweredScoredTopics =
        distinct(t.topic) over turns where
            t.counted == 1 AND t.voided == 0 AND t.answer != null AND t.topic != 'ask_back'
            // 关键：这里【不】看 grade_status —— 评分失败的轮次也算一个主题位
   if (distinctAnsweredScoredTopics < 3 || included.size() == 0):
        totals.score = totals.tech = totals.structure = totals.match = null
        incomplete = "insufficient"        // 注意：不抛错、不阻止写 report_json
   否则进入 ②

② 再判 partial（某一维一个有效样本都没有）
   for d in [tech, structure, match]:
        if (该维有效轮次数 == 0) totals[d] = null
   if (任一维为 null):
        totals.score = null
        incomplete = "partial"
   否则 incomplete = null
```

三条硬规则：

1. **`insufficient` 与 `partial` 互斥，`insufficient` 优先**。`<3` 个主题位时不去算任何维度，三维全 `null`，页面只显示「练习量不足，先完成 3 个主题位」，不显示三个空进度条。
2. **缺维绝不按 0 分算**。「模型这一维没给」与「这一维得了 0 分」是两件事；按 0 算会让一次模型抖动把总分拉低 20 分，而用户完全无法解释。所以缺维 → 该维 `null` → 总分 `null` → `incomplete="partial"`，页面显示「本题维度缺失，成绩不完整」并给「重新生成」入口（幂等：只补 `grade_status=0` 的轮次，重复点不会重评已成功的）。
3. `distinctAnsweredScoredTopics` **不看 `grade_status`**——它衡量的是「答过几个主题位」这个样本量，不是「评成功几个」。所以上例里 `self_intro` 虽然评分失败，它仍然计入位次：`{self_intro, project, tech, match} = 4 ≥ 3`，不进 `insufficient`。
   实操提醒（QA 第一次就是这么判错的）：只剩 `self_intro(评分失败) + project + tech` 三行时，`distinct=3`，**结果仍是 `partial` 而不是 `insufficient`**；要造 `insufficient` 必须把计分主题位删到 **2 个**，或让 `included` 变成空集。

---

## 7. 提示词设计

三段提示词都在 `InterviewPromptBuilder` 里；所有模型调用统一走 `InterviewModelGateway.callJson()`：`temperature`、`maxTokens`、`timeoutMs` 由调用方传入，内部 `Flux.timeout(d).block(d+800ms)`，超时/异常返回 `null` 并打 WARN（不打完整 prompt，避免日志里出现简历原文）。

**模型选型（出题与评分都用 `THUDM/GLM-4-9B-0414`）**：本项目原先对话用 `Qwen/Qwen2.5-7B-Instruct`，但面试需要**严格 JSON + 逐字证据**，试过 `Qwen3-8B` 后放弃——它默认开思考模式，单次 40s 才返回（撞死 `answer-timeout-ms`），而 Spring AI 1.0 的 `OpenAiChatOptions` **没有 `extraBody` 字段**，`enable_thinking:false` 传不进去，等于没法关。`GLM-4-9B-0414` 实测出题 4.7s、评分 4.4s / 3.2s，JSON 结构与 evidence 都稳定，且不需要任何非标准参数。注意它只作用于 `ferry.ai.interview.*`，`ferry.ai.chat-model` 仍留给助教链路，避免动到 A18 的基线。

### 7.1 上下文预算（先定预算，再谈提示词）

| 片段 | 上限（字符） | 配置项 | 裁剪方式 |
|---|---|---|---|
| 岗位元信息 | ~200 | 无 | 固定，不裁 |
| JD 正文 | 3000 | `max-jd-chars` | 头 2400 + 「……（中间省略）……」 + 尾 600 |
| 简历文本 | 2000 | `max-resume-prompt-chars` | 头 1400 + 「……」 + 尾 600（尾部常含教育/联系方式） |
| 已答轮次摘要 | 600 | `history-turns=3` × `history-answer-chars=200` | 取最近 3 个已答主问题，每条 `第N题（主题）：前200字` |
| 本轮任务 | ~200 | 无 | 固定 |
| **合计** | **≤7000** | `max-prompt-chars` | 超了按「已完成轮次 → 简历尾 → JD 尾」的顺序继续丢 |

`resume_text` 入库上限 8000 字（`max-resume-chars`），提示词里只用 2000，是为了**控制首字延迟**：7B 每多 1000 字输入，首字大约多 0.3~0.5s。8000 字全塞进去，出题会从 3s 掉到 6s，A15 直接破。

### 7.2 出题 + rubric（一次调用同源产出）

```
你是「渡口 Ferry」的模拟面试官，正在面试一位应聘【{jobName}】岗位的候选人。
岗位信息：{city} / {education} / {experience} / {jobCategory}

【岗位描述】
{jd ≤3000字}

【候选人简历（节选）】
{resume ≤2000字}          ← 没有简历时这一整段换成「（候选人未提供简历，请按岗位要求提问）」

【已完成的轮次】
{最近3条摘要}              ← 没有则整段省略

【本轮任务】
这是第 {seq} 题，考察主题：{topicLabel}。{topicInstruction}

【输出】
只输出一个 JSON 对象，不要 markdown 代码块，不要任何解释文字，不要前后缀：
{"question":"题干","points":[{"code":"lower_snake","point":"可判定的考察点","weight":0.35}]}

【硬约束】
1. points 必须 3 或 4 个，weight 之和必须等于 1.0（建议 0.4/0.3/0.3）。
2. question 60~200 字，只问一个问题；不要出现"以下""上面""第几点"这类指代；不要一次列多个子问题。
3. point 写成"能说出…/能给出…/能比较…/能举出…"这种可以被回答命中的句子，8~30 字；
   禁止使用"了解/熟悉/掌握/具备良好的"这类无法判定的词。
4. code 用 lower_snake_case，不超过 24 字符，同一题内不重复。
5. 不要给出答案，不要给出评分说明。
```

`topicInstruction` 按主题位不同（这是「题对得上岗位」的具体落点）：

| topic | 指令 |
|---|---|
| `self_intro` | 让候选人做自我介绍，要求结合与本岗位最相关的经历，不要问泛泛的"介绍一下自己" |
| `project` | 从简历里挑一个最相关的项目追问细节；简历为空时按 JD 里的核心技术栈假设一个典型项目场景 |
| `tech` | 从 JD 要求的技术里挑一个，问原理或排障，不要问八股定义的背诵 |
| `match` | 结合 JD 的职责与城市/经验要求，问候选人为什么匹配、哪些经历能迁移 |
| `ask_back` | 固定题干，不走模型 |

**为什么这样写能压住 7B 的漂移**：

1. **只让它做一件事**。7B 的失败模式是「顺手多写点」——多写解释、多写示例、多包一层 ` ```json `。所以输出契约压到「一个对象、两个字段、无前后缀」，并把 `points` 的结构写成示例而不是描述（示例比规则更省 token，也更难误解）。
2. **把不可判定的形容词换成可判定的动词**。`point` 写成「能给出至少两种缓存穿透的防护手段」，模型在评分时才有东西可对；写成「熟悉 Redis」，评分阶段只能靠感觉，A4 的证据校验就永远过不了。
3. **主题指令把「岗位相关性」变成硬约束**。A1 要求 10 道题里 ≥8 道含岗位词；只写「针对该岗位提问」模型会退化成通用题，写成「从 JD 要求的技术里挑一个」+ 把 JD 原文放进上下文，命中率才上得去。
4. **温度 0.2**。出题需要一点多样性（同一岗位两次练习不该一模一样），但不要 0.7；`0.2` 在实测里既不会复读也不会跑题。评分则用 `0.0`，同一个回答两次打分必须一样（A14 的隐含前提）。

### 7.3 评分（逐点核验）

```
你是面试评分员。只依据候选人这段回答做判断，不得使用回答以外的信息，也不得猜测他没说过的内容。

【题目】
{question}

【考察点】
1. [{code}] {point}（权重 {weight}）
...

【候选人回答】
"""
{answer ≤3000字}
"""

【输出】
只输出一个 JSON 对象，不要代码块，不要解释：
{"verdicts":[{"code":"同上表","verdict":"hit|partial|miss","evidence":"逐字摘自回答的片段或null","reason":"≤20字"}],
 "structure":{"score":0,"evidence":"..."},
 "match":{"score":0,"evidence":"..."},
 "advice":["下次回答时先说…再补…"]}

【判定标准】
- **verdicts 必须恰好覆盖上面每一个考察点，一个不多、一个不少**（`code` 与上表一一对应，顺序不限）。
- hit：明确说到了这个点，能指到具体句子；
- partial：方向对但缺关键要素（比如只说了一种防护手段，而点是"至少两种"）；
- miss：没提到，或说错了。**拿不准就判 miss**。
- evidence 必须从回答里**逐字复制**，5~30 字，不得改写、不得拼接两处不相邻的话；
  找不到能支撑的原文就填 `null`，同时 verdict 必须是 miss。
- structure：看"结论先行 / 分点表达 / 收束"三条，0~100，evidence 引用体现结构的原句。
- match：看是否用上了 JD 里的词、是否落到这个岗位的真实场景，0~100，evidence 同上。
- advice **只给 1 条，≤30 字**，写"下次回答时先说…再补…"，不要写"加强练习/多准备"。
- **不要输出 missing 字段**：哪些点没命中由服务端从 rubric 与 verdicts 推导，模型不许自己总结。
```

**回填机制（关键）**：模型只回 `code`，不回 `point`/`weight`，也不回 `missing`。`InterviewGradingService.verifyEvidence()` 用 `code` 去 rubric 里查，把 `point`/`weight` 填回去：

```
for each rubricPoint p:
    v = model.verdicts.firstWhere(code == p.code)   // 结构校验已保证能全部找到
    if v.verdict != miss:
        if v.evidence == null || evidence.length not in [5,30] || !answer.contains(evidence):
            v.verdict = miss; v.evidence = null      // A4：伪造证据自动降级
    tech += p.weight * coef(v.verdict)               // hit=1 partial=0.5 miss=0
missing = rubric.where(p => verdictOf(p) == miss).map(p => p.point)   // 服务端推导，模型不参与
tech = round1(tech * 100)
```

**结构校验**（`verdicts` 与 rubric 的 `code` 集合必须相等）：多出一个未知 `code`、或少任何一个考察点，都视为**输出不合格**，与解析失败走同一条重试路径——不做「缺的补 miss、多的丢掉」的宽容处理，否则模型少判定一个点会被静默记成 miss，直接压低分数且无从发现。

这样做有三个好处：① 模型没有机会篡改权重（权重和恒为 1.00，A2 稳定）；② 模型把 `point` 改写几个字也不会导致对齐失败；③ `tech` 完全由判定结果算出，可复算、可审计，Q1 里「7B 单点打分波动大」的问题被结构性消掉了——分数只取决于命中了几个点，不取决于它想给几分。

**失败路径**：解析失败或 `verdicts` 集合不匹配 → 用 `temp=0.0` 重试 1 次（追加一句「上次输出无法解析，这次只输出 JSON，不要代码块」）→ 仍失败 → **`grade_status=0`（未评估，延后到报告阶段补评）**，`grade_json=NULL`。此处**不写 2**——2 的语义是「补评后仍失败」，写在这里会让报告阶段失去重试机会（详见 §6.7）。`POST /answer` 不因此失败，`nextAction` 只按字数门槛判定。

### 7.4 反问轮回答

```
你是【{companyName}】的面试官。候选人问了你一个问题，请依据岗位描述回答。

【岗位描述】
{jd ≤3000字}

【候选人的问题】
{answer}

【规则】
1. 只能使用岗位描述里出现的信息。描述里没写的（团队规模、薪资、加班、融资、汇报线），
   直接说「这一点岗位描述里没有写，建议在面试中直接问招聘方」，不要用行业常识补充。
2. 150 字以内，用中文，语气平实，不要客套。
3. 不要反问候选人，不要给建议，只回答这个问题。
```

温度 0.3、`maxTokens=600`、超时 15s。失败时的固定兜底文案：`这个问题在岗位描述里没有对应的信息，建议在面试中直接问招聘方。`——写进 `ai_reply`，报告卡片照常展示，流程不中断。

### 7.5 追问

与 §7.2 同一个方法，只换 `topicInstruction` 与追加一段：

```
【这是对上一题的追问】
上一题：{parentQuestion}
候选人的回答：{answer 全文，≤3000字}
追问原因：{too_short: 回答少于80字 / all_miss: 核心考察点未答到}

要求：
- 只问一件事，必须指向回答里出现过的具体词（技术名、项目名、数字），不要问"还有其他吗"这种空问题；
- 不要重复上一题；
- 60~120 字；
- 仍然要给出 3~4 个考察点，围绕这次追问想确认的内容。
```

追问 rubric **重新生成**而不是复用主问题（取舍 4），因为 A2 要求排除 `ask_back` 后每题都是 3~4 点。

---

## 8. 配置项清单

全部走 `InterviewProperties`（`@ConfigurationProperties("ferry.ai.interview")` + `@Validated`），`application.properties` 里给默认值（与 PRD §5.11 一致，新增项标注「本文新增」）。

| 键 | 默认 | 作用 |
|---|---|---|
| `grade-model` | `THUDM/GLM-4-9B-0414` | 评分模型；与 `chat-model` 解耦，换模型不动出题（选型依据见 §7 开头） |
| `chat-model` | `THUDM/GLM-4-9B-0414` | 出题 / 追问 / 反问模型（新增）。**注意**：不再引用 `${ferry.ai.chat-model}`（那个值还被助教链路用着，改它会连带改掉 A18 的基线） |
| `max-answer-chars` | `3000` | 单题回答上限，超出 400 |
| `max-resume-chars` | `8000` | 简历粘贴上限，超出 400 |
| `max-followup-per-topic` | `1` | 每主题位追问上限 |
| `max-followup-total` | `3` | 整场追问总上限（与上一条同时生效，先到即停） |
| `max-swap` | `1` | 整场换题上限 |
| `answer-timeout-ms` | `30000` | 出题/追问单次模型调用超时，超时切备用题 |
| `grade-timeout-ms` | `10000` | 单题核验超时；超时置 **`grade_status=0`（未评估，延后补评）**，不写 2。GLM 好答案实测 ~5.9s，6s 是贴线设计，模型波动时会大量超时 |
| `report-grade-timeout-ms` | `15000` | 报告阶段补评单轮的超时（比 10s 宽）；补评仍失败才写 `grade_status=2`，且 2 仍可重试 |
| `askback-timeout-ms` | `15000` | 反问回答生成超时（新增） |
| `min-answer-chars` | `80` | 「回答太短」判定门槛 |
| `fallback-questions` | `file:./config/interview-fallback-questions.json` | 备用题库；docker 内由 compose 覆盖成 `file:/app/config/...` |
| `max-jd-chars` | `3000` | JD 进提示词的上限（新增） |
| `max-resume-prompt-chars` | `2000` | 简历进提示词的上限（新增） |
| `history-turns` | `3` | 已答轮次摘要条数（新增） |
| `history-answer-chars` | `200` | 每条摘要的答案截断（新增） |
| `max-prompt-chars` | `7000` | 提示词总预算，超了继续裁（新增） |
| `max-question-chars` | `300` | 出题结果题干长度上限，超出视为不合格（新增） |
| `question-temperature` | `0.2` | 出题/追问温度（新增） |
| `grade-temperature` | `0.0` | 评分温度（新增） |
| `question-max-tokens` | `900` | 出题输出上限（新增） |
| `grade-max-tokens` | `500` | 评分输出上限（新增）。verdicts 只回 code/verdict/evidence/reason，**不输出 `missing`**，500 足够；给大了模型会开始写长篇点评 |
| `stream-chunk-chars` | `12` | 打字机每片字数（新增） |
| `stream-chunk-interval-ms` | `30` | 打字机片间隔（新增） |
| `max-turns` | `10` | 单会话硬上限（5 主 + 3 追问 + 2 余量），超出 400，防死循环（新增） |

`application.properties` 落位：接在 `ferry.ai.job-sync-cron`（`:115`）之后新起一段注释块，写法与现有 `ferry.ai.*` 一致。`fallback-questions` 用占位符便于 compose 覆盖：

```properties
# 备用题库：与 job-category-keywords.json 同一套只读挂载范式（docker 内是 /app/config）
ferry.ai.interview.fallback-questions=${FERRY_AI_INTERVIEW_FALLBACK:file:./config/interview-fallback-questions.json}
```

docker 无需改 compose：`./config:/app/config:ro`（`docker-compose.yml:145`）已经覆盖，后端 `WORKDIR=/app` 时相对路径 `./config/...` 直接命中。

### 8.1 备用题库结构（示例：3 个主题位各 2 题）

```json
{
  "version": 1,
  "comment": [
    "备用题库：模型两次输出都解析失败时使用，保证面试一定开得了场（P0-12 / A13）。",
    "四个 key 必须齐全（ask_back 不走模型，不需要题库），每个 key ≥2 题，每题 3~4 个考察点、权重和 1.0。",
    "启动时校验：缺 key / 点数越界 / 权重和不在 [0.99,1.01] → 启动失败并打印具体位置。"
  ],
  "topics": {
    "self_intro": [
      {
        "question": "请用两分钟做一个自我介绍，重点讲和这个岗位最相关的一段经历。",
        "points": [
          { "code": "edu_bg", "point": "能说清专业、毕业时间与求职方向", "weight": 0.3 },
          { "code": "skill_match", "point": "能举出与岗位要求对应的两项具体技能", "weight": 0.4 },
          { "code": "motivation", "point": "能说明为什么投这个岗位而不是泛泛投递", "weight": 0.3 }
        ]
      },
      {
        "question": "用三句话介绍你自己：你是谁、你最擅长什么、你为什么适合这个岗位。",
        "points": [
          { "code": "who", "point": "能给出身份与当前阶段的明确说明", "weight": 0.3 },
          { "code": "strength", "point": "能举出一个可验证的强项并带例子", "weight": 0.4 },
          { "code": "fit", "point": "能把强项与岗位要求对上", "weight": 0.3 }
        ]
      }
    ],
    "project": [
      {
        "question": "挑一个你参与度最高的项目，说说你负责的那部分是怎么设计和落地的。",
        "points": [
          { "code": "role", "point": "能说清自己在项目中的具体职责边界", "weight": 0.3 },
          { "code": "design", "point": "能讲出一个关键技术选型及其取舍理由", "weight": 0.4 },
          { "code": "result", "point": "能给出可量化的结果或上线后的反馈", "weight": 0.3 }
        ]
      },
      {
        "question": "项目里遇到最难的一个问题是什么？你是怎么定位并解决的？",
        "points": [
          { "code": "symptom", "point": "能描述清楚故障现象与影响范围", "weight": 0.3 },
          { "code": "diagnose", "point": "能说出至少一种定位手段（日志/抓包/复现）", "weight": 0.4 },
          { "code": "fix", "point": "能说明修复方案与之后的预防措施", "weight": 0.3 }
        ]
      }
    ],
    "tech": [
      {
        "question": "说说你项目里数据库索引是怎么设计的，有没有遇到过索引失效？",
        "points": [
          { "code": "design", "point": "能说明联合索引的字段顺序依据", "weight": 0.35 },
          { "code": "invalid", "point": "能举出至少两种索引失效的场景", "weight": 0.35 },
          { "code": "explain", "point": "能说出用 EXPLAIN 验证的方法", "weight": 0.3 }
        ]
      },
      {
        "question": "如果接口响应突然从 100ms 涨到 2s，你会按什么顺序排查？",
        "points": [
          { "code": "observe", "point": "能先看监控与日志定位到具体环节", "weight": 0.3 },
          { "code": "layers", "point": "能按 网关/应用/缓存/数据库 分层排除", "weight": 0.4 },
          { "code": "verify", "point": "能给出验证手段（压测/慢查询/火焰图）", "weight": 0.3 }
        ]
      }
    ],
    "match": [
      {
        "question": "这个岗位要求 {jobCategory} 相关经验，你觉得你哪段经历最能迁移过来？",
        "points": [
          { "code": "jd_word", "point": "能引用岗位要求里的具体职责或技术词", "weight": 0.4 },
          { "code": "evidence", "point": "能举出一段对应得上的真实经历", "weight": 0.35 },
          { "code": "gap", "point": "能诚实说明差距并给出补齐计划", "weight": 0.25 }
        ]
      },
      {
        "question": "如果入职，你前三个月打算怎么上手？",
        "points": [
          { "code": "first_week", "point": "能说出第一周的信息获取方式", "weight": 0.3 },
          { "code": "milestone", "point": "能给出可交付的阶段目标", "weight": 0.4 },
          { "code": "ask", "point": "能说明需要什么支持与如何求助", "weight": 0.3 }
        ]
      }
    ]
  },
  "followupTemplates": [
    {
      "question": "你刚才提到「%s」，能具体说说你当时是怎么做的、结果怎么样吗？",
      "points": [
        { "code": "detail", "point": "能补充具体做法而不是重复结论", "weight": 0.4 },
        { "code": "result", "point": "能给出结果或数据", "weight": 0.35 },
        { "code": "reflect", "point": "能说明当时的取舍或复盘", "weight": 0.25 }
      ]
    },
    {
      "question": "关于「%s」这部分，如果重来一次你会怎么改？",
      "points": [
        { "code": "problem", "point": "能指出原方案的具体问题", "weight": 0.4 },
        { "code": "alternative", "point": "能给出替代方案并说理由", "weight": 0.35 },
        { "code": "tradeoff", "point": "能比较两种方案的代价", "weight": 0.25 }
      ]
    }
  ]
}
```

**选题规则（`InterviewFallbackBank.pick`）**：`index = (interviewId * 31 + seq) % list.size()`，若该题干已在本场用过（与 `turns[].question` 全等比较）则 `index+1` 顺延，最多试 `size` 次。这样同场不会重复、不同场又不会永远同一题。`%s` 由「上一轮回答的前 12 个字」替换；回答不足 12 字时取全部。

**启动校验**（`@PostConstruct`，失败直接抛 `IllegalStateException`）：`topics` 必含 `self_intro/project/tech/match` 四个 key 且各 ≥2 题；每题 `points.size()` ∈ [3,4]；`Σweight` ∈ [0.99,1.01]。宁可启动失败，也不要上线后 A13 静默失效——这是一个「兜底本身失效」的典型场景，必须响亮地失败。

---

## 9. 任务列表

> 组织方式：**Wave（阶段）× Batch（提交）**。每个 Batch ≤6 个文件、以可编译/可启动为界；Wave 之间是硬依赖，Wave 内可并行。
> 与团队任务的对应：B01~B14 属于任务 #3（实现），B15 与任务 #4（QA）共用（文档同步 + 全量验收）。共 **15 个批次 / 57 个文件**。

### 9.1 Wave 总览

```mermaid
flowchart TD
  B01["B01 数据基座<br/>DDL + 迁移 + 题库 + 配置"]
  B02["B02 领域骨架<br/>实体系 Mapper 枚举 配置类"]
  B03["B03 模型接入<br/>ChatClient 网关 提示词"]
  B04["B04 出题与降级"]
  B05["B05 评分"]
  B06["B06 报告聚合 + 状态机 + 锁"]
  B07["B07 DTO/VO 一批"]
  B08["B08 DTO/VO 二批"]
  B09["B09 Service 组装"]
  B10["B10 Controller + 删旧接口"]
  B11["B11 前端 API/路由/文案"]
  B12["B12 会话页 + 入口对话框"]
  B13["B13 报告页 + 列表页"]
  B14["B14 前端减法"]
  B15["B15 文档同步 + 全量验收"]

  B01 --> B02 --> B03 --> B04 --> B05 --> B06
  B04 --> B07
  B05 --> B07
  B06 --> B08
  B07 --> B09
  B08 --> B09
  B09 --> B10 --> B11
  B11 --> B12 --> B13 --> B14
  B14 --> B15
  B06 --> B09
```

### 9.2 逐批任务

| Wave | Batch | 文件（≤6） | 完成判据 | 并行前置 |
|---|---|---|---|---|
| W0 | **B01 数据与配置基座** | `schema.sql`(M)、`db/migration/s3-interview.sql`(N)、`data.sql`(M)、`config/interview-fallback-questions.json`(N)、`application.properties`(M) | ① `docker compose down -v && up -d` 后 §3.3 四条 SQL 返回 18/26/35/实测索引数；② 迁移脚本在 17 表库上连跑两次不报错，第二次 `ROW_COUNT()=0`；③ 迁移后 `COUNT(status=1)=0`、`COUNT(status=2 AND report_json IS NULL)=A+B`、`COUNT(status=0)=D+C`；④ 应用能启动（题库 JSON 校验通过） | 无 |
| W1 | **B02 领域骨架** | `entity/AiInterview.java`(M)、`entity/AiInterviewTurn.java`(N)、`mapper/AiInterviewMapper.java`(M)、`mapper/AiInterviewTurnMapper.java`(N)、`InterviewProperties.java`(N)、`InterviewTopic.java`(N) | `mvn -q compile` 通过；`InterviewProperties` 能注入 §8 全部键（启动后 `/actuator` 不需要，用日志打印一次即可）；`InterviewTopic` 的 `labelOf` 与 PRD 文案逐字一致 | B01 |
| W2 | **B03 模型接入与提示词** | `InterviewChatClientConfig`(N)、`InterviewModelGateway`(N)、`InterviewJson`(N)、`RubricPoint`(N)、`QuestionDraft`(N)、`InterviewPromptBuilder`(N) | ① 单测/临时 main 方法：给定 `"```json\n{...}\n```"` 能解析成功；给 `"好的，这是题目：{...}"` 也能解析；给 `"{ 半截"` 返回 null；② `RubricPoint.normalize([0.3,0.3,0.3])` 结果为 `[0.34,0.33,0.33]`，和恒为 1.00（BigDecimal 两位） | B02 |
| W2 | **B04 出题与降级** | `InterviewFallbackBank`(N)、`InterviewQuestionGenerator`(N)、`GradeResult`(N) | ① 把 `SILICONFLOW_API_KEY` 置空启动，`generate()` 返回 `fallbackUsed=true` 且 rubric 3~4 点、权重和 1.00；② 同一 `interviewId` 连续取 5 次不出现重复题干；③ 日志里能区分 `PARSE_FAILED`（重试过）与 `MODEL_UNAVAILABLE` | B03 |
| W3 | **B05 评分** | `InterviewGradingService`(N)、`ReportDocument`(N) | ① 构造一个 RUBRIC + 一个回答（含 2 段原文），`grade()` 的 `tech` 与手工按权重算出的值一致；② 把 evidence 改成回答里没有的句子 → verdict 自动降为 `miss`、`tech` 下降；③ 超时路径（把 `grade-timeout-ms` 调成 1）返回 null 且不抛异常，落库为 `grade_status=0`（不是 2）；④ 报告阶段对 `grade_status=0` 补评成功置 1、失败才置 2 | B04 |
| W3 | **B06 报告聚合 + 状态机 + 锁** | `InterviewReportService`(N)、`InterviewStateService`(N)、`InterviewLockRegistry`(N) | ① 单元验证 §6.11 公式：4 个计分轮次（1 主 + 1 追问 + 2 主，另有 1 轮评分失败、1 轮 ask_back）→ `score=78.4`、`tech=80.0`/`structure=76.0`/`match=77.6`，与 §6.11.3 表格逐格相等；② 2 个主题位 → `totals` 四个字段全 null、`incomplete="insufficient"`；③ 三个计入轮次都缺 `structure` → `totals.structure=null`、`totals.score=null`、`incomplete="partial"`；④ `finish()` 在 `status=2` 时返回 false 且不改分；⑤ `tryLock` 第二次返回 false，`unlock` 后可再取 | B05 |
| W4 | **B07 DTO/VO（一）** | `InterviewCreateDTO`、`InterviewQuestionDTO`、`InterviewAnswerDTO`、`InterviewCreateVO`、`InterviewDetailVO`、`InterviewAnswerVO`（全 N） | 编译通过；`InterviewDetailVO` 的 `TurnVO` 字段清单里**没有** `rubric/gradeJson/score` 三个词（`grep` 断言） | B04、B05 |
| W4 | **B08 DTO/VO（二）** | `InterviewListVO`、`InterviewReportVO`（N） | `InterviewListVO.Item` 含 `totalScore/techScore/structureScore/matchScore/legacy`；`InterviewReportVO` 能同时表达 `{legacy:false,report}` 与 legacy 三字段（用 `@JsonInclude(NON_NULL)`） | B06 |
| W5 | **B09 Service 组装** | `InterviewService`(N)、`InterviewServiceImpl`(N) | 编译通过；`streamQuestion` 的守卫顺序与 §6.5 表逐条对应；答案接口在 `grade` 返回 null 时仍返回 200 并落到 `nextAction` | B07、B08 |
| W5 | **B10 Controller + 删旧接口** | `InterviewController`(N)、`SseWriter`(N)、`JobController`(M)、`JobService`(M)、`JobServiceImpl`(M)、`AiInterviewSubmitDTO`(D) | ① `curl` 7 个接口有响应（未登录 401 body.code）；② 旧三个接口 404；③ `GET /api/job/my/applications` 的 JSON 里 `grep -c interview` = 0；④ `mvn -q compile` 无未使用 import 警告（`AiInterview`/`AiInterviewMapper` 引用已清） | B09 |
| W6 | **B11 前端 API/路由/文案** | `api/interview.js`(N)、`utils/sse.js`(N)、`api/job.js`(M)、`router/index.js`(M)、`utils/status.js`(M) | ① `npm run build` 通过；② `/interview/my` 优先于 `/interview/:id` 匹配（`router.resolve('/interview/my').name` 指向列表页）；③ 旧路径 `/job/interview/3` 重定向到 `/interview/3` | B10 |
| W6 | **B12 会话页 + 入口对话框** | `InterviewSession.vue`(N)、`InterviewStartDialog.vue`(N)、`JobDetail.vue`(M) | ① 岗位详情点按钮弹窗、计数器 `/8000`、超长禁用「开始面试」；② 进入会话页自动出第一题、`meta` 先到（先看到主题标签再看到文字）；③ 刷新后停在原题、题干一字不差 | B11 |
| W6 | **B13 报告页 + 列表页** | `InterviewReport.vue`(N)、`InterviewList.vue`(N) | ① 正常路径：进报告页无进度条、1s 内出分数；② legacy 记录显示「本次是旧版记录」+ 等宽原文；③ 列表「最高分」排除 legacy | B11 |
| W6 | **B14 前端减法** | `JobApplicants.vue`(M)、`MyApplications.vue`(M)、`Profile.vue`(M)、`Interview.vue`(D) | ① `grep -rn "interview" frontend/src/views/job/JobApplicants.vue MyApplications.vue` 无命中；② 投递页统计卡恰好 3 张；③ 个人中心出现「我的面试」且可点进列表 | B13 |
| W7 | **B15 文档同步 + 全量验收** | `README.md`(M)、`HANDOFF.md`(M) | ① 文档里的表数/外键/CHECK/索引数与 §3.3 SQL 实测逐项相同；② HANDOFF §0「下一步」= S4；③ A11/A12/A18 三条跑通（迁移并集断言、脚本幂等、`scripts/eval_assistant.py` 全绿） | B14 |

### 9.3 实现顺序上的两个硬提醒

1. **B01 必须在 B02 之前落地**，否则实体的 `@TableName("ai_interview_turn")` 一跑就 1146。先用「17 表老库 + 迁移脚本」验证增量路径（A12），再用「空库 + schema.sql」验证重建路径（A16），**两条路都要走**——只验一条是这类改造最常见的翻车点。
2. **B10 删旧接口与 B14 删旧页面必须在同一天完成**。中间态（后端删了、前端还在调）会让 `JobDetail.vue:56` 直接 404 白屏。如果必须分段提交，B10 之后再补一次「临时 410 提示」是允许的，但不建议——15 个批次已经足够细。

---

## 10. 风险与默认决策

> 以下是 PRD 未覆盖、但施工必须定死的点。每条都给默认值，不留「待定」。

| # | 冲突 / 空白 | 默认决策 | 影响面 |
|---|---|---|---|
| **R1** | PRD §5.10 写「HTTP 400/403」，但 `GlobalExceptionHandler.java:11-14` 统一返回 **HTTP 200 + body.code**，前端 `request.js:13-20` 也只认 body.code | **按现有工程约定走 body.code**。QA 的 A8/A10 断言改成「body.code=400/403 且 message 逐字相等」，不要断言 HTTP 状态码。改 HTTP 状态码会打断 196 条 pytest 与前端拦截器 | A8、A10 的判定方式；PRD 表格需在验收时按此理解 |
| **R2** | PRD 未定义 `POST /report` 遇到 legacy 记录（`status=2` 且 `report_json IS NULL`）返回什么 | `meta{cached:true,total:0,legacy:true}` + `report` 事件携带 `{legacy:true,score,rawResult,createTime}` + `done`。**不生成新报告、不改 `score`** | 老记录点「查看报告」不会 500；A11 的 `rawResult` 逐字节断言 |
| **R3** | 报告 item 需要「我的回答可展开全文」，但 §6.2 的 JSON 只有 `answerSummary`；把 3000 字 × 8 条塞进报告会让单条 SSE `data` 到 70KB+ | **报告 JSON 只放 `answerSummary`（120 字）**；报告页额外调一次 `GET /api/interview/{id}` 拿 `turns[].answer`，按 `seq` 合并。报告体积稳定在 20KB 内 | 报告页多一次请求（<200ms）；`status=2` 时 §5.4 已规定返回全部轮次，契约不需要扩 |
| **R4** | 种子数据 `data.sql:435-441` 有 2 条 `status=2` 且 `result` 为 JSON，全新环境里它们天然就是 legacy | **fresh env 也接受 3 条 legacy**：列表里 `legacy=true`、`bestScore` 不统计、报告页走「旧版记录」。不加任何「种子迁移补丁」去伪造轮次 | A16 的表数断言不受影响；列表页首屏可能只有 legacy 记录，UI 必须有空态文案 |
| **R5** | 并发防护依赖 JVM 内锁，多副本部署会失效 | `InterviewLockRegistry` 只保证单实例；`uk_turn_interview_seq` 是 DB 层最后一道闸。docker-compose 当前是 1 个 backend 副本，够用。**写进 HANDOFF 已知问题**：多副本前需换 Redis 锁（`SET NX PX`） | 未来水平扩容；当前无影响 |
| **R6** | `resumed` 与「并发出题返回 400」看似矛盾 | 按「锁是否被占用」区分：**锁被占 → 400；锁空闲但有未答轮次 → `resumed`**。同一条规则写进 Controller 注释与 QA 用例 | A8 的并发断言只测「锁被占」分支；A7 的刷新分支不触发 `resumed`（前端不会调） |
| **R7** | 7B 对「能给出一条优化后的 SQL」这类点仍会误判（把"讲思路"当"给了 SQL"） | 不改权重、不改阈值；改 `point` 的**表述**：把考察点写成回答里会出现的名词短语（「能给出改写后的 SQL 语句」而不是「具备 SQL 优化能力」）。若 A3 区分度不达标，先调提示词再考虑换 `grade-model` | A3、A4；P1-4 的黄金集评测是改 prompt 的前置 |
| **R8** | `ask_back` 轮模型失败时报告卡片会不会空 | 写固定兜底文案（§7.4 末段），`ai_reply` 非空；`counted=0`、`grade_status=0` 不变 | A13 的「走完 5 个主题位」不因反问失败中断 |
| **R9** | `resume_text` 8000 字用 `text`（64KB）够不够 | 够：8000 个中文 × 3 字节 ≈ 24KB。**不加** `MEDIUMTEXT`；若未来放宽到 2 万字再改列类型 | 无 |
| **R10** | 学员在 `POST /question` 推流过程中关页面 | 轮次已在推流前落库；重进 `GET` 就是 `pending`，符合 A7。不做「中断回滚」——回滚会让「看了一半的题」消失 | A7；`done.saved` 恒 true |
| **R11** | 旧路由 `/job/interview/:id` 的书签/外部链接会 404 | 在 `router/index.js` 加 `{path:'/job/interview/:id', redirect: to => `/interview/${to.params.id}`}`，不加任何提示页 | 无（旧页已删，重定向是唯一合理落点） |
| **R12** | `GET /api/interview/my` 会 N+1 查 job 与 turnCount | job 用 `jobMapper.selectBatchIds` 一次捞；turnCount 用 `SELECT interview_id, COUNT(*) ... GROUP BY` 一次捞。**禁止**在循环里 `selectCount` | A9 的性能下限（列表 10 条 ≤300ms） |
| **R13** | HANDOFF 第三节写「24 外键 / 26 CHECK / 43+ 索引」，`schema.sql:436` 写「25 外键 / 26 CHECK」，两处已经不一致 | **两处都不采信**，B15 用 §3.3 的 SQL 实测后同时改；本文不写死索引数 | A16；文档同步 |
| **R14** | `max-turns=10` 与「5 主 + 3 追问 = 8」的关系 | 10 是硬上限（含换题产生的 2 条作废物），正常路径上限仍是 8 张卡片（PRD §6.3）。超 10 直接 400「本场轮次已达上限，请生成报告」 | 防死循环；不影响正常路径 |
| **R15** | 部分题目评估失败 | 不再返回 `GRADE_INCOMPLETE` 拒绝生成；报告照常落库，`incomplete="grade_incomplete"`，报告页显示「有 N 道题评估未完成，分数仅基于已评题目」，失败卡片显示「本题评估未完成」。理由见 D1：模型抖动不能让学员白答一场 | A15 的失败分支；PRD §5.7 已在实施期变更 |

### 10.1 实现时最容易翻车的三处（留给工程师的加粗提示）

1. **事务边界跨了模型调用**。`POST /answer` 的「写回答」和「写评分」必须拆成两个事务，中间那次 6s 的模型调用绝不能包在事务里——MySQL 连接池默认 10 个，7 个人同时答题就会把池占满，表现是「第 8 个人一直转圈、日志里全是 `HikariPool timeout`」。
2. **`rubric` 写库前不做校验**。`json` 列会拒绝非法 JSON，但**接受** `[{"code":null}]` 这种结构合法、语义垃圾的内容。`RubricPoint.normalize` 必须在 `INSERT` 之前跑，权重和不是 1.00 的题一旦落库，报告的分母就永久错了，且没有任何报错。
3. **`meta` 与首个 `delta` 之间不能有阻塞**。如果实现成「先发 meta，再同步调模型」，Nginx 会因为没有数据流动而超时断连（`proxy_read_timeout`）；正确顺序是「先调模型取到完整结果（这一步页面看到的是骨架屏），再连续发 meta + delta」。这也是为什么 §5.1 的时序图里 `meta` 出现在模型返回之后——**meta 的语义是"题目已就绪"，不是"我开始调模型了"**。

---

## 附录：与现有代码的交互点索引

| 交互点 | 位置 | 处理方式 |
|---|---|---|
| SSE 建流 / 超时 / 取消 | `ai/controller/AssistantController.java:50,64-65,68,92-136` | 同语义复制到 `SseWriter`，**不改原文件** |
| `send()` 失败不抛异常 | `AssistantController.java:147-155` | 照抄（客户端断开是常态） |
| 历史预算裁剪（从最旧丢） | `ai/service/impl/AssistantServiceImpl.java:329-351` | 思路复用到 `InterviewPromptBuilder.answeredSummary`，但预算更小（600 字） |
| `Flux.timeout` 用法 | `AssistantServiceImpl.java:139,222` | 出题/评分/反问都用，超时值分别 30s/6s/15s |
| 旧创建接口 | `controller/JobController.java:49-52` → `JobServiceImpl.java:104-114` | 删除，逻辑搬到 `InterviewStateService.create`（新增 `resume_text`） |
| 旧提交接口（`||` 拼接计分） | `JobController.java:54-58` → `JobServiceImpl.java:116-138` | 删除；`||` 逻辑不进新代码 |
| 旧报告读取接口 | `JobController.java:60-63` → `JobServiceImpl.java:140-146` | 删除，由 `GET /api/interview/{id}/report` 取代 |
| 企业端面试列 | `JobServiceImpl.java:237-247`、`JobApplicants.vue:54,69-75` | 两处同时删 |
| 投递页面试字段 | `JobServiceImpl.java:275-285`、`MyApplications.vue:22-24,97-105` | 两处同时删，统计卡回 3 张 |
| `ai_interview` 旧 DDL | `schema.sql:364-379` | 整段替换（§3.1） |
| DROP 顺序 | `schema.sql:40-56` | 在 `DROP ai_interview` 前插入 `DROP ai_interview_turn` |
| 种子注释 | `data.sql:430` | 改成「0待开始 1进行中 2已完成」 |
| 状态文案 | `utils/status.js:10` | 改为三态 + tone |
| 前端面试 API | `api/job.js:7-9` | 三行删除，迁到 `api/interview.js` |
| 路由 | `router/index.js:18` | 换成三条新路由 + 一条 redirect |
| 岗位详情入口 | `JobDetail.vue:53-58,80` | 换按钮文案 + 打开对话框 |
| 统一响应体 | `common/Result.java:13-19`、`GlobalExceptionHandler.java:11-14` | 直接复用，不改 |
| 鉴权上下文 | `auth/UserContext.java:7-10`、`JwtInterceptor.java:19-53` | 直接复用；role 检查放 Controller |
| 自动填充 `create_time` | `config/MyMetaObjectHandler.java:12-15` | 实体加 `@TableField(fill = INSERT)` 即可，与现状一致 |
| 包扫描 | `SmartEduBackendApplication.java:18-19`（`scanBasePackages="seb"`、`@MapperScan("seb.mapper")`） | 新包 `seb.interview` 自动被扫；**新 Mapper 必须放 `seb.mapper`**，不能放 `seb.interview.mapper` |
| config 只读挂载 | `docker-compose.yml:145`、`application.properties:110-112` | 备用题库沿用同一范式，compose 不用改 |
