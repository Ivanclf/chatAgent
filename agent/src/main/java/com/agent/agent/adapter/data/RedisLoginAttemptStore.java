package com.agent.agent.adapter.data;

import com.agent.agent.common.exception.AgentException;
import com.agent.agent.common.exception.ErrorCode;
import com.agent.agent.domain.user.LoginAttemptStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Repository;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Objects;

/**
 * 登录失败计数的 Redis 实现。
 *
 * <p>计数与过期时间是<b>同一段 Lua 脚本</b>（{@code classpath:redis/login-attempt.lua}）
 * 里完成的：分两步做，中间断连就会留下「有计数、无 TTL」的键，把那账号永久锁死。
 */
@Repository
public class RedisLoginAttemptStore implements LoginAttemptStore {

    private static final Logger log = LoggerFactory.getLogger(RedisLoginAttemptStore.class);

    /** 计数脚本的位置，随 jar 打包。 */
    private static final String SCRIPT_PATH = "redis/login-attempt.lua";

    static final String KEY_PREFIX = "auth:fail:";

    private final StringRedisTemplate redis;
    private final RedisScript<Long> recordFailureScript;

    public RedisLoginAttemptStore(StringRedisTemplate redis) {
        this.redis = Objects.requireNonNull(redis, "StringRedisTemplate 不能为空");
        // 启动期就读进内存：脚本文件缺失或不可读应当让上下文起不来，而不是等到第一次登录失败
        this.recordFailureScript = new DefaultRedisScript<>(loadScript(), Long.class);
    }

    @Override
    public int failureCount(String username) {
        String value;
        try {
            value = redis.opsForValue().get(key(username));
        } catch (DataAccessException e) {
            throw storageUnavailable("读取登录失败计数失败", e);
        }
        return parseCount(value);
    }

    @Override
    public int recordFailure(String username, Duration window) {
        String key = key(username);
        // 窗口至少 1 秒：配成 500ms 时 toSeconds() 是 0，EXPIRE 0 会把键直接删掉，
        // 计数永远停在 0，锁定形同虚设
        String windowSeconds = String.valueOf(Math.max(1, window.toSeconds()));

        Long count;
        try {
            count = redis.execute(recordFailureScript, List.of(key), windowSeconds);
        } catch (DataAccessException e) {
            throw storageUnavailable("累加登录失败计数失败", e);
        }
        return (count == null) ? 0 : count.intValue();
    }

    @Override
    public void clear(String username) {
        try {
            redis.delete(key(username));
        } catch (DataAccessException e) {
            // 登录已经成功了，清计数失败不该把成功变成失败；最多是下次少一次重锁机会
            log.warn("清除登录失败计数失败，该用户可能比预期更早被锁定", e);
        }
    }

    /** 启动期读入脚本；失败说明打包漏了资源，属于部署错误，直接让上下文起不来。 */
    private static String loadScript() {
        ClassPathResource resource = new ClassPathResource(SCRIPT_PATH);
        try (InputStream in = resource.getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("无法加载登录失败计数脚本：" + SCRIPT_PATH, e);
        }
    }

    private static int parseCount(String value) {
        if (value == null || value.isBlank()) {
            return 0;
        }
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            // 手工改坏了的键：按 0 处理并留痕，不让登录接口因为一个脏键 500
            log.warn("登录失败计数的值不是整数，按 0 处理：{}", value);
            return 0;
        }
    }

    private static String key(String username) {
        return KEY_PREFIX + username;
    }

    private static AgentException storageUnavailable(String action, DataAccessException cause) {
        log.warn("Redis 登录失败计数异常：{}", action, cause);
        return new AgentException(ErrorCode.STORAGE_UNAVAILABLE, null, cause);
    }
}
