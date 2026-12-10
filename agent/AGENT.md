# AGENT.md

> 聊天 Agent 后端平台 · vibe coding 参考
>
> 状态：骨架期（目录已建，实现为零）。本文档只描述**做什么、放哪里、按什么规则写**。

---

## 1. 项目定位

纯后端的聊天 Agent 平台。在大模型之上做一层可控的推理编排：支持思维链流式输出、通过 MCP 接入外部工具、用 Redis 做向量检索的简单 RAG。

**不做**：前端 UI、用户体系、鉴权、多模态、多租户。

---

## 2. 技术栈

| 项 | 选型 | 说明 |
|---|---|---|
| Java | 21 | pom 现为 17，需改 21 |
| Spring Boot | 4.2.0 | 已就绪 |
| Web | **Spring MVC**（`spring-boot-starter-webmvc`） | 保持现状，不换 WebFlux |
| LLM 调用 | **手搓 RestTemplate** | 必须自己写，不用 Spring AI / 官方 SDK |
| 流式 | MVC `SseEmitter` + **虚拟线程** | `spring.threads.virtual.enabled=true` |
| Redis | `spring-boot-starter-data-redis` | 阻塞 Lettuce |
| MCP | `io.modelcontextprotocol.sdk:mcp:0.14.1` | 用 **sync** 客户端，避免引入 Reactor |
| 构建 | Maven Wrapper | 统一 `./mvnw`，不用 PATH 里的 3.9.6 |

**为什么手搓 RestTemplate 可行**：RestTemplate 是阻塞的，一条 SSE 连接占一个线程。Java 21 虚拟线程让这个代价几乎为零（一连接一虚拟线程），比 WebFlux 简单得多，也符合"手搓"的要求。

---

## 3. 架构规则

分层：`adapter`（HTTP / LLM / Redis / MCP）→ `application`（编排）→ `domain`（模型与端口）。

**必须遵守**

- `domain` 不出现 Spring 注解、不出现 Jackson、不感知 HTTP。
- `application` 只依赖 `domain` 端口，不 `new` 任何适配器。
- 端口（接口）放 `domain`，实现放 `adapter`。
- 上游错误（LLM / MCP / Redis）必须转译成本项目错误码，禁止原样透出。

**禁止**

- 不用 Spring AI、不用官方模型 SDK，LLM 交互全部手写。
- 不写 `apiFactory` / `parserFactory` 这类工厂类，用 Spring 注入 `Map<String, Xxx>` 或 `@ConditionalOnProperty` 选择实现。
- 不使用 WebFlux / Reactor。

---

## 4. 目录骨架

`✓` 已存在，`✗` 待建。

