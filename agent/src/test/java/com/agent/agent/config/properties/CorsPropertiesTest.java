package com.agent.agent.config.properties;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 守卫 {@link CorsProperties} 的缺省值：没配 = 不开放跨域，
 * 别让「yml 里少写一段」变成「任何站点都能跨」。
 */
class CorsPropertiesTest {

    @Test
    void defaultsToNoOriginsAndOneHour() {
        CorsProperties properties = new CorsProperties(null, null);

        assertThat(properties.allowedOrigins()).isEmpty();
        assertThat(properties.maxAge()).isEqualTo(Duration.ofHours(1));
    }

    @Test
    void trimsAndDeduplicatesOrigins() {
        CorsProperties properties = new CorsProperties(
                List.of(" http://localhost:[*] ", "http://localhost:[*]", "  ", "https://chat.example.com"),
                Duration.ofMinutes(10));

        assertThat(properties.allowedOrigins())
                .containsExactly("http://localhost:[*]", "https://chat.example.com");
        assertThat(properties.maxAge()).isEqualTo(Duration.ofMinutes(10));
    }

    @Test
    void nonPositiveMaxAgeFallsBackToDefault() {
        assertThat(new CorsProperties(List.of(), Duration.ZERO).maxAge()).isEqualTo(Duration.ofHours(1));
        assertThat(new CorsProperties(List.of(), Duration.ofSeconds(-5)).maxAge()).isEqualTo(Duration.ofHours(1));
    }
}
