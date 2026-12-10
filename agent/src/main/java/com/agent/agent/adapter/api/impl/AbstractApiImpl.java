package com.agent.agent.adapter.api.impl;

import com.agent.agent.adapter.api.Api;
import com.agent.agent.common.exception.AgentException;
import com.agent.agent.common.exception.ErrorCode;
import com.agent.agent.config.properties.LlmProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * 厂商实现的公共部分：配置校验、HTTP 调用、错误码转译。
 *
 * <p><b>启动期校验</b>：厂商配置为空、{@code api-key} 为空都在构造器里抛
 * {@link IllegalStateException}——没 key 的服务不该起来（AGENT §9）。
 *
 * <p>请求体与响应体都经 Jackson 3 的 {@link JsonMapper} 手工编解码，不依赖
 * {@code RestClient} 的消息转换器：这样不会和 MCP SDK 带进来的 Jackson 2 混用（§11 风险 2）。
 *
 * <p>持有<b>两个</b> {@code RestClient}：非流式（60s 读超时）与流式（300s，按单次读取计时）。
 * 超时绑在请求工厂上、不能按请求改，只能开两个 Bean（见 {@code LlmConfig}）。
 */
public abstract class AbstractApiImpl implements Api {

    private static final Logger log = LoggerFactory.getLogger(AbstractApiImpl.class);

    /** 日志里最多留多少上游错误体，避免把整段响应灌进日志。 */
    private static final int MAX_LOGGED_BODY = 500;

    /** SSE 每行的数据前缀；其余字段（{@code event:} / {@code id:} / 注释）在 M4 一律不用。 */
    private static final String SSE_DATA_PREFIX = "data:";

    /** OpenAI 兼容协议的流结束标记。 */
    private static final String SSE_DONE = "[DONE]";

    private final String provider;
    private final String apiKey;
    private final String baseUrl;
    private final String model;
    private final RestClient restClient;
    private final RestClient streamRestClient;
    /** 厂商实现共用：请求体拼装、工具 schema / 参数解析都要它。 */
    protected final JsonMapper jsonMapper;

    /**
     * @param provider        厂商业务名
     * @param config          该厂商的配置；{@code api-key} 必须非空
     * @param restClient      非流式客户端（{@code LlmConfig.REST_CLIENT}）
     * @param streamRestClient 流式客户端（{@code LlmConfig.STREAM_REST_CLIENT}）
     * @param jsonMapper      Jackson 3 的 mapper
     * @param defaultBaseUrl  配置里没写 base-url 时的默认值
     * @param defaultModel    配置里没写 model 时的默认值
     */
    protected AbstractApiImpl(String provider,
                              LlmProperties.Provider config,
                              RestClient restClient,
                              RestClient streamRestClient,
                              JsonMapper jsonMapper,
                              String defaultBaseUrl,
                              String defaultModel) {
        this.provider = requireText(provider, "provider");
        if (config == null) {
            throw new IllegalStateException("llm.providers." + provider + " 未配置");
        }
        if (isBlank(config.apiKey())) {
            throw new IllegalStateException(
                    "llm.providers." + provider + ".api-key 未配置：没有 key 的服务不应启动");
        }
        this.apiKey = config.apiKey().trim();
        this.baseUrl = trimTrailingSlash(isBlank(config.baseUrl()) ? defaultBaseUrl : config.baseUrl());
        this.model = isBlank(config.model()) ? defaultModel : config.model().trim();
        this.restClient = Objects.requireNonNull(restClient, "RestClient 不能为空");
        this.streamRestClient = Objects.requireNonNull(streamRestClient, "流式 RestClient 不能为空");
        this.jsonMapper = Objects.requireNonNull(jsonMapper, "JsonMapper 不能为空");
    }

    @Override
    public String provider() {
        return provider;
    }

    /** 当前厂商的默认模型。 */
    protected String model() {
        return model;
    }

    /**
     * 向厂商的 {@code path} POST 一个 JSON 对象，返回解析后的响应树。
     *
     * <p>所有上游失败都收敛成本项目错误码：HTTP 非 2xx → {@code LLM_UPSTREAM_ERROR}，
     * 超时 → {@code LLM_TIMEOUT}。上游原文只进日志，不进响应体。
     *
     * @param path    以 {@code /} 开头的路径，如 {@code /chat/completions}
     * @param payload 会被 Jackson 序列化的请求对象
     */
    protected JsonNode postJson(String path, Object payload) {
        String requestBody = writeJson(payload);

        try {
            String responseBody = restClient.post()
                    .uri(baseUrl + path)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(requestBody)
                    .retrieve()
                    .body(String.class);
            if (isBlank(responseBody)) {
                throw new AgentException(ErrorCode.LLM_UPSTREAM_ERROR, "模型服务返回空响应");
            }
            return jsonMapper.readTree(responseBody);
        } catch (RestClientResponseException e) {
            log.warn("LLM 上游返回错误：provider={}, status={}, body={}",
                    provider, e.getStatusCode(), abbreviate(e.getResponseBodyAsString()));
            throw new AgentException(ErrorCode.LLM_UPSTREAM_ERROR, null, e);
        } catch (ResourceAccessException e) {
            if (isTimeout(e)) {
                log.warn("LLM 调用超时：provider={}", provider);
                throw new AgentException(ErrorCode.LLM_TIMEOUT, null, e);
            }
            log.warn("LLM 连接失败：provider={}", provider, e);
            throw new AgentException(ErrorCode.LLM_UPSTREAM_ERROR, null, e);
        } catch (JacksonException e) {
            log.warn("LLM 响应不是合法 JSON：provider={}", provider, e);
            throw new AgentException(ErrorCode.LLM_UPSTREAM_ERROR, null, e);
        } catch (RestClientException e) {
            log.warn("LLM 调用失败：provider={}", provider, e);
            throw new AgentException(ErrorCode.LLM_UPSTREAM_ERROR, null, e);
        }
    }

