package com.agent.agent.adapter.controller;

import com.agent.agent.application.login.LoginService;
import com.agent.agent.application.login.TokenPair;
import com.agent.agent.common.exception.AgentException;
import com.agent.agent.common.exception.ErrorCode;
import com.agent.agent.common.exception.GlobalExceptionHandler;
import com.agent.agent.common.security.UserContext;
import com.agent.agent.domain.user.User;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;

import java.time.Duration;
import java.time.Instant;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 守卫 {@link AuthController} 的 HTTP 契约：响应字段名、状态码、
 * 以及 {@code /me} 只认 {@link UserContext}（不接受从参数里传 userId）。
 *
 * <p>standalone MockMvc：不启动上下文、不需要 Redis。拦截器由
 * {@code AuthInterceptorTest} 单独覆盖，这里只测控制器与 DTO 的形状。
 */
class AuthControllerMvcTest {

    private LoginService loginService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        loginService = mock(LoginService.class);
        LocalValidatorFactoryBean validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();
        mockMvc = MockMvcBuilders.standaloneSetup(new AuthController(loginService))
                .setControllerAdvice(new GlobalExceptionHandler())
                .setValidator(validator)
                .build();
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    void loginReturnsBearerTokenPair() throws Exception {
        when(loginService.login("alice", "correct"))
                .thenReturn(new TokenPair("access-1", "refresh-1", 900L, "u-1"));

        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"alice\",\"password\":\"correct\"}"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.accessToken").value("access-1"))
                .andExpect(jsonPath("$.refreshToken").value("refresh-1"))
                .andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.expiresIn").value(900))
                // token 里不带 userId：客户端要知道自己是谁，走 /me
                .andExpect(jsonPath("$.userId").doesNotExist());
    }

    @Test
    void loginFailureIs401WithProjectCode() throws Exception {
        when(loginService.login(anyString(), anyString()))
                .thenThrow(new AgentException(ErrorCode.AUTH_INVALID_CREDENTIALS));

        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"alice\",\"password\":\"wrong\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, "Bearer"))
                .andExpect(jsonPath("$.code").value("AUTH_INVALID_CREDENTIALS"));
    }

    @Test
    void lockedAccountIs429WithRetryAfter() throws Exception {
        when(loginService.login(anyString(), anyString()))
                .thenThrow(new AgentException(ErrorCode.AUTH_ACCOUNT_LOCKED, Duration.ofMinutes(15)));

        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"alice\",\"password\":\"wrong\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string(HttpHeaders.RETRY_AFTER, "900"))
                .andExpect(jsonPath("$.code").value("AUTH_ACCOUNT_LOCKED"));
    }

    @Test
    void blankPasswordIs400BeforeReachingTheService() throws Exception {
        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"alice\",\"password\":\"\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.errors[0]").value("password：密码不能为空"));

        verifyNoInteractions(loginService);
    }

    @Test
    void refreshReturnsNewPair() throws Exception {
        when(loginService.refresh("refresh-1"))
                .thenReturn(new TokenPair("access-2", "refresh-2", 900L, "u-1"));

        mockMvc.perform(post("/api/v1/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"refresh-1\"}"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.accessToken").value("access-2"))
                .andExpect(jsonPath("$.refreshToken").value("refresh-2"));
    }

    @Test
    void refreshWithUnknownTokenIs401() throws Exception {
        when(loginService.refresh("gone"))
                .thenThrow(new AgentException(ErrorCode.AUTH_REFRESH_INVALID));

        mockMvc.perform(post("/api/v1/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"gone\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_REFRESH_INVALID"));
    }

    @Test
    void logoutIs204AndRevokesToken() throws Exception {
        mockMvc.perform(post("/api/v1/auth/logout")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"refresh-1\"}"))
                .andExpect(status().isNoContent());

        verify(loginService).logout("refresh-1");
    }

    @Test
    void meUsesUserIdFromContext() throws Exception {
        UserContext.set("u-1");
        when(loginService.currentUser("u-1"))
                .thenReturn(new User("u-1", "alice", "$2a$10$" + "x".repeat(53),
                        Instant.parse("2026-01-01T00:00:00Z")));

        mockMvc.perform(get("/api/v1/auth/me"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value("u-1"))
                .andExpect(jsonPath("$.username").value("alice"))
                .andExpect(jsonPath("$.createdAt").value("2026-01-01T00:00:00Z"))
                // 绝不能把密码哈希带出去
                .andExpect(jsonPath("$.passwordHash").doesNotExist());
    }

    @Test
    void meWithoutContextIs401() throws Exception {
        mockMvc.perform(get("/api/v1/auth/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_TOKEN_MISSING"));

        verifyNoInteractions(loginService);
    }
}
