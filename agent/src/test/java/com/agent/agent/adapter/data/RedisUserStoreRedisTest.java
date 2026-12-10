package com.agent.agent.adapter.data;

import com.agent.agent.application.login.BootstrapUserSeeder;
import com.agent.agent.common.security.PasswordHasher;
import com.agent.agent.config.properties.AuthProperties;
import com.agent.agent.domain.user.User;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 真实 Redis 上的端到端验证：{@code SETNX} 的幂等性与「改配置不重置密码」。
 *
 * <p>这是唯一能证明「第二条 SETNX 真的没覆盖哈希」的测试——Mockito 只能证明我们
 * 调了 {@code setIfAbsent} 并尊重了它的返回值。
 *
 * <p><b>默认不跑</b>：需要本机 Redis（默认 {@code 127.0.0.1:6379}）。手动执行：
 * <pre>{@code ./mvnw test -Dtest=RedisUserStoreRedisTest -Dredis.it=true}</pre>
 * 用 {@code it-<uuid>} 前缀的用户名，结束后清理自己建的键，不碰已有账号。
 */
@EnabledIfSystemProperty(named = "redis.it", matches = "true")
class RedisUserStoreRedisTest {

    private final List<String> createdUsernames = new ArrayList<>();
    private final PasswordHasher passwordHasher = new PasswordHasher();

    private LettuceConnectionFactory connectionFactory;
    private StringRedisTemplate redis;
    private RedisUserStore store;

    @BeforeEach
    void setUp() {
        connectionFactory = new LettuceConnectionFactory("127.0.0.1", 6379);
        connectionFactory.afterPropertiesSet();
        redis = new StringRedisTemplate(connectionFactory);
        redis.afterPropertiesSet();
        store = new RedisUserStore(redis);
    }

    @AfterEach
    void tearDown() {
        if (redis != null) {
            List<String> keys = new ArrayList<>();
            for (String username : createdUsernames) {
                String nameKey = RedisUserStore.NAME_KEY_PREFIX + username;
                String id = redis.opsForValue().get(nameKey);
                if (id != null) {
                    keys.add(RedisUserStore.ID_KEY_PREFIX + id);
                }
                keys.add(nameKey);
            }
            if (!keys.isEmpty()) {
                redis.delete(keys);
            }
        }
        if (connectionFactory != null) {
            connectionFactory.destroy();
        }
    }

    @Test
    void setnxIsIdempotentAndNeverResetsPassword() {
        String username = newUsername();
        User first = User.create(username, passwordHasher.hash("first-pass"));
        assertThat(store.createIfAbsent(first)).isTrue();

        // 索引与记录两处都真的写进去了
        assertThat(redis.opsForValue().get(RedisUserStore.NAME_KEY_PREFIX + username))
                .isEqualTo(first.id());
        User loaded = store.findByUsername(username).orElseThrow();
        assertThat(loaded.id()).isEqualTo(first.id());
        assertThat(loaded.createdAt()).isEqualTo(first.createdAt());

        // 同名再建一次（模拟「改了配置里的密码后重启」）：必须失败且密码不变
        User second = User.create(username, passwordHasher.hash("second-pass"));
        assertThat(store.createIfAbsent(second)).isFalse();

        User afterRestart = store.findByUsername(username).orElseThrow();
        assertThat(afterRestart.id()).isEqualTo(first.id());
        assertThat(afterRestart.passwordHash()).isEqualTo(first.passwordHash());
        assertThat(passwordHasher.matches("first-pass", afterRestart.passwordHash())).isTrue();
        assertThat(passwordHasher.matches("second-pass", afterRestart.passwordHash())).isFalse();
    }

    @Test
    void findByIdReadsBackTheSameUser() {
        String username = newUsername();
        User user = User.create(username, passwordHasher.hash("pw"));
        assertThat(store.createIfAbsent(user)).isTrue();

        User loaded = store.findById(user.id()).orElseThrow();

        assertThat(loaded).isEqualTo(user);
    }

    @Test
    void seederOnlyCreatesMissingUsers() {
        String username = newUsername();
        new BootstrapUserSeeder(
                new AuthProperties(null, null,
                        List.of(new AuthProperties.BootstrapUser(username, "seed-pass"))),
                store, passwordHasher).run(null);

        User seeded = store.findByUsername(username).orElseThrow();
        assertThat(passwordHasher.matches("seed-pass", seeded.passwordHash())).isTrue();

        // 再跑一次、这次配置里换了密码：账号不该被重建，密码也不该变
        new BootstrapUserSeeder(
                new AuthProperties(null, null,
                        List.of(new AuthProperties.BootstrapUser(username, "changed-pass"))),
                store, passwordHasher).run(null);

        User afterSecondRun = store.findByUsername(username).orElseThrow();
        assertThat(afterSecondRun.id()).isEqualTo(seeded.id());
        assertThat(afterSecondRun.passwordHash()).isEqualTo(seeded.passwordHash());
    }

    private String newUsername() {
        String username = "it-" + UUID.randomUUID();
        createdUsernames.add(username);
        return username;
    }
}
