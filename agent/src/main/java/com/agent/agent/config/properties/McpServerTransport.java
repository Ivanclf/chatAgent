package com.agent.agent.config.properties;

/**
 * MCP server 的传输方式。
 *
 * <p>只支持两种：{@link #STDIO}（本地子进程，配置 {@code command} / {@code args} / {@code env}）
 * 与 {@link #HTTP}（远程 Streamable HTTP，配置 {@code url} / {@code headers}）。
 * 旧版 SSE 传输（2024-11 协议）不在 M6 范围。
 *
 * <p>Spring Boot 的字符串转枚举是大小写不敏感的，yml 里写 {@code stdio} / {@code http} 即可。
 */
public enum McpServerTransport {
    STDIO,
    HTTP
}
