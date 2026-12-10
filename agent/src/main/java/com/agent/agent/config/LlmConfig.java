package com.agent.agent.config;

import com.agent.agent.config.properties.LlmProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.time.Duration;

/**
 * LLM 出站 HTTP 装配：只负责 {@link RestClient} 与超时，不碰任何厂商协议。
 *
 * <p>为什么两个客户端：非流式与流式的读超时语义不同，而超时绑在请求工厂上、
 * 不能按请求改，只能开两个 Bean。注入时按名字取：
 * <pre>{@code
 * @Qualifier(LlmConfig.STREAM_REST_CLIENT) RestClient restClient;
 * }</pre>
 *
 * <p><b>两个客户端用的工厂不一样，这是实测结论</b>：
 * <ul>
 *   <li>非流式（{@link JdkClientHttpRequestFactory}）：用 JDK HttpClient，读超时就是
 *       「整个请求要在多久内完成」，一次性调用够用。</li>
 *   <li>流式（{@link SimpleClientHttpRequestFactory}）：JDK 客户端的读超时是
 *       <b>总时限</b>，不是「单次读取」——一条持续吐 token 的 5 分钟回答会被它整条掐断。
 *       HttpURLConnection 的 {@code setReadTimeout} 才是**空闲超时**（两次读到数据之间），
 *       正是 SSE 需要的语义：上游还在吐就不算超时，停了超过阈值才报错。</li>
 * </ul>
 *
 * <p>JSON 不在这里造 {@code JsonMapper}：Boot 4 已自动装配 Jackson 3 的
 * {@code JsonMapper}，自己再声明一个会让 Boot 的自动装配退让，
 * 连带丢掉 JSR310 等模块，影响 MVC 的序列化。
 */
@Configuration(proxyBeanMethods = false)
public class LlmConfig {

    /** 非流式调用用的客户端名 */
    public static final String REST_CLIENT = "llmRestClient";

    /** 流式（SSE）调用用的客户端名 */
    public static final String STREAM_REST_CLIENT = "llmStreamRestClient";

    /** 建连超时固定 10s：握手都慢说明链路有问题，与业务读超时分开看 */
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);

    @Bean(REST_CLIENT)
    public RestClient llmRestClient(LlmProperties properties) {
        // 显式钉 HTTP/1.1：省掉 h2 协商，少一层不确定性
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                .version(HttpClient.Version.HTTP_1_1)
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(properties.timeout());
        return RestClient.builder().requestFactory(requestFactory).build();
    }

    /**
     * 流式客户端：读超时是**空闲超时**（两次读到数据之间的上限），不是整条流的总时限。
     *
     * <p>详见类注释里关于两个工厂的说明——这条是拿真实长流验证出来的，别改回 JDK 客户端。
     */
    @Bean(STREAM_REST_CLIENT)
    public RestClient llmStreamRestClient(LlmProperties properties) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(CONNECT_TIMEOUT);
        requestFactory.setReadTimeout(properties.streamReadTimeout());
        return RestClient.builder().requestFactory(requestFactory).build();
    }
}
