# AGENT.md

> 聊天 Agent 后端平台 · vibe coding 参考
>
> 状态：**M4 已完成并提交；M5 已完成（提交 `eaf1b35`，提交信息写的是 m4）；M6 已完成（2026-12-10，未提交）**。`domain` 三层、`common/exception`、认证链路（`application/login`、`adapter/controller`、`adapter/data`、`common/security`、CORS）与对话链路（`application/chat`、`adapter/api`、`POST /chat`、`POST /chat/stream`）全部落地，均有单测。M4 之后又补了**服务端 system prompt**（`prompts/system.md` 模板 + 可配置覆盖）、**SSE 心跳**（注释帧）与 **`llm.thinking.*` 请求接线**。M5 全链路已通：`ToolRegistry`、`GET /tools`、`run_command`、`ToolExecutor`、`ReActLoop`，以及模型侧的 `tools` / `tool_calls` 协议。M6 已通：**MCP 外部工具接入**（stdio / Streamable HTTP、启动注册、双层白名单、超时/截断/审计、stdio 环境隔离）。仍未实现：`Parser` 族与工厂（返回假值，业务逻辑为零）、`adapter/rag`（M7）。
> 进度：**M0 / M1 / M2 / M3 / M4 / M5 / M6 已完成**。commit 对应：M0 = `4cd28c8`、`d6b5c6f`；M1 = `19cf76c`、`419c5a1`；M2 = `d977c6c`；M3 = `15d2cbf`；M4 = `5d237b8`；M5 = `eaf1b35`（提交信息写的是 m4）；**M6 已完成（未提交）**。
> 本文档只描述**做什么、放哪里、按什么规则写**。

---

## 1. 项目定位

纯后端的聊天 Agent 平台。面向个人/小团队自用：把订阅的 API Key 变成自己服务器上的 AI 服务，供本地网页与手机 App 访问。

在大模型之上做一层可控的推理编排：多用户登录、思维链流式输出、MCP 外部工具、Redis 向量检索的简单 RAG。

**不做**：前端 UI、公开注册、计费与配额、权限分级（用户不分级，所有账号权限相同）、多模态。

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
| 流式 | MVC `SseEmitter` + 虚拟线程（M4 已落地） | `spring.threads.virtual.enabled=true` |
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
- 端口（接口）默认放 `domain`；纯 I/O 端口（如 Parser）放 `adapter` 自身包内即可。
- **用例级出站端口**（如 LLM 调用）放 `application` 对应包，由 adapter 实现：它描述"应用需要外部提供什么"，不是业务概念，不塞进 domain。
- 上游错误（LLM / MCP / Redis / 解析）必须转译成本项目 `ErrorCode`，禁止原样透出。
- **所有业务数据按 `userId` 隔离**：知识库文档、RAG 分块都必须带归属，禁止跨用户读写。
- **会话历史不落后端**：聊天记录由客户端保存（网页 `localStorage` / App 本地文档），请求自带 `messages[]`。
  因此后端**无状态**：不生成会话 id、不回写历史、不跨请求记忆；`ChatService` 每次调用都是一次性的。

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
├── config/                                      ✓（LLM + 认证 + CORS + 流式执行器）
│   ├── LlmConfig.java                           ✓ llmRestClient（JdkClientHttpRequestFactory）/ llmStreamRestClient（SimpleClientHttpRequestFactory，读超时=空闲超时）；JsonMapper 用 Boot 自动装配，不自己 new
│   ├── StreamConfig.java                        ✓ chatStreamExecutor：一连接一虚拟线程
│   ├── ToolConfig.java                          ✓（M5）ToolRegistry Bean + 按开关注册本地工具
│   ├── RedisConfig.java                         ✗ 连接工厂 + 启动建向量索引
│   ├── McpClientConfig.java                     ✓（M6-2）MCP 客户端 / 映射器 / 调用器 Bean；连接/注册归 McpToolProvider
│   ├── AuthConfig.java                          ✓ 拦截器注册 + 免鉴权路径白名单
│   ├── CorsConfig.java                          ✓ 跨域来源白名单与预检（WebMvcConfigurer）
│   └── properties/
│       ├── LlmProperties.java                   ✓ llm.*
│       ├── ChatProperties.java                  ✓ chat.*（条数 / 字符上限）
│       ├── SseProperties.java                   ✓ chat.stream.heartbeat（SSE 心跳间隔）
│       ├── PromptProperties.java                ✓ prompt.system / prompt.file（服务端提示词来源）
│       ├── ToolProperties.java                  ✓（M5）tool.*（轮次 / 单轮条数 / 超时 / 输出上限 / shell 白名单）
│       ├── RagProperties.java                   ✗ rag.*
│       ├── McpProperties.java                   ✓（M6-1）mcp.*（启动期校验 + env/headers 打码）
│       ├── McpServerTransport.java              ✓（M6-1）stdio / http
│       ├── AuthProperties.java                  ✓ auth.*（预置账号、锁定策略）
│       ├── JwtProperties.java                   ✓ jwt.*（secret 长度校验、TTL）
│       └── CorsProperties.java                  ✓ cors.*（来源白名单、预检缓存）
│
├── adapter/
│   ├── controller/                              ✓
│   │   ├── AuthController.java                  ✓ 登录 / 刷新 / 登出 / me（**无注册**）
│   │   ├── ChatController.java                  ✓ POST /chat（同步）+ POST /chat/stream（SSE）
│   │   ├── SseStreamBridge.java                 ✓ AgentEvent → SSE 帧；finished / aborted 两个状态
│   │   ├── ToolController.java                  ✓ GET /tools 工具清单（M5）
│   │   ├── KnowledgeController.java             ✗ 知识库上传/删除
│   │   └── dto/                                 ✓
│   │       ├── LoginRequest.java                ✓ username / password（@NotBlank）
│   │       ├── TokenResponse.java               ✓ 令牌响应 + RefreshRequest（刷新/登出共用）
│   │       ├── CurrentUserResponse.java         ✓ id / username / createdAt（不含密码哈希）
│   │       ├── ChatRequest.java                 ✓ messages[].role / content，@Valid 校验
│   │       ├── ChatResponse.java                ✓ content / reasoning / finishReason
│   │       ├── ToolInfoResponse.java            ✓ name / description / parameters（schema 已解析成对象）
│   │       └── AgentEventDto.java               ✗ 不再需要：SSE 数据直接用 Map 由 SseEmitter 序列化
│   │
│   ├── api/                                     ✓ 手搓 LLM 调用
│   │   ├── Api.java                             ✓ 3 方法：provider() + chat() + chatStream()
│   │   ├── ApiFactory.java                      ✓ 按 provider() 索引 + LlmClient 路由 + 启动校验
│   │   └── impl/
│   │       ├── AbstractApiImpl.java             ✓ 配置校验 / HTTP / 错误码转译 / SSE 流读取（UTF-8、只认 data:、[DONE] 终止）
│   │       └── DeepseekApiImpl.java             ✓ reasoning / content 分流；tools、tool_calls（流式按 index 聚合）
│   │
│   ├── parser/                                  ✓ 外部文本文件解析
│   │   ├── Parser.java                          ✓ 3 方法：canParse(MultipartFile)/canParse(String)/parse(MultipartFile)
│   │   ├── ParserFactory.java                   ✓ @Component + Map<String,Parser>，**缺查找方法**
│   │   └── impl/
│   │       ├── AbstractParserImpl.java          ✓ **返回假值，需改抛异常**
│   │       └── DocParserImpl.java               ✓ @Service，继承假值
│   │
│   ├── tool/                                    ✓（M5）本地工具
│   │   └── shell/
│   │       ├── InvalidCommandException.java     ✓ 命令不合法（模型写错命令，翻成 isError 结果）
│   │       ├── CommandLine.java                 ✓ 切参 + 拒绝 shell 元字符
│   │       └── ShellTool.java                   ✓ run_command：ProcessBuilder、合并输出、超时杀进程树
│   │
│   ├── data/                                    ✓
│   │   ├── RedisUserStore.java                  ✓ 用户读写（实现 UserRepository），含 SETNX 建号 + 失败回滚
│   │   ├── RedisRefreshTokenStore.java          ✓ 刷新令牌（键存 SHA-256 摘要，GETDEL 一次性消费）
│   │   ├── RedisLoginAttemptStore.java          ✓ 登录失败计数（Lua 原子 INCR + EXPIRE）
│   │   ├── RedisVectorStore.java                ✗ FT.CREATE / FT.SEARCH
│   │   └── RedisDocumentStore.java              ✗ 文档元数据
│   │
│   └── mcp/                                     ✓（M6）
│       ├── McpClientFactory.java                ✓ Server → 未初始化 McpSyncClient（测试替身点）
│       ├── SdkMcpClientFactory.java             ✓ stdio / http transport、超时、stderr 消费
│       ├── ConfinedStdioClientTransport.java    ✓ stdio 子进程环境变量白名单
│       ├── McpSchemaMapper.java                 ✓ McpSchema.Tool → 名字 / 描述 / schema 原文
│       ├── McpToolInfo.java                     ✓ 注册前的工具元数据
│       ├── McpResultMapper.java                 ✓ CallToolResult → ToolResult（图片/二进制只占位）
│       ├── McpTool.java                         ✓ Tool 包装（原名、source=mcp:<server>）
│       ├── McpToolProvider.java                 ✓ tools/list → ToolRegistry、白名单、关闭
│       └── McpToolInvoker.java                  ✓ tools/call、异常 → isError / ErrorCode
│
├── application/                                 ✓（login / chat 已完成：M2 / M3 / M4）
│   ├── login/                                   ✓ ★ 登录相关
│   │   ├── LoginService.java                    ✓ 登录 / 刷新 / 登出 / 当前用户用例
│   │   ├── TokenService.java                    ✓ JWT 签发与校验、refresh 旋转
│   │   ├── TokenPair.java                       ✓ access + refresh + expiresIn + userId
│   │   └── BootstrapUserSeeder.java             ✓ 启动时按配置 SETNX 预置账号
│   ├── chat/                                    ✓ ★ 对话用例（M3 同步 / M4 流式）
│   │   ├── ChatService.java                     ✓ 校验 messages[]（prepare，含 system prompt 注入）→ chat / stream，无状态
│   │   ├── LlmClient.java                       ✓ 出站端口：chat + chatStream
│   │   ├── ChatCommand.java                     ✓ 输入：messages[]
│   │   ├── ChatResult.java                      ✓ 输出：message + usage + finishReason
│   │   ├── SystemPromptProvider.java            ✓ prompt.system 优先，否则读 prompts/system.md；都没有就不发 system
│   │   └── StreamAbortedException.java          ✓ 下游已断开，读循环必须停
│   ├── react/                                   ✓（M5）★ 推理循环
│   │   ├── ReActLoop.java                       ✓ 思考 → 工具 → 观察，轮次 / 单轮条数上限；done 只发一次
│   │   ├── ToolExecutor.java                    ✓ 工具名白名单 / 超时（含宽限）/ 截断 / 审计日志（带 source）
│   └── rag/
│       ├── IngestionService.java                ✗ 解析 → 切分 → 向量化 → 入库
│       └── RetrievalService.java                ✗ KNN 召回 → 拼提示词
│
├── domain/
│   ├── user/                                    ✓ ★ 登录相关
│   │   ├── User.java                            ✓ record：id / username / passwordHash / createdAt，构造期校验并拒收明文
│   │   ├── UserRepository.java                  ✓ 端口：findById / findByUsername / createIfAbsent
│   │   ├── RefreshTokenStore.java               ✓ 端口：save / consume（取走即删）/ revoke
│   │   └── LoginAttemptStore.java               ✓ 端口：failureCount / recordFailure / clear
│   ├── model/                                   ✓
│   │   ├── Message.java                         ✓ role / content / reasoning / toolCalls / toolCallId，构造期校验角色配对
│   │   ├── ToolCall.java                        ✓ id / name / arguments（不可变快照）
│   │   ├── ToolResult.java                      ✓ content / isError，ok() / error()
│   │   ├── AgentEvent.java                      ✓ sealed：7 种流式事件，对应 §8 的 SSE 事件名
│   │   └── Document.java                        ✓ id / userId / fileName / size / createdAt（仅元数据）
│   ├── tool/                                    ✓
│   │   ├── Tool.java                            ✓ 端口：name / description / parametersSchema / invoke / source（审计用）
│   │   └── ToolRegistry.java                    ✓ 注册（重名即炸）/ get（未命中抛）/ list（按名字排序）/ isValidName
│
└── common/
    ├── exception/                               ✓
    │   ├── ErrorCode.java                       ✓ 码名 + HTTP 状态 + 用户文案；AUTH_* / CHAT_* / TOOL_* / DOC_* …
    │   ├── AgentException.java                  ✓ 业务异常，detail 面向用户、cause 只进日志
    │   └── GlobalExceptionHandler.java          ✓ @RestControllerAdvice，异常 → ProblemDetail
    └── security/                                ✓
        ├── AuthInterceptor.java                 ✓ 校验 Bearer token（OPTIONS 预检放行），写入当前用户上下文
        ├── UserContext.java                     ✓ ThreadLocal 持有 userId，含异步/线程复用清理
        └── PasswordHasher.java                  ✓ 封装 BCrypt（hash / matches）

