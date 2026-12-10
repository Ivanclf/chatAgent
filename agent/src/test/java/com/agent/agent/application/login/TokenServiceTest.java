package com.agent.agent.application.login;

import com.agent.agent.common.exception.AgentException;
import com.agent.agent.common.exception.ErrorCode;
import com.agent.agent.config.properties.JwtProperties;
import com.agent.agent.domain.user.RefreshTokenStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 守卫 {@link TokenService}：签名可验、过期与伪造分得开、刷新令牌是「一次性」的。
 */
@ExtendWith(MockitoExtension.class)
class TokenServiceTest {

    private static final String SECRET = "unit-test-secret-0123456789abcdef0123456789";

    @Mock
    private RefreshTokenStore refreshTokenStore;

    private TokenService serviceWith(JwtProperties jwt) {
        return new TokenService(jwt, refreshTokenStore);
    }

    private TokenService service() {
        return serviceWith(new JwtProperties(SECRET, null, null, null));
    }

    @Test
    void accessTokenRoundTripsTheUserId() {
        String token = service().issue("u-1").accessToken();

        assertThat(service().userIdFromAccessToken(token)).isEqualTo("u-1");
    }

    @Test
    void refreshTokenIsOpaqueRandomAndSavedWithTtl() {
        TokenPair pair = service().issue("u-1");

        // 43 字符 = 32 字节 Base64URL 无填充；不是 JWT
        assertThat(pair.refreshToken()).hasSize(43).doesNotContain(".");
        assertThat(pair.expiresInSeconds()).isEqualTo(Duration.ofMinutes(15).toSeconds());
        verify(refreshTokenStore).save(pair.refreshToken(), "u-1", Duration.ofDays(7));
    }

    @Test
    void twoIssuesNeverProduceTheSameRefreshToken() {
        String first = service().issue("u-1").refreshToken();
        String second = service().issue("u-1").refreshToken();

        assertThat(first).isNotEqualTo(second);
    }

    @Test
    void expiredAccessTokenIsReportedAsExpiredNotInvalid() {
        // 客户端拿到 AUTH_TOKEN_EXPIRED 才知道该去 refresh，而不是重新登录
        TokenService shortLived = serviceWith(
                new JwtProperties(SECRET, null, Duration.ofMillis(1), null));
        String token = shortLived.issue("u-1").accessToken();
        sleep(50);

        assertThatThrownBy(() -> shortLived.userIdFromAccessToken(token))
                .isInstanceOfSatisfying(AgentException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.AUTH_TOKEN_EXPIRED));
    }

    @Test
    void tokenFromAnotherSecretIsInvalid() {
        String foreign = serviceWith(
                new JwtProperties("another-secret-0123456789abcdef0123456789", null, null, null))
                .issue("u-1").accessToken();

        assertThatThrownBy(() -> service().userIdFromAccessToken(foreign))
                .isInstanceOfSatisfying(AgentException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.AUTH_TOKEN_INVALID));
    }

    @Test
    void malformedTokenIsInvalid() {
        assertThatThrownBy(() -> service().userIdFromAccessToken("not-a-jwt"))
                .isInstanceOfSatisfying(AgentException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.AUTH_TOKEN_INVALID));
    }

    @Test
    void blankTokenIsMissing() {
        assertThatThrownBy(() -> service().userIdFromAccessToken("  "))
                .isInstanceOfSatisfying(AgentException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.AUTH_TOKEN_MISSING));
    }

    @Test
    void missingOrShortSecretFailsAtStartup() {
        // 空密钥签出来的 token 谁都能伪造：宁可引起不来，也不能悄悄跑
        assertThatThrownBy(() -> serviceWith(new JwtProperties(null, null, null, null)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("JWT_SECRET");
        assertThatThrownBy(() -> serviceWith(new JwtProperties("short", null, null, null)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("32");
    }

    @Test
    void secretOfExactly32BytesIsAccepted() {
        TokenService ok = serviceWith(new JwtProperties("x".repeat(32), null, null, null));

        assertThat(ok.issue("u-1").accessToken()).isNotBlank();
        assertThat("x".repeat(32).getBytes(StandardCharsets.UTF_8)).hasSize(32);
    }

    @Test
    void consumeReturnsUserId() {
        when(refreshTokenStore.consume("r-1")).thenReturn(Optional.of("u-1"));

        assertThat(service().consumeRefreshToken("r-1")).isEqualTo("u-1");
    }

    @Test
    void consumeOfUnknownTokenIsRefreshInvalid() {
        when(refreshTokenStore.consume("gone")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service().consumeRefreshToken("gone"))
                .isInstanceOfSatisfying(AgentException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.AUTH_REFRESH_INVALID));
        assertThatThrownBy(() -> service().consumeRefreshToken(null))
                .isInstanceOfSatisfying(AgentException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.AUTH_REFRESH_INVALID));
    }

    @Test
    void revokeIgnoresBlankButForwardsRealToken() {
        TokenService service = service();

        service.revokeRefreshToken(null);
        service.revokeRefreshToken("  ");
        verify(refreshTokenStore, never()).revoke(anyString());

        service.revokeRefreshToken("r-1");
        verify(refreshTokenStore).revoke("r-1");
    }

    @Test
    void issueRejectsBlankUserId() {
        assertThatThrownBy(() -> service().issue(" "))
                .isInstanceOf(IllegalArgumentException.class);
        verify(refreshTokenStore, never()).save(any(), any(), any());
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
