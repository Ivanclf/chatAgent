package com.agent.agent.application.login;

import com.agent.agent.common.exception.AgentException;
import com.agent.agent.common.exception.ErrorCode;
import com.agent.agent.common.security.PasswordHasher;
import com.agent.agent.config.properties.AuthProperties;
import com.agent.agent.config.properties.JwtProperties;
import com.agent.agent.domain.user.LoginAttemptStore;
import com.agent.agent.domain.user.RefreshTokenStore;
import com.agent.agent.domain.user.User;
import com.agent.agent.domain.user.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 守卫 {@link LoginService}：失败不区分「用户不存在」与「密码错」、
 * 失败计数与锁定、刷新令牌旋转、登出吊销。
 */
@ExtendWith(MockitoExtension.class)
class LoginServiceTest {

    private static final String SECRET = "unit-test-secret-0123456789abcdef0123456789";
    private static final int MAX_ATTEMPTS = 3;

    @Mock
    private UserRepository userRepository;

    @Mock
    private LoginAttemptStore loginAttemptStore;

    @Mock
    private RefreshTokenStore refreshTokenStore;

    private final PasswordHasher passwordHasher = new PasswordHasher();

    private LoginService loginService;

    @BeforeEach
    void setUp() {
        AuthProperties properties = new AuthProperties(MAX_ATTEMPTS, Duration.ofMinutes(15), List.of());
        loginService = new LoginService(userRepository, passwordHasher,
                new TokenService(new JwtProperties(SECRET, null, null, null), refreshTokenStore),
                loginAttemptStore, properties);
    }

    private User alice() {
        return new User("u-1", "alice", passwordHasher.hash("correct"), Instant.parse("2026-01-01T00:00:00Z"));
    }

    @Test
    void successfulLoginIssuesPairAndClearsFailures() {
        when(loginAttemptStore.failureCount("alice")).thenReturn(2);
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(alice()));

        TokenPair pair = loginService.login("alice", "correct");

        assertThat(pair.accessToken()).isNotBlank();
        assertThat(pair.refreshToken()).hasSize(43);
        assertThat(pair.userId()).isEqualTo("u-1");
        verify(loginAttemptStore).clear("alice");
    }

    @Test
    void usernameIsTrimmedBeforeLookup() {
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(alice()));

        loginService.login("  alice  ", "correct");

        verify(userRepository).findByUsername("alice");
    }

    @Test
    void unknownUserGetsTheSameErrorAsWrongPassword() {
        when(userRepository.findByUsername("ghost")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> loginService.login("ghost", "whatever"))
                .isInstanceOfSatisfying(AgentException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.AUTH_INVALID_CREDENTIALS));

        // 不给不存在的用户名建计数键：否则等于开放了一个往 Redis 写垃圾的入口
        verify(loginAttemptStore, never()).recordFailure(anyString(), any());
    }

    @Test
    void wrongPasswordRecordsFailureAndStaysGeneric() {
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(alice()));
        when(loginAttemptStore.recordFailure("alice", Duration.ofMinutes(15))).thenReturn(1);

        assertThatThrownBy(() -> loginService.login("alice", "wrong"))
                .isInstanceOfSatisfying(AgentException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.AUTH_INVALID_CREDENTIALS));

        verify(loginAttemptStore).recordFailure("alice", Duration.ofMinutes(15));
        verify(loginAttemptStore, never()).clear(anyString());
    }

    @Test
    void reachingTheThresholdLocksTheAccount() {
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(alice()));
        when(loginAttemptStore.recordFailure("alice", Duration.ofMinutes(15))).thenReturn(MAX_ATTEMPTS);

        assertThatThrownBy(() -> loginService.login("alice", "wrong"))
                .isInstanceOfSatisfying(AgentException.class, ex -> {
                    assertThat(ex.errorCode()).isEqualTo(ErrorCode.AUTH_ACCOUNT_LOCKED);
                    // 客户端要能照 Retry-After 退避，不能只看到一个 429
                    assertThat(ex.retryAfterSeconds()).isEqualTo(Duration.ofMinutes(15).toSeconds());
                });
    }

    @Test
    void lockedAccountIsRejectedBeforePasswordComparison() {
        when(loginAttemptStore.failureCount("alice")).thenReturn(MAX_ATTEMPTS);

        assertThatThrownBy(() -> loginService.login("alice", "correct"))
                .isInstanceOfSatisfying(AgentException.class, ex -> {
                    assertThat(ex.errorCode()).isEqualTo(ErrorCode.AUTH_ACCOUNT_LOCKED);
                    assertThat(ex.retryAfterSeconds()).isEqualTo(Duration.ofMinutes(15).toSeconds());
                });

        // 锁定期间连用户都不查、密码都不算：省 BCrypt 开销，也不给「拿正确密码试」的机会
        verifyNoInteractions(userRepository);
    }

    @Test
    void refreshRotatesTokenForExistingUser() {
        when(refreshTokenStore.consume("r-1")).thenReturn(Optional.of("u-1"));
        when(userRepository.findById("u-1")).thenReturn(Optional.of(alice()));

        TokenPair pair = loginService.refresh("r-1");

        assertThat(pair.userId()).isEqualTo("u-1");
        // 新的一枚落库，旧的那枚已在 consume 时被删掉
        verify(refreshTokenStore).save(anyString(), eq("u-1"), any(Duration.class));
    }

    @Test
    void refreshOfUnknownTokenIsRejected() {
        when(refreshTokenStore.consume("gone")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> loginService.refresh("gone"))
                .isInstanceOfSatisfying(AgentException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.AUTH_REFRESH_INVALID));
    }

    @Test
    void refreshForDeletedUserIsRejected() {
        // 令牌合法不等于用户还在：签发后删号，旧令牌不能再换出新令牌
        when(refreshTokenStore.consume("r-1")).thenReturn(Optional.of("u-1"));
        when(userRepository.findById("u-1")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> loginService.refresh("r-1"))
                .isInstanceOfSatisfying(AgentException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.AUTH_REFRESH_INVALID));
    }

    @Test
    void logoutRevokesRefreshToken() {
        loginService.logout("r-1");

        verify(refreshTokenStore).revoke("r-1");
    }

    @Test
    void currentUserOfDeletedAccountIsRejected() {
        when(userRepository.findById("u-9")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> loginService.currentUser("u-9"))
                .isInstanceOfSatisfying(AgentException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.AUTH_TOKEN_INVALID));
    }
}
