package com.agent.agent.adapter.controller.dto;

import com.agent.agent.domain.user.User;

/**
 * 当前用户信息（{@code GET /auth/me}）。
 *
 * @param id        用户 id
 * @param username  登录名
 * @param createdAt 账号创建时间，ISO-8601
 */
public record CurrentUserResponse(String id, String username, String createdAt) {

    public static CurrentUserResponse of(User user) {
        return new CurrentUserResponse(user.id(), user.username(), user.createdAt().toString());
    }
}