src/main/resources/
├── application.yml                              ✓ 公共项已补全（§9）
├── application-dev.yml                          ✓ 开发档：预置账号、调试日志（**被 .gitignore 忽略**，模板见 `application-dev.example.yml`）
├── application-prod.yml                         ✓ 生产档：密码走环境变量 `${ALICE_PASSWORD}`（同上，仅留 example）
├── redis/login-attempt.lua                      ✓ 登录失败计数脚本（INCR + EXPIRE 原子执行）
├── prompts/                                     ✓ system.md（示例模板；M5 的工具使用说明也写这里）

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
| **用户分级** | **不做，`User` 无 role 字段**。没有运行时的账号管理接口，也就没有「谁有权建号」的判定；数据一律按 `userId` 隔离，谁登录都只能看自己的知识库。`auth.bootstrap-users[]` 只写 `username` / `password` |
| **会话与历史** | **不存后端**。网页存 `localStorage`、App 存本地文档，后端无 `/sessions` 接口、无会话表、无服务端上下文；每个请求自带完整 `messages[]`，服务端算完就忘（契约见 §8） |
| 流式鉴权 | **只需 Bearer 头**，SSE 分片不携带 token，不需要 `?token=` 兜底 |
| **工具注册表** | `ToolRegistry` 是 **domain 具体类**（有状态的共享实例），不是端口；由 `config` 声明为单例 Bean 注入，domain 不引 Spring 注解。重名在启动期抛异常 |

---

## 5. 现有代码契约

### 5.1 `Api` 族（LLM 调用）

| 类型 | 现状 | 职责 |
|---|---|---|
| `Api` | ✓ 3 方法 | `provider()` + `chat(ChatCommand)` + `chatStream(ChatCommand, Consumer<AgentEvent>)`。`ChatCommand` / `ChatResult` / `AgentEvent` 是 `application/chat`、`domain/model` 的类型 |
| `AbstractApiImpl` | ✓ 公共逻辑 | 持有两个 `RestClient`（非流式 / 流式，按名注入）、`JsonMapper`、`LlmProperties.Provider`；构造期校验 `api-key` 非空；承载通用 HTTP / JSON / 错误码转译 / SSE 流读取（`streamJson`） |
| `DeepseekApiImpl` | ✓ 非流式 + 流式 | `@ConditionalOnProperty(prefix = "llm.providers.deepseek", name = "enabled", havingValue = "true")`；`provider()` 返回 `deepseek`；非流式处理 `reasoning_content` + usage，流式把 `delta.reasoning_content` / `delta.content` 分开发；请求按 `ChatCommand.tools()` 带 `tools`，非流式读 `message.tool_calls`，流式按 `index` 聚合 `delta.tool_calls`；默认 model / base-url |
| `ApiFactory` | ✓ 索引 + 路由 | 构造期按 `provider()` 建索引并校验 `llm.provider` 已加载；实现 `LlmClient`（`chat` 与 `chatStream` 都转发给当前厂商）；`get(String)` 未命中抛 `LLM_PROVIDER_UNSUPPORTED` |

**多厂商开关（§9）**：`llm.providers.<vendor>.enabled` 决定实现类是否加载（`@ConditionalOnProperty`），`llm.provider` 指定实际调用哪一家；配置的厂商未启用、或启用厂商的 `api-key` 为空，都在启动期失败。

**RestClient 流式实现要点**

- 请求体 `stream: true`，Header `Accept: text/event-stream`。
- 必须用 `restClient.post()...exchange((request, response) -> ...)` 读 `response.getBody()` 的 `InputStream` 逐行解析。
- **禁止** `retrieve().body(...)` / `body(String.class)` 取流式响应——会全量缓冲，流式失效。
- **流式客户端必须用 `SimpleClientHttpRequestFactory`（HttpURLConnection），不能用 JDK 客户端**。实测（2026-12-10）：
  `JdkClientHttpRequestFactory.setReadTimeout` 是**整条请求的总时限**——把读超时配成 5s、让上游每 1s 吐一片共 15s，
  流会在第 5 秒被掐断，且异常表现为 `ResourceAccessException: I/O error ... closed`，不是超时类型。
  HttpURLConnection 的 `setReadTimeout` 才是**空闲超时**（两次读到数据之间），配 5s 时同一条 15s 流可完整跑完。
- 只处理 `data:` 行，遇 `data: [DONE]` 终止。
- 工具调用分片按 `index` 聚合（首片带 `id` / `name`，后续只追加 `arguments` 字符串片段），拼完才发 `ToolCallRequested`；**有 tool_calls 的轮次不发 `done`**，由 `ReActLoop` 在最后一轮发。
- 客户端断连时读循环要立刻停：`SseEmitter.send` 抛 `IOException`（含 `AsyncRequestNotUsableException`）
  → `SseStreamBridge` 转 `StreamAbortedException` → 适配器关上游连接并上抛。
