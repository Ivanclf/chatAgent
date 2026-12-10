package com.agent.agent.adapter.api.impl;

import com.agent.agent.adapter.api.Api;
import com.agent.agent.common.exception.AgentException;
import com.agent.agent.common.exception.ErrorCode;
import com.agent.agent.config.properties.LlmProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.util.Objects;

/**
 * 厂商实现的公共部分：配置校验、HTTP 调用、错误码转译。
 *
 * <p><b>启动期校验</b>：厂商配置为空、{@code api-key} 为空都在构造器里抛
 * {@link IllegalStateException}——没 key 的服务不该起来（AGENT §9）。
 *
 * <p>请求体与响应体都经 Jackson 3 的 {@link JsonMapper} 手工编解码，不依赖
 * {@code RestClient} 的消息转换器：这样不会和 MCP SDK 带进来的 Jackson 2 混用（§11 风险 2）。
 */
public abstract class AbstractApiImpl implements Api {

    private static final Logger log = LoggerFactory.getLogger(AbstractApiImpl.class);

    /** 日志里最多留多少上游错误体，避免把整段响应灌进日志。 */
    private static final int MAX_LOGGED_BODY = 500;

    private final String provider;
    private final String apiKey;
    private final String baseUrl;
    private final String model;
    private final RestClient restClient;
    private final JsonMapper jsonMapper;

    /**
     * @param provider        厂商业务名
     * @param config          该厂商的配置；{@code api-key} 必须非空
     * @param restClient      非流式客户端（{@code LlmConfig.REST_CLIENT}）
     * @param jsonMapper      Jackson 3 的 mapper
     * @param defaultBaseUrl  配置里没写 base-url 时的默认值
     * @param defaultModel    配置里没写 model 时的默认值
     */
    protected AbstractApiImpl(String provider,
                              LlmProperties.Provider config,
                              RestClient restClient,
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
        String requestBody;
        try {
            requestBody = jsonMapper.writeValueAsString(payload);
        } catch (JacksonException e) {
            // 请求体是我们自己拼的，序列化失败属于编程错误
            throw new IllegalStateException("LLM 请求体序列化失败", e);
        }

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
