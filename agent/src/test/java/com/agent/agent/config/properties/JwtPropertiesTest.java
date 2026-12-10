package com.agent.agent.config.properties;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.mock.env.MockEnvironment;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 守卫 {@link JwtProperties}：默认值、密钥长度判定、密钥不入日志。
 */
class JwtPropertiesTest {

    private static final String SECRET = "secret-must-never-be-logged-0123456789";

    @Test
    void missingValuesFallBackToDefaults() {
        JwtProperties jwt = bind(new MockEnvironment());

        assertThat(jwt.issuer()).isEqualTo("chatagent");
        assertThat(jwt.accessTtl()).isEqualTo(Duration.ofMinutes(15));
        assertThat(jwt.refreshTtl()).isEqualTo(Duration.ofDays(7));
        assertThat(jwt.secret()).isEmpty();
    }

    @Test
    void bindsRootJwtKeys() {
        // 键位是顶层的 jwt.*（README 的 JWT_SECRET → jwt.secret），不是 auth.jwt.*
        MockEnvironment env = new MockEnvironment()
                .withProperty("jwt.secret", SECRET)
                .withProperty("jwt.issuer", "chatagent-test")
                .withProperty("jwt.access-ttl", "5m")
                .withProperty("jwt.refresh-ttl", "1d");

        JwtProperties jwt = bind(env);

        assertThat(jwt.secret()).isEqualTo(SECRET);
        assertThat(jwt.issuer()).isEqualTo("chatagent-test");
        assertThat(jwt.accessTtl()).isEqualTo(Duration.ofMinutes(5));
        assertThat(jwt.refreshTtl()).isEqualTo(Duration.ofDays(1));
    }

    @Test
    void nonPositiveTtlsFallBackToDefaults() {
        JwtProperties jwt = bind(new MockEnvironment().withProperty("jwt.access-ttl", "0s"));

        // 0 秒有效 = 拿到就过期
        assertThat(jwt.accessTtl()).isEqualTo(Duration.ofMinutes(15));
    }

    @Test
    void secretIsUsableOnlyFrom32Bytes() {
        assertThat(jwtWith(null).hasUsableSecret()).isFalse();
        assertThat(jwtWith("   ").hasUsableSecret()).isFalse();
        assertThat(jwtWith("too-short").hasUsableSecret()).isFalse();
        assertThat(jwtWith("x".repeat(31)).hasUsableSecret()).isFalse();
        assertThat(jwtWith("x".repeat(32)).hasUsableSecret()).isTrue();
        // 按字节算：32 个汉字是 96 字节，够长
        assertThat(jwtWith("密".repeat(32)).hasUsableSecret()).isTrue();
    }

    @Test
    void toStringDoesNotLeakSecret() {
        assertThat(jwtWith(SECRET).toString()).doesNotContain(SECRET).contains("***");
        assertThat(jwtWith(null).toString()).contains("<未配置>");
    }

    private static JwtProperties jwtWith(String secret) {
        return new JwtProperties(secret, null, null, null);
    }

    private static JwtProperties bind(MockEnvironment environment) {
        return Binder.get(environment).bindOrCreate("jwt", JwtProperties.class);
    }
}
