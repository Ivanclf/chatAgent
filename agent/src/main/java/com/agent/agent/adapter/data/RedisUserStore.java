package com.agent.agent.adapter.data;

import com.agent.agent.common.exception.AgentException;
import com.agent.agent.common.exception.ErrorCode;
import com.agent.agent.domain.user.User;
import com.agent.agent.domain.user.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * 用户存储的 Redis 实现：{@link UserRepository} 的唯一适配器。
 */
@Repository
public class RedisUserStore implements UserRepository {

    private static final Logger log = LoggerFactory.getLogger(RedisUserStore.class);

    /** 用户记录的键前缀，后接 id。 */
    static final String ID_KEY_PREFIX = "user:";

    /** 用户名索引的键前缀，后接 username。 */
    static final String NAME_KEY_PREFIX = "user:name:";

    static final String FIELD_ID = "id";
    static final String FIELD_USERNAME = "username";
    static final String FIELD_PASSWORD_HASH = "passwordHash";
    static final String FIELD_CREATED_AT = "createdAt";

    private final StringRedisTemplate redis;

    public RedisUserStore(StringRedisTemplate redis) {
        this.redis = Objects.requireNonNull(redis, "StringRedisTemplate 不能为空");
    }

    @Override
    public Optional<User> findById(String id) {
        if (id == null || id.isBlank()) {
            return Optional.empty();
        }
        Map<String, String> record;
        try {
            record = hash().entries(idKey(id));
        } catch (DataAccessException e) {
            throw storageUnavailable("读取用户记录失败（id=" + id + "）", e);
        }
        if (record == null || record.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(toUser(id, record));
    }

    @Override
    public Optional<User> findByUsername(String username) {
        if (username == null || username.isBlank()) {
            return Optional.empty();
        }
        String normalized = username.trim();
        String id;
        try {
            id = values().get(nameKey(normalized));
        } catch (DataAccessException e) {
            throw storageUnavailable("读取用户名索引失败（username=" + normalized + "）", e);
        }
        if (id == null || id.isBlank()) {
            return Optional.empty();
        }
        Optional<User> user = findById(id);
        if (user.isEmpty()) {
            // 悬空索引：正常流程里只在「抢到名字但写记录失败且回滚也没成功」时出现。
            // 这种情况下名字被永久占住、登录又永远查不到人，必须留下痕迹而不是静默返回空。
            log.warn("用户名索引指向不存在的用户记录：username={}, id={}", normalized, id);
        }
        return user;
    }

    @Override
    public boolean createIfAbsent(User user) {
        Objects.requireNonNull(user, "user 不能为空");
        String nameKey = nameKey(user.username());
        String idKey = idKey(user.id());

        Boolean claimed;
        try {
            // SETNX：已存在的用户名不会被覆盖，因此改配置里的密码**不会**重置已有账号
            claimed = values().setIfAbsent(nameKey, user.id());
        } catch (DataAccessException e) {
            throw storageUnavailable("占用用户名失败（username=" + user.username() + "）", e);
        }
        if (!Boolean.TRUE.equals(claimed)) {
            return false;
        }

        try {
            hash().putAll(idKey, toRecord(user));
        } catch (DataAccessException e) {
            // 记录没写成，名字却已被占用：回滚掉占位，否则该用户名永远登录不了
            releaseNameKey(nameKey);
            throw storageUnavailable("写入用户记录失败（id=" + user.id() + "）", e);
        }
        return true;
    }

    /** 用户记录 → Redis Hash 字段。{@code createdAt} 存 ISO-8601，人类可读。 */
    private static Map<String, String> toRecord(User user) {
        return Map.of(
                FIELD_ID, user.id(),
                FIELD_USERNAME, user.username(),
                FIELD_PASSWORD_HASH, user.passwordHash(),
                FIELD_CREATED_AT, user.createdAt().toString());
    }

    /**
     * Hash 记录 → 用户。字段缺失或时间串坏了说明数据被手工改坏了，
     * 这时返回 {@code empty} 会让「账号存在但登录永远失败」，所以直接报出去。
     */
    private static User toUser(String id, Map<String, String> record) {
        String username = record.get(FIELD_USERNAME);
        String passwordHash = record.get(FIELD_PASSWORD_HASH);
        String createdAtText = record.get(FIELD_CREATED_AT);
        if (isBlank(username) || isBlank(passwordHash) || isBlank(createdAtText)) {
            log.error("用户记录字段不完整，id={}，实际字段={}", id, record.keySet());
            throw new AgentException(ErrorCode.STORAGE_UNAVAILABLE, "用户数据不完整，请联系运维检查 Redis");
        }
        Instant createdAt;
        try {
            createdAt = Instant.parse(createdAtText);
        } catch (DateTimeParseException e) {
            log.error("用户记录的 createdAt 不是合法 ISO-8601，id={}，值={}", id, createdAtText);
            throw new AgentException(ErrorCode.STORAGE_UNAVAILABLE, "用户数据不完整，请联系运维检查 Redis", e);
        }
        try {
            return new User(id, username, passwordHash, createdAt);
        } catch (IllegalArgumentException e) {
            // passwordHash 不是 BCrypt（多半被手工写成了明文）
            log.error("用户记录不满足 User 的不变量，id={}：{}", id, e.getMessage());
            throw new AgentException(ErrorCode.STORAGE_UNAVAILABLE, "用户数据不完整，请联系运维检查 Redis", e);
        }
    }

    private void releaseNameKey(String nameKey) {
        try {
            redis.delete(nameKey);
        } catch (DataAccessException e) {
            // 回滚失败只能记下来：用户名已被占住，需要人工删掉这个键才能重新建号
            log.warn("回滚用户名占位失败，需手工删除 {} 后重启", nameKey, e);
        }
    }

    /** {@code user:{id}} */
    private static String idKey(String id) {
        return ID_KEY_PREFIX + id;
    }

    /** {@code user:name:{username}} */
    private static String nameKey(String username) {
        return NAME_KEY_PREFIX + username;
    }

    private ValueOperations<String, String> values() {
        return redis.opsForValue();
    }

    private HashOperations<String, String, String> hash() {
        return redis.<String, String>opsForHash();
    }

    /**
     * 统一把 Redis 故障转成业务码。
     *
     * @param action 当时在做什么（抢占名字 / 写记录 / 读索引）。这条只进日志：
     *               {@link AgentException} 的 message 是给客户端看的，不能带键名与地址
     */
    private static AgentException storageUnavailable(String action, DataAccessException cause) {
        log.warn("Redis 用户存储异常：{}", action, cause);
        return new AgentException(ErrorCode.STORAGE_UNAVAILABLE, null, cause);
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