```
src/main/java/com/agent/agent/
├── AgentApplication.java                    ✓ 启动类
│
├── config/                                  ✓ 空
│   ├── LlmConfig.java                       ✗ RestTemplate、超时、线程池、虚拟线程
│   ├── RedisConfig.java                     ✗ 连接工厂 + 启动时建向量索引
│   ├── McpClientConfig.java                 ✗ 装配 MCP sync client
│   └── properties/
│       ├── LlmProperties.java               ✗ llm.*
│       ├── RagProperties.java               ✗ rag.*
│       └── McpProperties.java               ✗ mcp.*
│
├── adapter/
│   ├── controller/
│   │   ├── ChatController.java              ✗ POST /chat、SSE /chat/stream
│   │   ├── SessionController.java           ✗ 会话 CRUD
│   │   ├── ToolController.java              ✗ 工具清单
│   │   ├── KnowledgeController.java         ✗ 知识库上传/删除
│   │   └── dto/                             ✓ 空
│   │       ├── ChatRequest.java             ✗
│   │       ├── ChatResponse.java            ✗
│   │       └── AgentEventDto.java           ✗ SSE 载荷
│   │
│   ├── api/                                 ✓ 手搓 LLM 调用层
│   │   ├── api.java                         ✓ 空接口 → 改名 LlmApi.java，定义 chat / chatStream
│   │   ├── apiFactory.java                  ✓ 空类 → **删除**
│   │   └── impl/
│   │       └── OpenAiCompatApi.java         ✗ RestTemplate 实现，含 SSE 逐行解析
│   │
│   ├── data/
│   │   ├── RedisVectorStore.java            ✗ FT.CREATE / FT.SEARCH 封装
│   │   ├── RedisSessionStore.java           ✗ 会话读写
│   │   └── RedisDocumentStore.java          ✗ 文档元数据
│   │
│   └── mcp/
│       ├── McpToolProvider.java             ✗ tools/list → 注册进 ToolRegistry
│       └── McpToolInvoker.java              ✗ tools/call，含超时与白名单
│
├── application/
│   ├── ChatService.java                     ✗ ★ 唯一用例入口
│   ├── react/
│   │   └── ReActLoop.java                   ✗ 思考 → 工具 → 观察 循环
│   └── rag/
│       ├── IngestionService.java            ✗ 解析 → 切分 → 向量化 → 入库
│       └── RetrievalService.java            ✗ KNN 召回 → 拼提示词
│
├── domain/
│   ├── model/
│   │   ├── Message.java                     ✗ 含 reasoning 字段
│   │   ├── Conversation.java                ✗
│   │   ├── ToolCall.java                    ✗
│   │   ├── ToolResult.java                  ✗
│   │   ├── AgentEvent.java                  ✗ 流式事件
│   │   └── Document.java                    ✗
│   ├── tool/
│   │   ├── Tool.java                        ✗ 端口，MCP 与本地工具都实现
│   │   └── ToolRegistry.java                ✗ 统一注册与查找
│   ├── parser/                              ✓ 外部文本文件解析
│   │   ├── parser.java                      ✓ 空接口 → 改名 DocumentParser.java
│   │   ├── parserFactory.java               ✓ 空类 → **删除**
│   │   └── impl/
│   │       ├── TextDocumentParser.java      ✗ txt / md，直接读
│   │       └── PdfDocumentParser.java       ✗ 可选扩展
│   └── session/
│       └── SessionRepository.java           ✗ 端口，实现在 adapter/data
│
└── common/exception/
    ├── AgentException.java                  ✗ 业务异常基类
    ├── ErrorCode.java                       ✗ 错误码枚举
    └── GlobalExceptionHandler.java          ✗ @RestControllerAdvice

src/main/resources/
├── application.yml                          ✓ 需补全（见 §9）
├── prompts/
│   ├── system.md                            ✗ 系统提示词
│   └── react.md                             ✗ ReAct 格式约束
├── static/                                  ✓ Initializr 冗余 → 删除
└── templates/                               ✓ Initializr 冗余 → 删除
```

---

## 5. 领域概念

| 概念 | 字段要点 |
|---|---|
| `Message` | `role`(SYSTEM/USER/ASSISTANT/TOOL)、`content`、`reasoning`、`toolCalls`、`toolCallId` |
| `AgentEvent` | `Reasoning` / `Content` / `ToolCallStart` / `ToolResult` / `Citation` / `Done` 六种 |
| `Tool` | `name`、`description`、`inputSchema`（JSON Schema）、`invoke(args) → ToolResult` |
| `Document` | `id`、`title`、`source`、`createdAt`、`chunkCount`、`status` |
| `Conversation` | `id`、`messages`、`createdAt`、`updatedAt` |

---

## 6. 核心能力

### 6.1 LLM 调用（手搓 RestTemplate）

`adapter/api/impl/OpenAiCompatApi` 同时提供两种能力：

| 能力 | 做法 |
|---|---|
| 非流式 | `RestTemplate.postForObject`，取 `choices[0].message`，分离 `content` 与 `reasoning_content` |
| 流式 | `RestTemplate.execute` + `ResponseExtractor` 读 `InputStream`，按行解析 SSE |

**流式实现硬性要求**

