package com.agent.agent.application.login;

import com.agent.agent.common.exception.AgentException;
import com.agent.agent.common.exception.ErrorCode;
import com.agent.agent.common.security.PasswordHasher;
import com.agent.agent.config.properties.AuthProperties;
import com.agent.agent.domain.user.LoginAttemptStore;
import com.agent.agent.domain.user.User;
import com.agent.agent.domain.user.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.Objects;

/**
 * 登录 / 刷新 / 登出三个用例。
 */
@Service
public class LoginService {

    private static final Logger log = LoggerFactory.getLogger(LoginService.class);

    private final UserRepository userRepository;
    private final PasswordHasher passwordHasher;
    private final TokenService tokenService;
    private final LoginAttemptStore loginAttemptStore;
    private final AuthProperties properties;

    public LoginService(UserRepository userRepository,
                        PasswordHasher passwordHasher,
                        TokenService tokenService,
                        LoginAttemptStore loginAttemptStore,
                        AuthProperties properties) {
        this.userRepository = Objects.requireNonNull(userRepository, "UserRepository 不能为空");
        this.passwordHasher = Objects.requireNonNull(passwordHasher, "PasswordHasher 不能为空");
        this.tokenService = Objects.requireNonNull(tokenService, "TokenService 不能为空");
        this.loginAttemptStore = Objects.requireNonNull(loginAttemptStore, "LoginAttemptStore 不能为空");
        this.properties = Objects.requireNonNull(properties, "AuthProperties 不能为空");
    }

    /**
     * 登录。
     *
     * @throws AgentException {@link ErrorCode#AUTH_INVALID_CREDENTIALS} 用户名或密码错；
     *                        {@link ErrorCode#AUTH_ACCOUNT_LOCKED} 失败次数已达上限
     */
    public TokenPair login(String username, String rawPassword) {
        String name = (username == null) ? "" : username.trim();

        // 先查锁定状态：锁定期间连密码都不必算，省下 BCrypt 的开销
        if (isLocked(name)) {
            log.warn("账号处于锁定期，拒绝登录：username={}", name);
            throw new AgentException(ErrorCode.AUTH_ACCOUNT_LOCKED, properties.lockDuration());
        }

        User user = userRepository.findByUsername(name).orElse(null);
        if (user == null) {
            // 不计数：给不存在的用户名建计数键，等于提供了一种写满 Redis 的方式
            log.warn("登录失败：用户不存在，username={}", name);
            throw new AgentException(ErrorCode.AUTH_INVALID_CREDENTIALS);
        }
        if (!passwordHasher.matches(rawPassword, user.passwordHash())) {
            int failures = loginAttemptStore.recordFailure(name, properties.lockDuration());
            log.warn("登录失败：密码错误，username={}，本次为连续第 {} 次", name, failures);
            if (failures >= properties.maxLoginAttempts()) {
                log.warn("账号已锁定 {}：username={}", properties.lockDuration(), name);
                // 带上锁定窗口：客户端照 Retry-After 退避，而不是继续重试把窗口越拖越长
                throw new AgentException(ErrorCode.AUTH_ACCOUNT_LOCKED, properties.lockDuration());
            }
            throw new AgentException(ErrorCode.AUTH_INVALID_CREDENTIALS);
        }

        loginAttemptStore.clear(name);
        log.info("登录成功：username={}, id={}", name, user.id());
        return tokenService.issue(user.id());
    }

    /**
     * 用刷新令牌换一对新令牌。旧刷新令牌在取出时即失效（旋转），
     * 因此一个 refresh token 只能用一次。
     *
     * @throws AgentException {@link ErrorCode#AUTH_REFRESH_INVALID} 令牌无效、已用过或已过期
     */
    public TokenPair refresh(String refreshToken) {
        String userId = tokenService.consumeRefreshToken(refreshToken);
        // 用户在签发之后可能已被删除：令牌合法不等于用户还在
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new AgentException(ErrorCode.AUTH_REFRESH_INVALID));
        log.debug("刷新令牌：username={}, id={}", user.username(), user.id());
        return tokenService.issue(user.id());
    }

    /** 登出。幂等：令牌不存在也算成功。access token 无法撤回，只能等它自己过期。 */
    public void logout(String refreshToken) {
        tokenService.revokeRefreshToken(refreshToken);
    }

    /**
     * 取当前用户（{@code /auth/me} 用）。
     *
     * @throws AgentException {@link ErrorCode#AUTH_TOKEN_INVALID} 令牌有效但用户已不存在
     */
    public User currentUser(String userId) {
        return userRepository.findById(userId)
                .orElseThrow(() -> new AgentException(ErrorCode.AUTH_TOKEN_INVALID));
    }

    private boolean isLocked(String username) {
        return loginAttemptStore.failureCount(username) >= properties.maxLoginAttempts();
    }
}
