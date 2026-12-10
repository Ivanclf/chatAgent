package com.agent.agent.application.login;

import com.agent.agent.common.exception.AgentException;
import com.agent.agent.common.exception.ErrorCode;
import com.agent.agent.config.properties.JwtProperties;
import com.agent.agent.domain.user.RefreshTokenStore;
import com.auth0.jwt.JWT;
import com.auth0.jwt.JWTVerifier;
import com.auth0.jwt.algorithms.Algorithm;
import com.auth0.jwt.exceptions.JWTVerificationException;
import com.auth0.jwt.exceptions.TokenExpiredException;
import com.auth0.jwt.interfaces.DecodedJWT;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.Objects;

/**
 * 令牌签发与校验。
 */
@Service
public class TokenService {

    /** 刷新令牌的随机字节数：32 字节 = 256 位，Base64 后 43 个字符。 */
    private static final int REFRESH_TOKEN_BYTES = 32;

    private final JwtProperties jwt;
    private final RefreshTokenStore refreshTokenStore;
    private final Algorithm algorithm;
    private final JWTVerifier verifier;
    private final SecureRandom random = new SecureRandom();

    public TokenService(JwtProperties jwt, RefreshTokenStore refreshTokenStore) {
        this.jwt = Objects.requireNonNull(jwt, "JwtProperties 不能为空");
        this.refreshTokenStore = Objects.requireNonNull(refreshTokenStore, "RefreshTokenStore 不能为空");
        if (!jwt.hasUsableSecret()) {
            throw new IllegalStateException(
                    "jwt.secret 未配置或不足 " + JwtProperties.MIN_SECRET_BYTES
                            + " 字节：请通过环境变量 JWT_SECRET 注入一段固定的随机串（更换后所有已签发令牌立即失效）");
        }
        this.algorithm = Algorithm.HMAC256(jwt.secret());
        this.verifier = JWT.require(algorithm).withIssuer(jwt.issuer()).build();
    }

    /**
     * 签发一对令牌。
     *
     * @param userId 已经过密码校验的用户
     */
    public TokenPair issue(String userId) {
        if (userId == null || userId.isBlank()) {
            throw new IllegalArgumentException("userId 不能为空");
        }
        Instant now = Instant.now();
        String accessToken = JWT.create()
                .withIssuer(jwt.issuer())
                .withSubject(userId)
                .withIssuedAt(now)
                .withExpiresAt(now.plus(jwt.accessTtl()))
                .sign(algorithm);

        String refreshToken = newRefreshToken();
        refreshTokenStore.save(refreshToken, userId, jwt.refreshTtl());

        return new TokenPair(accessToken, refreshToken, jwt.accessTtl().toSeconds(), userId);
    }

    /**
     * 校验 access token 并取出 {@code sub}（用户 id）。
     *
     * @throws AgentException {@link ErrorCode#AUTH_TOKEN_EXPIRED} 已过期（客户端该走 refresh）；
     *                        {@link ErrorCode#AUTH_TOKEN_INVALID} 签名不对、被篡改、不是本服务签发
     */
    public String userIdFromAccessToken(String accessToken) {
        if (accessToken == null || accessToken.isBlank()) {
            throw new AgentException(ErrorCode.AUTH_TOKEN_MISSING);
        }
        try {
            DecodedJWT decoded = verifier.verify(accessToken);
            String userId = decoded.getSubject();
            if (userId == null || userId.isBlank()) {
                // 签名对但没有 sub：只有本服务能签出这种 token，属于代码问题
                throw new AgentException(ErrorCode.AUTH_TOKEN_INVALID);
            }
            return userId;
        } catch (TokenExpiredException e) {
            throw new AgentException(ErrorCode.AUTH_TOKEN_EXPIRED, null, e);
        } catch (JWTVerificationException e) {
            throw new AgentException(ErrorCode.AUTH_TOKEN_INVALID, null, e);
        }
    }

    /**
     * 消费一枚刷新令牌：换出新 access token 的同时**吊销旧的**（旋转）。
     *
     * @throws AgentException {@link ErrorCode#AUTH_REFRESH_INVALID} 不存在、已用过或已过期
     */
    public String consumeRefreshToken(String refreshToken) {
        if (refreshToken == null || refreshToken.isBlank()) {
            throw new AgentException(ErrorCode.AUTH_REFRESH_INVALID);
        }
        return refreshTokenStore.consume(refreshToken)
                .orElseThrow(() -> new AgentException(ErrorCode.AUTH_REFRESH_INVALID));
    }

    /** 吊销刷新令牌。登出用；access token 无法撤回，只能等它自然过期。 */
    public void revokeRefreshToken(String refreshToken) {
        if (refreshToken == null || refreshToken.isBlank()) {
            return;
        }
        refreshTokenStore.revoke(refreshToken);
    }

    private String newRefreshToken() {
        byte[] bytes = new byte[REFRESH_TOKEN_BYTES];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
