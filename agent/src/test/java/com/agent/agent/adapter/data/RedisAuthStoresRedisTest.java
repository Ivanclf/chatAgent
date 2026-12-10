package com.agent.agent.adapter.data;

import com.agent.agent.domain.user.LoginAttemptStore;
import com.agent.agent.domain.user.RefreshTokenStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 真实 Redis 上验证两个鉴权存储：刷新令牌的「一次性」与失败计数的过期窗口。
 *
 * <p>这两条都依赖 Redis 的原子命令（{@code GETDEL} / {@code INCR} + {@code EXPIRE}），
 * Mockito 只能证明「我们调了哪个方法」，证明不了语义。
 *
 * <p><b>默认不跑</b>，与 {@code RedisUserStoreRedisTest} 同一个开关：
 * <pre>{@code ./mvnw test -Dtest=RedisAuthStoresRedisTest -Dredis.it=true}</pre>
 */
@EnabledIfSystemProperty(named = "redis.it", matches = "true")
class RedisAuthStoresRedisTest {

    private LettuceConnectionFactory connectionFactory;
    private StringRedisTemplate redis;
    private RefreshTokenStore refreshTokenStore;
    private LoginAttemptStore loginAttemptStore;
    private String username;

    @BeforeEach
    void setUp() {
        connectionFactory = new LettuceConnectionFactory("127.0.0.1", 6379);
        connectionFactory.afterPropertiesSet();
        redis = new StringRedisTemplate(connectionFactory);
        redis.afterPropertiesSet();
        refreshTokenStore = new RedisRefreshTokenStore(redis);
        loginAttemptStore = new RedisLoginAttemptStore(redis);
        username = "it-" + UUID.randomUUID();
    }

    @AfterEach
    void tearDown() {
        if (redis != null) {
            redis.delete(RedisLoginAttemptStore.KEY_PREFIX + username);
        }
        if (connectionFactory != null) {
            connectionFactory.destroy();
        }
    }

    @Test
    void refreshTokenCanBeConsumedOnlyOnce() {
        String token = "it-refresh-" + UUID.randomUUID();
        refreshTokenStore.save(token, "u-1", Duration.ofMinutes(5));

        assertThat(refreshTokenStore.consume(token)).contains("u-1");
        // 第二次必须为空：否则被偷走的令牌能在有效期内无限换新
        assertThat(refreshTokenStore.consume(token)).isEmpty();
    }

    @Test
    void refreshTokenExpiresAccordingToTtl() throws Exception {
        String token = "it-refresh-" + UUID.randomUUID();
        refreshTokenStore.save(token, "u-1", Duration.ofMillis(1));

        Thread.sleep(50);

        assertThat(refreshTokenStore.consume(token)).isEmpty();
    }

    @Test
    void refreshTokenIsStoredUnderDigestNotPlaintext() {
        String token = "it-refresh-" + UUID.randomUUID();
        refreshTokenStore.save(token, "u-1", Duration.ofMinutes(5));

        // 原文不得出现在键空间里：Redis 内容泄露（备份 / MONITOR / 误开公网）不等于凭证泄露
        assertThat(redis.hasKey(RedisRefreshTokenStore.KEY_PREFIX + token)).isFalse();
        // 但摘要键必须仍然能被消费
        assertThat(refreshTokenStore.consume(token)).contains("u-1");
    }

    @Test
    void revokedTokenIsGoneImmediately() {
        String token = "it-refresh-" + UUID.randomUUID();
        refreshTokenStore.save(token, "u-1", Duration.ofHours(1));

        refreshTokenStore.revoke(token);

        assertThat(refreshTokenStore.consume(token)).isEmpty();
        // 吊销一个不存在的令牌不报错（登出要幂等）
        refreshTokenStore.revoke(token);
    }

    @Test
    void failuresAccumulateAndClear() {
        assertThat(loginAttemptStore.failureCount(username)).isZero();

        assertThat(loginAttemptStore.recordFailure(username, Duration.ofMinutes(15))).isEqualTo(1);
        assertThat(loginAttemptStore.recordFailure(username, Duration.ofMinutes(15))).isEqualTo(2);
        assertThat(loginAttemptStore.failureCount(username)).isEqualTo(2);

        loginAttemptStore.clear(username);
        assertThat(loginAttemptStore.failureCount(username)).isZero();
    }

    @Test
    void failureCounterCarriesTheLockWindow() {
        loginAttemptStore.recordFailure(username, Duration.ofMinutes(15));

        Long ttl = redis.getExpire(RedisLoginAttemptStore.KEY_PREFIX + username);

        // 窗口从第一次失败开始计时：没有 TTL 的话计数永不过期，账号会被永久锁死
        assertThat(ttl).isNotNull().isPositive().isLessThanOrEqualTo(Duration.ofMinutes(15).toSeconds());
    }

    @Test
    void failureCounterHealsKeyLeftWithoutTtl() {
        String key = RedisLoginAttemptStore.KEY_PREFIX + username;
        // 模拟「INCR 成功、EXPIRE 之前进程被 kill」留下的脏键：有计数、无 TTL
        redis.opsForValue().set(key, "4");
        assertThat(redis.getExpire(key)).isEqualTo(-1L);

        // 脚本里顺手补 TTL，否则下一次失败就把账号锁到永久
        assertThat(loginAttemptStore.recordFailure(username, Duration.ofMinutes(15))).isEqualTo(5);

        Long ttl = redis.getExpire(key);
        assertThat(ttl).isNotNull().isPositive().isLessThanOrEqualTo(Duration.ofMinutes(15).toSeconds());
    }
}
