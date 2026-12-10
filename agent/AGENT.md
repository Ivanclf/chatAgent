# AGENT.md

> 聊天 Agent 后端平台 · vibe coding 参考
>
> 状态：骨架已成形（2 端口 + 2 抽象基类 + 2 具体实现 + 2 注册表工厂；登录/用户目录已建但为空），业务逻辑为零。
> 进度：**M0 已完成**（Java 21 + 依赖补全 + 基础档与 dev/prod 配置档 + `LlmConfig`；`/health` 可通）。
> 本文档只描述**做什么、放哪里、按什么规则写**。

---

## 1. 项目定位

纯后端的聊天 Agent 平台。面向个人/小团队自用：把订阅的 API Key 变成自己服务器上的 AI 服务，供本地网页与手机 App 访问。

在大模型之上做一层可控的推理编排：多用户登录、思维链流式输出、MCP 外部工具、Redis 向量检索的简单 RAG。

**不做**：前端 UI、公开注册、计费与配额、权限分级、多模态。

---

## 2. 技术栈（已实测）

| 项 | 选型 | 备注 |
|---|---|---|
| Java | 21 | pom 已改 21；本机 JDK 21.0.2 |
| Spring Boot | 4.2.0 | |
| Spring Framework | 7.1.0 | 由 Boot 4.2.0 带入 |
| Web | Spring MVC（`spring-boot-starter-webmvc`） | 保持现状，不用 WebFlux |
| LLM 调用 | **手搓 RestClient** | 不用 Spring AI / 官方 SDK；`RestTemplate` 自 7.1 起 `forRemoval`，不再使用 |
| JSON | **Jackson 3**（`tools.jackson`，3.1.8） | Boot 4 默认，见 §11 风险 |
| 流式 | MVC `SseEmitter` + 虚拟线程 | `spring.threads.virtual.enabled=true` |
| 密码哈希 | `spring-security-crypto` 7.2.0 | 只用 `BCryptPasswordEncoder`，不引完整 Spring Security |
| JWT | `com.auth0:java-jwt` 4.4.0 | jjwt 本地缺失 |
| 鉴权入口 | 自写 `HandlerInterceptor` | 不引 Spring Security filter chain |
| Redis | `spring-boot-starter-data-redis` | 阻塞 Lettuce 7.8.0 |
| MCP | `io.modelcontextprotocol.sdk:mcp:0.14.1` | 用 **sync** 客户端，不引 Reactor |
| 测试 | JUnit 6.1.3 / Mockito 5.24 / AssertJ 3.27 / Awaitility 4.3 | Boot 4 自带 |
| 构建 | Maven Wrapper（3.10.2） | 统一 `./mvnw`，不用 PATH 的 3.9.6 |

**为什么手搓 RestClient 可行**：RestClient 阻塞，一条 SSE 连接占一个线程。Java 21 虚拟线程让这个代价几乎为零（一连接一虚拟线程），比 WebFlux 简单得多。

**为什么不引完整 Spring Security**：只需要 Bearer token 校验一件事，引入 filter chain、CSRF、会话管理反而增加理解成本。用轻量 `spring-security-crypto` 拿密码哈希、`java-jwt` 拿签发校验，拦截器自己做。

---

## 3. 架构规则

分层：`adapter`（HTTP / LLM / Parser / Redis / MCP）→ `application`（编排）→ `domain`（模型与端口）。

**必须遵守**

- `domain` 不出现 Spring 注解、不出现 Jackson、不感知 HTTP。
- `application` 只依赖 `domain` 的抽象，不 `new` 任何适配器。
- 端口（接口）放 `domain`；纯 I/O 端口（如 Parser）放 `adapter` 自身包内即可。
- 上游错误（LLM / MCP / Redis / 解析）必须转译成本项目 `ErrorCode`，禁止原样透出。
- **所有业务数据按 `userId` 隔离**：会话、知识库文档、RAG 分块都必须带归属，禁止跨用户读写。

**账号规则**

- **不提供公开注册接口**。账号来源只有两条：启动时由配置预置、运维手工写入 Redis。
- 预置账号用 **`SETNX`** 写入，保证幂等：已存在的用户名绝不覆盖（不会重置密码）。

**工厂规则（按现有代码）**

