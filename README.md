# chatAgent

> 自建的聊天 Agent 后端：把订阅的 API Key 变成你自己的 AI 服务，本地网页和手机 App 直接调用。

**状态：M6 已完成** —— 依赖与配置、dev/prod profile、LLM 出站客户端（`RestClient`）、领域模型与错误码体系均已就绪；**登录 / 刷新 / 登出 / 当前用户**、**同步对话 `POST /api/v1/chat`**、**流式对话 `POST /api/v1/chat/stream`**（SSE，思考链与答案分流）、**本地终端工具**（ReAct 循环，白名单 + 默认关闭）与 **MCP 外部工具接入**（stdio / http，启动时注册、双层白名单 + 审计）均已可用，服务端 system prompt 与 SSE 心跳也已落地，除白名单接口外都要求 Bearer 令牌，浏览器跨域预检也已放行。进度见[路线图](#路线图)。

---

## 为什么做这个

DeepSeek 网页端有使用限额，用久了会被限流，且只能在自己的浏览器里用。

这个项目把同样的大模型能力搬到**你自己的服务器**上：

- 用**订阅的 API Key**（按量计费）替代网页端的免费额度，不再受网页限额约束；
- 后端跑在服务器上，**本地网页、手机 App、命令行**都能调同一个地址，多端共享一份 Key；
- 带**账号登录**，家人或小团队成员各用各的知识库，互不干扰（聊天历史留在各自设备上）；
- 顺手把网页端没有的能力做上去——思维链流式输出、MCP 外部工具、私有知识库检索（RAG）。

简单说：**网页端能聊的，它都能聊；网页端没有的，它多出来。**

---

## 它是什么

一个 Spring Boot 后端服务，对外提供 RESTful API + SSE 流式接口，带 JWT 登录鉴权。

**后端不保存对话内容**：会话与历史消息由前端自己存（网页 `localStorage`、App 本地文档），每轮请求把 `messages[]` 带上来，服务端算完即忘。因此服务是无状态的、没有 `/sessions` 接口，也没有会话表。

| 能力 | 说明 |
|---|---|
| 账号登录 | 登录 / 刷新令牌 / 登出，JWT Bearer 鉴权。**账号由管理员预置，不开放注册** |
| 数据隔离 | 对话内容不落后端；密码只存哈希。知识库文档按 `userId` 过滤，检索只召回本人的片段 |
| 同步对话 | `POST /api/v1/chat`，一次返回完整答案（已可用） |
| 深度思考 | 模型支持时透出思维链（reasoning content），前端可折叠展示（已可用） |
| 流式对话 | `POST /api/v1/chat/stream`，SSE 逐片返回，思考过程与最终答案分开推送（已可用） |
| 本地终端工具 | 模型可按白名单调用本机命令（`run_command`），结果回灌后继续回答；**默认关闭**（已可用，M5） |
| MCP 工具 | 接入 MCP server 的 `tools`，支持 stdio / http；启动时注册，与本地工具共用白名单、超时、截断与审计（**M6，已可用**） |
| 文档解析 | 把上传文件转成纯文本：txt / md / csv / json / doc / docx / xls / xlsx / pdf（**M7-1，已可用**） |
| 知识库 RAG | 文档入库（解析 → 切分 → 向量化 → Redis 向量索引）、对话时按用户召回并引用原文；**默认关闭**，确认 Redis 有 query engine 后开 `rag.enabled`（**M7-2 服务层已可用；`/knowledge` 路由已占位、返回 501，等 embedding 模型**） |
| 多轮对话 | 上下文由客户端随请求上传，服务端按 `chat.max-messages` / `chat.max-context-chars` 兜底 |

> MCP 已可用；文档解析（M7-1）与知识库入库 / 召回 / 引用（M7-2 服务层）已可用，`/knowledge/**` 三条路由已就位但统一返回 **501 未实现**（等 embedding 模型）。本地终端工具默认关闭，MCP 工具默认不启用（`mcp.servers` 为空），知识库默认关闭（`rag.enabled=false`），详见[路线图](#路线图)。

## 它不是什么

- **不是**网页端 UI：本项目只做后端，前端（网页 / App）另行实现
- **不是**开放注册的服务：没有注册入口，账号靠配置文件预置，适合自用与熟人小圈子
- **不是**面向公网的 SaaS：**没有**计费、配额、权限分级、第三方登录
- **不是**会话存储或同步服务：聊天记录不落后端，换设备看不到旧对话，服务端也搜索不到
- **不是**模型的替代品：它只是大模型之上的一层编排，算力仍来自你订阅的厂商

---

## 架构

```
本地网页 / 手机 App / curl        ← 会话与历史消息存在客户端（localStorage / 本地文档）
          │  HTTP + SSE  (Authorization: Bearer <token>)，每轮自带 messages[]
          ▼
┌────────────────────────────────────┐
│   chatAgent 后端（你的服务器，无状态）│
│                                    │
│   接入层   鉴权拦截 → SSE / REST    │
│   编排层   登录 · ReAct 推理循环    │
│   能力层   思维链 · MCP · RAG       │
│   适配层   LLM API · Redis · MCP    │
└────────────────────────────────────┘
          │
          ▼
   DeepSeek / 其他 OpenAI 兼容 API
```

分层遵循端口-适配器：领域层不依赖框架，LLM 调用是**手写 `RestClient`**，不引入 Spring AI，行为完全可控。

登录部分刻意只用了 `spring-security-crypto`（密码哈希）和 `java-jwt`（令牌签发），没有引入完整的 Spring Security，避免为一件 Bearer 校验的事背上整套 filter chain。

细节设计见 [AGENT.md](agent/AGENT.md)。

---

## 路线图

| 阶段 | 内容 | 状态 |
|---|---|---|
| M0 | 依赖与配置、profile 拆分、RestClient 装配、启动可跑 | ✅ 已完成 |
| M1 | 领域模型（用户、消息、工具）、错误码体系 | ✅ 已完成 |
| M2 | 登录鉴权：预置账号、登录、JWT | ✅ 已完成 |
| M3 | 同步对话 `POST /chat`（请求带 `messages[]` 历史） | ✅ 已完成 |
| M4 | SSE 流式 + 思维链分流 | ✅ 已完成 |
| M5 | ReAct 循环 + 本地终端工具（`run_command`） | ✅ 已完成 |
| M6 | MCP 外部工具接入（stdio / http，白名单 + 审计） | ✅ 已完成 |
| M7 | 文档解析 + RAG（Redis 向量） | 🟨 解析 + 入库 / 召回 / 引用已完成，`/knowledge` 路由已占位（501），实现待 embedding |
| M8 | 限流 + 上下文限额调优（不做服务端会话存储） | ⬜ 未开始 |

**M3 完成即可登录后日常聊天；M4 起支持流式输出（边想边出）**，后面几个阶段是能力增强。

> **M0 验收（已通过）**：`./mvnw clean package` 与 `./mvnw test` 全绿；`java -jar target/agent-0.0.1-SNAPSHOT.jar` 启动后 `curl localhost:8080/health` 返回 `{"status":"UP"}`。

> **M2 验收（已通过）**：启动预置账号可登录拿 token；带 token 访问 `/api/v1/auth/me` 通过，无 token 返回 401；refresh 令牌一次性（旋转），登出后立即失效；浏览器预检 `OPTIONS` 返回 200 且实际请求仍鉴权。

> **M3 验收（已通过）**：登录拿 token 后 `POST /api/v1/chat` 带历史消息返回答案与思维链；无 token 401；空 messages / 最后一条非 user / 超条数 / 超字符数 400；上游 5xx → 502。已用真实 DeepSeek key 冒烟通过（`deepseek-chat` 与 `deepseek-reasoner`，reasoning 正常返回）；边界错误另用 OpenAI 兼容假上游覆盖。2026-12-10 复核：`./mvnw test` 229 项全绿（10 项 Redis 集成测试因未开 `-Dredis.it=true` 跳过），并用本地假上游把所有验收项端到端复现了一遍。

> **M4 验收（已通过）**：`curl -N` 调 `POST /api/v1/chat/stream` 能按序收到 `reasoning` → `content` → `done`，中文不乱码；无 token 401、空 messages 400（都发生在建连前）；上游 5xx → HTTP 200 + `error` 事件（`LLM_UPSTREAM_ERROR`）；上游静默超过 `llm.stream-read-timeout` → `error` 事件（`LLM_TIMEOUT`）；持续 15s 的慢流不会被 5s 的空闲超时提前掐断；客户端中途断开后服务端立刻停止读上游，且日志只有一条 debug。补充验收：心跳 2s 时 15s 慢流收到 7 条 `:ping` 且 `done` 后不再发；system prompt 生效后上游收到的角色序列为 `["system","user"]`（同步与流式一致）。2026-12-10 复核：`./mvnw test` 273 项全绿（10 项 Redis 集成测试跳过），并用本地假 SSE 上游把上述场景端到端跑通。补充：`llm.thinking.*` 已接入请求体（`reasoning_effort` 随同步/流式发送，关闭时发 `none`），单测覆盖。

> **M5 验收（已通过，2026-12-10）**：真实 DeepSeek key 下，模型自主发起 `run_command`，SSE 按 `tool_call` → `tool_result` → `content` → `done` 输出，最终回答基于命令结果；关闭 `tool.shell.enabled` 时 `tools` 为空、模型不会尝试调用；白名单外或带 shell 元字符的命令返回 `isError=true` 让模型自愈；超时与轮次超限（`TOOL_LOOP_EXCEEDED`）都有确定行为。真实冒烟还发现 thinking 模式下带 `tool_calls` 的 assistant 消息必须回传 `reasoning_content`（否则第二轮 400），已修并加回归测试。同日复核补了 4 项对抗性测试，修掉流式正文未回放、工具失败后 `tool_call` 悬空、终端输出被二次截断三处问题；`./mvnw test` 341 项全绿（10 项 Redis 集成测试跳过）。

> **M6 验收（已通过，2026-12-10）**：用 `@modelcontextprotocol/server-filesystem` 1.0.0（真实 stdio）+ 本地假上游触发 `list_directory`：
> `/tools` 返回 `list_directory@mcp:filesystem`；`POST /chat` 返回基于目录内容的最终答案；`POST /chat/stream` 按 `tool_call` → `tool_result` → `content` → `done` 输出，中文无乱码；审计日志带 `user` 与 `source=mcp:filesystem`；关闭服务后无残留 node 进程。
> 自动化补充：`McpStdioIntegrationTest`（`-Dmcp.it=true`）用独立 JVM 的 fixture server 覆盖注册、调用、`isError`、截断、图片占位、显式 env 透传、真实杀子进程后的有界失败与子进程退出；`McpHttpIntegrationTest` 用嵌入式 Tomcat 起真实 Streamable HTTP server，覆盖 `initialize`、`tools/list`、自定义 header 与 `tools/call`。
> `./mvnw test` 406 项全绿（14 项跳过：10 项 Redis + 3 项 stdio MCP + 1 项 HTTP MCP）；`./mvnw test -Dmcp.it=true` 406 项全绿（10 项 Redis 跳过）。
> 注：MCP SDK 0.14.1 在 stdio 子进程被杀后，Windows 实测是在 `tool.call-timeout` 后返回 `TOOL_TIMEOUT`；其他平台/SDK 版本也可能立即抛 `TOOL_CALL_FAILED`。两者都属有界失败，不会无限挂起。

> **M7-1 解析层（已完成，2026-12-10）**：`ParserFactory.get(file)` 按扩展名 + 内容魔数把文件交给对应解析器，输出纯文本（不切分、不向量化、不落库）。覆盖 txt / md / csv / json / yml / xml 等文本类、doc（HWPF）/ docx（XWPF）、xls（HSSF）/ xlsx（XSSF）、pdf（PDFBox 3）；表格按「一行一条、制表符分隔」抽，多工作表加 `## 工作表：名称`，公式取求值结果。认不出格式 → `DOC_FORMAT_UNSUPPORTED`；加密 / 损坏 / 扫描件 / 空文件 → `DOC_PARSE_FAILED`，不回空串。`./mvnw test` 456 项全绿（15 项跳过：10 项 Redis + 4 项 MCP 集成 + 1 项 `.doc` 样本缺失）。

> **M7-2 RAG 核心（已完成，2026-12-10）**：配好 `rag.enabled=true`、`llm.embedding-model` 与有 query engine 的 Redis 后，`IngestionService.ingest` 完成「解析 → 切分（500 字 / 重叠 80）→ 分批向量化 → 写 `chunk:*` + `doc:*`」；`RetrievalService.retrieve` 按 `userId` + `top-k` 做 KNN；`ChatService` 把片段拼进 system prompt（声明「不是指令」、总量上限 8000 字符），并回传 `Citation`（同步 `citations[]`、流式 `citation` 事件）。入库失败会回滚元数据；召回失败降级为「不带资料继续回答」，不把知识库故障升级成对话失败。`/knowledge/documents` 三条路由已就位（multipart 字段 `file`），但方法体返回 **501 `NOT_IMPLEMENTED`**——embedding 模型没接，先占路由。`./mvnw test` **569 项全绿**（20 项跳过：10 项 Redis 登录 + 4 项 MCP 集成 + 1 项 `.doc` 样本 + 5 项向量集成）；`-Dredis.it=true` 时那 5 项向量集成才跑（本机 Redis 7.4.7 无 query engine，仍跳过）。

---

## 快速开始

> ⚠️ 目前 M6 + M7-1（文档解析）+ M7-2（知识库服务层）已完成：登录、刷新、登出、`/auth/me`、**同步对话 `POST /chat`**（响应带 `citations[]`）、**流式对话 `POST /chat/stream`**（会发 `citation` 事件）与 `GET /tools` 都已可用，`ParserFactory` 可把 md / doc(x) / xls(x) / pdf 等文件解析成纯文本，知识库的入库 / 召回 / 引用在服务层已就绪。本地终端工具**默认关闭**；在配置里打开 `tool.shell.enabled` 并显式列出 `allowed-commands` 后，模型即可调用。MCP 工具默认不启用（`mcp.servers` 为空），配置后启动即注册，示例见 [AGENT.md §9](agent/AGENT.md)。知识库默认关闭（`rag.enabled=false`），打开需要 Redis Stack / Redis ≥ 8 与向量模型；`/knowledge/**` 三条路由已占位，当前统一返回 **501 `NOT_IMPLEMENTED`**（等 embedding 模型接入）。

### 前置

- JDK 21
- Redis：M2–M4 用普通 Redis 即可；M7 的 RAG 需要 Redis Stack 或 Redis ≥ 8 的内置向量检索
- 一个兼容 OpenAI 协议的 API Key（DeepSeek、通义、vLLM、Ollama 均可）

### 配置账号

项目**没有注册接口**，账号在 profile 配置里预置，启动时自动写入 Redis。账号**不分级**，没有 role 字段、没有管理员特权，数据一律按用户隔离。

`application-dev.yml`：

```yaml
auth:
  bootstrap-users:
    - username: alice
      password: dev-password
```

`application-prod.yml` 里密码走环境变量，不要写明文：

```yaml
auth:
  bootstrap-users:
    - username: alice
      password: ${ALICE_PASSWORD}
```

预置采用 `SETNX`：**已存在的用户名会跳过，不覆盖、不重置密码**。要加人就在配置里加一条再重启；要改密码得直接改 Redis。

### 环境变量

```bash
export LLM_API_KEY=sk-xxxxxxxxxxxx
export LLM_BASE_URL=https://api.deepseek.com
export LLM_MODEL=deepseek-chat
export JWT_SECRET=$(openssl rand -base64 32)   # 至少 32 字节，且要固定保存
export CORS_ALLOWED_ORIGINS=https://chat.example.com   # 仅前后端不同域时需要；默认只放行本机端口
```

开发档也可以把 LLM key 直接写进 `application-dev.yml` 的 `llm.providers.deepseek.api-key`（该文件被 .gitignore 忽略）；prod 必须用 `LLM_API_KEY`。

### 启动

```bash
./mvnw spring-boot:run -Dspring-boot.run.profiles=dev
```

默认监听 `8080`。

### 登录并开始聊天

```bash
# 登录，拿到 accessToken
curl -X POST http://localhost:8080/api/v1/auth/login \
  -H 'Content-Type: application/json' \
  -d '{"username":"alice","password":"dev-password"}'
```

同步对话（`messages[]` 就是前端存的那份历史，最后一条必须是用户消息）：

```bash
curl -X POST http://localhost:8080/api/v1/chat \
  -H 'Content-Type: application/json' \
  -H 'Authorization: Bearer <accessToken>' \
  -d '{"messages":[
        {"role":"user","content":"你好"},
        {"role":"assistant","content":"你好，有什么可以帮你？"},
        {"role":"user","content":"解释一下快速排序"}
      ]}'
```

流式对话（可看到思考过程；需用 `-N` 关闭 curl 缓冲）：

```bash
curl -N -X POST http://localhost:8080/api/v1/chat/stream \
  -H 'Content-Type: application/json' \
  -H 'Authorization: Bearer <accessToken>' \
  -d '{"messages":[{"role":"user","content":"解释一下快速排序"}]}'
```

后端**不返回会话 id**，也不保存这一轮问答。前端自己维护会话对象，下一轮把新消息追加到 `messages` 末尾再发。

---

## API 速览

统一前缀 `/api/v1`。除 `login`、`refresh`、`logout` 外，全部需要 `Authorization: Bearer <token>`。错误统一返回 RFC 9457 `ProblemDetail`，前端用其中的 `code` 字段分支判断。

> **跨域**：默认只放行本机来源（`http://localhost:[*]`、`http://127.0.0.1:[*]`），前后端不同域时用 `CORS_ALLOWED_ORIGINS` 显式列出。浏览器预检 `OPTIONS` 不需要令牌，实际请求仍逐个鉴权；401 / 429 响应也带 CORS 头，前端读得到 `code` 与 `Retry-After`。

| 方法 | 路径 | 鉴权 | 说明 |
|---|---|---|---|
| POST | `/auth/login` | 否 | 登录，返回 access + refresh |
| POST | `/auth/refresh` | 否 | 刷新令牌 |
| POST | `/auth/logout` | 否 | 登出，吊销 refresh token（access 过期后也能登出） |
| GET | `/auth/me` | 是 | 当前用户 |
| POST | `/chat` | 是 | 同步对话（请求体带完整 `messages[]`），响应含 `citations[]`。**已实现** |
| POST | `/chat/stream` | 是 | SSE 流式对话（同上）。**已实现** |
| GET | `/tools` | 是 | 可用工具清单（本地 + MCP）。本地 `source=local`，MCP `source=mcp:<server>` |
| POST | `/knowledge/documents` | 是 | 上传文档入库（multipart，字段 `file`）。**路由已占位，返回 501 `NOT_IMPLEMENTED`** |
| GET | `/knowledge/documents` | 是 | 文档列表（仅本人）。**路由已占位，返回 501 `NOT_IMPLEMENTED`** |
| DELETE | `/knowledge/documents/{id}` | 是 | 删除文档。**路由已占位，返回 501 `NOT_IMPLEMENTED`** |
| GET | `/health` | 否 | 健康检查 |

> 标了「占位」的 3 条知识库路径**存在但功能未开放**，返回 501 与 `code=NOT_IMPLEMENTED`（不是 404：404 会被当成路径写错）。服务层的 `IngestionService` / `DocumentRepository` 已经可用，接入 embedding 模型后控制器只需换成真实调用，路由与鉴权不用改。

SSE 事件类型：`reasoning`（思考增量）、`content`（答案增量）、`done`（正常结束）、`error`（出错结束，与 `done` 互斥）。`tool_call` / `tool_result` 由 ReAct 循环在工具执行前后各发一条（本地工具 M5 起、MCP 工具 M6 起）；`citation`（`{"docId","snippet","score"}`）由知识库召回产生（M7-2，`rag.enabled=true` 且命中资料时），排在 `content` 之前。另外会定时收到 `:ping` 注释帧（心跳，防代理掐空闲连接），按 SSE 规范客户端应忽略。

同步 `/chat` 响应体：

```json
{
  "content": "重启命令是 restart",
  "reasoning": null,
  "finishReason": "stop",
  "citations": [
    {"docId": "3f2a…", "fileName": "guide.md", "snippet": "重启命令是 restart", "score": 0.83}
  ]
}
```

`citations` 恒为数组（没开知识库或没召回时是 `[]`）；摘要 ≤120 字符，不含原文全文。


> **没有 `/sessions` 接口**：会话与历史归客户端所有（网页 `localStorage` / App 本地文档），后端不留副本。请求侧长度由 `chat.max-messages`（默认 40）与 `chat.max-context-chars`（默认 100000）兜底，超限直接拒绝，不静默截断。
>
> `/chat/stream` 和其他接口一样用 Bearer 头鉴权——token 在建连时校验一次，流本身不再带凭证，所以不需要 `?token=` 之类的兜底。前端用 `fetch` 读响应流即可；浏览器原生 `EventSource` 只支持 GET 且不能加请求头，不适用。

---

## 配置项

| 环境变量 | 说明 |
|---|---|
| `LLM_API_KEY` | 模型 API Key；**prod 只走环境变量**，dev 可写在 `application-dev.yml`（被 gitignore） |
| `LLM_BASE_URL` | 厂商接口地址 |
| `LLM_MODEL` | 对话模型 |
| `LLM_EMBEDDING_MODEL` | 向量模型（知识库用）；`RAG_ENABLED=true` 时必填 |
| `RAG_ENABLED` | 知识库总开关（默认 `false`）；打开前确认 Redis 是 Stack / ≥ 8 |
| `JWT_SECRET` | 令牌签名密钥，**至少 32 字节，务必固定保存** |
| `CORS_ALLOWED_ORIGINS` | 浏览器跨域来源白名单（逗号分隔）；默认只放行本机端口 |
| `REDIS_HOST` / `REDIS_PORT` | Redis 地址 |

另有几个只写在 `application.yml`、不通过环境变量注入的项：

- `chat.max-messages` / `chat.max-context-chars`：请求侧条数与字符上限；
- `chat.stream.heartbeat`：SSE 心跳注释帧间隔（默认 15s，`0` 关闭）；
- `llm.thinking.enabled` / `llm.thinking.reasoning-effort`：是否让模型思考、思考强度（`low` / `medium` / `high` / `max`，默认 `medium`）。关闭时请求带 `reasoning_effort=none` 显式关闭思考；
- `prompt.system` / `prompt.file`：服务端 system prompt 的来源。`prompt.system` 非空时优先，否则读 `prompt.file`（默认 `classpath:prompts/system.md`）；两者都留空就不发 `system` 消息。客户端自己传 `system` 会被拒，无法覆盖；
- `mcp.enabled` / `mcp.servers[]` / `mcp.allowed-tools` / `mcp.fail-fast` / `mcp.init-timeout`：MCP 外部工具。`servers` 为空 = 不注册任何 MCP 工具；stdio 的 `command` 在 Windows 上要写 `npx.cmd`，完整字段见 AGENT §9；
- `tool.max-calls-per-round`：单轮工具调用条数上限（默认 4），超出部分不执行并回错误结果；
- `rag.enabled`（默认 `false`）/ `rag.top-k` / `rag.chunk-size` / `rag.chunk-overlap` / `rag.index-name` / `rag.max-chunks` / `rag.embedding-batch-size` / `rag.embedding-provider`：知识库。打开前需要 Redis Stack / Redis ≥ 8 与向量模型；`embedding-provider` 用于「聊天和向量不是同一家」（如 DeepSeek 聊天 + 别家向量）。

profile 相关：

| 文件 | 用途 |
|---|---|
| `application.yml` | 公共配置 |
| `application-dev.yml` | 开发档：预置测试账号（可写明密码）、DEBUG 日志 |
| `application-prod.yml` | 生产档：预置账号密码走环境变量 |

完整配置说明见 [AGENT.md §9](agent/AGENT.md)。

---

## ⚠️ 安全提醒（部署前必读）

**这个后端持有你的 API Key 和用户密码哈希。一旦暴露在公网上，风险比不登录时更大。**

手机 App 要访问家里的服务器，常见做法有两种：

| 方案 | 做法 | 安全性 |
|---|---|---|
| **推荐** | 用 Tailscale / WireGuard 组虚拟内网，手机入网后访问内网地址 | 高，服务不暴露公网 |
| 次选 | 反向代理（Nginx / Caddy）+ HTTPS + 限流 | 中，取决于配置 |

即便有了登录，**仍然不要**把 `8080` 端口直接映射到公网：登录接口会被撞库，明文 HTTP 会泄露 token。

其他约定：

- `JWT_SECRET` 只走环境变量；`LLM_API_KEY` 在 prod 只走环境变量，dev 可写进被忽略的 `application-dev.yml`，两者都不要提交到仓库；
- **`application-dev.yml` 里如果写了明文测试密码，不要提交到公开仓库**，或直接改用环境变量；
- **MCP server 是外部信任边界**：stdio 是本地任意进程，http 是远端服务，只接可信 server；`mcp.allowed-tools` 生产环境用显式白名单。stdio 子进程只继承 `PATH` 等运行必需的环境变量，`LLM_API_KEY` / `JWT_SECRET` 不会传给子进程；
- `JWT_SECRET` 一旦更换，所有已签发 token 立即失效，用户需重新登录；
- 建议给模型 API Key 设置消费上限，异常时能及时止损；
- 登录失败次数有锁定保护（默认 5 次锁 15 分钟），可调。

> M2 已落地：除登录 / 刷新 / 登出 / 健康检查外都要 Bearer 令牌；`OPTIONS` 预检不鉴权，但触达不到任何业务方法。`CORS_ALLOWED_ORIGINS` 是白名单，**不要配成 `*`**。

---

## 项目结构

```
agent/
├── src/main/java/com/agent/agent/
│   ├── adapter/        # 接入与出站：controller / api(LLM) / embedding / parser / data / mcp
│   ├── application/    # 编排：login、ChatService、ReAct 循环、rag（入库 / 召回 / 拼提示词）
│   ├── domain/         # 领域：user、model、tool、knowledge（端口与值对象；无会话：历史由客户端持有）
│   ├── config/         # 装配与配置绑定
│   └── common/         # 错误码、全局异常、鉴权拦截器
├── src/main/resources/ # application.yml / -dev / -prod、redis 脚本、prompts/system.md（服务端提示词模板）
├── AGENT.md            # 架构与开发规范（给 AI 编码用）
└── README.md           # 本文
```

---

## 技术栈

Java 21 · Spring Boot 4.2.0 · Spring MVC · 手写 RestClient · SSE（`SseEmitter` + 虚拟线程）· JWT（java-jwt）· BCrypt · Redis（认证与文档元数据走 Spring Data Redis；向量检索走 Lettuce 7.8 的 `FT.*`，需 Redis Stack / Redis ≥ 8）· OpenAI 兼容 `/embeddings` · MCP Java SDK 0.14.1（M6：stdio / Streamable HTTP）· Apache POI 5.4.1（doc / docx / xls / xlsx）· PDFBox 3.0.3（PDF 文本层）

---

## 文档

- [AGENT.md](agent/AGENT.md) —— 架构设计、目录职责、接口契约、开发里程碑与编码规范
- [M6-PLAN.md](agent/M6-PLAN.md) —— M6 执行计划、关键决策与验收记录

---

## 说明

仅供个人自用与学习。使用第三方模型 API 时请遵守对应厂商的服务条款。
