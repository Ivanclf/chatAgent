package com.agent.agent.adapter.controller;

import com.agent.agent.adapter.controller.dto.CurrentUserResponse;
import com.agent.agent.adapter.controller.dto.LoginRequest;
import com.agent.agent.adapter.controller.dto.TokenResponse;
import com.agent.agent.application.login.LoginService;
import com.agent.agent.application.login.TokenPair;
import com.agent.agent.common.security.UserContext;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.Objects;

/**
 * 认证接口：登录 / 刷新 / 登出 / 当前用户。
 */
@RestController
@RequestMapping(path = "/api/v1/auth", produces = "application/json")
public class AuthController {

    private final LoginService loginService;

    public AuthController(LoginService loginService) {
        this.loginService = Objects.requireNonNull(loginService, "LoginService 不能为空");
    }

    /** 登录：换成对 access + refresh。免鉴权。 */
    @PostMapping("/login")
    public TokenResponse login(@Valid @RequestBody LoginRequest request, HttpServletResponse response) {
        TokenPair pair = loginService.login(request.username(), request.password());
        noStore(response);
        return TokenResponse.of(pair);
    }

    /** 用 refresh token 换一对新令牌（旧的立即失效）。免鉴权。 */
    @PostMapping("/refresh")
    public TokenResponse refresh(@Valid @RequestBody TokenResponse.RefreshRequest request,
                                 HttpServletResponse response) {
        TokenPair pair = loginService.refresh(request.refreshToken());
        noStore(response);
        return TokenResponse.of(pair);
    }

    /**
     * 登出：吊销 refresh token。**免鉴权**（见 {@code AuthConfig} 白名单）。
     */
    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logout(@Valid @RequestBody TokenResponse.RefreshRequest request) {
        loginService.logout(request.refreshToken());
    }

    /**
     * 当前用户。用户 id 只从 {@link UserContext} 取——
     * 绝不从路径或查询参数里读，否则改个参数就能查别人的信息。
     */
    @GetMapping("/me")
    public CurrentUserResponse me() {
        return CurrentUserResponse.of(loginService.currentUser(UserContext.requireUserId()));
    }

    /**
     * 令牌响应禁止被任何缓存保存。
     */
    private static void noStore(HttpServletResponse response) {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
    }
}
