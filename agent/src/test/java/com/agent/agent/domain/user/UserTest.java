package com.agent.agent.domain.user;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 守卫 {@link User} 的构造契约：字段校验、防明文密码、id 生成。
 *
 * <p>纯 JUnit，不起 Spring 上下文——domain 不依赖容器，测试也就不该为它付启动成本。
 */
class UserTest {

    /** 一个格式合法的 BCrypt 哈希（60 字符），仅用于构造合法的 User。 */
    private static final String HASH = "$2a$10$N9qo8uLOickgx2ZMRZoMyeIjZAgcfl7p92ldGxad68LJZdL17lhWy";

    @Test
    void createGeneratesIdAndCreatedAt() {
        Instant before = Instant.now();
        User user = User.create("alice", HASH);

        assertThat(user.id()).isNotBlank();
        assertThat(user.username()).isEqualTo("alice");
        assertThat(user.passwordHash()).isEqualTo(HASH);
        assertThat(user.createdAt()).isBetween(before, Instant.now());
    }

    @Test
    void createTrimsUsername() {
        assertThat(User.create("  alice  ", HASH).username()).isEqualTo("alice");
    }

    @Test
    void eachCreateGetsDistinctId() {
        assertThat(User.create("alice", HASH).id())
                .isNotEqualTo(User.create("alice", HASH).id());
    }

    @Test
    void rejectsBlankUsername() {
        assertThatThrownBy(() -> User.create("   ", HASH))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("username");
    }

    @Test
    void rejectsPlaintextPassword() {
        // 这正是最危险的一种误用：把明文密码当哈希传进来
        assertThatThrownBy(() -> User.create("alice", "dev-password"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("BCrypt");
    }

    @Test
    void rejectsTruncatedHash() {
        assertThatThrownBy(() -> User.create("alice", "$2a$10$too-short"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("BCrypt");
    }

    @Test
    void rejectsMissingCreatedAt() {
        assertThatThrownBy(() -> new User("id-1", "alice", HASH, null))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("createdAt");
    }

    @Test
    void reconstructingFromStorageKeepsValues() {
        Instant createdAt = Instant.parse("2026-01-01T00:00:00Z");
        User user = new User("id-1", "alice", HASH, createdAt);

        assertThat(user.id()).isEqualTo("id-1");
        assertThat(user.username()).isEqualTo("alice");
        assertThat(user.createdAt()).isEqualTo(createdAt);
    }

    @Test
    void neverExposesPasswordHashInToString() {
        // 一行 log.debug("user={}", user) 就足以把哈希写进日志，record 的默认 toString 是坑
        String text = User.create("alice", HASH).toString();

        assertThat(text).doesNotContain(HASH).contains("alice", "***");
    }
}
