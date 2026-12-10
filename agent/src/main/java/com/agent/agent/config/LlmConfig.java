package com.agent.agent.config;

import com.agent.agent.config.properties.LlmProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestTemplate;

import java.time.Duration;

/**
 * LLM 出站 HTTP 装配：只负责 {@link RestTemplate} 与超时，不碰任何厂商协议。
 *
 * <p>为什么两个模板：非流式与流式的读超时策略不同（60s vs 300s），
 * 而 {@code RestTemplate} 的超时绑在请求工厂上，不能按请求改，只能开两个 Bean。
 * 注入时按名字取：
 * <pre>{@code
 * @Resource(name = LlmConfig.STREAM_REST_TEMPLATE) RestTemplate restTemplate;
 * }</pre>
 *
 * <p>JSON 不在这里造 {@code JsonMapper}：Boot 4 已自动装配 Jackson 3 的
 * {@code JsonMapper}，自己再声明一个会让 Boot 的自动配置退让，
 * 连带丢掉 JDK8/JSR310 等模块，影响 MVC 的序列化。
 */
@Configuration(proxyBeanMethods = false)
public class LlmConfig {

    /** 非流式调用用的模板名 */
    public static final String REST_TEMPLATE = "llmRestTemplate";

    /** 流式（SSE）调用用的模板名 */
    public static final String STREAM_REST_TEMPLATE = "llmStreamRestTemplate";

    /** 建连超时固定 10s：握手都慢说明链路有问题，与业务读超时分开看 */
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);

    @Bean(REST_TEMPLATE)
    public RestTemplate llmRestTemplate(LlmProperties properties) {
        return buildRestTemplate(properties.timeout());
    }

    @Bean(STREAM_REST_TEMPLATE)
    public RestTemplate llmStreamRestTemplate(LlmProperties properties) {
        return buildRestTemplate(properties.streamReadTimeout());
    }

    private RestTemplate buildRestTemplate(Duration readTimeout) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(CONNECT_TIMEOUT);
        // 流式场景下 HttpURLConnection 的读超时按「单次读取」计时，
        // 只要上游还在吐 token 就不会触发，符合 SSE 需要
        requestFactory.setReadTimeout(readTimeout);
        return new RestTemplate(requestFactory);
    }
}
