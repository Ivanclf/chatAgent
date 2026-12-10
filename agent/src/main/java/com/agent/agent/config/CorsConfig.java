package com.agent.agent.config;

import com.agent.agent.config.properties.CorsProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.Objects;

/**
 * 浏览器跨域（CORS）配置。
 *
 * <p>为什么需要：网页前端通常跑在另一个端口（如 5173、3000），浏览器会先发
 * {@code OPTIONS} 预检；后端不应答预检，前端连登录请求都发不出去。
 *
 * <p>策略：只放行 {@link CorsProperties} 里的来源，默认只有本机端口；生产必须用
 * {@code CORS_ALLOWED_ORIGINS} 显式加域名。**不开启 {@code allowCredentials}**：
 * 鉴权靠 {@code Authorization} 头，不靠 Cookie，开了只会扩大攻击面。
 */
@Configuration(proxyBeanMethods = false)
public class CorsConfig implements WebMvcConfigurer {

    /** 预检与实际请求都可能出现的头；漏一个浏览器就报「不是被允许的请求头」。 */
    private static final String[] ALLOWED_HEADERS = {"Authorization", "Content-Type", "Accept"};

    /** 业务用到的动词；{@code OPTIONS} 是预检本身。 */
    private static final String[] ALLOWED_METHODS = {"GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"};

    private final CorsProperties properties;

    public CorsConfig(CorsProperties properties) {
        this.properties = Objects.requireNonNull(properties, "CorsProperties 不能为空");
    }

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        if (properties.allowedOrigins().isEmpty()) {
            // 空列表 = 不开放跨域。给 /** 挂一份「什么都不允许」的配置没有意义，
            // 还会让人误以为跨域已经配过了
            return;
        }
        registry.addMapping("/**")
                .allowedOriginPatterns(properties.allowedOrigins().toArray(String[]::new))
                .allowedMethods(ALLOWED_METHODS)
                .allowedHeaders(ALLOWED_HEADERS)
                // 429 的 Retry-After 要让前端读得到，否则登录被锁后前端只能瞎猜退避时间
                .exposedHeaders("Retry-After")
                .allowCredentials(false)
                .maxAge(properties.maxAge().toSeconds());
    }
}
