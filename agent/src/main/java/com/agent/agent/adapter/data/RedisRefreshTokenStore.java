package com.agent.agent.adapter.data;

import com.agent.agent.common.exception.AgentException;
import com.agent.agent.common.exception.ErrorCode;
import com.agent.agent.domain.user.RefreshTokenStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Repository;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Base64;
import java.util.Objects;
import java.util.Optional;

/**
 * 刷新令牌的 Redis 实现。
 *
 * <p>键不是令牌原文，而是 <b>SHA-256(令牌)</b> 的 Base64URL：Redis 里的内容一旦泄露
 * （备份、误开公网、有人 {@code MONITOR}），拿到的只是摘要，换不出任何可用凭证。
 * 令牌原文只存在于客户端与请求体里，服务端每次用时现算摘要。
 *
 * <p>摘要不可逆、且不含盐：同一枚令牌永远映射到同一个键，{@code consume} 的
 * 「取走即删」语义不受影响。
 */
@Repository
public class RedisRefreshTokenStore implements RefreshTokenStore {

    private static final Logger log = LoggerFactory.getLogger(RedisRefreshTokenStore.class);

    /** 键前缀，与 {@code user:*} 区分开：这里是「短期凭证」，不是用户数据。 */
    static final String KEY_PREFIX = "auth:refresh:";

    private final StringRedisTemplate redis;

    public RedisRefreshTokenStore(StringRedisTemplate redis) {
        this.redis = Objects.requireNonNull(redis, "StringRedisTemplate 不能为空");
    }

    @Override
    public void save(String refreshToken, String userId, Duration ttl) {
        String key = key(refreshToken);
        try {
            redis.opsForValue().set(key, userId, ttl);
        } catch (DataAccessException e) {
            throw storageUnavailable("写入刷新令牌失败", e);
        }
    }

    @Override
    public Optional<String> consume(String refreshToken) {
        String key = key(refreshToken);
        String userId;
        try {
            userId = redis.opsForValue().getAndDelete(key);
        } catch (DataAccessException e) {
            throw storageUnavailable("读取刷新令牌失败", e);
        }
        return Optional.ofNullable(userId);
    }

    @Override
    public void revoke(String refreshToken) {
        String key = key(refreshToken);
        try {
            redis.delete(key);
        } catch (DataAccessException e) {
            throw storageUnavailable("吊销刷新令牌失败", e);
        }
    }

    /** {@code auth:refresh:{Base64URL(SHA-256(令牌))}}，43 字符定长，不含令牌原文。 */
    static String key(String refreshToken) {
        return KEY_PREFIX + digest(refreshToken);
    }

    /**
     * 令牌 → 存储键摘要。
     *
     * @throws IllegalArgumentException 令牌为空——调用方本该先拦住，走到这里属于编程错误
     */
    private static String digest(String refreshToken) {
        if (refreshToken == null || refreshToken.isBlank()) {
            throw new IllegalArgumentException("refreshToken 不能为空");
        }
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest(refreshToken.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(hash);
        } catch (NoSuchAlgorithmException e) {
            // 每个 JVM 都必须实现 SHA-256（JCA 规范要求）；真没有就是运行环境坏了
            throw new IllegalStateException("JVM 未提供 SHA-256，无法派生刷新令牌的存储键", e);
        }
    }

    private static AgentException storageUnavailable(String action, DataAccessException cause) {
        log.warn("Redis 刷新令牌存储异常：{}", action, cause);
        return new AgentException(ErrorCode.STORAGE_UNAVAILABLE, null, cause);
    }
}
