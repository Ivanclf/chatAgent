package com.agent.agent.domain.user;

import java.util.Optional;

/**
 * 用户存储端口。
 */
public interface UserRepository {

    /**
     * 按 id 查用户。
     *
     * @param id 用户 id（JWT 的 {@code sub}）
     * @return 用户；不存在时为空
     */
    Optional<User> findById(String id);

    /**
     * 按登录名查用户。登录链路的第一步，之后才做密码比对。
     *
     * @param username 登录名
     * @return 用户；不存在时为空
     */
    Optional<User> findByUsername(String username);

    /**
     * 用户名未被占用时创建用户，语义对应 Redis 的 {@code SETNX user:name:{username}}。
     *
     * @param user 待创建的用户，{@code id} 已由 {@link User#create} 生成
     * @return {@code true} 本次创建成功；{@code false} 用户名已存在，未做任何修改
     */
    boolean createIfAbsent(User user);
}
