package com.agent.agent.common.security;

import com.agent.agent.application.login.TokenService;
import com.agent.agent.common.exception.AgentException;
import com.agent.agent.common.exception.ErrorCode;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.AsyncHandlerInterceptor;

import java.util.Objects;

/**
 * Bearer 令牌校验拦截器。
 *
 * <p>不引完整 Spring Security：只需要「取头 → 验签 → 记 userId」这一件事，
 * 引 filter chain 会连带 CSRF、会话、默认登录页，理解成本远超收益（§2）。
 *
 * <p>抛出的 {@link AgentException} 会被 {@code GlobalExceptionHandler} 翻译成
 * 401 {@code ProblemDetail} —— 拦截器里抛异常同样走异常解析链，不必自己写响应。
 */
@Component
public class AuthInterceptor implements AsyncHandlerInterceptor {

    private static final Logger log = LoggerFactory.getLogger(AuthInterceptor.class);

    private static final String BEARER_PREFIX = "Bearer ";

    private final TokenService tokenService;

    public AuthInterceptor(TokenService tokenService) {
        this.tokenService = Objects.requireNonNull(tokenService, "TokenService 不能为空");
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        // 线程复用：先把上一次请求可能残留的值清掉，再谈本次
        UserContext.clear();

        // OPTIONS 是预检与能力探测：不带凭证，也触达不到任何业务方法。
        // 不放行的话 CORS 处理器还没机会应答，请求就先被拦成 401；
        // 没有 Origin 的 OPTIONS 更会因为异常发生在 MVC 的异常解析之外而变成 500。
        if (HttpMethod.OPTIONS.matches(request.getMethod())) {
            return true;
        }

        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header == null || !header.regionMatches(true, 0, BEARER_PREFIX, 0, BEARER_PREFIX.length())) {
            log.debug("缺少 Bearer 头：{} {}", request.getMethod(), request.getRequestURI());
            throw new AgentException(ErrorCode.AUTH_TOKEN_MISSING);
        }

        String token = header.substring(BEARER_PREFIX.length()).trim();
        if (token.isEmpty()) {
            throw new AgentException(ErrorCode.AUTH_TOKEN_MISSING);
        }

        UserContext.set(tokenService.userIdFromAccessToken(token));
        return true;
    }

    /** 请求正常结束或抛异常都会走到这里（{@code preHandle} 返回 true 的前提下）。 */
    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response,
                                Object handler, Exception ex) {
        UserContext.clear();
    }

    /**
     * SSE 这类异步请求：容器线程在 {@code preHandle} 之后就被释放，不会再走
     * {@code afterCompletion}（那是异步派发完成后才调）。这里不清的话，
     * userId 会残留在这条线程上，被下一个恰好复用它的请求读到——等于越权。
     */
    @Override
    public void afterConcurrentHandlingStarted(HttpServletRequest request, HttpServletResponse response,
                                               Object handler) {
        UserContext.clear();
    }
}