- 容器侧的断连异常（`AsyncRequestNotUsableException`）由 `GlobalExceptionHandler` 单独吞掉：
  响应已提交且 `Content-Type: text/event-stream`，走兜底只会抛「No converter for ProblemDetail」二次异常。

> 实现落点：`AbstractApiImpl.streamJson`（`exchange` + 手动查状态码 + UTF-8 逐行 + `[DONE]` 终止）；
> `DeepseekApiImpl.chatStream`（reasoning / content 分流）；`ChatController.stream`（校验前置、`SseEmitter` 超时 0、
> `X-Accel-Buffering: no`、虚拟线程执行）；`SseStreamBridge`（事件映射 + finished/aborted 状态 + 错误收尾）。

### 5.2 `Parser` 族（外部文本文件解析）

| 类型 | 现状 | 目标职责 |
|---|---|---|
| `Parser` | 3 方法已定义 | `canParse(MultipartFile)` 看内容/MIME，`canParse(String)` 看扩展名，`parse` 返回纯文本 |
| `AbstractParserImpl` | 返回 `false`/`false`/`""` | 改抛 `UnsupportedOperationException`；可留公共工具（去 BOM、统一换行） |
| `DocParserImpl` | 继承假值 | 覆盖 doc/docx，需引入 `poi-ooxml` |
| `ParserFactory` | 只有 Map | 补 `get(MultipartFile file)`：遍历注册表，取第一个 `canParse==true` 的实现；无匹配抛 `AgentException(DOC_FORMAT_UNSUPPORTED)` |

**边界**：`parse` 只做「文件 → 纯文本」，不切分（切分归 `IngestionService`）、不向量化、不落库。解析失败必须抛异常，不许返回空串。

**待补实现**：`TextParserImpl`（txt/md，本期必需）、`PdfParserImpl`（可选，需 `pdfbox`）。

### 5.3 登录与用户（M2 已完成）

| 类型 | 归属 | 职责 | 状态 |
|---|---|---|---|
| `User` | `domain/user` | 纯领域对象：`id`、`username`、`passwordHash`、`createdAt`。**不存明文密码**；`create(...)` 生成 UUID 与 `createdAt`；校验在紧凑构造器里。**无 role 字段**（见 §4 决策） | ✓ |
| `UserRepository` | `domain/user` | 端口：`findByUsername`、`findById`、`createIfAbsent`（`SETNX` 语义，`false` 仅表示用户名已占用） | ✓ |
| `LoginService` | `application/login` | 登录、刷新、登出三个用例；密码校验与失败计数都在这里 | ✓ |
| `TokenService` | `application/login` | 签发 / 校验 access token；refresh token 落 Redis 以支持吊销 | ✓ |
| `BootstrapUserSeeder` | `application/login` | `ApplicationRunner`，启动时按 `auth.bootstrap-users` 用 `SETNX` 建号 | ✓ |
| `AuthController` | `adapter/controller` | `/api/v1/auth/**`，只做参数绑定与响应组装。**无 register** | ✓ |
| `AuthInterceptor` | `common/security` | 校验 `Authorization: Bearer`，解析出 `userId` 写入 `UserContext`，`afterCompletion` 清理 | ✓ |
| `PasswordHasher` | `common/security` | 封装 `BCryptPasswordEncoder`，禁止业务代码直接调用哈希库 | ✓ |

**`User` 的两条硬约束**（实现存储时不要绕过）

- 密码只以 BCrypt 哈希形式进 `User`：构造器校验「`$2a$/$2b$/$2y$` 开头、60 字符」，传明文直接 `IllegalArgumentException`。哈希由 `PasswordHasher` 算，比对由 `LoginService` 做。
- 字段非法属于**编程错误**，抛 `IllegalArgumentException` 而不是 `AgentException`——`AgentException` 留给可返回给客户端的业务错误（M1 建）。

**认证方案（定案）**

| 项 | 决定 |
|---|---|
| 账号来源 | **不开放注册**。配置预置（dev/prod）+ 运维手工写 Redis |
| 预置方式 | 启动时遍历 `auth.bootstrap-users`，对每个用户名执行 `SETNX user:name:{username}`：已存在则跳过，**不覆盖、不重置密码** |
| 密码存储 | BCrypt（cost 10），在 seeder 里对配置中的明文现算哈希，配置不落库 |
| 令牌 | JWT（HS256），`sub` = userId，`exp` = 15 分钟 |
| 刷新 | refresh token（不透明随机串）存 Redis，7 天，登出即删；**键是 SHA-256(令牌)**，Redis 内容泄露拿不到可用凭证 |
| 传递 | `Authorization: Bearer <accessToken>`，**所有接口统一**，含 `/chat/stream` |
| 免鉴权路径 | `/api/v1/auth/login`、`/api/v1/auth/refresh`、`/api/v1/auth/logout`、`/health`、`/actuator/**`、`/error` |
| 跨域预检 | `OPTIONS` 一律不鉴权（不带凭证、触达不到业务）；放行来源由 `cors.allowed-origins` 决定，见 §8 / §9 |
| 用户存储 | **Redis**（`user:{id}`、`user:name:{username}`），不引入关系库 |

> 用户存 Redis 是当前的简单选择：项目已依赖 Redis，不额外引数据库。若后续要复杂查询/多表关联，再迁 `spring-boot-starter-data-jpa`。

### 5.4 `Tool` 族（工具端口与注册表）

| 类型 | 现状 | 职责 |
|---|---|---|
| `Tool` | ✓ 5 方法 | 端口：`name` / `description` / `parametersSchema` / `invoke(Map)` + `source()`（审计与 `/tools` 展示，默认 `local`）。本地工具（M5）与 MCP 工具（M6）**共用同一接口** |
| `ToolRegistry` | ✓ 注册 + 查找 | domain 具体类：`register` 校验名字与必填项、重名抛 `IllegalStateException`；`get` 未命中抛 `IllegalArgumentException`；`list()` 按名字排序、不可修改 |
| `ToolResult` | ✓ `domain/model` | `content` + `isError`，配套 `ok()` / `error()`。**工具跑完了但报错**用 `isError = true`；**调用压根没发生**（超时、依赖不可用）才抛异常 |

**三条口径（写实现时别绕开）**

- `parametersSchema()` 返回 JSON Schema **原文**（如 `{"type":"object",...}`），不是对象树：domain 不引 Jackson（§3），MCP 的 `tools/list` schema 可原样透传，不经二次编码。
- `invoke` 收 `Map<String, Object>`——已解析的 JSON 对象；空参传空 Map，**不传 `null`**；工具内不要再解析 JSON 文本。
- 超时、返回体大小上限、白名单、审计日志**不在 `Tool` 里**，全部归调用方（§7.3）。策略放工具实现里，就得每个工具重写一遍，且容易漏。

> 工具名同时是注册键与模型看到的 function name，按 `[A-Za-z0-9_-]{1,64}` 校验（与 OpenAI function calling 一致）：空格 / 中文 / 超长在启动期拦下，不留到上游报 400。

**M5 的调用链（已落地）**：`ToolRegistry`（注册）→ `ToolExecutor`（查表 / 工具名白名单 / 超时 / 输出截断 / 审计）→ `Tool.invoke`。`Tool` 只负责「怎么执行」，策略不放进去；本地工具与 M6 的 MCP 工具共用 `ToolExecutor` 这一套。

唯一例外是**终端工具的命令级白名单**：`run_command` 的参数是 argv，只有它自己懂「这条命令能不能跑」，所以 `allowed-commands` 留在 `ShellTool` 里；工具名白名单、超时、输出上限、审计仍在调用方。两者别混成一层。

### 5.5 `domain/model` 族（对话与知识库模型）

| 类型 | 字段 | 关键约束 |
|---|---|---|
| `Message` | `role` / `content` / `reasoning` / `toolCalls` / `toolCallId` | 角色与附加字段配对校验（见下）；`reasoning` 无思考时为 `null`，**不用空串**（空串会和「吐了空白思考」混） |
| `ToolCall` | `id` / `name` / `arguments` | 参数是**不可变快照**，保留键顺序，允许 `null` 值 |
| `ToolResult` | `content` / `isError` | 工具报错 → `isError = true`；调用压根没发生 → 抛异常 |
| `AgentEvent` | sealed：`Reasoning` / `Content` / `ToolCallRequested` / `ToolCallFinished` / `Citation` / `Done` / `Failed` | 与 §8 的 SSE 事件一一对应；`Done` 与 `Failed` 互斥且必为最后一帧 |
| `Document` | `id` / `userId` / `fileName` / `size` / `createdAt` | `userId` 必填（**不允许孤儿文档**）；只存元数据，正文在向量库 |

**`Message` 的配套规则（构造期强制，别绕过去拼）**

- `SYSTEM` / `USER`：正文不能为空白；带 `toolCalls` 或 `toolCallId` 直接抛。
- `ASSISTANT`：正文可为空，但**正文与 `toolCalls` 不能同时为空**——模型不可能既没说话也没调工具。
- `TOOL`：必须带 `toolCallId`；正文可为空（工具成功但无输出）。
- 优先用工厂：`user()` / `system()` / `assistant(content, reasoning)` / `assistantCallingTools(calls, reasoning)` / `tool(callId, content)`；直接 `new` 只留给反序列化。

