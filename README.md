# 渡口 Ferry

> 课程是岸，岗位是岸。中间那一段水，得有船。

一个把「学」和「做」接起来的学习与求职平台：学员买课、学习、写简历、投岗位；讲师与企业上架内容、发布职位；管理员负责上下架审核。

项目从一个课程作业起步，逐步重构成一个**可以一键跑起来、也经得起代码阅读**的工程项目。后端是 Spring Boot 3 + MyBatis-Plus，前端是 Vue 3 + Vite，数据库用 Flyway 管理迁移，AI 侧接入了学习答疑与岗位 RAG 两条链路。

[![CI](https://github.com/Derrick-Amor/ferry/actions/workflows/ci.yml/badge.svg)](https://github.com/Derrick-Amor/ferry/actions/workflows/ci.yml)

**仓库**：[github.com/Derrick-Amor/ferry](https://github.com/Derrick-Amor/ferry)

---

## 截图

| 首页 | 课程中心 |
|---|---|
| ![首页](docs/screenshots/home.png) | ![课程中心](docs/screenshots/courses.png) |

| 我的学习 | 问渡口 AI |
|---|---|
| ![我的学习](docs/screenshots/my-courses.png) | ![问渡口 AI](docs/screenshots/assistant.png) |

数据库设计：[E-R 图](docs/er-diagram.png)

---

## 项目亮点

- **四角色 RBAC**：学员 / 讲师 / 企业 / 管理员，JWT + 后端 `AuthRule` 路径角色白名单 + 前端路由守卫，接口与菜单双线隔离。
- **完整学习闭环**：课程浏览与筛选、章节四种内容（视频 / 图文 / 图片 / 附件）、逐章进度、评价与标签、购物车与订单。
- **求职闭环**：简历维护、职位投递、投递状态、模拟面试；招聘方只能看到投递与候选人，看不到练习评分。
- **上下架审核**：讲师/企业提交申请，管理员审核后生效；讲师修改已上架课程走「待审快照」，不直接改线上内容。
- **AI 双链路**：学习答疑走生成式对话，岗位咨询走 RAG + 重排 + 引用溯源，两条链路的回答约束不同。
- **工程实践**：Flyway `V1~V9` 版本化迁移、Redis 列表缓存、JUnit 5 单测、Docker Compose 一键启动、GitHub Actions 双作业 CI。

---

## 技术栈

| 层次 | 技术选型 |
|---|---|
| 后端 | Java 21、Spring Boot 3.3.4、Spring MVC 三层架构、MyBatis-Plus 3.5.8 |
| 前端 | Vue 3.4（`<script setup>`）、Vite 5、Pinia、Vue Router 4、Axios |
| 数据库 | MySQL 8.0，24 张业务表、47 个 CHECK 约束；结构与种子数据由 Flyway 管理（`V1` 基线 + `V2~V9` 增量） |
| 缓存 | Redis（列表缓存、面试出题锁） |
| 鉴权 | JWT + 后端拦截器 + 前端路由守卫，四角色 RBAC |
| 构建 | Maven（含 wrapper）、npm |
| 测试 | JUnit 5（140 条单测）；GitHub Actions 跑单测与前端构建 |
| 部署 | Docker Compose（mysql / redis / backend / frontend 四容器） |
| AI | Spring AI 1.0 + 硅基流动：bge-m3 向量、bge-reranker-v2-m3 重排、Qwen2.5-7B 生成 |

---

## 快速开始

### 方式一：Docker Compose（推荐）

```bash
cp .env.example .env
# 编辑 .env，至少填写 MYSQL_ROOT_PASSWORD 与 MYSQL_PASSWORD
docker compose up -d --build
```

打开 `http://localhost:8088`。

- MySQL 容器只负责建空库，建表与种子数据由 backend 启动时的 Flyway 自动执行，约 20~30 秒。
- 后端 8080 与 MySQL 3306 不对宿主机暴露，API 由 Nginx 把 `/api`、`/uploads` 反代到容器内。
- 停止：`docker compose down`；连数据一起清空：`docker compose down -v`（下次启动自动重建）。

### 方式二：本地开发

前置条件：JDK 21、Maven 3.9+、Node 18+、MySQL 8.0+、Redis。

```bash
# 后端
cd backend
mvn spring-boot:run

# 前端
cd frontend
npm install
npm run dev
```

前端开发服务器在 `http://localhost:5173`，`/api` 与 `/uploads` 已代理到后端。

数据库口令、JWT 密钥、AI Key 都通过环境变量注入，`.env` 已被 `.gitignore` 排除；`application.properties` 中使用 `${...}` 占位，不保存明文密钥。

---

## 演示账号

所有账号口令统一为 `123456`，仅用于本地演示。

| 用户名 | 角色 | 说明 |
|---|---|---|
| `admin` | 管理员 | 上下架 / 课程修改审核、用户/课程/职位/订单管理、授予学习权 |
| `teacher01` / `teacher02` | 讲师 | 上架 / 编辑课程、提交课程修改审核；同时拥有学习、购买、评价、收藏能力 |
| `company01` | 企业 | 发布职位、查看候选人、维护企业资料 |
| `student01` ~ `student04` | 学员 | 购课、学习、评价、投递、模拟面试 |

---

## 功能概览

| 模块 | 已实现 | 说明 |
|---|---|---|
| 用户与鉴权 | ✅ | 注册（学生/讲师/企业，管理员不可自助）、登录、找回密码、四角色隔离 |
| 课程 | ✅ | 浏览、筛选、详情、章节（视频 / 图文 / 图片 / 附件）、学习进度与逐章完成 |
| 交易 | ✅ | 购物车、下单、订单查询（课程一次购买永久使用，数量恒为 1） |
| 课程评价 | ✅ | 五星 + 评论 + 匿名；一人一课一条、可修改；无评价显示「暂无评分」 |
| 课程标签 | ✅ | 技术体系 ≥1、技术方向 ≤3，列表按标签筛选 |
| 站内通知 | ✅ | 下架 / 删除 / 审核结果 / 课程停开 / 职位关闭；铃铛轮询 + 消息中心 |
| 简历与投递 | ✅ | 简历维护、职位投递、投递状态跟踪 |
| 上下架审核 | ✅ | 讲师/企业提交申请，管理员审核；课程与职位都可申请下架 |
| 讲师工作台 | ✅ | 「我发布的课程」按四态展示，可编辑课程、提交修改审核、申请下架 |
| 课程修改审核 | ✅ | 讲师编辑不直接改线上：快照进 `pending_payload`，管理员对比后通过/驳回 |
| 后台管理 | ✅ | 用户、课程、职位、订单管理；软删/恢复、报名数重算、授予学习权 |
| 模拟面试 | ✅ | 依据目标岗位动态出题、逐题作答、会追问；结束才给带原文证据的三维报告 |
| 学习答疑 | ✅ | 不检索、不拒答，讲清楚 + 给例子；支持多轮追问，会话在页面间保留 |
| 岗位咨询 | ✅ | 只依据系统里在架的职位记录回答，带引用可跳岗位详情；没有就说没有 |

> 模拟面试是**练习与自评**工具，不是招聘评价，也不参与投递流程；报告里的分数招聘方看不到。

---

## 两条 AI 链路

助手不是「什么问题都去检索」：问学习概念需要解释力，问岗位需要准确。

| | 学习答疑 | 岗位咨询 |
|---|---|---|
| 范式 | 生成式对话 | RAG（检索 + 重排） |
| 依据 | 模型自身知识，课程只作背景提示 | 仅系统里的在架职位记录 |
| 没有依据时 | 讲不了就说不确定，不拒答 | 明说「系统里暂时没有符合条件的岗位」 |
| 引用 | 无 | 有，`[1]` 可点开原文、可跳岗位详情 |
| 上下文 | 最近 10 轮 / 1.2 万字符预算 | 最近 10 轮，用于追问消解指代 |

岗位咨询的链路：

```
提问
 ├─ 解析硬条件：城市 / 岗位方向 / 经验 / 是否实习（规则解析，不是模型猜）
 ├─ 向量召回（bge-m3）+ 回 MySQL 补标题与归属
 ├─ 结构化过滤：不符合硬条件的候选直接剔除
 │    └─ 过滤后为空 → 拒答「系统里暂时没有符合条件的岗位。」
 ├─ 重排到 4 条（bge-reranker-v2-m3），同一岗位只保留分最高的那块
 └─ 带着编号资料流式生成，先推引用再推正文
```

引用不是模型「说」出来的，而是检索结果本身：SSE 的第一个事件就是 `citations`。

评测脚本 [`scripts/eval_assistant.py`](scripts/eval_assistant.py) 用 25 条黄金集跑四项指标：岗位命中、库外不编造、追问回应、答疑可用。脚本只依赖 Python 标准库，走与前端完全相同的 SSE 接口：

```bash
export FERRY_PASSWORD=123456
python scripts/eval_assistant.py --base-url http://localhost:8088
```

---

## 目录结构

```
ferry/
├── backend/                      Spring Boot 后端
│   ├── src/main/java/seb/
│   │   ├── controller/ service/  课程、交易、简历、审核、通知、企业
│   │   ├── ai/                   学习答疑与岗位 RAG：检索、重排、分流、SSE
│   │   ├── interview/            模拟面试：动态出题、逐点评分、报告
│   │   ├── mapper/ entity/ dto/  数据访问、实体与传输对象
│   │   ├── auth/                 JWT、AuthRule 与四角色拦截器
│   │   └── config/               数据源、MyBatis-Plus、静态资源、向量库
│   └── src/main/resources/db/migration/   Flyway：V1 基线 + V2~V9 增量
├── frontend/                     Vue 3 前端（35 个页面 + 14 个通用组件）
├── config/                       岗位方向词表、地区词表、面试题词表
├── docs/
│   ├── er-diagram.png            数据库 E-R 图
│   └── screenshots/              README 截图
├── scripts/eval_assistant.py     AI 黄金集评测
├── docker-compose.yml            一键启动四容器
└── .env.example                  环境变量清单
```

---

## 测试与 CI

```bash
# 后端单测（不需要 MySQL / Redis / 模型 Key）
cd backend && ./mvnw -B -ntp test      # 140 passed
```

GitHub Actions 配置在 [`.github/workflows/ci.yml`](.github/workflows/ci.yml)，包含两个独立作业：

- **后端 · mvn test**：JDK 21 + Maven wrapper，跑 140 条单测并归档 surefire 报告。
- **前端 · vite build**：Node 20 + `npm ci`，验证生产构建。

---

## 数据库与迁移

- `V1__ferry_schema.sql` 是基线，包含 24 张业务表与演示种子数据；`V2~V9` 是增量迁移。
- 迁移文件由 Flyway 按全文校验和校验，**已应用的迁移不要改**；结构变更只能追加 `V10`。
- 首次启动自动执行迁移；想从零重来请删库/清卷，不要重跑 `V1`。

---

## 说明

- 仓库内用户数据均为虚构，手机号使用 `138xxxxxxxx` 占位段，邮箱统一为 `@ferry.local`。
- 章节视频、封面、讲师 logo 与示例简历随仓库提供，位于 `backend/uploads/`，用于验证上传与播放链路；视频是 ffmpeg 生成的 5 秒测试片段。
- 数据库口令、JWT 密钥、AI Key 均通过环境变量注入；`.env` 不进入版本库。
- 演示账号口令 `123456` 仅用于本地演示，请勿用于任何线上部署。

## License

[MIT](LICENSE)