- 请求体 `stream: true`，Header `Accept: text/event-stream`。
- **禁止**用 `getForObject` / `postForObject` 取流式响应——会全量缓冲，流式失效。
- 连接超时与读超时分开配；流式读超时需放宽（如 5 分钟）。
- 按行读，只处理 `data:` 行，遇 `data: [DONE]` 终止。
- 客户端断连时在 `SseEmitter.onCompletion` / `onError` 中关闭上游 `InputStream`，否则 token 白烧。
- `SseEmitter` 超时设为 `0`（不超时），由上游流结束来收尾。

### 6.2 思维链

- 请求侧开关：`llm.thinking.enabled`、`reasoning-effort`。
- 响应侧读厂商的 `reasoning_content`；厂商不支持则留空，**不伪造**。
- 思考与答案走**不同 SSE 事件**，永不复用同一字段。
- 多轮对话时 `reasoning` **不回灌**进上下文（多数厂商要求剔除），只保留给前端渲染。

### 6.3 MCP

- 传输：`stdio`（本地子进程）、`http`（远程）。
- 启动时 `tools/list` → 包装成 `Tool` → 注册进 `ToolRegistry`。
- 用 SDK 的 **sync** 客户端（`McpClient.sync(...)`），保持全链路阻塞风格。
- **安全底线**：工具白名单（未显式允许不注册）、单次调用超时 30s、返回体大小上限、每次调用写审计日志。

### 6.4 RAG（Redis 向量）

前置：需要 **Redis Stack** 或 **Redis ≥ 8**（内置 query engine）。原生老版本 Redis 无向量检索能力。

| 步骤 | 内容 |
|---|---|
| 解析 | 上传文件 → `DocumentParser` 转纯文本 |
| 切分 | 固定窗口 500 字 + 80 字重叠 |
| 向量化 | 调厂商 embedding 接口，维度可配（默认 1536） |
| 入库 | `FT.CREATE idx:chunk ON HASH PREFIX 1 chunk: ... VECTOR HNSW ... COSINE` |
| 检索 | `FT.SEARCH ... *=>[KNN 5 @embedding $vec AS score] ... DIALECT 2` |
| 增强 | 召回片段拼进 system prompt，同时回传 `Citation` 事件 |

本期只做这些，不做语义切分、不做 rerank、不做混合检索。

### 6.5 parser（外部文本文件解析）

`domain/parser` 的**唯一职责**：把外部传入的文件转成纯文本，供 RAG 入库。

- 输入：`InputStream` + 文件名/扩展名；输出：纯文本 `String`（或分页文本）。
- 本期只做 `txt` / `md`；`pdf` / `docx` 为可选扩展。
- 按扩展名从注入的 `Map<String, DocumentParser>` 取实现，**不写工厂类**。
- 不感知 HTTP、不感知 Redis、不做切分（切分是 `IngestionService` 的事）。
- 解析失败抛 `AgentException(ErrorCode.DOC_PARSE_FAILED)`，不吞异常。

> 注：严格说文件 I/O 属适配层，但按现有骨架保留在 `domain/parser`，前提是只做纯文本抽取、不引入框架依赖。

---

## 7. REST API