**两处刻意的实现选择**

- `AgentEvent` 用 **sealed + record** 而不是「一个类 + 类型枚举 + 一堆可空字段」：七种事件载荷完全不同，塞一个类里就只能靠字段可空表达「没有那个字段」，校验被推给每个读取方。sealed 让 `switch` 穷举编译期检查——新增事件时所有分发处不补齐就编译不过（`AgentEventTest` 里那个不带 `default` 的 switch 就是干这个的）。
- `ToolCall` 的参数用 `LinkedHashMap` + `unmodifiableMap`，**不用 `Map.copyOf`**：JSON 参数允许 `null` 值（`Map.copyOf` 会 NPE），且键顺序影响回放时提示词的稳定性。

### 5.6 `common/exception`（错误码与统一出口）

| 类型 | 职责 |
|---|---|
| `ErrorCode` | 枚举：码名（**即对外契约**）+ `HttpStatus` + 面向用户的默认文案；`isServerSide()` 决定日志级别 |
| `AgentException` | 携带 `ErrorCode` 的 `RuntimeException`；`detail` 覆盖默认文案，上游原文只能进 `cause` |
| `GlobalExceptionHandler` | `@RestControllerAdvice`；所有异常 → RFC 9457 `ProblemDetail` |

**错误响应（所有接口统一）**

```json
{ "status": 401, "detail": "用户名或密码错误", "code": "AUTH_INVALID_CREDENTIALS" }
```

校验失败额外带数组：`"errors": ["messages：不能为空"]`。

**分工：别用错异常类型**

- `IllegalArgumentException` / `IllegalStateException` = **编程错误**（空白用户名、明文当哈希、工具名非法、重名注册）→ 没有对应的对外码，落到兜底 500，属于「该改代码」；
- `AgentException` = **可返回给客户端的业务错误**（登录失败、上下文超限、上游超时、工具白名单）→ 必须有码、有文案。

**三条纪律**

- **兜底不外泄**：`Exception` handler 只回固定文案「服务内部错误」，异常信息与堆栈只进日志。把 `ex.getMessage()` 写进响应，等于把 Redis 键、上游地址送上公网。
- **404 / 405 / 415 不能被吞**：只写一个 `Exception` handler 会把框架的 `NoResourceFoundException` 变成 500，所以逐一显式处理。
- **流式例外**：`/chat/stream` 响应头一旦发出就改不了状态码，中途错误走 SSE 的 `error` 事件（`{"code","message"}`），不走 `ProblemDetail`。

**码表分组**：`AUTH_*`（含 `AUTH_ACCOUNT_LOCKED`）、请求形状（`VALIDATION_FAILED` / `INVALID_REQUEST_BODY` / `INVALID_REQUEST` / `PAYLOAD_TOO_LARGE` / `RESOURCE_NOT_FOUND` / `METHOD_NOT_ALLOWED` / `UNSUPPORTED_MEDIA_TYPE`）、`CHAT_*`、`LLM_*`、`TOOL_*`、`DOC_*` + `RAG_UNAVAILABLE`、`STORAGE_UNAVAILABLE` / `RATE_LIMITED` / `INTERNAL_ERROR`。

新增码的两条规矩：**一码一文案**（文案重复，排查时分不清走了哪条路径）；**登录失败只有一个码**（不区分「用户不存在」与「密码错」，防账号枚举）。

---

## 7. 核心能力

### 7.1 认证与用户

- **账号只能由配置预置或运维手工写入**，系统内没有注册入口。
- **用户不分级**：没有 role 字段，也没有管理员特权接口；`admin` 与普通账号的唯一差别是密码谁设的。
- 新增用户 = 在 `application-dev.yml` / `application-prod.yml` 的 `auth.bootstrap-users` 里加一条，然后重启。重启对已存在账号无副作用（`SETNX`）。
- 登录失败计数存 Redis，连续 5 次锁 15 分钟，防爆破。
- 浏览器跨域走 CORS 白名单（`cors.allowed-origins`），默认只放行本机端口；`OPTIONS` 预检不鉴权，实际请求照常校验 Bearer。
- 所有业务接口经 `AuthInterceptor`，从 `UserContext` 取 `userId`；**禁止**从请求参数里读 userId。
- 知识库文档、RAG 分块、登录失败计数按 `userId` 隔离，键前缀带用户 id；会话历史不落后端（见 §7.5）。

### 7.2 思维链

- 请求侧开关：`llm.thinking.enabled`、`reasoning-effort`（`low` / `medium` / `high` / `max`）。
- 响应侧读厂商 `reasoning_content`；不支持则留空，**不伪造**。
- 思考与答案走**不同 SSE 事件**，永不复用同一字段。
- 多轮对话时 `reasoning` **不回灌**进上下文（多数厂商要求剔除），只保留给前端渲染。

> 现状：已接线。适配器把开关落成 OpenAI 兼容请求体的 `reasoning_effort`：`enabled=true` 发配置的强度（`medium` 由 DeepSeek 映射为 high），`enabled=false` 发 `none` **显式关闭**——不省略参数，否则会回到上游默认的「开启思考」。强度在 `LlmProperties.Thinking` 构造期校验，写错在启动期失败，不会拖到第一次对话才被上游报 400。

> **thinking 模式下工具调用是例外**：普通回答的 `reasoning` 仍然不回灌；但回灌**带 `tool_calls` 的 assistant 消息**时必须把 `reasoning_content` 原样带上，否则 DeepSeek 直接 400（实测 2026-12-10：`The reasoning_content in the thinking mode must be passed back to the API`）。`DeepseekApiImpl.toWireMessages` 只为这类消息补 `reasoning_content`；流式路径由 `ReActLoop` 累积 reasoning 增量后再回灌。对外的事件契约不变（思考与答案仍是不同事件）。

### 7.3 MCP

- 传输：`stdio`（本地子进程）、`http`（Streamable HTTP）；旧版 SSE 不在 M6 范围。
- 启动时 `tools/list`（按 cursor 分页拉全）→ 包装成 `Tool` → 注册进 `ToolRegistry`。
- **注册入口唯一**：都走 `ToolRegistry.register`；两个 server 撞名会在启动期抛异常，不静默覆盖。工具名不合法（不匹配 `[A-Za-z0-9_-]{1,64}`）跳过并 WARN，不让第三方工具名把服务卡住。
- 用 SDK 的 **sync** 客户端，保持全链路阻塞风格。
- **安全底线**：`mcp.allowed-tools` 注册期白名单（未显式允许不注册）、单次调用受 `tool.call-timeout`（默认 15s，执行器再加 2s 宽限）、输出由 `ToolExecutor` 统一截断、每次调用写审计日志（含 `userId` 与 `source=mcp:<server>`）；stdio 子进程只继承运行必需的环境变量（§11 #28）。
- **生命周期**：`McpToolProvider` 在 `SmartInitializingSingleton` 阶段连接并注册，早于 Web 端口开放；`mcp.fail-fast=false` 时跳过起不来的 server，撞名始终失败；`@PreDestroy` 关闭 client 与子进程。

> 现状（2026-12-10，M6 已完成）：`McpProperties` / `McpClientConfig` / `McpClientFactory` / `McpSchemaMapper` / `McpResultMapper` / `McpTool` / `McpToolProvider` / `McpToolInvoker` 均已落地，单测覆盖注册、白名单、撞名（含与本地工具撞名）、fail-fast、分页、关闭与异常翻译。`McpStdioIntegrationTest`（`-Dmcp.it=true`）用独立 JVM 的 fixture server 覆盖真实 stdio、显式 env 透传与真实杀子进程；`McpHttpIntegrationTest` 用嵌入式 Tomcat 覆盖真实 Streamable HTTP。另用 `@modelcontextprotocol/server-filesystem` 1.0.0 + 本地假上游走通了 `POST /chat` 与 `/chat/stream`（`tool_call` → `tool_result` → `content` → `done`），`GET /tools` 返回 `source=mcp:filesystem`。全量 406 项通过（10 项 Redis、3 项 stdio MCP、1 项 HTTP MCP 默认跳过；`-Dmcp.it=true` 时 4 项 MCP 集成也跑）。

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

### 7.5 会话与上下文（客户端持有）

**后端不存聊天历史。** 网页把会话列表与消息放进 `localStorage`，App 存本地文档（或 SQLite）；两边格式自定，后端不感知存储形态，也没有会话表、没有 `/sessions` 接口。

| 项 | 约定 |
|---|---|
| 会话 id | **由客户端生成**，仅用于前端本地索引；后端不接收、不返回、不校验 |
| 请求内容 | 每轮带 `messages[]`（`role` + `content`），数组顺序即上下文顺序，最后一条必须是 `user` |
| system prompt | **服务端拼**：`prompt.system` 或 `prompts/system.md`（RAG 召回片段 M7 拼进来）。客户端传来的 `system` 消息一律拒绝，**不允许**覆盖服务端提示词 |
| `reasoning` | 不回灌（§7.2）。客户端即使保存了思考过程，下一轮也**不得**放进 `messages[]` |
| 限额 | `chat.max-messages`（默认 40）、`chat.max-context-chars`（默认 100000）在 `ChatService` 入口校验，超限抛业务错误，不发给上游 |
| 无记忆 | 两次请求之间没有任何服务端状态；想「记住上次」只能靠前端把历史带回来 |

