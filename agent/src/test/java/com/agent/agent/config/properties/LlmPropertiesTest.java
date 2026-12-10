package com.agent.agent.config.properties;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 守卫 {@link LlmProperties} 的「不泄漏」与缺省值：{@code apiKey} 不能经 {@code toString()}
 * 出去，没写配置不能把 {@code null} 递到出站客户端。
 *
 * <p>record 默认的 toString 会打印全部组件；Spring 绑定失败时也会把对象拼进异常信息，
 * 所以打码这件事不能只靠「没人会打印它」的约定。
 */
class LlmPropertiesTest {

    private static final String API_KEY = "sk-must-never-be-logged";

    private static LlmProperties withProvider(String apiKey) {
        return new LlmProperties(
                "deepseek",
                Map.of("deepseek", new LlmProperties.Provider(
                        true, "https://api.deepseek.com", apiKey, "deepseek-chat")),
                null, null, null, null, null);
    }

    @Test
    void toStringDoesNotExposeApiKey() {
        LlmProperties properties = withProvider(API_KEY);

        assertThat(properties.toString())
                .doesNotContain(API_KEY)
                .contains("deepseek", "***");
    }

    @Test
    void toStringMarksMissingApiKeyAsNotConfigured() {
        assertThat(withProvider("  ").toString()).contains("<未配置>");
    }

    @Test
    void defaultsToDeepseekAndEmptyProviderMap() {
        LlmProperties properties = new LlmProperties(null, null, null, null, null, null, null);

        assertThat(properties.provider()).isEqualTo("deepseek");
        assertThat(properties.providers()).isEmpty();
        assertThat(properties.activeProvider()).isNull();
        assertThat(properties.timeout()).isEqualTo(Duration.ofSeconds(60));
        assertThat(properties.streamReadTimeout()).isEqualTo(Duration.ofSeconds(300));
    }

    @Test
    void activeProviderIsLookedUpByConfiguredName() {
        assertThat(withProvider(API_KEY).activeProvider())
                .extracting(LlmProperties.Provider::apiKey)
                .isEqualTo(API_KEY);
    }

    @Test
    void thinkingDefaultsToEnabledMedium() {
        LlmProperties properties = new LlmProperties(
                "deepseek",
                Map.of("deepseek", new LlmProperties.Provider(
                        true, "https://api.deepseek.com", API_KEY, "deepseek-chat")),
                null, null, null, null, null);

        assertThat(properties.thinking().enabled()).isTrue();
        assertThat(properties.thinking().reasoningEffort()).isEqualTo("medium");
    }

    @Test
    void thinkingNormalizesEffort() {
        LlmProperties.Thinking thinking = new LlmProperties.Thinking(true, " HIGH ");

        assertThat(thinking.reasoningEffort()).isEqualTo("high");
    }

    @Test
    void thinkingKeepsDisabledFlag() {
        assertThat(new LlmProperties.Thinking(false, "low").enabled()).isFalse();
    }

    @Test
    void invalidReasoningEffortFailsFast() {
        assertThatThrownBy(() -> new LlmProperties.Thinking(true, "ultra"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("reasoning-effort");
    }
}
