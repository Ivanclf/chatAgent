package com.agent.agent.domain.user;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * 用户领域对象。
 */
public record User(
        /** 用户 id，{@code user:{id}} 的键后缀，JWT 的 {@code sub} 就是它。 */
        String id,
        /** 登录名，全局唯一，{@code user:name:{username}} 的第二主键。 */
        String username,
        /** BCrypt 哈希，**不是**明文密码。 */
        String passwordHash,
        Instant createdAt) {

    /** BCrypt 的输出固定 60 字符，以 {@code $2a$} / {@code $2b$} / {@code $2y$} 开头。 */
    private static final String BCRYPT_PREFIX = "$2";
    private static final int BCRYPT_LENGTH = 60;

    public User {
        id = requireText(id, "id");
        username = requireText(username, "username");
        passwordHash = requireBcryptHash(passwordHash);
        createdAt = Objects.requireNonNull(createdAt, "createdAt 不能为空");
    }

    /**
     * 新建用户：{@code id} 与 {@code createdAt} 由领域自己生成，调用方只提供业务字段。
     *
     * @param username     登录名，两端空白会被去掉
     * @param passwordHash BCrypt 哈希，**不要**传明文
     * @return 尚未持久化的用户（持久化走 {@link UserRepository#createIfAbsent}）
     */
    public static User create(String username, String passwordHash) {
        return new User(UUID.randomUUID().toString(), username, passwordHash, Instant.now());
    }

    /**
     * record 默认的 {@code toString()} 会把 {@code passwordHash} 原样打出来。
     * 只要有 {@code log.debug("user={}", user)} 这样的语句，哈希就进日志了——这里显式盖掉。
     */
    @Override
    public String toString() {
        return "User[id=" + id + ", username=" + username + ", passwordHash=***, createdAt=" + createdAt + "]";
    }

    private static String requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " 不能为空");
        }
        return value.trim();
    }

    /**
     * 拦住「不小心把明文密码存进来」这一类错误——统一前缀校验比事后审计便宜得多。
     */
    private static String requireBcryptHash(String passwordHash) {
        if (passwordHash == null || passwordHash.isBlank()) {
            throw new IllegalArgumentException("passwordHash 不能为空");
        }
        String hash = passwordHash.trim();
        if (hash.length() != BCRYPT_LENGTH || !hash.startsWith(BCRYPT_PREFIX)) {
            throw new IllegalArgumentException(
                    "passwordHash 只接受 BCrypt 哈希（$2a$/$2b$/$2y$ 开头、60 字符），传入的值疑似明文密码");
        }
        return hash;
    }
}