> 现状：system prompt 已落地——`SystemPromptProvider` 启动时读 `prompt.system`，为空则读 `prompts/system.md`；
> `ChatService.prepare` 把它插到客户端消息之前。**校验只算客户端带来的消息**，提示词不占条数/字符额度。
> 客户端传 `system` 仍会被 400 拒绝，无法覆盖。

**取舍**：换来零服务端状态——不用建会话表、不用做迁移、用户清缓存即「删除全部记录」，隐私留在自己设备上；代价是换设备看不到旧对话、服务端无法搜索或审计对话内容、上下文可能被客户端篡改（服务端只校验形状与长度，不保证历史真实性）。

### 7.6 本地终端工具（M5，流程已定）

M5 只做一条最小闭环：**模型能自己调一条终端命令、看到输出、再决定下一步**。工具名 `run_command`；它不是通用 shell 沙箱，也不做远程执行。

**运行流程（一次请求内；同步与流式共用一套）**

```
prepare（校验 + system prompt，不变）
  │
  └─ ReActLoop.run
       round = 0
       while true:
         if round++ >= tool.max-rounds → TOOL_LOOP_EXCEEDED
         result = LlmClient.chat | chatStream(messages, tools = registry.list())
         ├ 没有 tool_calls → 发 done，返回 result
         └ 有 tool_calls：
              messages += assistant(tool_calls)          // 正文可为空
              for call in tool_calls（顺序执行）:
                  emit tool_call
                  toolResult = ToolExecutor.invoke(call) // 白名单 → 超时 → 截断 → 审计
                  emit tool_result
                  messages += tool(call.id, toolResult)
              continue
```

**三条不变量**

- **`done` 只发一次**，在最后一轮。有 `tool_calls` 的轮次由 `ReActLoop` 收尾，适配器不发 `done`——否则客户端会在工具还没跑完时收到「结束」。
- **工具上下文不出服务端**：`assistant.tool_calls` / `role=tool` 只存在于这一轮循环；客户端上传的历史仍只收 `user` / `assistant`（M3 的校验不改），响应体也不回传工具消息。
- **`reasoning` 每轮推给前端；普通回答不回灌，带 `tool_calls` 的 assistant 消息例外**（§7.2）。

**终端工具的硬约束（实现时不能绕）**

| 约束 | 做法 |
|---|---|
| 默认关闭 | `tool.shell.enabled=false`。关闭 = 不注册 = 模型在 `tools` 里根本看不到 |
| 命令白名单 | `tool.shell.allowed-commands` 比的是 **argv[0]**，不是整行；空列表 = **启动失败**（开了工具却忘了配白名单，服务不该起来）。只放参数可控的具体命令，**别放解释器 / `env`**（见 §11 风险 23） |
| 不经过 shell | 自己按空白切参数（支持双引号），出现管道、重定向、`;`、`&`、`$`、反引号、通配符、括号、换行等元字符直接拒绝，返回 `isError=true` |
| 固定目录 | `tool.shell.work-dir`，启动期校验存在；模型不能指定 cwd |
| 硬超时 | `tool.call-timeout` 到点 `destroyForcibly`，并杀 `ProcessHandle.descendants()`（`mvn` / `git` 会派生孙进程，只杀父进程会留孤儿） |
| 输出上限 | 合并 stdout/stderr，超 `tool.max-output-chars` 截断并标注；不把整份构建日志灌进上下文 |
| 审计 | 每次调用记一条 INFO：`userId`、工具名、命令、退出码、耗时；命令串截断，避免日志爆掉 |

**为什么不给模型一个完整 shell**：M7 会把文档内容喂给模型，提示词注入就可能变成任意命令执行。白名单 + 无元字符把「模型乱来」限制在几条命令里；需要更多能力就显式加白名单，而不是把闸门拆了。风险见 §11。

> 现状：**M5 已完成（2026-12-10）**。`GET /api/v1/tools` 可用；`run_command` 有白名单、元字符拒绝、固定工作目录、超时杀进程树、输出截断；`ToolExecutor` 负责超时/截断/审计；`ReActLoop` 接进同步与流式对话；`DeepseekApiImpl` 会发 `tools`、解析 `tool_calls`、按 `index` 聚合流式分片。已用真实 DeepSeek key 冒烟：模型自主发起 `run_command` → 工具执行 → 结果回灌 → 最终回答（流式按 `tool_call` → `tool_result` → `content` → `done` 顺序）。默认仍关闭（`tool.shell.enabled=false`）。

---

## 8. REST API 与 SSE

统一前缀 `/api/v1`。错误统一为 RFC 9457 `ProblemDetail`（形状与码表见 §5.6）。除 `/auth/login`、`/auth/refresh`、`/auth/logout` 外，全部需要 `Authorization: Bearer <token>`。

**跨域**：浏览器跨域先发 `OPTIONS` 预检。预检不带凭证，由 `CorsConfig` 直接应答（来源白名单见 §9）；`AuthInterceptor` 对 `OPTIONS` 一律放行，避免预检被拦成 401、无 `Origin` 的 `OPTIONS` 被拦成 500。非预检请求仍逐个校验 Bearer；401 / 429 响应同样带 `Access-Control-Allow-Origin`，前端才读得到 `code` 与 `Retry-After`。

| 方法 | 路径 | 鉴权 | 说明 |
|---|---|---|---|
| POST | `/auth/login` | 否 | 登录，返回 access + refresh |
| POST | `/auth/refresh` | 否 | 用 refresh 换新 access |
| POST | `/auth/logout` | 否 | 吊销 refresh token；执行它只需要 refresh token，access 过期后客户端仍必须能登出 |
| GET | `/auth/me` | 是 | 当前用户信息 |
| POST | `/chat` | 是 | 同步对话（请求体带完整 `messages[]`） |
| POST | `/chat/stream` | 是 | SSE 流式对话（同上）。**已实现** |
| GET | `/tools` | 是 | 工具清单（本地 + MCP）。本地工具 `source=local`，MCP 工具 `source=mcp:<server>`；**M6 已接入** |
| POST | `/knowledge/documents` | 是 | 上传文档（multipart/form-data）。**M7，未实现** |
| GET | `/knowledge/documents` | 是 | 文档列表（仅本人）。**M7，未实现** |
| DELETE | `/knowledge/documents/{id}` | 是 | 删除文档及向量。**M7，未实现** |
| GET | `/health` | 否 | 健康检查 |

> **没有 `/auth/register`**。账号由启动时配置预置，见 §5.3。
>
> **没有 `/sessions`**。聊天历史由客户端保存（§7.5），后端不提供会话读写接口。
>
> **当前状态（M6）**：`POST /chat`、`POST /chat/stream`、`GET /tools` 都已实现；`/tools` 会列出已注册的本地与 MCP 工具（`source` 区分来源）。上表标了 M7 的 3 条知识库路径**尚未实现**，现在调用统一返回 404 `RESOURCE_NOT_FOUND`。

**对话请求体**（`/chat`、`/chat/stream` 共用，`ChatRequest`）

```json
{
  "messages": [
    {"role": "user", "content": "解释一下快速排序"},
    {"role": "assistant", "content": "快速排序的思路是……"},
    {"role": "user", "content": "那它的平均复杂度呢？"}
  ]
}
```

- `messages` 非空，最后一条必须是 `user`；长度与字符数受 `chat.max-messages` / `chat.max-context-chars` 限制，超限返回业务错误而不是截断后照发（截断会悄悄改变用户意图）。
- 服务端**不回传**会话 id，也不保存本轮问答；响应只有答案本身。
- 想开新会话 = 前端自己换一个会话对象，请求里只带新的 `messages`。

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

