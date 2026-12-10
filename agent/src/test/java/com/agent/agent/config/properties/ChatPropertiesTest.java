package com.agent.agent.config.properties;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** 守卫 {@link ChatProperties} 的缺省值，避免 yml 少写一项就变成"无上限"。 */
class ChatPropertiesTest {

    @Test
    void defaultsWhenMissing() {
        ChatProperties properties = new ChatProperties(null, null);

        assertThat(properties.maxMessages()).isEqualTo(40);
        assertThat(properties.maxContextChars()).isEqualTo(100_000);
    }

    @Test
    void nonPositiveValuesFallBackToDefaults() {
        ChatProperties properties = new ChatProperties(0, -1);

        assertThat(properties.maxMessages()).isEqualTo(40);
        assertThat(properties.maxContextChars()).isEqualTo(100_000);
    }
}