- 工厂**保留**，形态是 `@Component` + `@Resource Map<String, T>` 的注册表。
- 工厂只做两件事：**注册**与**查找**。业务逻辑一律不进工厂。
- 键不能用 bean 名（那是 `deepseekApiImpl` 这种），要按业务名（`deepseek`）索引。
- 查找失败必须抛 `AgentException`，返回 `null` 或空实现一律禁止。

**禁止**

- 不用 Spring AI、不用官方模型 SDK，LLM 交互全部手写。
- 不使用 WebFlux / Reactor。
- **抽象基类禁止返回假值**。`canParse()` 返回 `false`、`parse()` 返回 `""` 会让调用方静默拿到空结果；未实现的方法必须抛 `UnsupportedOperationException`。
- 禁止把密码、API Key、JWT secret 写进代码或 `application.yml` 明文。

---

## 4. 目录骨架

`✓` 已存在（有实现），`○` 目录已建但为空，`✗` 待建。

```
src/main/java/com/agent/agent/
├── AgentApplication.java                        ✓ 启动类
│
├── config/                                      ✓（仅 LLM 部分）
│   ├── LlmConfig.java                           ✓ llmRestClient / llmStreamRestClient（RestClient + JdkClientHttpRequestFactory，超时按非流式/流式分开；JsonMapper 用 Boot 自动装配，不自己 new）
│   ├── RedisConfig.java                         ✗ 连接工厂 + 启动建向量索引
│   ├── McpClientConfig.java                     ✗ 装配 MCP sync client
│   ├── AuthConfig.java                          ✗ 拦截器注册 + 免鉴权路径白名单
│   └── properties/
│       ├── LlmProperties.java                   ✓ llm.*
│       ├── RagProperties.java                   ✗ rag.*
│       ├── McpProperties.java                   ✗ mcp.*
│       └── AuthProperties.java                  ✗ jwt.* / auth.*
│
├── adapter/
│   ├── controller/                              ○
│   │   ├── AuthController.java                  ✗ 登录 / 刷新 / 登出 / me（**无注册**）
│   │   ├── ChatController.java                  ✗ POST /chat、SSE /chat/stream
│   │   ├── SessionController.java               ✗ 会话 CRUD
│   │   ├── ToolController.java                  ✗ 工具清单
│   │   ├── KnowledgeController.java             ✗ 知识库上传/删除
│   │   └── dto/                                 ○
│   │       ├── LoginRequest.java                ✗
│   │       ├── TokenResponse.java               ✗
│   │       ├── ChatRequest.java                 ✗
│   │       ├── ChatResponse.java                ✗
│   │       └── AgentEventDto.java               ✗
│   │
│   ├── api/                                     ✓ 手搓 LLM 调用
│   │   ├── Api.java                             ✓ 端口，**0 方法，契约待补**
│   │   ├── ApiFactory.java                      ✓ @Component + Map<String,Api>，**缺查找方法**
│   │   └── impl/
│   │       ├── AbstractApiImpl.java             ✓ 空抽象，**待承载 RestClient**
│   │       └── DeepseekApiImpl.java             ✓ @Service，**无能力**
│   │
│   ├── parser/                                  ✓ 外部文本文件解析
│   │   ├── Parser.java                          ✓ 3 方法：canParse(MultipartFile)/canParse(String)/parse(MultipartFile)
│   │   ├── ParserFactory.java                   ✓ @Component + Map<String,Parser>，**缺查找方法**
│   │   └── impl/
│   │       ├── AbstractParserImpl.java          ✓ **返回假值，需改抛异常**
│   │       └── DocParserImpl.java               ✓ @Service，继承假值
│   │
│   ├── data/                                    ○
│   │   ├── RedisUserStore.java                  ✗ 用户读写（实现 UserRepository），含 SETNX 建号
│   │   ├── RedisVectorStore.java                ✗ FT.CREATE / FT.SEARCH
│   │   ├── RedisSessionStore.java               ✗ 会话读写（按 userId 隔离）
│   │   └── RedisDocumentStore.java              ✗ 文档元数据
│   │
│   └── mcp/                                     ○
│       ├── McpToolProvider.java                 ✗ tools/list → ToolRegistry
│       └── McpToolInvoker.java                  ✗ tools/call + 白名单 + 审计
│
├── application/                                 ○
│   ├── login/                                   ○ ★ 登录相关
│   │   ├── LoginService.java                    ✗ 登录 / 刷新 / 登出用例
│   │   ├── TokenService.java                    ✗ JWT 签发与校验
│   │   └── BootstrapUserSeeder.java             ✗ 启动时按配置 SETNX 预置账号
│   ├── ChatService.java                         ✗ ★ 唯一对话入口
│   ├── react/
│   │   └── ReActLoop.java                       ✗ 思考 → 工具 → 观察
│   └── rag/
│       ├── IngestionService.java                ✗ 解析 → 切分 → 向量化 → 入库
│       └── RetrievalService.java                ✗ KNN 召回 → 拼提示词
│
├── domain/
│   ├── user/                                    ○ ★ 登录相关
│   │   ├── User.java                            ✗ id / username / passwordHash / role / createdAt
│   │   └── UserRepository.java                  ✗ 端口（含 createIfAbsent）
│   ├── model/                                   ○
│   │   ├── Message.java                         ✗ 含 reasoning
│   │   ├── Conversation.java                    ✗ 含 userId
│   │   ├── ToolCall.java                        ✗
│   │   ├── ToolResult.java                      ✗
│   │   ├── AgentEvent.java                      ✗ 流式事件
│   │   └── Document.java                        ✗ 含 userId
│   ├── tool/                                    ○
│   │   ├── Tool.java                            ✗ 端口
│   │   └── ToolRegistry.java                    ✗ 统一注册查找
│   └── session/                                 ○
│       └── SessionRepository.java               ✗ 端口
│
└── common/
    ├── exception/                               ○
    │   ├── AgentException.java                  ✗
    │   ├── ErrorCode.java                       ✗ 含 AUTH_* 错误码
    │   └── GlobalExceptionHandler.java          ✗
    └── security/                                ✗ 待建
        ├── AuthInterceptor.java                 ✗ 校验 Bearer token，写入当前用户上下文
        ├── UserContext.java                     ✗ ThreadLocal 持有 userId
        └── PasswordHasher.java                  ✗ 封装 BCrypt

src/main/resources/
├── application.yml                              ✓ 公共项已补全（§9）
├── application-dev.yml                          ✓ 开发档：预置账号、调试日志（**被 .gitignore 忽略**，模板见 `application-dev.example.yml`）
├── application-prod.yml                         ✓ 生产档：密码走环境变量 `${ALICE_PASSWORD}`（同上，仅留 example）
├── prompts/                                     ○ system.md / react.md 待建

根目录
├── AGENT.md                                     ✓ 本文
├── README.md                                    ✓ 项目介绍
└── test.md                                      ✓ 测试参考基线（UTF-8）
```

