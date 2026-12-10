package com.agent.agent.common.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Component;

/**
 * 密码哈希的唯一入口。
 *
 * <p>业务代码只认这里的 {@link #hash(String)} 与 {@link #matches(String, String)}，
 * 不直接引用 {@code BCryptPasswordEncoder}——否则「换哈希算法」或「调 cost」
 * 就得全项目搜一遍调用点，还容易漏掉某处写成明文比较。
 *
 * <p>只引 {@code spring-security-crypto}，不引完整 Spring Security：项目只需要
 * 这一件事，不背 filter chain。
 */
@Component
public class PasswordHasher {

    private static final Logger log = LoggerFactory.getLogger(PasswordHasher.class);

    /** 默认强度 10：单次哈希约 50–100ms，够挡住离线爆破，也不至于拖慢启动。 */
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();

    /**
     * 算 BCrypt 哈希。
     *
     * @param rawPassword 配置里的明文密码，只会存在于内存与哈希过程中
     * @return 60 字符的 BCrypt 串（{@code $2a$} 开头），可直接交给 {@code User.create}
     * @throws IllegalArgumentException 明文为空——空密码等于没有密码，必须拦在入口
     */
    public String hash(String rawPassword) {
        if (rawPassword == null || rawPassword.isBlank()) {
            throw new IllegalArgumentException("明文密码不能为空");
        }
        return encoder.encode(rawPassword);
    }

    /**
     * 比对密码。
     *
     * <p>库里存了非 BCrypt 的串（典型是有人手工把明文写进 Redis）时，
     * {@code BCryptPasswordEncoder} 会抛 {@link IllegalArgumentException}。
     * 这里收敛成 {@code false}：登录链路对外只有一个「用户名或密码错误」，
     * 让一条脏数据把接口打成 500 既暴露了「这个账号有问题」，也没法自愈。
     *
     * @param rawPassword  客户端提交的明文
     * @param passwordHash 库里存的 BCrypt 哈希
     * @return 匹配为 {@code true}；任一参数为空、或哈希格式非法，一律 {@code false}
     */
    public boolean matches(String rawPassword, String passwordHash) {
        if (rawPassword == null || passwordHash == null || passwordHash.isBlank()) {
            return false;
        }
        try {
            return encoder.matches(rawPassword, passwordHash);
        } catch (IllegalArgumentException e) {
            log.warn("密码哈希不是合法的 BCrypt 串，比对按失败处理（检查该用户的 passwordHash 字段）");
            return false;
        }
    }
}
