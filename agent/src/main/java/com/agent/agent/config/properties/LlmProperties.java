package com.agent.agent.config.properties;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * {@code llm.*} 配置载体。
 *
 * <p>缺省值写在紧凑构造器里：yml 少写一项不会把 null 传进出站客户端，
 * 免得在 Bean 装配阶段炸成 NPE。
 */
@ConfigurationProperties(prefix = "llm")
public record LlmProperties(
        String provider,
        String baseUrl,
        String apiKey,
        String model,
        String embeddingModel,
        Integer embeddingDim,
        Duration timeout,
        Duration streamReadTimeout,
        Thinking thinking) {

    private static final String DEFAULT_PROVIDER = "deepseek";
    private static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(60);
    private static final Duration DEFAULT_STREAM_READ_TIMEOUT = Duration.ofSeconds(300);
    private static final int DEFAULT_EMBEDDING_DIM = 1536;

    public LlmProperties {
        provider = isBlank(provider) ? DEFAULT_PROVIDER : provider;
        timeout = (timeout == null) ? DEFAULT_TIMEOUT : timeout;
        streamReadTimeout = (streamReadTimeout == null) ? DEFAULT_STREAM_READ_TIMEOUT : streamReadTimeout;
        embeddingDim = (embeddingDim == null || embeddingDim <= 0) ? DEFAULT_EMBEDDING_DIM : embeddingDim;
        thinking = (thinking == null) ? new Thinking(true, "medium") : thinking;
    }

    /**
     * record 默认的 {@code toString()} 会把 {@code apiKey} 原样打出来
     * （Spring 绑定失败时也会把对象拼进异常信息）。这里显式打码。
     */
    @Override
    public String toString() {
        return "LlmProperties[provider=" + provider
                + ", baseUrl=" + baseUrl
                + ", apiKey=" + (isBlank(apiKey) ? "<未配置>" : "***")
                + ", model=" + model
                + ", embeddingModel=" + embeddingModel
                + ", embeddingDim=" + embeddingDim
                + ", timeout=" + timeout
                + ", streamReadTimeout=" + streamReadTimeout
                + ", thinking=" + thinking + "]";
    }

    /**
     * @param enabled         请求侧是否带思维链开关
     * @param reasoningEffort low / medium / high
     */
    public record Thinking(boolean enabled, String reasoningEffort) {

        private static final String DEFAULT_EFFORT = "medium";

        public Thinking {
            reasoningEffort = isBlank(reasoningEffort) ? DEFAULT_EFFORT : reasoningEffort;
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
