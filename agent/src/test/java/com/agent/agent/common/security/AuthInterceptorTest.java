package com.agent.agent.common.security;

import com.agent.agent.application.login.TokenService;
import com.agent.agent.common.exception.AgentException;
import com.agent.agent.common.exception.ErrorCode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 守卫 {@link AuthInterceptor}：缺头/坏头的错误码、
 * 以及 {@link UserContext} 在请求结束与线程复用时都必须清干净。
 */
@ExtendWith(MockitoExtension.class)
class AuthInterceptorTest {

    @Mock
    private TokenService tokenService;

    private AuthInterceptor interceptor;
    private MockHttpServletRequest request;
    private MockHttpServletResponse response;

    @BeforeEach
    void setUp() {
        interceptor = new AuthInterceptor(tokenService);
        request = new MockHttpServletRequest("GET", "/api/v1/auth/me");
        response = new MockHttpServletResponse();
    }

    @AfterEach
    void tearDown() {
        // ThreadLocal 是静态的：测试之间不清会互相污染
        UserContext.clear();
    }

    @Test
    void validBearerHeaderBindsUserContext() throws Exception {
        request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer good-token");
        when(tokenService.userIdFromAccessToken("good-token")).thenReturn("u-1");

        assertThat(interceptor.preHandle(request, response, new Object())).isTrue();
        assertThat(UserContext.requireUserId()).isEqualTo("u-1");
    }

    @Test
    void bearerSchemeIsCaseInsensitive() throws Exception {
        // RFC 6750 里 scheme 不区分大小写；前端写 bearer 不该被判 401
        request.addHeader(HttpHeaders.AUTHORIZATION, "bearer good-token");
        when(tokenService.userIdFromAccessToken("good-token")).thenReturn("u-1");

        assertThat(interceptor.preHandle(request, response, new Object())).isTrue();
        assertThat(UserContext.requireUserId()).isEqualTo("u-1");
    }

    @Test
    void missingHeaderIsRejectedAsMissingToken() {
        assertThatThrownBy(() -> interceptor.preHandle(request, response, new Object()))
                .isInstanceOfSatisfying(AgentException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.AUTH_TOKEN_MISSING));
        verifyNoInteractions(tokenService);
    }

    @Test
    void otherSchemesAreRejected() {
        request.addHeader(HttpHeaders.AUTHORIZATION, "Basic dXNlcjpwYXNz");

        assertThatThrownBy(() -> interceptor.preHandle(request, response, new Object()))
                .isInstanceOfSatisfying(AgentException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.AUTH_TOKEN_MISSING));
    }

    @Test
    void bearerWithoutTokenIsRejected() {
        request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer   ");

        assertThatThrownBy(() -> interceptor.preHandle(request, response, new Object()))
                .isInstanceOfSatisfying(AgentException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.AUTH_TOKEN_MISSING));
        verifyNoInteractions(tokenService);
    }

    @Test
    void invalidTokenErrorPropagatesUnchanged() {
        request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer bad-token");
        when(tokenService.userIdFromAccessToken("bad-token"))
                .thenThrow(new AgentException(ErrorCode.AUTH_TOKEN_INVALID));

        assertThatThrownBy(() -> interceptor.preHandle(request, response, new Object()))
                .isInstanceOfSatisfying(AgentException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.AUTH_TOKEN_INVALID));
        // 验不过就不能留下「半个身份」
        assertThat(UserContext.currentUserId()).isEmpty();
    }

    @Test
    void staleValueFromReusedThreadIsClearedBeforeValidation() {
        // 模拟容器线程复用：上一个请求留下了 userId，本次请求连头都没带
        UserContext.set("u-from-previous-request");

        assertThatThrownBy(() -> interceptor.preHandle(request, response, new Object()))
                .isInstanceOf(AgentException.class);

        // 关键点：失败路径也不能把上一个人的身份留下
        assertThat(UserContext.currentUserId()).isEmpty();
    }

    @Test
    void afterCompletionClearsContext() throws Exception {
        request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer good-token");
        when(tokenService.userIdFromAccessToken(anyString())).thenReturn("u-1");
        interceptor.preHandle(request, response, new Object());

        interceptor.afterCompletion(request, response, new Object(), null);

        assertThat(UserContext.currentUserId()).isEmpty();
    }

    @Test
    void concurrentHandlingStartClearsContext() throws Exception {
        // SSE 场景：容器线程在 preHandle 之后就被释放，不走 afterCompletion
        request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer good-token");
        when(tokenService.userIdFromAccessToken(anyString())).thenReturn("u-1");
        interceptor.preHandle(request, response, new Object());

        interceptor.afterConcurrentHandlingStarted(request, response, new Object());

        assertThat(UserContext.currentUserId()).isEmpty();
        verify(tokenService).userIdFromAccessToken("good-token");
    }

    @Test
    void requireUserIdWithoutContextIs401Not500() {
        assertThatThrownBy(UserContext::requireUserId)
                .isInstanceOfSatisfying(AgentException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.AUTH_TOKEN_MISSING));
    }

    @Test
    void optionsRequestIsPassedThroughWithoutToken() {
        // 预检与能力探测不带凭证：放行交给 MVC 的 CORS 处理器应答，
        // 在这里拦成 401 会让浏览器永远发不出实际请求
        request.setMethod("OPTIONS");

        assertThat(interceptor.preHandle(request, response, new Object())).isTrue();
        verifyNoInteractions(tokenService);
        assertThat(UserContext.currentUserId()).isEmpty();
    }
}
