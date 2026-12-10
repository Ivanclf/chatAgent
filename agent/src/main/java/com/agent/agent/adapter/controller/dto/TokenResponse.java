package com.agent.agent.adapter.controller.dto;

import com.agent.agent.application.login.TokenPair;
import jakarta.validation.constraints.NotBlank;

/**
 * 令牌响应体，也是刷新 / 登出请求体的形状。
 *
 * @param accessToken  访问令牌，放 {@code Authorization: Bearer} 里
 * @param refreshToken 刷新令牌，过期前用它换新的访问令牌
 * @param tokenType    固定 {@code Bearer}，方便前端按 OAuth2 惯例拼请求头
 * @param expiresIn    access token 有效秒数
 */
public record TokenResponse(String accessToken, String refreshToken, String tokenType, long expiresIn) {

    public static TokenResponse of(TokenPair pair) {
        return new TokenResponse(pair.accessToken(), pair.refreshToken(), "Bearer", pair.expiresInSeconds());
    }

    /**
     * 刷新 / 登出请求体。
     *
     * @param refreshToken 登录时拿到的刷新令牌
     */
    public record RefreshRequest(
            @NotBlank(message = "refreshToken 不能为空") String refreshToken) {
    }
}
