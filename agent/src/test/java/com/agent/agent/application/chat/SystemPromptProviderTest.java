package com.agent.agent.application.chat;

import com.agent.agent.config.properties.PromptProperties;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.DefaultResourceLoader;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 守卫 {@link SystemPromptProvider} 的解析优先序：内联覆盖 → classpath 模板 → 都没有则空。
 */
class SystemPromptProviderTest {

    private final DefaultResourceLoader resourceLoader = new DefaultResourceLoader();

    @Test
    void inlinePromptWinsOverTemplateFile() {
        SystemPromptProvider provider = new SystemPromptProvider(
                new PromptProperties("  你是测试助手  ", "classpath:prompts/system.md"), resourceLoader);

        assertThat(provider.systemPrompt()).contains("你是测试助手");
    }

    @Test
    void classpathTemplateIsLoaded() {
        SystemPromptProvider provider = new SystemPromptProvider(
                new PromptProperties("", "classpath:prompts/system.md"), resourceLoader);

        assertThat(provider.systemPrompt()).hasValueSatisfying(prompt ->
                assertThat(prompt).contains("chatAgent").doesNotStartWith("#"));
    }

    @Test
    void blankConfigurationMeansNoSystemPrompt() {
        SystemPromptProvider provider = new SystemPromptProvider(
                new PromptProperties("", ""), resourceLoader);

        assertThat(provider.systemPrompt()).isEmpty();
    }

    @Test
    void missingTemplateOnlyWarnsAndMeansNoSystemPrompt() {
        SystemPromptProvider provider = new SystemPromptProvider(
                new PromptProperties("", "classpath:prompts/does-not-exist.md"), resourceLoader);

        assertThat(provider.systemPrompt()).isEmpty();
    }
}