> M5 起会真实产生 `tool_call` / `tool_result`（由 `ReActLoop` 驱动）；`citation` 的映射已经在 `SseStreamBridge` 里写好，等 M7 产生。
>
> **对话里的工具是服务端决定的**：客户端既不能指定工具，也传不了 `tool` 消息（`ChatService` 直接 400）；能调什么由 `ToolRegistry` 与 `tool.allowed-tools` 决定。
>
> **心跳**：`chat.stream.heartbeat`（默认 15s）会定时发一条 SSE 注释帧 `:ping`，防止反向代理把「模型思考期间长时间无数据」的连接判成空闲。注释行按 SSE 规范必须被客户端忽略，不属于上表的事件。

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
| `cors.allowed-origins` | `http://localhost:[*]`、`http://127.0.0.1:[*]` | 浏览器跨域来源模式：`*` 通配主机、`[*]` 通配端口；空列表 = 不开放跨域 |
| `cors.max-age` | 1h | 预检结果在浏览器里的缓存时长 |
| `chat.max-messages` | 40 | 请求侧 `messages[]` 条数上限，超限拒绝（只算客户端消息） |
| `chat.max-context-chars` | 100000 | 请求侧所有 `content` 合计字符上限（只算客户端消息） |
| `chat.stream.heartbeat` | 15s | SSE 注释帧间隔，防代理掐空闲连接；0 / 负数 = 关闭 |
| `prompt.system` | 空 | 内联 system prompt；非空时优先于 `prompt.file` |
| `prompt.file` | `classpath:prompts/system.md` | 提示词模板路径；文件不存在只 warn，按无提示词处理 |
| `llm.provider` | deepseek | 实际调用的厂商；必须是 `llm.providers` 中 `enabled=true` 的键 |
| `llm.providers.<vendor>.enabled` | deepseek: true | 是否加载该厂商实现类（`@ConditionalOnProperty`） |
| `llm.providers.<vendor>.base-url` | deepseek: `https://api.deepseek.com` | 厂商接口地址 |
| `llm.providers.<vendor>.api-key` | — | **dev 写 `application-dev.yml`（被 gitignore）；prod 走 `LLM_API_KEY`**；为空则启动失败 |
| `llm.providers.<vendor>.model` | deepseek: `deepseek-chat` | 该厂商默认模型 |
| `llm.embedding-model` | — | |
| `llm.embedding-dim` | 1536 | 必须与索引维度一致 |
| `llm.timeout` | 60s | 非流式 |
| `llm.stream-read-timeout` | 300s | 流式**空闲超时**（两次读到数据之间）；不是整条流的总时长 |
| `llm.thinking.enabled` | true | 请求侧是否让模型思考；关闭时发 `reasoning_effort=none` |
| `llm.thinking.reasoning-effort` | medium | low / medium / high / max；写错在启动期失败 |
| `rag.top-k` | 5 | |
| `rag.chunk-size` / `chunk-overlap` | 500 / 80 | |
| `rag.index-name` | `idx:chunk` | |
| `mcp.enabled` | true | 总开关；true + 空 `servers` = 不注册任何 MCP 工具 |
| `mcp.fail-fast` | true | server 初始化失败 → 启动失败；false = 跳过该 server 并 WARN |
| `mcp.init-timeout` | 30s | `initialize` 握手超时（含 npx 首次下载包）；单次调用仍受 `tool.call-timeout` 约束 |
| `mcp.allowed-tools` | 空 | 注册期白名单；空 = 全部允许，生产建议显式列出 |
| `mcp.servers[].name` | — | 诊断名，`[A-Za-z0-9_-]{1,32}` 且唯一；不参与 function name |
| `mcp.servers[].enabled` | true | 是否连接该 server；false 时跳过校验与连接 |
| `mcp.servers[].transport` | — | `stdio` / `http`（Streamable HTTP；旧版 SSE 不支持） |
| `mcp.servers[].command` | — | stdio 启动命令；Windows 上 `npx` 要写 `npx.cmd` |
| `mcp.servers[].args` | 空 | stdio 启动参数 |
| `mcp.servers[].env` | 空 | stdio 额外环境变量；不写则只继承 PATH / SystemRoot 等运行必需项 |
| `mcp.servers[].url` | — | http 地址，必须 `http(s)://` |
| `mcp.servers[].headers` | 空 | http 请求头，值支持 `${ENV}` 占位 |
| `tool.allowed-tools` | 空 | 允许模型调用的工具名；空 = 只受注册结果约束（本地工具；MCP 工具还要先过 `mcp.allowed-tools`） |
| `tool.max-rounds` | 5 | 一次请求里「模型 → 工具」的最大轮次，超过即失败 |
| `tool.max-calls-per-round` | 4 | 单轮最多执行几个工具调用；超出部分不执行，回一条错误结果给模型 |
| `tool.call-timeout` | 15s | 单次工具调用上限：执行器中断线程 + 工具内杀进程共用同一个值 |
| `tool.max-output-chars` | 8000 | 工具输出截断长度（超出部分丢弃并标注） |
| `tool.shell.enabled` | false | 注册 `run_command` 的开关；关闭时模型看不到它 |
| `tool.shell.allowed-commands` | 空 | 允许执行的命令（比 argv[0]）；空 = 全部拒绝 |
| `tool.shell.work-dir` | `${user.dir}` | 命令工作目录，启动期校验存在且是目录 |
| `tool.shell.charset` | UTF-8 | 读子进程输出的编码；Windows 控制台常是 GBK，乱码时改这里 |
| `tool.shell.max-command-chars` | 2000 | 单条命令长度上限（也用于审计日志截断） |

> 现状：`llm.thinking.*` 已绑定并接入请求体（见 §7.2）；`tool.*` 已由 `ToolProperties` 绑定并生效（§7.6），其中 `tool.max-calls-per-round` 在 M6-0 补上。`mcp.*` 已由 `McpProperties` 绑定并做启动期校验（M6-1），客户端工厂、工具注册与调用均已落地（M6-2 ~ M6-5）：配置 `mcp.servers` 后启动即连接并按 `mcp.allowed-tools` 注册工具。`rag.*` 仍没有类绑定（`RagProperties` 未创建）。`llm.embedding-model` / `embedding-dim` 已绑定进 `LlmProperties`，同样等 M7 才用到。

**多厂商**：新增一家 = 在 `llm.providers` 加一段 + 一个 `XxxApiImpl`（`@ConditionalOnProperty` 用同一前缀），`ApiFactory` 与 Controller 不用改。`llm.providers.<vendor>.enabled=false` 时该实现类不会进容器；`llm.provider` 指向未启用的厂商、或启用厂商的 `api-key` 为空，都在启动期抛异常。

**预置账号（写在 profile 里，不在基础档）**

| 档位 | 做法 |
|---|---|
| `application-dev.yml` | 直接写死开发用账号与明文密码，方便本机调试；日志级别 DEBUG |
| `application-prod.yml` | 用户名写死，密码走环境变量占位（如 `${ALICE_PASSWORD}`），**禁止明文** |

`BootstrapUserSeeder` 对每条配置执行 `SETNX user:name:{username}`：成功则写入用户 Hash，失败则跳过并记 INFO 日志「已存在，跳过」。因此**改配置里的密码不会重置已有账号**——需要改密码时直接改 Redis 或删号后重启。

**跨域来源**走环境变量 `CORS_ALLOWED_ORIGINS`（逗号分隔，如 `https://chat.example.com,https://admin.example.com`）覆盖 `cors.allowed-origins`；默认值只放行本机端口，够本地网页调试，生产不要把域名写进仓库。

**pom 现状（M0 已补齐）**：已含 `validation`、`data-redis`、`actuator`、`configuration-processor`、`mcp:0.14.1`、`spring-security-crypto`、`java-jwt:4.4.0`、`poi-ooxml:5.4.1`（doc/docx 用）；`webmvc` 与 `webmvc-test` 未动；`java.version` = 21。

---

## 10. 里程碑