**已由代码/决策定案的事**

| 问题 | 结论 |
|---|---|
| `parser` 归哪层 | **`adapter/parser`**（原 `domain/parser` 已移除）。文件 I/O 属适配层，正确 |
| 上传形态 | **`MultipartFile`**（`multipart/form-data`），走 Spring MVC 文件上传 |
| 登录结构 | **`application/login`（用例）+ `domain/user`（实体与端口）**，控制器与存储分别落 `adapter/controller`、`adapter/data` |
| 账号来源 | **无公开注册**，靠配置预置（`SETNX`）+ 运维手写 Redis |
| 流式鉴权 | **只需 Bearer 头**，SSE 分片不携带 token，不需要 `?token=` 兜底 |

---

## 5. 现有代码契约

### 5.1 `Api` 族（LLM 调用）

| 类型 | 现状 | 目标职责 |
|---|---|---|
| `Api` | 0 方法 | 定义 `chat(...)`（非流式）与 `chatStream(...)`（流式，回调逐事件） |
| `AbstractApiImpl` | 空 | 持有 `RestClient`（按名注入非流式 / 流式两个 Bean）、`JsonMapper`、`LlmProperties`；实现通用 SSE 逐行解析、超时、错误码转译；声明 `provider()` 供工厂索引 |
| `DeepseekApiImpl` | 空 `@Service` | `provider()` 返回 `deepseek`；处理 `reasoning_content`；提供默认 model / base-url |
| `ApiFactory` | 只有 Map | 补 `get(String provider)`，按 `provider()` 建索引，未命中抛 `AgentException` |

**RestClient 流式实现要点**

