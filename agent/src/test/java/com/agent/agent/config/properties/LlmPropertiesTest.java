package com.agent.agent.config.properties;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 守卫 {@link LlmProperties} 的「不泄漏」属性：{@code apiKey} 不能经 {@code toString()} 出去。
 *
 * <p>record 默认的 toString 会打印全部组件；Spring 绑定失败时也会把对象拼进异常信息，
 * 所以这条不能只靠「没人会打印它」的约定。
 */
class LlmPropertiesTest {

    private static final String API_KEY = "sk-must-never-be-logged";

    @Test
    void toStringDoesNotExposeApiKey() {
        LlmProperties properties = new LlmProperties(
                "deepseek", "https://api.deepseek.com", API_KEY, "deepseek-chat",
                null, null, null, null, null);

        assertThat(properties.toString())
                .doesNotContain(API_KEY)
                .contains("deepseek", "***");
    }

    @Test
    void toStringMarksMissingApiKeyAsNotConfigured() {
        LlmProperties properties = new LlmProperties(
                "deepseek", "https://api.deepseek.com", "  ", "deepseek-chat",
                null, null, null, null, null);

        assertThat(properties.toString()).contains("<未配置>");
    }
}