| 阶段 | 内容 | 验收 |
|---|---|---|
| M0 ✅ | pom 改 Java 21 + 补依赖、基础档与 `-dev`/`-prod` profile、删 `static`/`templates`、`LlmConfig` 装配 RestClient、首次 commit | 已验收：`./mvnw test` 通过，启动后 `GET /health` 返回 `{"status":"UP"}` |
| M1 ✅ | `domain` 三包（`model` / `user` / `tool`）+ `common/exception`（`ErrorCode` / `AgentException` / `GlobalExceptionHandler`），均含单测 | 已验收：`./mvnw clean test` 全绿 |
| M2 ✅ | 认证：`RedisUserStore`（含 SETNX）+ `BootstrapUserSeeder` + `LoginService` + `TokenService` + `AuthController` + `AuthInterceptor` + CORS | 已验收：启动预置账号可登录拿 token，带 token 访问受保护接口通过、无 token 被拒；`OPTIONS` 预检 200；`./mvnw test -Dredis.it=true` 全绿 |
| M3 ✅ | 定 `Api` 契约 → `AbstractApiImpl` 通用逻辑 → `DeepseekApiImpl` 非流式 → `ChatService`（含 `messages[]` 校验）→ `POST /chat`；多厂商配置开关（§9） | 已验收：预置账号登录拿 token；带历史消息的 `POST /chat` 返回答案与思维链；无 token 401；空 messages / 末尾非 user / 超条数 / 超字符 400；上游 5xx 502。已用真实 DeepSeek key 冒烟（`deepseek-chat` / `deepseek-reasoner`），边界错误用假上游覆盖。2026-12-10 复核：`./mvnw test` 229 项全绿（10 项 Redis 集成测试跳过），并用本地假上游端到端复现上述全部验收项 |
| M4 ✅ | SSE 端点 + 虚拟线程 + `reasoning`/`content` 分流 | 已验收（2026-12-10，本地假上游 + 真实 HTTP）：`curl -N` 按序收到 `reasoning` → `content` → `done`，中文无乱码；无 token 401、空 messages 400（都在建连前，不进 SSE）；上游 500 → 200 + `error`/`LLM_UPSTREAM_ERROR`；上游静默超过 `stream-read-timeout=5s` → `error`/`LLM_TIMEOUT`；持续吐字 15s 的慢流不被 5s 配置掐断（证明读超时是空闲而非总时限）；`curl --max-time 2` 中断后日志只有一条「客户端已断开」，无二次异常。补充验收：心跳配 2s 时，15s 慢流收到 7 条 `:ping` 注释帧且 `done` 之后不再发；system prompt 生效后上游收到的角色序列为 `["system","user"]`（同步与流式一致） |
| M5 ✅ | `ReActLoop` + 首个本地 `Tool`（`run_command`，注册进 `ToolRegistry`）+ 模型侧 `tools` / `tool_calls` 接线 | 已验收（2026-12-10）：真实 DeepSeek key 下模型自主发起 `run_command`，SSE 按 `tool_call` → `tool_result` → `content` → `done` 输出，最终回答基于工具结果；关掉开关时 `tools` 为空；白名单、元字符、超时、轮次超限都有确定行为；`./mvnw test` 337 项全绿（10 项 Redis 集成测试跳过）。真实冒烟还发现并修掉了 thinking 模式要求回传 `reasoning_content` 的 400。**同日复核**：补 4 项对抗性测试，修掉「流式正文未随 assistant 回放」「工具失败后 `tool_call` 悬空」「ShellTool 输出被执行器二次截断」三处问题，并再次用真实 key 冒烟；全量 341 项全绿 |
| M6 ✅ | MCP 外部工具接入：`McpProperties` / `McpClientConfig` / `McpToolProvider` / `McpToolInvoker`，stdio + http、双层白名单、审计、stdio 环境隔离 | 已验收（2026-12-10）：真实 filesystem MCP server（stdio）+ 本地假上游；`/tools` 出 `list_directory@mcp:filesystem`；`/chat` 与 `/chat/stream` 均基于工具结果；`McpStdioIntegrationTest`（`-Dmcp.it=true`）覆盖真实 stdio、显式 env 与杀进程；`McpHttpIntegrationTest` 覆盖真实 Streamable HTTP；全量 406 项通过（10 项 Redis + 3 项 stdio MCP + 1 项 HTTP MCP 默认跳过） |
| M7 | `TextParserImpl` + `ParserFactory.get` + `IngestionService` + `RetrievalService` + `Citation` | 上传 md 后回答能引用原文 |
| M8 | 限流（按 userId）+ 上下文限额调优（**无服务端会话持久化**，历史由客户端持有） | 超频请求被拒；同一用户连续请求之间无残留状态 |

**M5 执行流程（2026-12-10 定，按顺序做，每步可独立验证；1–6 已完成）**

1. ✅ **装配（2026-12-10 完成）**：`ToolConfig` 声明 `ToolRegistry` Bean；`ToolProperties` 绑定 `tool.*`（`ShellTool` 构造期校验 `work-dir` 存在、白名单非空）；`GET /tools` 返回已注册工具的名字 / 描述 / 参数 schema（schema 解析成对象返回）。
2. ✅ **终端工具（2026-12-10 完成）**：`CommandLine`（切参 + 元字符拒绝）+ `ShellTool`（`ProcessBuilder`、合并输出、超时/interrupt 杀进程树、退出码非零按 `isError=true` 正常返回）。38 项新单测覆盖（含真实 JDK 进程与装配语义）。
3. ✅ **调用方护栏（2026-12-10 完成）**：`ToolExecutor`（查表 → 工具名白名单 → 超时 → 截断 → 审计日志）。工具跑完报错返回 `isError=true`，让模型自己改命令；只有「压根没跑成」（工具线程不响应中断、工具抛异常）才抛 `TOOL_TIMEOUT` / `TOOL_CALL_FAILED`。超时是两段式：工具先按 `call-timeout` 收尾，执行器再多等 2s 宽限。
   - 前置修正已完成：`ChatController` 在建连线程取 `userId`，pump 虚拟线程里 `UserContext.set/clear`。
4. ✅ **循环（2026-12-10 完成）**：`ReActLoop`（轮次上限、收集 `tool_calls`、追加 assistant/tool 消息、`done` 只发一次），接进 `ChatService.chat` 与 `ChatService.stream`。流式超限时先给悬空的 `tool_call` 补一条错误 `tool_result`，再抛 `TOOL_LOOP_EXCEEDED`。
5. ✅ **模型侧接线（2026-12-10 完成）**：`DeepseekApiImpl` 发 `tools`、非流式读 `message.tool_calls`、流式按 `index` 聚合 `delta.tool_calls`；`toWireMessages` 支持 `assistant.tool_calls`（含 thinking 模式必需的 `reasoning_content`）与 `role=tool`。
6. ✅ **配置与文案（2026-12-10 完成）**：`application.yml` 增 `tool.*`；`prompts/system.md` 加工具使用说明；AGENT / README 同步。真实上游冒烟验证了分片形状与回灌格式。

**M5 验收**

- 开 `tool.shell.enabled=true`、白名单里放一条真实可执行文件（Windows 上别用 `echo` / `dir` 这类 cmd 内建）：问「用终端说句话」→ SSE 依次 `tool_call` → `tool_result` → `content` → `done`；`POST /chat` 返回最终答案。
- 关掉开关：`tools` 为空，模型不会尝试调用。
- 非白名单命令、带管道或重定向的命令 → `tool_result` 的 `isError=true`，模型改用允许的命令或直接说明。
- 命令超时 → 结果里写明超时，请求不挂死。
- 轮次超限 → `error` 事件 / 同步 502，码 `TOOL_LOOP_EXCEEDED`。
- `./mvnw test` 全绿；新增单测覆盖切参、白名单、元字符、截断、超时、轮次上限、`tool_calls` 聚合。

**M6 执行流程（2026-12-10，M6-0 ~ M6-7 全部完成）**

1. ✅ **单轮上限（M6-0）**：`tool.max-calls-per-round`（默认 4）；`ReActLoop` 同步/流式封顶，超出不执行、补错误结果。
2. ✅ **配置（M6-1）**：`McpProperties` + `McpServerTransport`；`mcp.fail-fast` / `init-timeout` / `servers[].enabled/env/headers`；删 `mcp.tool-timeout`。
3. ✅ **客户端工厂（M6-2）**：`SdkMcpClientFactory` 支持 stdio / Streamable HTTP；`ConfinedStdioClientTransport` 清环境，只继承运行必需变量；stderr 消费。
4. ✅ **映射（M6-3）**：`McpSchemaMapper` 把 SDK schema 重新序列化；`McpResultMapper` 文本拼接、图片/二进制只占位、`structuredContent` 追加。
5. ✅ **注册（M6-4）**：`McpToolProvider` 在 `SmartInitializingSingleton` 阶段连接、分页 `tools/list`、`mcp.allowed-tools` 过滤、非法名跳过、撞名失败、`@PreDestroy` 关闭。
6. ✅ **调用与审计（M6-5）**：`McpToolInvoker` 把 JSON-RPC 错误翻成 `isError` 结果、传输/超时翻成 `TOOL_CALL_FAILED` / `TOOL_TIMEOUT`；`ToolExecutor` 审计带 `source`；`/tools` 返回 `source`。
7. ✅ **集成测试（M6-6）**：`McpStdioIntegrationTest` + `McpFixtureServer`（独立 JVM），覆盖注册、调用、`isError`、截断、图片占位、显式 `env` 透传、真实杀子进程后的有界失败、子进程退出；`McpHttpIntegrationTest` 用嵌入式 Tomcat 覆盖真实 Streamable HTTP 的初始化、`tools/list`、自定义 header 与 `tools/call`。
8. ✅ **文档与冒烟（M6-7）**：README / AGENT / 提示词 / 示例 profile 同步；真实 filesystem server + 假上游走通 `/chat` 与 `/chat/stream`。

**M6 验收**

- `GET /tools` 返回 `list_directory` 且 `source=mcp:filesystem`；未列入 `mcp.allowed-tools` 的工具不注册。
- `POST /chat`：假上游发起 `list_directory` → 工具返回目录内容 → 最终答案基于结果。
- `POST /chat/stream`：`tool_call` → `tool_result` → `content` → `done`，中文无乱码。
- 工具审计：`user=<uuid>, tool=list_directory, source=mcp:filesystem, ...`。
- fixture 集成测试验证：图片只出占位符、10000 字符被截断、`isError` 透传、stdio 子进程读不到 `LLM_API_KEY` / `JWT_SECRET`、显式 `env` 能传进子进程、关闭后子进程退出。
- 真实杀 stdio 子进程：Windows 实测在 `tool.call-timeout` 后返回 `TOOL_TIMEOUT`；也可能立即抛 `TOOL_CALL_FAILED`。两者都属有界失败，不会挂死。
- `./mvnw test` 406 项（14 项跳过）；`./mvnw test -Dmcp.it=true` 406 项（10 项跳过）。

> **提交状态**：M0 = `4cd28c8`、`d6b5c6f`；M1 = `19cf76c`、`419c5a1`；M2 = `d977c6c`；M3 = `15d2cbf`；M4 = `5d237b8`；M5 = `eaf1b35`（提交信息写的是 m4）。**M6 已完成，改动仍在工作区，尚未提交。**