- 请求体 `stream: true`，Header `Accept: text/event-stream`。
- 必须用 `restClient.post()...exchange((request, response) -> ...)` 读 `response.getBody()` 的 `InputStream` 逐行解析。
- **禁止** `retrieve().body(...)` / `body(String.class)` 取流式响应——会全量缓冲，流式失效。
- 连接超时与读超时分开配；流式读超时放宽（默认 300s）。`JdkClientHttpRequestFactory.setReadTimeout` 按**单次读取**计时，上游持续吐 token 不会触发。
- 只处理 `data:` 行，遇 `data: [DONE]` 终止。
- 客户端断连时在 `SseEmitter.onCompletion` / `onError` 关闭上游流，否则 token 白烧。

### 5.2 `Parser` 族（外部文本文件解析）

| 类型 | 现状 | 目标职责 |
|---|---|---|
| `Parser` | 3 方法已定义 | `canParse(MultipartFile)` 看内容/MIME，`canParse(String)` 看扩展名，`parse` 返回纯文本 |
| `AbstractParserImpl` | 返回 `false`/`false`/`""` | 改抛 `UnsupportedOperationException`；可留公共工具（去 BOM、统一换行） |
| `DocParserImpl` | 继承假值 | 覆盖 doc/docx，需引入 `poi-ooxml` |
| `ParserFactory` | 只有 Map | 补 `get(MultipartFile file)`：遍历注册表，取第一个 `canParse==true` 的实现；无匹配抛 `AgentException(DOC_FORMAT_UNSUPPORTED)` |

**边界**：`parse` 只做「文件 → 纯文本」，不切分（切分归 `IngestionService`）、不向量化、不落库。解析失败必须抛异常，不许返回空串。

**待补实现**：`TextParserImpl`（txt/md，本期必需）、`PdfParserImpl`（可选，需 `pdfbox`）。

### 5.3 登录与用户（目录已建，全部待实现）

| 类型 | 归属 | 职责 |
|---|---|---|
| `User` | `domain/user` | 纯领域对象：`id`、`username`、`passwordHash`、`role`、`createdAt`。**不存明文密码** |
| `UserRepository` | `domain/user` | 端口：`findByUsername`、`findById`、`createIfAbsent` |
| `LoginService` | `application/login` | 登录、刷新、登出三个用例；密码校验与失败计数都在这里 |
| `TokenService` | `application/login` | 签发 / 校验 access token；refresh token 落 Redis 以支持吊销 |
| `BootstrapUserSeeder` | `application/login` | `ApplicationRunner`，启动时按 `auth.bootstrap-users` 用 `SETNX` 建号 |
| `AuthController` | `adapter/controller` | `/api/v1/auth/**`，只做参数绑定与响应组装。**无 register** |
| `AuthInterceptor` | `common/security` | 校验 `Authorization: Bearer`，解析出 `userId` 写入 `UserContext`，`afterCompletion` 清理 |
| `PasswordHasher` | `common/security` | 封装 `BCryptPasswordEncoder`，禁止业务代码直接调用哈希库 |

**认证方案（定案）**

| 项 | 决定 |
|---|---|
| 账号来源 | **不开放注册**。配置预置（dev/prod）+ 运维手工写 Redis |
| 预置方式 | 启动时遍历 `auth.bootstrap-users`，对每个用户名执行 `SETNX user:name:{username}`：已存在则跳过，**不覆盖、不重置密码** |
| 密码存储 | BCrypt（cost 10），在 seeder 里对配置中的明文现算哈希，配置不落库 |
| 令牌 | JWT（HS256），`sub` = userId，`exp` = 15 分钟 |
| 刷新 | refresh token（不透明随机串）存 Redis，7 天，登出即删 |
| 传递 | `Authorization: Bearer <accessToken>`，**所有接口统一**，含 `/chat/stream` |
| 免鉴权路径 | `/api/v1/auth/login`、`/api/v1/auth/refresh`、`/health`、`/actuator/**` |
| 用户存储 | **Redis**（`user:{id}`、`user:name:{username}`），不引入关系库 |

> 用户存 Redis 是当前的简单选择：项目已依赖 Redis，不额外引数据库。若后续要复杂查询/多表关联，再迁 `spring-boot-starter-data-jpa`。

---

## 6. 当前代码待修（P0）

