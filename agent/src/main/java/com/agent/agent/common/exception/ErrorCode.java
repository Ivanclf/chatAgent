package com.agent.agent.common.exception;

import org.springframework.http.HttpStatus;

/**
 * 业务错误码：本项目唯一允许跨层传递的错误标识。
 */
public enum ErrorCode {

    // ---------- 鉴权（M2） ----------

    /** 登录失败。 */
    AUTH_INVALID_CREDENTIALS(HttpStatus.UNAUTHORIZED, "用户名或密码错误"),

    /** 受保护接口没带 {@code Authorization: Bearer}。 */
    AUTH_TOKEN_MISSING(HttpStatus.UNAUTHORIZED, "缺少访问令牌"),

    /** 令牌签名不对、格式不对、或不是本服务签发。 */
    AUTH_TOKEN_INVALID(HttpStatus.UNAUTHORIZED, "访问令牌无效"),

    /** 令牌过期，客户端应走 refresh 换新。 */
    AUTH_TOKEN_EXPIRED(HttpStatus.UNAUTHORIZED, "访问令牌已过期"),

    /** refresh token 不存在、已吊销或已过期，客户端应重新登录。 */
    AUTH_REFRESH_INVALID(HttpStatus.UNAUTHORIZED, "刷新令牌无效或已过期，请重新登录"),

    /** 连续登录失败触发锁定（默认 5 次锁 15 分钟）。 */
    AUTH_ACCOUNT_LOCKED(HttpStatus.TOO_MANY_REQUESTS, "登录失败次数过多，请稍后再试"),

    // ---------- 请求形状 ----------

    /** {@code @Valid} 校验失败，{@code errors} 属性里带字段级原因。 */
    VALIDATION_FAILED(HttpStatus.BAD_REQUEST, "请求参数不合法"),

    /** JSON 语法错误、类型对不上、字段缺失。 */
    INVALID_REQUEST_BODY(HttpStatus.BAD_REQUEST, "请求体无法解析"),

    /** 查询参数缺失或类型不匹配。 */
    INVALID_REQUEST(HttpStatus.BAD_REQUEST, "请求参数缺失或类型不匹配"),

    /** 上传超过 {@code spring.servlet.multipart.max-file-size}（默认 20MB）。 */
    PAYLOAD_TOO_LARGE(HttpStatus.PAYLOAD_TOO_LARGE, "上传文件超过大小限制"),

    /** 路径不存在。不能掉进兜底的 500。 */
    RESOURCE_NOT_FOUND(HttpStatus.NOT_FOUND, "接口或资源不存在"),

    METHOD_NOT_ALLOWED(HttpStatus.METHOD_NOT_ALLOWED, "请求方法不支持"),

    UNSUPPORTED_MEDIA_TYPE(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "不支持的 Content-Type"),

    /** Accept 协商失败：客户端只要 XML，而服务端只能给出 JSON。 */
    NOT_ACCEPTABLE(HttpStatus.NOT_ACCEPTABLE, "无法以客户端接受的格式返回响应"),

    /**
     * 路由已定义、功能尚未开放（目前是知识库的三条接口）。
     *
     * <p>用 501 而不是 404：404 会让客户端以为路径拼错了、去改 URL；501 明确表示
     * 「接口在这里，但还没实现」。等 embedding 模型接入后这三条路径会切到真实实现。
     */
    NOT_IMPLEMENTED(HttpStatus.NOT_IMPLEMENTED, "功能未实现"),

    // ---------- 对话 ----------

    /** {@code messages[]} 结构不合法：为空、最后一条不是 user、缺 role/content。 */
    CHAT_MESSAGES_INVALID(HttpStatus.BAD_REQUEST, "messages 不合法：不能为空，且最后一条必须是用户消息"),

    /** 超过 {@code chat.max-messages} 或 {@code chat.max-context-chars}。**不静默截断**。 */
    CHAT_CONTEXT_TOO_LARGE(HttpStatus.BAD_REQUEST, "对话上下文超过上限，请新建会话或精简历史"),

    // ---------- 模型上游 ----------

    /** 上游返回非 2xx、或响应体不是预期结构。原始报错只进日志/异常 cause，不进消息。 */
    LLM_UPSTREAM_ERROR(HttpStatus.BAD_GATEWAY, "模型服务调用失败"),

