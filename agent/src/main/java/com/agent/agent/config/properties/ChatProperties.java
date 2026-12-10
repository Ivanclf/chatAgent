package com.agent.agent.config.properties;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * {@code chat.*} 配置载体：请求侧上下文护栏。
 *
 * <p>后端不保存历史，但客户端可以把任意长的 {@code messages[]} 传上来；
 * 这两个上限是服务端唯一的兜底，超限直接拒绝而不是静默截断。
 *
 * @param maxMessages     单次请求的 {@code messages[]} 条数上限，默认 40
 * @param maxContextChars 所有 {@code content} 合计字符上限，默认 100000
 */
@ConfigurationProperties(prefix = "chat")
public record ChatProperties(Integer maxMessages, Integer maxContextChars) {

    private static final int DEFAULT_MAX_MESSAGES = 40;
    private static final int DEFAULT_MAX_CONTEXT_CHARS = 100_000;

    public ChatProperties {
        maxMessages = (maxMessages == null || maxMessages <= 0) ? DEFAULT_MAX_MESSAGES : maxMessages;
        maxContextChars = (maxContextChars == null || maxContextChars <= 0)
                ? DEFAULT_MAX_CONTEXT_CHARS
                : maxContextChars;
    }
}
