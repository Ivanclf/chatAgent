package com.agent.agent.application.login;

/**
 * 一次签发产出的一对令牌。
 *
 * @param accessToken       自包含 JWT，放 {@code Authorization: Bearer} 里
 * @param refreshToken      不透明随机串，换新访问令牌用
 * @param expiresInSeconds  access token 剩余有效秒数，给前端做续期提示
 * @param userId            归属用户，仅用于日志与审计，**不返回给客户端**
 */
public record TokenPair(String accessToken, String refreshToken, long expiresInSeconds, String userId) {
}