| # | 位置 | 问题 | 修法 |
|---|---|---|---|
| 1 | `AbstractParserImpl` | `canParse` 返回 `false`、`parse` 返回 `""`——**静默空结果**：上传任何文件都匹配不到，或拿到空文档入库且全程无异常 | 未实现方法抛 `UnsupportedOperationException` |
| 2 | `ParserFactory` / `ApiFactory` | 只有 `Map` 字段，**无查找方法**，也不处理未命中 | 补 `get(...)`，未命中抛业务异常 |
| 3 | `Api` | 0 方法，契约缺失；`DeepseekApiImpl` 注册了但无法被调用 | 先定契约再写实现 |
| 4 | `ApiFactory` | `@Resource Map<String, Api>` 的键是 bean 名（`deepseekApiImpl`），不是 provider 名 | 用 `provider()` 建业务名索引 |
| 5 | `AbstractApiImpl` | 空抽象类，未承载 `RestClient`，模板方法方法名不副实 | 公共逻辑下沉，子类只留 provider 差异 |
| 6 | `application/login`、`domain/user` | 目录为空，登录链路零实现 | 按 §5.3 补齐 |
| 7 | `application.yml` | 仍只有 `spring.application.name` | 按 §9 补全，并补 `-dev` / `-prod` 两个 profile |
| 8 | `pom.xml` | 仍是 Java 17，无 Redis / MCP / JWT / BCrypt / validation / actuator 依赖 | 按 §9 补 |
| 9 | 无 `config` | `RestClient`、`JsonMapper`、拦截器均未装配 | 先建 `LlmConfig`、`AuthConfig` |

> 第 7、8、9 条已在 M0 修完（见 §10）；1–6 分属 M1–M7。

---

## 7. 核心能力

### 7.1 认证与用户

- **账号只能由配置预置或运维手工写入**，系统内没有注册入口。
- 新增用户 = 在 `application-dev.yml` / `application-prod.yml` 的 `auth.bootstrap-users` 里加一条，然后重启。重启对已存在账号无副作用（`SETNX`）。
- 登录失败计数存 Redis，连续 5 次锁 15 分钟，防爆破。
- 所有业务接口经 `AuthInterceptor`，从 `UserContext` 取 `userId`；**禁止**从请求参数里读 userId。
- 会话、知识库、RAG 分块全部按 `userId` 隔离，键前缀带用户 id。

### 7.2 思维链

- 请求侧开关：`llm.thinking.enabled`、`reasoning-effort`。
- 响应侧读厂商 `reasoning_content`；不支持则留空，**不伪造**。
- 思考与答案走**不同 SSE 事件**，永不复用同一字段。
- 多轮对话时 `reasoning` **不回灌**进上下文（多数厂商要求剔除），只保留给前端渲染。

### 7.3 MCP

- 传输：`stdio`（本地子进程）、`http`（远程）。
- 启动时 `tools/list` → 包装成 `Tool` → 注册进 `ToolRegistry`。
- 用 SDK 的 **sync** 客户端，保持全链路阻塞风格。
- **安全底线**：工具白名单（未显式允许不注册）、单次调用超时 30s、返回体大小上限、每次调用写审计日志（含 `userId`）。

### 7.4 RAG（Redis 向量）

前置：需要 **Redis Stack** 或 **Redis ≥ 8**（内置 query engine）。原生老版本 Redis 无向量检索。

| 步骤 | 内容 |
|---|---|
| 解析 | 上传文件 → `ParserFactory.get(file).parse(file)` |
| 切分 | 固定窗口 500 字 + 80 字重叠 |
| 向量化 | 厂商 embedding 接口，维度可配（默认 1536） |
| 入库 | `FT.CREATE idx:chunk ... VECTOR HNSW ... COSINE`，字段含 `userId` 以便过滤 |
| 检索 | `FT.SEARCH ... @userId:{id} =>[KNN 5 @embedding $vec AS score] ... DIALECT 2` |
| 增强 | 召回片段拼进 system prompt，同时回传 `Citation` 事件 |

本期不做语义切分、不做 rerank、不做混合检索。

---

## 8. REST API 与 SSE

统一前缀 `/api/v1`。错误响应遵循 RFC 9457 `ProblemDetail`。除 `/auth/login`、`/auth/refresh` 外，全部需要 `Authorization: Bearer <token>`。