---

## 11. 风险

| #  | 事项 |
|----|---|
| 1  | **Redis 必须有 query engine**（Redis Stack / Redis ≥ 8），否则 RAG 做不了 |
| 2  | **Jackson 2 / 3 混用**：Boot 4 默认 Jackson 3（`tools.jackson`）；MCP SDK 0.14.1 依赖 Jackson 2（`com.fasterxml.jackson`）。手搓 LLM 解析统一注入 Jackson 3 的 `JsonMapper`，**禁止**自己 `new` Jackson 2 的 `ObjectMapper` |
| 3  | 本机 Maven 镜像 `alimaven` 与 `~/.m2` 内 `_remote.repositories` 的 `central` 来源冲突，离线构建失败，需联网 `./mvnw -U` |
| 4  | `RestTemplate` 自 Spring Framework 7.1 起已 `@Deprecated(forRemoval=true)`；本项目改用同源阻塞方案 **`RestClient`**（`exchange` 拿原始流，不引 Reactor） |
| 5  | MCP SDK 本地可用版本 0.14.1，偏旧；升级需确认 `mcp-core` 同版本可得 |
| 6  | **用户存 Redis 无事务、无关系约束**，并发建号靠 `SETNX` 保证唯一性，只覆盖"首次创建"场景 |
| 7  | **改配置不会改密码**：`SETNX` 只建不改。运维改密码必须直接操作 Redis，否则会误以为重启生效 |
| 8  | **JWT secret 一旦泄露等于全部账号失守**；多实例部署必须共享同一 secret，轮换需同时保留新旧两个 key 的校验窗口 |
| 9  | `Parser` 端口签名含 `MultipartFile`，与 Spring MVC 绑定，无法脱离 MVC 复用——当前可接受 |
| 10 | 包名 `com.agent.agent` 有 stutter；`adapter.api.Api` 存在包/类同名，`import` 时注意 |
| 11 | **上下文由客户端提供**：`messages[]` 可被伪造、裁剪或注入，服务端只校验形状与长度，无法保证历史真实性。别把「后端校验过 messages」误解成「历史可信」 |
| 12 | **没有服务端历史**：换设备、清浏览器缓存即丢对话；服务端无法搜索、导出或用对话内容做审计。这是有意的取舍（§7.5），不是待修 bug |
| 13 | **CORS 白名单配成 `*` 等于任何网页都能拿用户的 token 调接口**：Bearer 令牌存在浏览器里，宽松的跨域配置会让恶意页面直接借用户的身份。生产只列真实域名，别用通配；CORS 也不是 CSRF 防护 |
| 14 | **dev 的 LLM key 写在 `application-dev.yml`**：只靠 `.gitignore` 兜底，`git add -f`、复制文件到别处、把整个目录打 zip 都会泄露。prod 必须走环境变量；换 key 要重启（配置在启动期绑定） |
| 15 | **流式客户端不能用 JDK HttpClient**：`JdkClientHttpRequestFactory.setReadTimeout` 是整条请求的总时限（实测：5s 配置把 15s 慢流的第 5 秒掐断），流式必须用 `SimpleClientHttpRequestFactory`（HttpURLConnection，空闲超时）。改回 JDK 客户端会让长回答被截断 |
| 16 | **反向代理会缓冲 SSE**：nginx 默认 `proxy_buffering on` 会把逐片推送攒成大块（甚至等流结束），表现为「前端一直空白然后一次性出现」。后端已发 `X-Accel-Buffering: no`，代理侧仍要确认关闭缓冲、关闭压缩（gzip 也会延迟 flush） |
| 17 | **客户端断开是常态，不是异常**：`SseEmitter.send` 抛 `IOException`/`AsyncRequestNotUsableException`，`GlobalExceptionHandler` 已单独吞掉后者；若以后改异常处理，注意别让兜底 handler 在已提交的 `text/event-stream` 上写 ProblemDetail |
| 18 | **本地终端工具 = 模型手里的 RCE**：白名单 + 无 shell 元字符是唯一闸门，`tool.shell.enabled` 默认 false。M7 接入文档 / 网页后，提示词注入可以直接驱动它——加白名单前先想清楚「最坏能删掉什么」 |
| 19 | **流式线程不继承 ThreadLocal**：`ChatController` 把推流交给虚拟线程，`UserContext` 在那边取不到。M5 已处理（建连线程取好、pump 里 set/clear）；以后新增异步路径注意同样的问题，别在工具里直接读 |
| 20 | **Windows 控制台编码不是 UTF-8**：`cmd.exe` 输出常是 GBK，按 UTF-8 解码会乱码；`tool.shell.charset` 可改。Linux 部署一般无此问题，但别写死 |
| 21 | **终端工具能读进程环境变量**：`ProcessBuilder` 默认继承环境，`env` / `printenv` / `set` 一条命令就能把 `LLM_API_KEY`、`JWT_SECRET` 打给模型。白名单里别放这类命令；真要用环境，先决定要不要在 `ShellTool` 里清空环境 |
| 22 | **thinking 模式下带 `tool_calls` 的 assistant 消息必须回传 `reasoning_content`**：漏了会 400，而且要到第二轮才报错，看起来像工具坏了。改动 `toWireMessages` 或 `ReActLoop` 的 reasoning 累积时要一起想；`reasoning_effort=none` 时没这个要求 |
| 23 | **白名单里放解释器等于拆掉闸门**：`bash -c` / `cmd /c` / `powershell -Command` / `python -c` / `node -e` 一条命令就能执行任意代码，`allowed-commands` 只比 argv[0]，挡不住参数里的代码；`env` / `printenv` / `set` 则直接打印 `LLM_API_KEY`、`JWT_SECRET`。白名单只放参数可控、行为可预期的具体命令 |
| 24 | **单轮工具调用条数上限**（M6-0 已补）：模型一次可以要求 N 个调用，`ReActLoop` 逐条执行，最坏 N × `tool.call-timeout`；`max-rounds` 只限轮次、不减条数。现由 `tool.max-calls-per-round`（默认 4）封顶，超出部分不执行、回一条错误结果给模型 |
| 25 | **Windows 上 `command: npx` 起不来**：实测 `ProcessBuilder("npx")` → `CreateProcess error=2`，`npx.cmd` 正常。stdio 配置在 Windows 必须写 `npx.cmd`（或 `cmd /c npx`）；Linux/macOS 写 `npx`。别在代码里做跨平台猜测 |
| 26 | **`npx -y` 首次运行要下载包**：需要网络，可能超过 `mcp.init-timeout`；npm cache 目录不可写会直接 EPERM。部署时预热一次，或把 cache 指到可写目录，再调大 `init-timeout` |
| 27 | **stdio 的 stderr 必须有人读**：不消费会把管道写满、子进程阻塞。SDK 默认逐行打 INFO 很吵，`SdkMcpClientFactory` 降到 DEBUG；排障时打开 `logging.level.com.agent.agent.adapter.mcp=DEBUG` |
| 28 | **MCP 子进程会继承环境变量**：不处理就能读到 `LLM_API_KEY` / `JWT_SECRET`（同 #21）。`ConfinedStdioClientTransport` 只保留运行必需的变量；要传业务变量走 `mcp.servers[].env` |
| 29 | **MCP server 是外部信任边界**：stdio 意味着任意本地进程，http 意味着远端返回的文本可以带提示词注入。只接可信 server；`mcp.allowed-tools` 生产环境用显式白名单，别留空 |
| 30 | **MCP 工具名来自外部**：非法名跳过并 WARN、撞名启动失败。注册成功只代表模型能拼对名字，不代表这个工具该被调用；写操作类工具在提示词里要求用户明确授权 |
| 31 | **没有热更新**：server 挂了 / `tools/list` 变了都要重启；调用期失败：传输异常 → `TOOL_CALL_FAILED`，stdio 子进程被杀时 Windows 实测在 `tool.call-timeout` 后返回 `TOOL_TIMEOUT`（也可能立即 `TOOL_CALL_FAILED`），有界、不挂死，不自动重连。多实例部署时每个实例各自起 stdio 子进程 |
| 32 | **超时只有一个旋钮**：`tool.call-timeout` 同时约束 `run_command` 和 MCP 工具；MCP 慢工具要调大它，本地命令也会跟着变宽松。真需要分开时再加 `tool.timeouts.<name>`，不要在 M6 里加回 `mcp.tool-timeout` |
| 33 | **`McpSyncClient` 是阻塞外观，内部仍是 Reactor**：业务代码只调 sync API，禁止在 `adapter/mcp` 里写 `Mono` / `Flux`；线程模型仍是「一次工具调用一条虚拟线程」 |
| 34 | **关停顺序**：`@PreDestroy` 先 unbind 再关 client，异常也要关；否则 stdio 的 node 子进程会变成孤儿，占着端口/文件。启动失败时也要关闭已经连上的前序 client |
| 35 | **二进制内容不进上下文**：图片/音频只放占位符。MCP server 返回 base64 图片时，若原样回灌，一次就能吃掉整个 8000 字输出预算 |