统一前缀 `/api/v1`。错误响应遵循 RFC 9457 `ProblemDetail`。

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/chat` | 同步一次性回答 |
| POST | `/chat/stream` | SSE 流式，返回 `text/event-stream` |
| GET | `/sessions` | 会话列表 |
| GET | `/sessions/{id}` | 会话详情 |
| DELETE | `/sessions/{id}` | 删除会话 |
| GET | `/tools` | 工具清单（本地 + MCP） |
| POST | `/knowledge/documents` | 上传文档入库 |
| GET | `/knowledge/documents` | 文档列表 |
| DELETE | `/knowledge/documents/{id}` | 删除文档及其向量 |
| GET | `/health` | 健康检查 |

### 7.1 SSE 事件

| event | data | 说明 |
|---|---|---|
| `reasoning` | `{"delta":"..."}` | 思考链增量 |
| `content` | `{"delta":"..."}` | 答案增量 |
| `tool_call` | `{"id","name","arguments"}` | 发起工具调用 |
| `tool_result` | `{"id","result","isError"}` | 工具返回 |
| `citation` | `{"docId","snippet","score"}` | 引用来源 |
| `done` | `{"finishReason"}` | 必发，正常结束 |
| `error` | `{"code","message"}` | 与 `done` 互斥 |

---

## 8. 配置项

| 键 | 默认 | 说明 |
|---|---|---|
| `server.port` | 8080 | |
| `spring.threads.virtual.enabled` | true | **必开**，SSE 线程模型依赖它 |
| `spring.data.redis.host` / `port` | localhost / 6379 | |
| `llm.provider` | openai-compatible | 用于选实现 |
| `llm.base-url` | — | 厂商地址 |
| `llm.api-key` | — | **只走环境变量 `LLM_API_KEY`** |
| `llm.model` | — | 对话模型 |
| `llm.embedding-model` | — | 向量模型 |
| `llm.embedding-dim` | 1536 | 必须与索引维度一致 |
| `llm.timeout` | 60s | 非流式超时 |
| `llm.stream-read-timeout` | 300s | 流式读超时 |
| `llm.thinking.enabled` | true | 深度思考开关 |
| `llm.thinking.reasoning-effort` | medium | low / medium / high |
| `rag.top-k` | 5 | |
| `rag.chunk-size` / `chunk-overlap` | 500 / 80 | |
| `rag.index-name` | `idx:chunk` | |
| `mcp.enabled` | true | |
| `mcp.servers[].transport` | — | stdio / http |
| `mcp.tool-timeout` | 30s | |
| `mcp.allowed-tools` | 空 | 空=全部允许，生产建议显式白名单 |

**pom 需增减**：加 `validation`、`data-redis`、`actuator`、`configuration-processor`、`mcp:0.14.1`；`webmvc` 与 `webmvc-test` 保持不变；`java.version` 改 21。

---

## 9. 里程碑

每个阶段结束必须有一个能跑通的端点。

| 阶段 | 内容 | 验收 |
|---|---|---|
| M0 | pom 改 Java 21、补依赖、补配置、删两个空工厂、删 `static`/`templates`、首次 commit | 能起，`/health` 通 |
| M1 | `domain/model` + `domain/tool` + `SessionRepository` | 编译通过，字段定稿 |
| M2 | `OpenAiCompatApi` 非流式 + `ChatService` + `POST /chat` | curl 能拿到回答 |
| M3 | SSE 端点 + 虚拟线程 + `reasoning`/`content` 分流 | 思考流与答案流分离可见 |
| M4 | `ReActLoop` + 本地 `Tool` | 模型能自主调一个本地工具 |
| M5 | `McpToolProvider` / `McpToolInvoker` + 白名单 + 审计 | 接入官方 filesystem server 成功调用 |
| M6 | `DocumentParser` + `IngestionService` + `RetrievalService` + `Citation` | 上传文档后回答能引用原文 |
| M7 | Redis 会话持久化、滑动窗口、限流 | 多轮上下文正确 |

---

## 10. 风险

| # | 事项 |
|---|---|
| 1 | **Redis 必须有 query engine**（Redis Stack / Redis ≥ 8），否则 RAG 做不了 |
| 2 | 本机 Maven 镜像 `alimaven` 与 `~/.m2` 内 `_remote.repositories` 的 `central` 来源冲突，离线构建失败，需联网 `./mvnw -U` |
| 3 | `RestTemplate` 官方已属维护模式（推荐 RestClient），本项目按需求仍用手搓 RestTemplate |
| 4 | MCP SDK 本地可用版本为 0.14.1，偏旧；升级需确认 `mcp-core` 同版本可得 |
| 5 | 包名 `com.agent.agent` 有 stutter，改动成本高，暂保留 |
| 6 | `.gitignore` 第 1 行忽略了 `HELP.md`，建议移除 |
