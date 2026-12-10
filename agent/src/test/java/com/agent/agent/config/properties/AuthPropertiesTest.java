package com.agent.agent.config.properties;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.mock.env.MockEnvironment;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 守卫 {@link AuthProperties}：yml 里少写项不能变成 null（会一路传进登录逻辑），
 * 预置账号的明文密码不能经 {@code toString()} 漏出去。
 */
class AuthPropertiesTest {

    private static final String PASSWORD = "must-never-be-logged";

    @Test
    void missingValuesFallBackToDefaults() {
        AuthProperties properties = bind(new MockEnvironment());

        assertThat(properties.maxLoginAttempts()).isEqualTo(5);
        assertThat(properties.lockDuration()).isEqualTo(Duration.ofMinutes(15));
        assertThat(properties.bootstrapUsers()).isEmpty();
    }

    @Test
    void bindsKebabCaseKeysAndLists() {
        MockEnvironment env = new MockEnvironment()
                .withProperty("auth.max-login-attempts", "3")
                .withProperty("auth.lock-duration", "30m")
                .withProperty("auth.bootstrap-users[0].username", "alice")
                .withProperty("auth.bootstrap-users[0].password", PASSWORD)
                .withProperty("auth.bootstrap-users[1].username", "bob")
                .withProperty("auth.bootstrap-users[1].password", PASSWORD);

        AuthProperties properties = bind(env);

        assertThat(properties.maxLoginAttempts()).isEqualTo(3);
        assertThat(properties.lockDuration()).isEqualTo(Duration.ofMinutes(30));
        assertThat(properties.bootstrapUsers())
                .extracting(AuthProperties.BootstrapUser::username)
                .containsExactly("alice", "bob");
    }

    @Test
    void nonPositiveValuesFallBackToDefaults() {
        MockEnvironment env = new MockEnvironment()
                .withProperty("auth.max-login-attempts", "0")
                .withProperty("auth.lock-duration", "0s");

        AuthProperties properties = bind(env);

        // 0 次失败即锁定 = 谁都登录不了；0 秒锁定 = 防爆破失效
        assertThat(properties.maxLoginAttempts()).isEqualTo(5);
        assertThat(properties.lockDuration()).isEqualTo(Duration.ofMinutes(15));
    }

    @Test
    void toStringDoesNotLeakPlaintextPasswords() {
        AuthProperties properties = new AuthProperties(5, null,
                List.of(new AuthProperties.BootstrapUser("alice", PASSWORD)));

        assertThat(properties.toString())
                .doesNotContain(PASSWORD)
                .contains("alice", "***");
        assertThat(properties.bootstrapUsers().get(0).toString()).doesNotContain(PASSWORD);
    }

    private static AuthProperties bind(MockEnvironment environment) {
        // bindOrCreate：环境里一个 auth.* 都没有时 bind() 会返回空，而空白配置
        // 恰恰是最常见的启动形态（基础档就写了 auth.bootstrap-users: []）
        return Binder.get(environment).bindOrCreate("auth", AuthProperties.class);
    }
}