    /**
     * 向厂商的 {@code path} POST 一个流式请求，逐条把 {@code data:} 的 JSON 交给 {@code onData}。
     *
     * <p><b>只能用 {@code exchange}</b>：{@code retrieve().body(...)} 会把整条流缓冲完才返回，
     * 流式就失效了。回调里拿到的响应流边读边解析，读完 / 中途结束都在这里关掉。
     *
     * <p><b>{@code exchange} 不会因 4xx / 5xx 抛异常</b>（这正是它与 {@code retrieve} 的差别），
     * 所以状态码必须自己查。
     *
     * <p>{@code onData} 抛出的异常（例如客户端已断开）原样上抛，不转译成上游错误——
     * 那不是上游的问题，调用方要靠异常类型区分「谁断了」。
     *
     * @param path    以 {@code /} 开头的路径
     * @param payload 会被 Jackson 序列化的请求对象
     * @param onData  每个数据片段的处理器
     * @return {@code true} 表示收到了 {@code [DONE]}；{@code false} 表示流在结束标记前就断了
     */
    protected boolean streamJson(String path, Object payload, Consumer<JsonNode> onData) {
        String requestBody = writeJson(payload);

        try {
            Boolean completed = streamRestClient.post()
                    .uri(baseUrl + path)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey)
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.TEXT_EVENT_STREAM)
                    .body(requestBody)
                    .exchange((request, response) -> {
                        // 显式关闭：客户端中途断开时异常会跳出回调，靠这里收口。
                        // exchange 默认也会关一次，重复关闭对 HTTP 响应是幂等的。
                        try (response) {
                            if (!response.getStatusCode().is2xxSuccessful()) {
                                log.warn("LLM 流式上游返回错误：provider={}, status={}, body={}",
                                        provider, response.getStatusCode(),
                                        abbreviate(readBodyQuietly(response)));
                                throw new AgentException(ErrorCode.LLM_UPSTREAM_ERROR);
                            }
                            return readSse(response.getBody(), onData);
                        }
                    });
            return Boolean.TRUE.equals(completed);
        } catch (ResourceAccessException e) {
            if (isTimeout(e)) {
                log.warn("LLM 流式调用超时：provider={}", provider);
                throw new AgentException(ErrorCode.LLM_TIMEOUT, null, e);
            }
            log.warn("LLM 流式连接失败：provider={}", provider, e);
            throw new AgentException(ErrorCode.LLM_UPSTREAM_ERROR, null, e);
        } catch (JacksonException e) {
            log.warn("LLM 流式响应不是合法 JSON：provider={}", provider, e);
            throw new AgentException(ErrorCode.LLM_UPSTREAM_ERROR, null, e);
        } catch (RestClientException e) {
            log.warn("LLM 流式调用失败：provider={}", provider, e);
            throw new AgentException(ErrorCode.LLM_UPSTREAM_ERROR, null, e);
        }
    }

    /**
     * 逐行读 SSE：只认 {@code data:}，空行与 {@code :} 开头的心跳注释跳过。
     *
     * <p>字符集写死 UTF-8：Windows 默认字符集是 GBK，跟着默认走会把中文答案读成乱码。
     *
     * @return {@code true} 表示读到 {@code data: [DONE]} 正常收尾
     */
    private boolean readSse(InputStream body, Consumer<JsonNode> onData) throws IOException {
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(body, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String trimmed = line.strip();
                if (trimmed.isEmpty() || trimmed.startsWith(":")) {
                    continue;
                }
                if (!trimmed.startsWith(SSE_DATA_PREFIX)) {
                    continue;
                }
                String data = trimmed.substring(SSE_DATA_PREFIX.length()).strip();
                if (data.isEmpty()) {
                    continue;
                }
                if (SSE_DONE.equals(data)) {
                    return true;
                }
                onData.accept(jsonMapper.readTree(data));
            }
        }
        return false;
    }

    /** 尽力读出错误体用于日志；读不出来就返回占位，别让日志再把请求搞挂。 */
    private String readBodyQuietly(ClientHttpResponse response) {
        try (InputStream body = response.getBody()) {
            return new String(body.readNBytes(MAX_LOGGED_BODY), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "<unreadable>";
        }
    }

    private String writeJson(Object payload) {
        try {
            return jsonMapper.writeValueAsString(payload);
        } catch (JacksonException e) {
            // 请求体是我们自己拼的，序列化失败属于编程错误
            throw new IllegalStateException("LLM 请求体序列化失败", e);
        }
    }

    /** 超时可能被包在 {@link ResourceAccessException} 的 cause 链里。 */
    private static boolean isTimeout(Throwable error) {
        for (Throwable current = error; current != null; current = current.getCause()) {
            if (current instanceof HttpTimeoutException || current instanceof SocketTimeoutException) {
                return true;
            }
            if (current.getCause() == current) {
                break;
            }
        }
        return false;
    }

    private static String abbreviate(String value) {
        if (value == null) {
            return "<empty>";
        }
        return (value.length() <= MAX_LOGGED_BODY)
                ? value
                : value.substring(0, MAX_LOGGED_BODY) + "...";
    }

    private static String trimTrailingSlash(String url) {
        String trimmed = requireText(url, "base-url");
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    private static String requireText(String value, String field) {
        if (isBlank(value)) {
            throw new IllegalArgumentException(field + " 不能为空");
        }
        return value.trim();
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
