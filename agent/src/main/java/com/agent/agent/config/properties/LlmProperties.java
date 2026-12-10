package com.agent.agent.config.properties;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * {@code llm.*} 配置载体。
 *
 * <p>厂商相关的配置放在 {@code llm.providers.<vendor>} 下：每多一家厂商就多一段，
 * 实现类由 {@code @ConditionalOnProperty(prefix = "llm.providers.<vendor>", name = "enabled")}
 * 决定是否加载；{@code llm.provider} 指定实际调用哪一家。两者不一致、或启用厂商的
 * {@code api-key} 为空，都在启动期失败——没 key 的服务不该起来。
 *
 * <p>缺省值写在紧凑构造器里：yml 少写一项不会把 null 传进出站客户端。
 */
@ConfigurationProperties(prefix = "llm")
public record LlmProperties(
        String provider,
        Map<String, Provider> providers,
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
        // 不可变快照：启动后配置不该再变；null 值在 copyOf 处直接炸，属于配置错误
        providers = (providers == null) ? Map.of() : Map.copyOf(providers);
        timeout = (timeout == null) ? DEFAULT_TIMEOUT : timeout;
        streamReadTimeout = (streamReadTimeout == null) ? DEFAULT_STREAM_READ_TIMEOUT : streamReadTimeout;
        embeddingDim = (embeddingDim == null || embeddingDim <= 0) ? DEFAULT_EMBEDDING_DIM : embeddingDim;
        thinking = (thinking == null) ? new Thinking(true, "medium") : thinking;
    }

    /** 当前厂商的配置；该厂商没有配置段时为 {@code null}。 */
    public Provider activeProvider() {
        return providers.get(provider);
    }

    /**
     * record 默认的 {@code toString()} 会把 {@code apiKey} 原样打出来
     * （Spring 绑定失败时也会把对象拼进异常信息）。这里显式打码；
     * 厂商配置的打码在 {@link Provider#toString()}。
     */
    @Override
    public String toString() {
        return "LlmProperties[provider=" + provider
                + ", providers=" + providers
                + ", embeddingModel=" + embeddingModel
                + ", embeddingDim=" + embeddingDim
                + ", timeout=" + timeout
                + ", streamReadTimeout=" + streamReadTimeout
                + ", thinking=" + thinking + "]";
    }

    /**
     * 一家厂商的配置。
     *
     * @param enabled 是否加载该厂商实现类；{@code @ConditionalOnProperty} 读的是同一项
     * @param baseUrl 接口地址；为空由实现类填默认值
     * @param apiKey  API Key；为空时实现类构造期直接失败
     * @param model   该厂商默认模型；为空由实现类填默认值
     */
    public record Provider(boolean enabled, String baseUrl, String apiKey, String model) {

        /** 与 {@link LlmProperties#toString()} 同一套打码。 */
        @Override
        public String toString() {
            return "Provider[enabled=" + enabled
                    + ", baseUrl=" + baseUrl
                    + ", apiKey=" + (isBlank(apiKey) ? "<未配置>" : "***")
                    + ", model=" + model + "]";
        }
    }

    /**
     * 请求侧的思考开关与强度。
     *
     * <p>会直接落到 OpenAI 兼容请求体的 {@code reasoning_effort}：
     * {@code enabled=true} 时发配置的强度，{@code false} 时发 {@code none} 显式关闭。
     * 强度在启动期校验，写错不会拖到第一次对话才由上游报 400。
     *
     * @param enabled         请求侧是否让模型思考
     * @param reasoningEffort low / medium / high / max；{@code medium} 由 DeepSeek 映射为 high
     */
    public record Thinking(boolean enabled, String reasoningEffort) {

        private static final String DEFAULT_EFFORT = "medium";

        /** 允许的强度；{@code none} 不作为配置值，关闭思考请用 {@code enabled=false}。 */
        private static final Set<String> ALLOWED_EFFORTS = Set.of("low", "medium", "high", "max");

        public Thinking {
            String normalized = isBlank(reasoningEffort)
                    ? DEFAULT_EFFORT
                    : reasoningEffort.trim().toLowerCase(Locale.ROOT);
            if (!ALLOWED_EFFORTS.contains(normalized)) {
                throw new IllegalArgumentException(
                        "llm.thinking.reasoning-effort 只支持 " + ALLOWED_EFFORTS + "，实际为：" + reasoningEffort);
            }
            reasoningEffort = normalized;
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
