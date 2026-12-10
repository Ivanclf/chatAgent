package com.agent.agent.config;

import com.agent.agent.common.security.AuthInterceptor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.Objects;

/**
 * 鉴权拦截器的注册与免鉴权白名单。
 *
 * <p>策略是<b>失败闭合</b>：拦 {@code /**}，只放行白名单里的几条。
 * 反过来（只拦已知的业务前缀）意味着每加一个接口都得记得去注册拦截器，
 * 忘一次就是一个裸奔的端点。
 */
@Configuration(proxyBeanMethods = false)
public class AuthConfig implements WebMvcConfigurer {

    /**
     * 免鉴权路径。
     *
     * <p>{@code /auth/logout} 也在白名单里：执行它只需要一枚 refresh token，而
     * access token 只有 15 分钟。若要求带有效 access，客户端离开一会儿就再也吊销
     * 不掉自己的 refresh token，只能等 7 天自然过期——「退出登录」变成看运气。
     * 放行它不放大攻击面：能拿到 refresh token 的人本来就有权把它换掉或作废。
     */
    private static final String[] PUBLIC_PATHS = {
            "/api/v1/auth/login",
            "/api/v1/auth/refresh",
            "/api/v1/auth/logout",
            "/health",
            "/actuator/**",
            "/error"
    };

    private final AuthInterceptor authInterceptor;

    public AuthConfig(AuthInterceptor authInterceptor) {
        this.authInterceptor = Objects.requireNonNull(authInterceptor, "AuthInterceptor 不能为空");
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(authInterceptor)
                .addPathPatterns("/**")
                .excludePathPatterns(PUBLIC_PATHS);
    }
}
