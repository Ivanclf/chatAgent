package com.agent.agent.config.properties;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.List;

/**
 * {@code auth.*} 配置载体（JWT 参数在 {@link JwtProperties}）。
 *
 * <p>缺省值写在紧凑构造器里，与 {@link LlmProperties} 同一套做法：yml 少写一项
 * 不会把 {@code null} 递到登录逻辑里。
 *
 * @param maxLoginAttempts 连续登录失败达到几次触发锁定，默认 5
 * @param lockDuration     锁定时长，默认 15 分钟
 * @param bootstrapUsers   启动时预置的账号；空表示不预置。**只在 profile 里配置**
 */
@ConfigurationProperties(prefix = "auth")
public record AuthProperties(
        Integer maxLoginAttempts,
        Duration lockDuration,
        List<BootstrapUser> bootstrapUsers) {

    private static final int DEFAULT_MAX_LOGIN_ATTEMPTS = 5;
    private static final Duration DEFAULT_LOCK_DURATION = Duration.ofMinutes(15);

    public AuthProperties {
        maxLoginAttempts = (maxLoginAttempts == null || maxLoginAttempts <= 0)
                ? DEFAULT_MAX_LOGIN_ATTEMPTS
                : maxLoginAttempts;
        lockDuration = (lockDuration == null || lockDuration.isZero() || lockDuration.isNegative())
                ? DEFAULT_LOCK_DURATION
                : lockDuration;
        // copyOf 同时挡住列表里混进 null 元素：那种配置注定在建号时炸，不如启动期就说清楚
        bootstrapUsers = (bootstrapUsers == null) ? List.of() : List.copyOf(bootstrapUsers);
    }

    /**
     * record 默认的 {@code toString()} 会把每条 {@code bootstrapUsers[].password} 原样打出来，
     * 而 Spring 绑定失败时也会把对象拼进异常信息。与 {@code LlmProperties} 同一套打码做法。
     */
    @Override
    public String toString() {
        return "AuthProperties[maxLoginAttempts=" + maxLoginAttempts
                + ", lockDuration=" + lockDuration
                + ", bootstrapUsers=" + bootstrapUsers.stream()
                .map(user -> user == null ? "<null>" : user.username() + ":***")
                .toList()
                + "]";
    }

    /**
     * 一条预置账号。
     *
     * @param username 登录名
     * @param password 明文密码；**不落库**，只用于启动时现算 BCrypt 哈希
     */
    public record BootstrapUser(String username, String password) {

        @Override
        public String toString() {
            return "BootstrapUser[username=" + username + ", password=***]";
        }
    }
}
