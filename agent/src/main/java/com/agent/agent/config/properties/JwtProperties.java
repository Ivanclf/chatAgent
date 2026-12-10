package com.agent.agent.config.properties;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * {@code jwt.*} 配置载体。
 *
 * @param secret     HS256 密钥，**只走环境变量 JWT_SECRET**；至少 32 字节
 * @param issuer     {@code iss} 声明，默认 {@code chatagent}
 * @param accessTtl  访问令牌有效期，默认 15 分钟
 * @param refreshTtl 刷新令牌有效期，默认 7 天
 */
@ConfigurationProperties(prefix = "jwt")
public record JwtProperties(String secret, String issuer, Duration accessTtl, Duration refreshTtl) {

    private static final String DEFAULT_ISSUER = "chatagent";
    private static final Duration DEFAULT_ACCESS_TTL = Duration.ofMinutes(15);
    private static final Duration DEFAULT_REFRESH_TTL = Duration.ofDays(7);

    /** HS256 的最小密钥长度：低于这个量级等于没签。 */
    public static final int MIN_SECRET_BYTES = 32;

    public JwtProperties {
        // secret 不 trim：空白字符也是密钥的一部分，悄悄改掉会变成「明明配了却验不过」
        secret = (secret == null) ? "" : secret;
        issuer = isBlank(issuer) ? DEFAULT_ISSUER : issuer;
        accessTtl = (accessTtl == null || accessTtl.isZero() || accessTtl.isNegative())
                ? DEFAULT_ACCESS_TTL
                : accessTtl;
        refreshTtl = (refreshTtl == null || refreshTtl.isZero() || refreshTtl.isNegative())
                ? DEFAULT_REFRESH_TTL
                : refreshTtl;
    }

    /** 密钥是否够长。由 {@code TokenService} 在构造期查，不满足就让启动失败。 */
    public boolean hasUsableSecret() {
        return !secret.isBlank()
                && secret.getBytes(StandardCharsets.UTF_8).length >= MIN_SECRET_BYTES;
    }

    @Override
    public String toString() {
        return "JwtProperties[secret=" + (secret.isEmpty() ? "<未配置>" : "***")
                + ", issuer=" + issuer
                + ", accessTtl=" + accessTtl
                + ", refreshTtl=" + refreshTtl + "]";
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
