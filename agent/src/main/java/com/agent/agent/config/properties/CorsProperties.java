package com.agent.agent.config.properties;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.List;

/**
 * {@code cors.*} 配置载体：浏览器跨域来源白名单。
 *
 * <p>默认是空列表——**不配置就不放行任何跨域来源**。本机开发用的来源写在
 * {@code application.yml} 里，生产用环境变量 {@code CORS_ALLOWED_ORIGINS}
 * 显式列出，别把域名写进仓库。
 *
 * @param allowedOrigins 允许的来源模式。支持 {@code *} 通配主机、
 *                       {@code [*]} / {@code [a,b]} 通配端口，例如
 *                       {@code http://localhost:[*]}、{@code https://*.example.com}
 * @param maxAge         预检结果在浏览器里的缓存时长，默认 1 小时
 */
@ConfigurationProperties(prefix = "cors")
public record CorsProperties(List<String> allowedOrigins, Duration maxAge) {

    private static final Duration DEFAULT_MAX_AGE = Duration.ofHours(1);

    public CorsProperties {
        // 配置里多写个空格或空行不该变成非法来源；重复项留着只会让响应头变长
        allowedOrigins = (allowedOrigins == null) ? List.of() : allowedOrigins.stream()
                .filter(origin -> origin != null && !origin.isBlank())
                .map(String::trim)
                .distinct()
                .toList();
        maxAge = (maxAge == null || maxAge.isZero() || maxAge.isNegative()) ? DEFAULT_MAX_AGE : maxAge;
    }
}