| 方法 | 路径 | 鉴权 | 说明 |
|---|---|---|---|
| POST | `/auth/login` | 否 | 登录，返回 access + refresh |
| POST | `/auth/refresh` | 否 | 用 refresh 换新 access |
| POST | `/auth/logout` | 是 | 吊销 refresh token |
| GET | `/auth/me` | 是 | 当前用户信息 |
| POST | `/chat` | 是 | 同步对话 |
| POST | `/chat/stream` | 是 | SSE 流式对话 |
| GET | `/sessions` | 是 | 会话列表（仅本人） |
| GET | `/sessions/{id}` | 是 | 会话详情 |
| DELETE | `/sessions/{id}` | 是 | 删除会话 |
| GET | `/tools` | 是 | 工具清单（本地 + MCP） |
| POST | `/knowledge/documents` | 是 | 上传文档（multipart/form-data） |
| GET | `/knowledge/documents` | 是 | 文档列表（仅本人） |
| DELETE | `/knowledge/documents/{id}` | 是 | 删除文档及向量 |
| GET | `/health` | 否 | 健康检查 |

> **没有 `/auth/register`**。账号由启动时配置预置，见 §5.3。

**SSE 事件**

| event | data | 说明 |
|---|---|---|
| `reasoning` | `{"delta"}` | 思考链增量 |
| `content` | `{"delta"}` | 答案增量 |
| `tool_call` | `{"id","name","arguments"}` | 发起工具调用 |
| `tool_result` | `{"id","result","isError"}` | 工具返回 |
| `citation` | `{"docId","snippet","score"}` | 引用来源 |
| `done` | `{"finishReason"}` | 必发 |
| `error` | `{"code","message"}` | 与 `done` 互斥 |

**流式鉴权说明**：`/chat/stream` 是客户端先发起 POST 建连、服务端随后在该连接上推送事件。token 只在**建连时**校验一次，SSE 分片本身不携带任何凭证，因此**不需要** `?token=` 查询参数兜底。前端用 `fetch` + `ReadableStream` 读取响应体即可；原生 `EventSource` 只支持 GET 且无法自定义 Header，不适用于该端点。

---

## 9. 配置与依赖

基础档 `application.yml` 只放公共项；账号与调试相关的放 profile。

| 键 | 默认 | 说明 |
|---|---|---|
| `server.port` | 8080 | |
| `spring.threads.virtual.enabled` | true | **必开**，SSE 线程模型依赖 |
| `spring.servlet.multipart.max-file-size` | 20MB | 文档上传上限 |
| `spring.data.redis.host` / `port` | localhost / 6379 | |
| `jwt.secret` | — | **只走环境变量 `JWT_SECRET`**，≥32 字节 |
| `jwt.issuer` | chatagent | |
| `jwt.access-ttl` | 15m | |
| `jwt.refresh-ttl` | 7d | |
| `auth.max-login-attempts` | 5 | |
| `auth.lock-duration` | 15m | |
| `auth.bootstrap-users[]` | 空 | **仅 profile 中配置**，见下 |
| `llm.provider` | deepseek | 与 `Api.provider()` 对应 |
| `llm.base-url` | — | |
| `llm.api-key` | — | **只走环境变量 `LLM_API_KEY`** |
| `llm.model` | — | |
| `llm.embedding-model` | — | |
| `llm.embedding-dim` | 1536 | 必须与索引维度一致 |
| `llm.timeout` | 60s | 非流式 |
| `llm.stream-read-timeout` | 300s | 流式读超时 |
| `llm.thinking.enabled` | true | |
| `llm.thinking.reasoning-effort` | medium | low / medium / high |
| `rag.top-k` | 5 | |
| `rag.chunk-size` / `chunk-overlap` | 500 / 80 | |
| `rag.index-name` | `idx:chunk` | |
| `mcp.enabled` | true | |
| `mcp.servers[].transport` | — | stdio / http |
| `mcp.tool-timeout` | 30s | |
| `mcp.allowed-tools` | 空 | 空=全部允许，生产建议白名单 |

**预置账号（写在 profile 里，不在基础档）**

| 档位 | 做法 |
|---|---|
| `application-dev.yml` | 直接写死开发用账号与明文密码，方便本机调试；日志级别 DEBUG |
| `application-prod.yml` | 用户名写死，密码走环境变量占位（如 `${ALICE_PASSWORD}`），**禁止明文** |

