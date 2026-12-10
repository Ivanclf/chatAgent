package com.agent.agent.adapter.data;

import com.agent.agent.common.exception.AgentException;
import com.agent.agent.common.exception.ErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 守卫 {@link RedisRefreshTokenStore} 的键派生：三个方法必须落在同一个摘要键上，
 * 且键里不出现令牌原文。
 *
 * <p>真实 Redis 上的「一次性」语义由 {@link RedisAuthStoresRedisTest} 覆盖，
 * 这里只钉住「键到底是什么」——它才是这次改动的安全收益所在。
 */
@ExtendWith(MockitoExtension.class)
class RedisRefreshTokenStoreTest {

    private static final String TOKEN = "raw-refresh-token-1";

    /**
     * {@code SHA-256("raw-refresh-token-1")} 的 Base64URL。
     *
     * <p>钉成常量而不是在测试里重算：一旦有人把 {@link RedisRefreshTokenStore#key}
     * 改回明文拼接，重算的实现会跟着一起错、测试仍是绿的。
     */
    private static final String DIGEST_KEY =
            "auth:refresh:ZTouWPo6oUZTj74SryFolX0-ia2byfGwA8Lwgz2QxGw";

    @Mock
    private StringRedisTemplate redis;

    @Mock
    private ValueOperations<String, String> values;

    private RedisRefreshTokenStore store;

    @BeforeEach
    void setUp() {
        lenient().when(redis.opsForValue()).thenReturn(values);
        store = new RedisRefreshTokenStore(redis);
    }

    @Test
    void saveStoresUnderDigestNotPlaintext() {
        store.save(TOKEN, "u-1", Duration.ofDays(7));

        verify(values).set(DIGEST_KEY, "u-1", Duration.ofDays(7));
        assertThat(DIGEST_KEY).doesNotContain(TOKEN);
    }

    @Test
    void consumeLooksUpTheSameDigest() {
        when(values.getAndDelete(DIGEST_KEY)).thenReturn("u-1");

        assertThat(store.consume(TOKEN)).contains("u-1");
    }

    @Test
    void revokeDeletesTheSameDigest() {
        store.revoke(TOKEN);

        verify(redis).delete(DIGEST_KEY);
    }

    @Test
    void differentTokensNeverShareAKey() {
        store.save("token-a", "u-1", Duration.ofMinutes(5));
        store.save("token-b", "u-1", Duration.ofMinutes(5));

        ArgumentCaptor<String> keys = ArgumentCaptor.forClass(String.class);
        verify(values, times(2)).set(keys.capture(), eq("u-1"), any(Duration.class));

        assertThat(keys.getAllValues())
                .doesNotHaveDuplicates()
                .allSatisfy(key -> assertThat(key)
                        .startsWith("auth:refresh:")
                        // 前缀 13 + 摘要 43 = 56：定长说明走的是摘要，不是变长的原文
                        .hasSize(56));
    }

    @Test
    void blankTokenIsRejectedBeforeTouchingRedis() {
        assertThatThrownBy(() -> store.consume("  "))
                .isInstanceOf(IllegalArgumentException.class);

        verifyNoInteractions(values);
    }

    @Test
    void redisFailureIsTranslatedToStorageUnavailable() {
        when(values.getAndDelete(DIGEST_KEY))
                .thenThrow(new DataAccessResourceFailureException("down"));

        assertThatThrownBy(() -> store.consume(TOKEN))
                .isInstanceOfSatisfying(AgentException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.STORAGE_UNAVAILABLE));
    }
}