    /** 连接或读取超时（非流式 60s / 流式 300s）。 */
    LLM_TIMEOUT(HttpStatus.GATEWAY_TIMEOUT, "模型服务响应超时"),

    /** 配置里的 {@code llm.provider} 没有对应的 {@code Api} 实现。 */
    LLM_PROVIDER_UNSUPPORTED(HttpStatus.INTERNAL_SERVER_ERROR, "未配置的模型厂商"),

    // ---------- 工具 ----------

    /** 模型调了注册表里没有的工具名。M5 以 {@code isError} 结果回给模型，让它自己改，不中断整轮对话。 */
    TOOL_NOT_FOUND(HttpStatus.BAD_REQUEST, "工具不存在"),

    /** 命中 {@code tool.allowed-tools} / {@code mcp.allowed-tools} 白名单之外；同样以 {@code isError} 结果返回。 */
    TOOL_NOT_ALLOWED(HttpStatus.FORBIDDEN, "工具不在允许清单内"),

    /** 单次工具调用超时（默认 15s，见 {@code tool.call-timeout}）。 */
    TOOL_TIMEOUT(HttpStatus.GATEWAY_TIMEOUT, "工具调用超时"),

    /** 工具调用失败：MCP 传输错误、本地工具抛异常。 */
    TOOL_CALL_FAILED(HttpStatus.BAD_GATEWAY, "工具调用失败"),

    /** 模型连续调工具超过 {@code tool.max-rounds}：一次请求不能无限循环烧 token。 */
    TOOL_LOOP_EXCEEDED(HttpStatus.BAD_GATEWAY, "工具调用轮次超过上限"),

    // ---------- 知识库 / RAG ----------

    /** 没有匹配的 {@code Parser}，或扩展名不在支持列表。 */
    DOC_FORMAT_UNSUPPORTED(HttpStatus.BAD_REQUEST, "不支持的文件格式"),

    /** 文件能识别格式但解析不出来（加密、损坏、纯图片 PDF）。 */
    DOC_PARSE_FAILED(HttpStatus.BAD_REQUEST, "文件解析失败"),

    /**
     * 文档能解析，但切分后的片段数超过 {@code rag.max-chunks}。
     *
     * <p>与 {@link #PAYLOAD_TOO_LARGE} 分开：那个是上传体积超限，这个是「体积没超，
     * 但内容足以写出成千上万条向量」——后者更常见于纯文本，拦在入库前比写满 Redis 再回滚便宜。
     */
    DOC_TOO_LARGE(HttpStatus.PAYLOAD_TOO_LARGE, "文档内容过大，无法入库"),

    /** 文档不存在，或属于别的用户（两种情况返回同一码，不暴露他人数据是否存在）。 */
    DOC_NOT_FOUND(HttpStatus.NOT_FOUND, "文档不存在"),

    /** Redis 没有 query engine（需要 Redis Stack / Redis ≥ 8），向量检索不可用。 */
    RAG_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "知识库检索暂不可用"),

    // ---------- 基础设施 ----------

    /** Redis / MCP 子进程等依赖不可用。 */
    STORAGE_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "存储服务暂不可用"),

    /** 按 userId 的限流命中（M8）。 */
    RATE_LIMITED(HttpStatus.TOO_MANY_REQUESTS, "请求过于频繁，请稍后再试"),

    /** 兜底：未预期的异常。对外文案固定，原因只在日志里。 */
    INTERNAL_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "服务内部错误");

    private final HttpStatus status;
    private final String message;

    ErrorCode(HttpStatus status, String message) {
        this.status = status;
        this.message = message;
    }

    /** HTTP 状态。4xx 表示客户端能自己改正，5xx 表示我方或上游的问题。 */
    public HttpStatus status() {
        return status;
    }

    /** 面向用户的默认文案。具体场景可以覆盖（见 {@link AgentException#AgentException(ErrorCode, String)}）。 */
    public String message() {
        return message;
    }

    /** 是否服务端责任。决定日志级别：5xx 记 error 带堆栈，4xx 记 warn 不带。 */
    public boolean isServerSide() {
        return status.is5xxServerError();
    }
}