`BootstrapUserSeeder` 对每条配置执行 `SETNX user:name:{username}`：成功则写入用户 Hash，失败则跳过并记 INFO 日志「已存在，跳过」。因此**改配置里的密码不会重置已有账号**——需要改密码时直接改 Redis 或删号后重启。

**pom 需增减**：加 `validation`、`data-redis`、`actuator`、`configuration-processor`、`mcp:0.14.1`、`spring-security-crypto`、`java-jwt:4.4.0`、`poi-ooxml`（doc/docx 用）；`webmvc` 与 `webmvc-test` 保持不变；`java.version` 改 21。

---

## 10. 里程碑

| 阶段 | 内容 | 验收 |
|---|---|---|
| M0 ✅ | pom 改 Java 21 + 补依赖、基础档与 `-dev`/`-prod` profile、删 `static`/`templates`、`LlmConfig` 装配 RestClient、首次 commit | 已验收：`./mvnw test` 通过，启动后 `GET /health` 返回 `{"status":"UP"}` |
| M1 | `domain/model` + `domain/user` + `domain/tool` + `SessionRepository` + `ErrorCode`/`AgentException` | 编译通过，字段定稿 |
| M2 | 认证：`RedisUserStore`（含 SETNX）+ `BootstrapUserSeeder` + `LoginService` + `TokenService` + `AuthController` + `AuthInterceptor` | 启动预置账号可登录拿 token，带 token 访问受保护接口通过、无 token 被拒 |
| M3 | 定 `Api` 契约 → `AbstractApiImpl` 通用逻辑 → `DeepseekApiImpl` 非流式 → `ChatService` → `POST /chat` | 带 token 的 curl 能拿到回答 |
| M4 | SSE 端点 + 虚拟线程 + `reasoning`/`content` 分流 | 思考流与答案流分离可见 |
| M5 | `ReActLoop` + 本地 `Tool` | 模型能自主调一个本地工具 |
| M6 | MCP provider/invoker + 白名单 + 审计 | 接入 filesystem server 成功调用 |
| M7 | `TextParserImpl` + `ParserFactory.get` + `IngestionService` + `RetrievalService` + `Citation` | 上传 md 后回答能引用原文 |
| M8 | Redis 会话持久化、滑动窗口、限流 | 多轮上下文正确，会话按用户隔离 |

---

## 11. 风险

| # | 事项 |
|---|---|
| 1 | **Redis 必须有 query engine**（Redis Stack / Redis ≥ 8），否则 RAG 做不了 |
| 2 | **Jackson 2 / 3 混用**：Boot 4 默认 Jackson 3（`tools.jackson`）；MCP SDK 0.14.1 依赖 Jackson 2（`com.fasterxml.jackson`）。手搓 LLM 解析统一注入 Jackson 3 的 `JsonMapper`，**禁止**自己 `new` Jackson 2 的 `ObjectMapper` |
| 3 | 本机 Maven 镜像 `alimaven` 与 `~/.m2` 内 `_remote.repositories` 的 `central` 来源冲突，离线构建失败，需联网 `./mvnw -U` |
| 4 | `RestTemplate` 自 Spring Framework 7.1 起已 `@Deprecated(forRemoval=true)`；本项目改用同源阻塞方案 **`RestClient`**（`exchange` 拿原始流，不引 Reactor） |
| 5 | MCP SDK 本地可用版本 0.14.1，偏旧；升级需确认 `mcp-core` 同版本可得 |
| 6 | **用户存 Redis 无事务、无关系约束**，并发建号靠 `SETNX` 保证唯一性，只覆盖"首次创建"场景 |
| 7 | **改配置不会改密码**：`SETNX` 只建不改。运维改密码必须直接操作 Redis，否则会误以为重启生效 |
| 8 | **JWT secret 一旦泄露等于全部账号失守**；多实例部署必须共享同一 secret，轮换需同时保留新旧两个 key 的校验窗口 |
| 9 | `Parser` 端口签名含 `MultipartFile`，与 Spring MVC 绑定，无法脱离 MVC 复用——当前可接受 |
| 10 | 包名 `com.agent.agent` 有 stutter；`adapter.api.Api` 存在包/类同名，`import` 时注意 |
| 11 | `.gitignore` 第 1 行忽略了 `HELP.md`，建议移除 |
