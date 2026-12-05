# 渡口 Ferry

> 课程是岸，岗位是岸。中间那一段水，得有船。

一个把「学」和「做」接起来的学习与求职平台：学员在这里买课、学习、写简历、投岗位；讲师与企业在这里上架内容、发布职位；平台管理员负责上下架审核。

项目最初是一个课程作业，现在正在被重构成一个可以公开阅读、可以一键跑起来的工程项目。重构过程记录在 [路线图](#路线图) 里，每一步都有可验证的产出。

[![CI](https://github.com/Derrick-Amor/ferry/actions/workflows/ci.yml/badge.svg)](https://github.com/Derrick-Amor/ferry/actions/workflows/ci.yml)

**仓库**：[github.com/Derrick-Amor/ferry](https://github.com/Derrick-Amor/ferry) ｜
**工程交接与踩坑记录**：[HANDOFF.md](./HANDOFF.md)（23 条踩坑，接手前值得先看一眼）

**如果只看三处**：

1. [同一个入口，两种问答范式](#同一个入口两种问答范式)——为什么岗位咨询必须带引用、学习答疑不能带
2. [`scripts/eval_assistant.py`](./scripts/eval_assistant.py)——25 条黄金集、四项指标，都可以自己跑一遍
3. [路线图](#路线图)——每一阶段都有可验证的产出，不是功能清单

---

## 技术栈

| 层次 | 技术选型 |
|---|---|
| 后端 | Java 21、Spring Boot 3.3.4、Spring MVC 三层架构、MyBatis-Plus 3.5.8 |
| 前端 | Vue 3.4（`<script setup>`）、Vite 5、Pinia、Vue Router 4、Axios |
| 数据库 | MySQL 8.0，18 张表、35 个 CHECK 约束；结构与种子数据由 Flyway 管理（`V1__ferry_schema` 基线 + `V2__add_job_publisher` 增量） |
| 鉴权 | JWT + 后端拦截器 + 前端路由守卫，三角色 RBAC（学员 / 讲师·企业 / 管理员） |
| 构建 | Maven（含 wrapper）、npm |
| 测试 | JUnit 5（79 条单测）、pytest（221 条接口用例，CI 每次推送都跑） |
| 质量实践 | 慢 SQL 诊断、Redis 列表缓存、并发压测对比（结论：瓶颈在数据库与 CPU，虚拟线程反而慢 10%，故未启用） |
| 部署 | Docker Compose（4 容器：mysql / redis / backend / frontend） |
| AI | Spring AI 1.0 + 硅基流动：bge-m3 向量、bge-reranker-v2-m3 重排、Qwen2.5-7B 生成 |

---

## 快速开始

### 前置条件

- **推荐路径**：Docker Desktop，`docker compose up -d` 一条命令起完整环境
- **本机路径**：JDK 21、Maven 3.9+、Node 18+、MySQL 8.0+

### 1. 建库

数据库结构由 **Flyway** 管理（`backend/src/main/resources/db/migration/V1__ferry_schema.sql`），
建表与种子数据都在后端启动时执行。**不要再手工导入 SQL**——
原来 README 里那两条 `mysql < schema.sql` 已经随着迁移改造删掉了。

> 2026-12-05 起迁移链重新收敛为 **一条基线** `V1__ferry_schema`（原 V1~V5 的演进：结构 → 演示数据 →
> 知识库 → 修正 `is_free` → 锁定口令，已合并进同一次执行）。此后只许追加增量，
> `V2__add_job_publisher` 就是第一条。**不许再改基线**——Flyway 按文件全文算校验和，
> 改一个字节就会让所有已有库 `Validate failed: checksum mismatch`。

走 Docker 的话这一步不用管，`docker compose up -d` 会建好空库再交给 Flyway。

本机跑只需要建一个空库：

```bash
mysql -uroot -p -e "CREATE DATABASE ferry CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;"
```

> 首启会多花几秒执行 `V1__ferry_schema`。想从零重来就删库重建，**不要重跑 `V1`**：
> 它没有 `DROP TABLE`，在已有库上执行会直接报「表已存在」。

### 2. 配置环境变量

```bash
cp .env.example .env
```

编辑 `.env`，至少填入 `DB_PASSWORD`。数据库口令、JWT 密钥都不写在代码里。

**Linux / macOS / Git Bash**

```bash
set -a && source .env && set +a
```

**Windows PowerShell**

```powershell
Get-Content .env | ForEach-Object {
  if ($_ -match '^\s*([^#][^=]+)=(.*)$') {
    [Environment]::SetEnvironmentVariable($matches[1].Trim(), $matches[2].Trim(), 'Process')
  }
}
```

### 3. 启动后端

```bash
cd backend
mvn spring-boot:run
```

服务监听 `http://localhost:8080`。

### 4. 启动前端

```bash
cd frontend
npm install
npm run dev
```

打开 `http://localhost:5173`，`/api` 与 `/uploads` 已由 Vite 代理到后端。

---

### 5. 方式二：Docker Compose（一条命令）

上面的 1~4 步是「方式一：本地手动启动」。如果你只是想把项目跑起来看效果，
不想在本机装 JDK 21 / Maven / Node / MySQL，用方式二即可：

```bash
# 1) 准备环境变量：Docker 模式需要填 MYSQL_PASSWORD 与 MYSQL_ROOT_PASSWORD
#    （DB_PASSWORD 是「方式一」连宿主机 MySQL 用的，Docker 模式不读）
#    JWT_SECRET 可先用示例值
cp .env.example .env

# 2) 一条命令启动（首次要构建镜像，耗时较长）
docker compose up -d --build

# 3) 访问前端
#    http://localhost:8088
```

几点说明：

- **MySQL 容器只负责把空库建出来**，建表与灌数全部交给 backend 启动时的 Flyway，
  约需 **20-30 秒**。等 `docker compose ps` 里 `ferry-mysql` 变成 `healthy`、
  `ferry-backend` 也变成 `healthy` 之后再访问前端，否则可能出现空列表。
- 前端映射到宿主机 **8088**（不是 8080，避开花式冲突）；
  后端 8080 与 MySQL 3306 **都不对外暴露**，API 由 Nginx 把 `/api`、`/uploads`
  反代到容器内的 `backend:8080`。
- 容器与网络/数据卷都带 `ferry-` 前缀（`ferry-mysql`、`ferry-backend`、
  `ferry-frontend`、`ferry-net`、`ferry-mysql-data`），不会和你机器上
  其他项目（cpcc、tlias、vote_db 等）冲突。
- 改了 Java / Vue 代码后执行 `docker compose up -d --build` 重新构建；
  依赖层有缓存，只改业务代码时通常十几秒完成。
- 停止：`docker compose down`；**连数据一起清空**（下次启动由 Flyway 依次执行
  `db/migration/V1__ferry_schema.sql`，自动重建 18 张表并灌入种子数据）：`docker compose down -v`。
- **清空后不用再手工补数据**：`JobKnowledgeSyncJob` 挂在 `ApplicationReadyEvent` 上，
  容器 healthy 后会自动同步岗位文档并重建分块与向量。实测 `down -v` 重建后约 30 秒即达到
  **87 文档 / 265 分块 / 265 向量**。手工接口 `POST /api/admin/knowledge/rebuild`
  与 `sync-jobs` 只在需要**强制重建**时用（改了分块策略、或往库里直接灌了文档）。

### 国内网络环境的两处配置

如果构建卡住，通常是这两个网络问题，与代码无关：

**① 拉镜像报 `auth.docker.io ... Bad Gateway`**

在 Docker Desktop → Settings → Docker Engine 的 JSON 里加入：

```json
{
  "registry-mirrors": [
    "https://docker.m.daocloud.io",
    "https://docker.1ms.run",
    "https://docker.xuanyuan.me"
  ]
}
```

点 **Apply & restart**。

**② Maven 依赖下载报 `403 Forbidden`**

仓库已内置处理：`backend/settings.xml` 把 Maven Central 指向阿里云公共仓库，
构建时由 Dockerfile 复制为 `/root/.m2/settings.xml`。
如果你的网络访问阿里云反而更慢，改该文件里的 `<url>` 即可。

## 测试账号

所有账号口令统一为 `123456`（仅用于本地演示，正式环境请通过接口重置）。

| 用户名 | 角色 | 说明 |
|---|---|---|
| `admin` | 管理员 | 上下架审核、用户/课程/职位/订单管理 |
| `teacher01` / `teacher02` | 讲师 | 上架课程、查看学员 |
| `company01` | 企业 | 发布职位、查看投递 |
| `student01` ~ `student04` | 学员 | 购课、学习、投递、模拟面试 |

---

## 目录结构

```
ferry/
├── backend/                      Spring Boot 后端
│   ├── src/main/java/seb/
│   │   ├── controller/ service/  基础业务：课程、交易、简历、审核（11 个 controller）
│   │   ├── ai/                   智能助教与岗位问答：向量检索、重排、问题分流、SSE
│   │   ├── interview/            模拟面试：动态出题、逐点评分、报告
│   │   ├── mapper/ entity/ dto/  数据访问、实体与传输对象
│   │   ├── auth/                 JWT 工具与三角色拦截器
│   │   ├── common/               统一响应、异常、分页、列表缓存
│   │   └── config/               数据源、MyBatis-Plus、向量库等配置
│   └── src/main/resources/db/migration/   Flyway：V1 基线 + V2 增量
├── frontend/                     Vue 3 前端（33 个页面 + 11 个通用组件）
├── config/                       岗位方向词表、地区词表（只读挂载，改词只重启不重建）
├── test/                         221 条接口用例（UI 自动化与压测脚本已于 2026-12-05 移除）
├── docs/                         需求、设计、数据库、S3/S4 设计稿
└── .env.example                  环境变量清单
```

---

## 功能概览

| 模块 | 已实现 | 说明 |
|---|---|---|
| 用户与鉴权 | ✅ | 注册、登录、找回密码、三角色隔离 |
| 课程 | ✅ | 浏览、筛选、详情、章节、学习进度 |
| 交易 | ✅ | 购物车、下单、订单查询 |
| 简历与投递 | ✅ | 简历维护、职位投递、投递状态跟踪 |
| 上下架审核 | ✅ | 讲师/企业提交申请，管理员审核；课程与职位**都可申请下架**，下架需审核后才生效 |
| 讲师工作台 | ✅ | 「我发布的课程」按四态展示（待审核 / 已上架 / 已下架 / 已驳回），可申请下架；职位侧同页看投递 |
| 后台管理 | ✅ | 用户、课程、职位、订单管理 |
| 模拟面试（练习） | ✅ | 依据目标岗位动态出题、逐题作答、会追问；结束才给带原文证据的三维报告。**分数只给学员自己看，招聘方看不到** |
| 学习答疑（生成式） | ✅ | 不检索、不拒答，讲清楚 + 给例子；**支持多轮追问**，会话在页面间保留 |
| 岗位咨询（RAG） | ✅ | 只依据系统里在架的职位记录回答，带引用可跳岗位详情；没有就说没有 |

> 关于「模拟面试」：早期版本叫「AI 面试」，其实只有前端固定题目、后端按答题数计分，没有模型参与。S3 已改造成练习工具：题目由岗位描述与简历要点动态生成，每个考察点在出题时就定好，评分时逐点核验并引用回答原句，答完才出报告。它是**练习与自评**，不是招聘评价，也不参与投递流程；报告里的分数招聘方看不到。

---

## 路线图

| 阶段 | 内容 | 状态 |
|---|---|---|
| S0 止血 | monorepo 重组、可重建的 DDL 与种子数据、密钥外置、隐私清洗 | ✅ 完成 |
| S1 工程地基 | 升级 Java 21、Service 接口化、补事务、Docker Compose、密码脱敏 | ✅ 完成 |
| S2 智能助教 | 知识库建模、文档分块、向量检索、双范式问答（生成式 + RAG）、引用溯源、Python 评测 | ✅ 完成 |
| S3 模拟面试 | 练习工具：动态出题、多轮追问、rubric 逐点核验 + 原文证据报告、练习与投递解耦 | ✅ 完成（端到端复测 23/23） |
| S4 质量与性能 | JUnit 单测（79 条）、慢 SQL 诊断、Redis 列表缓存、并发压测对比 | ✅ 完成（压测结论：瓶颈在数据库与 CPU，虚拟线程反而慢 10%，未启用） |
| S5 展示 | README 精修、GitHub Actions CI | ✅ 完成（CI 三作业全绿：单测 79 / 前端构建 / 接口 221） |
| 交付前审计 | 登录态串号、投递事务与并发计数、分页上限、检索降级、企业端下架入口、死代码清理 | ✅ 完成（2026-12-04，详见 HANDOFF §7） |
| 缺陷修复与测试扩充 | 下架申请越权、重复投递、收藏不校验目标；面试用例迁移、业务逻辑覆盖 196→221 | ✅ 完成（2026-12-06，详见 HANDOFF §7.16） |
| 收尾 | 接口层 VO 化、出题锁换 Redis、岗位同步补偿、接口用例进 CI、功能补齐与全站巡检 | ✅ 完成（2026-12-01） |

### 同一个入口，两种问答范式

助手不是「什么问题都去检索」。**问什么就该用什么方式回答**：

| | 学习答疑 | 岗位咨询 |
|---|---|---|
| 范式 | 生成式对话 | RAG（检索 + 重排） |
| 依据 | 模型自身的知识，课程只作背景提示 | 仅系统里的在架职位记录 |
| 没有依据时 | 讲不了就说不确定，**不拒答** | 明说「系统里暂时没有符合条件的岗位」 |
| 引用 | 无（生成式回答硬配引用只会变成假溯源） | 有，`[1]` 可点开原文、可跳岗位详情 |
| 上下文 | 最近 10 轮 / 1.2 万字符预算，会话按场景留在 sessionStorage | 最近 10 轮，用于追问消解指代 |

这不是两种口味，是两种事实约束：讲清楚「多态是什么」需要的是解释力，
而回答「杭州有哪些后端岗」需要的是准确——薪资少写 5k、城市写错就是误导。

**岗位咨询的链路**（`scope=job`）：

```
提问
 ├─ 解析硬条件：城市 / 岗位方向 / 经验 / 是否实习（规则解析，不是模型猜）
 ├─ 向量召回（bge-m3）+ 回 MySQL 补标题与归属
 ├─ 结构化过滤：不符合硬条件的候选直接剔除
 │    └─ 过滤后为空 → 拒答「系统里暂时没有符合条件的岗位。」
 ├─ 重排到 4 条（bge-reranker-v2-m3），同一岗位只保留分最高的那块
 └─ 带着编号资料流式生成，先推引用再推正文
```

第 3 步是这套东西里最要紧的一步。实测「杭州 后端开发 岗位」这句问法，
重排模型会给杭州的运维岗打 **0.815** 的高分——它觉得「都在杭州、都算技术岗，挺相关」，
但用户问的是后端，运维岗就是不符合。城市、方向这类是**精确条件**，
必须先做结构化过滤，再让向量负责排序。

引用不是模型「说」出来的，而是检索结果本身：SSE 的第一个事件就是 `citations`，
模型再怎么编也改不了它。

![岗位咨询：回答里的引用标号与展开后的岗位原文](docs/images/assistant-citations.png)

上图点开的是第一条引用的原文——公司、岗位、城市、薪资、学历、经验、方向都来自
`job` 表里那条记录，末尾可以直接跳到岗位详情页。

岗位方向词表放在 `config/job-category-keywords.json`，**改词只需要
`docker compose restart backend`，不用重建镜像**；在架岗位每天凌晨自动同步一次
（内容没变就是空跑，不会白烧 embedding）。

评测脚本 `scripts/eval_assistant.py` 用 25 条黄金集跑四项指标：
岗位命中 **10/10**、库外不编造 **5/5**、追问回应 **4/4**、答疑可用 **6/6**。
其中一条追问是「锚定」用例：把上一轮引用的岗位带上去，断言引用必须落在那几条里，
用来证明上下文收敛真的生效，而不是碰巧答对。

值得注意的是：命中样本最低分 0.014、库外样本最高分 0.020，两段区间完全重叠——
**光靠相关度阈值根本分不开该不该答**。所以阈值已经不当闸门用了：条件命中就答；
库里没有对口的也照样回应，但必须先说「没有完全符合的」，再列出最接近的记录并
说明差在哪个条件上；记录里没写的字段（公积金、团队规模、远程办公）直接说没写，
不许用行业常识补。**「不乱猜」靠的是提示词与引用校验，不是靠少说话。**

---

## 文档

`docs/` 下保留了项目最初的需求、设计、数据库设计与测试报告。这些文档由课程作业阶段产出，内容未经改写，部分命名仍是旧项目名「智慧教育平台」，可与当前代码对照阅读。

| 文档 | 内容 |
|---|---|
| `01-需求文档.pdf` | 功能需求与非功能需求 |
| `02-设计文档.pdf` | 模块划分与接口设计 |
| `03-数据库设计.pdf` | 表结构与关系说明 |
| `er-diagram/` | 6 张 E-R 图 |
| `01~03` | 需求文档、设计文档、数据库设计 |

---

## 说明

- 仓库内所有用户数据均为虚构，手机号统一为 `138xxxxxxxx` 占位段，邮箱统一为 `@ferry.local`。
- **章节视频随仓库提供**：`backend/uploads/video/` 下有 37 个 5 秒示例片段（共约 2.4MB，由 ffmpeg 的 test-pattern 生成），
  学习页可以直接播放、拖进度条、来回切章。它们只是占位内容，用来验证播放链路，不是真实课程。
- 封面图、讲师 logo 与示例简历文件随仓库提供（`backend/uploads/cover|logo|demo`，以只读挂载进容器，
  `down -v` 也不会丢）；头像目录在首次上传时由程序创建，仓库里不预置。
- 数据库口令与 JWT 密钥通过环境变量注入，`.env` 已被 `.gitignore` 排除。

## License

[MIT](LICENSE)
