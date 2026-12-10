package com.agent.agent.adapter.embedding;

import com.agent.agent.application.rag.EmbeddingClient;
import com.agent.agent.common.exception.AgentException;
import com.agent.agent.common.exception.ErrorCode;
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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * OpenAI 兼容的 {@code POST /embeddings} 实现。
 *
 * <p>为什么走这个协议：DeepSeek 没有向量接口，但几乎所有国内厂商（硅基流动、通义、
 * Ollama、vLLM…）都提供 OpenAI 兼容的 {@code /embeddings}。复用一套请求形状，
 * 换厂商只需要改 {@code llm.providers.<vendor>.base-url} 与 {@code llm.embedding-model}。
 *
 * <p><b>为什么要校验维度</b>：Redis 索引在 {@code FT.CREATE} 时就把维度钉死了。
 * 换了向量模型却没改 {@code llm.embedding-dim}，写入会被 Redis 拒绝（或更糟：悄悄写坏索引），
 * 所以在返回前就比对，报错时明确告诉运维「期望几维、实际几维」。
 *
 * <p>不继承 {@code AbstractApiImpl}：那个类绑定了「一个厂商 + 聊天请求体 + SSE 读取」，
 * 向量调用只用到其中最简单的 POST，继承反而要绕开一半的字段。
 */
public class OpenAiCompatibleEmbeddingClient implements EmbeddingClient {

    private static final Logger log = LoggerFactory.getLogger(OpenAiCompatibleEmbeddingClient.class);

    /** OpenAI 兼容的向量接口路径。 */
    private static final String EMBEDDINGS_PATH = "/embeddings";

    /** 日志里最多留多少上游错误体。 */
    private static final int MAX_LOGGED_BODY = 500;

    private final RestClient restClient;
    private final JsonMapper jsonMapper;
    private final String baseUrl;
    private final String model;
    private final int dimension;

    /**
     * @param restClient 非流式客户端（{@code LlmConfig.REST_CLIENT}，60s 读超时够用）
     * @param jsonMapper Jackson 3 的 mapper（Boot 自动装配，不自己 new）
     * @param baseUrl    厂商地址，末尾斜杠会被去掉
     * @param model      向量模型名，非空
     * @param dimension  期望维度，&gt; 0
     */
    public OpenAiCompatibleEmbeddingClient(RestClient restClient, JsonMapper jsonMapper,
                                           String baseUrl, String model, int dimension) {
        this.restClient = Objects.requireNonNull(restClient, "RestClient 不能为空");
        this.jsonMapper = Objects.requireNonNull(jsonMapper, "JsonMapper 不能为空");
        this.baseUrl = trimTrailingSlash(requireText(baseUrl, "base-url"));
        this.model = requireText(model, "llm.embedding-model");
        if (dimension <= 0) {
            throw new IllegalArgumentException("llm.embedding-dim 必须大于 0，实际为：" + dimension);
        }
        this.dimension = dimension;
    }

    @Override
    public int dimension() {
        return dimension;
    }

    @Override
    public float[] embed(String text) {
        List<float[]> vectors = embedAll(List.of(text));
        return vectors.get(0);
    }

    @Override
    public List<float[]> embedAll(List<String> texts) {
        if (texts == null || texts.isEmpty()) {
            return List.of();
        }
        for (String text : texts) {
            // 空白文本向量化没有意义；上游有的会报 400，有的会返回全零向量，两者都别放过去
            if (text == null || text.isBlank()) {
                throw new IllegalArgumentException("待向量化的文本不能为空白");
            }
        }
        return request(texts);
    }

    private List<float[]> request(List<String> texts) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("model", model);
        payload.put("input", texts);
        // 显式要 float 表示：个别实现默认返回 base64，解析会把日志刷满
        payload.put("encoding_format", "float");

        JsonNode root;
        try {
            String responseBody = restClient.post()
                    .uri(baseUrl + EMBEDDINGS_PATH)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(writeJson(payload))
                    .retrieve()
                    .body(String.class);
            if (responseBody == null || responseBody.isBlank()) {
                throw new AgentException(ErrorCode.LLM_UPSTREAM_ERROR, "向量服务返回空响应");
            }
            root = jsonMapper.readTree(responseBody);
        } catch (RestClientResponseException e) {
            log.warn("向量上游返回错误：model={}, status={}, body={}",
                    model, e.getStatusCode(), abbreviate(e.getResponseBodyAsString()));
            throw new AgentException(ErrorCode.LLM_UPSTREAM_ERROR, null, e);
        } catch (ResourceAccessException e) {
            if (isTimeout(e)) {
                log.warn("向量调用超时：model={}", model);
                throw new AgentException(ErrorCode.LLM_TIMEOUT, null, e);
            }
            log.warn("向量服务连接失败：model={}", model, e);
            throw new AgentException(ErrorCode.LLM_UPSTREAM_ERROR, null, e);
        } catch (JacksonException e) {
            log.warn("向量响应不是合法 JSON：model={}", model, e);
            throw new AgentException(ErrorCode.LLM_UPSTREAM_ERROR, null, e);
        } catch (RestClientException e) {
            log.warn("向量调用失败：model={}", model, e);
            throw new AgentException(ErrorCode.LLM_UPSTREAM_ERROR, null, e);
        }

        return parseVectors(root, texts.size());
    }

    /**
     * 解析 {@code data[].embedding}。
     *
     * <p>按 {@code index} 放回原位，而不是按数组顺序：OpenAI 协议允许乱序返回，
     * 顺序错了会把 A 片段的向量写到 B 片段上，检索结果就全是错的，而且很难发现。
     */
    private List<float[]> parseVectors(JsonNode root, int expected) {
        JsonNode data = root.path("data");
        if (!data.isArray() || data.size() != expected) {
            log.warn("向量响应条数不符：期望 {} 条，实际 {}", expected, data.isArray() ? data.size() : -1);
            throw new AgentException(ErrorCode.LLM_UPSTREAM_ERROR, "向量服务返回的数据条数不符");
        }
        float[][] vectors = new float[expected][];
        for (int position = 0; position < data.size(); position++) {
            JsonNode item = data.get(position);
            JsonNode embedding = item.path("embedding");
            if (!embedding.isArray() || embedding.isEmpty()) {
                throw new AgentException(ErrorCode.LLM_UPSTREAM_ERROR, "向量服务返回的向量为空");
            }
            int target = item.path("index").asInt(position);
            if (target < 0 || target >= expected) {
                log.warn("向量响应的 index 越界：index={}, 期望 0 ~ {}", target, expected - 1);
                throw new AgentException(ErrorCode.LLM_UPSTREAM_ERROR, "向量服务返回的序号越界");
            }
            float[] vector = new float[embedding.size()];
            for (int i = 0; i < embedding.size(); i++) {
                vector[i] = (float) embedding.get(i).asDouble();
            }
            checkDimension(vector);
            vectors[target] = vector;
        }
        List<float[]> result = new ArrayList<>(expected);
        for (int i = 0; i < expected; i++) {
            if (vectors[i] == null) {
                log.warn("向量响应缺少第 {} 条", i);
                throw new AgentException(ErrorCode.LLM_UPSTREAM_ERROR, "向量服务返回的数据不完整");
            }
            result.add(vectors[i]);
        }
        return List.copyOf(result);
    }

    /**
     * 维度不一致属于配置错误，不是上游故障。
     *
     * <p>用 {@code RAG_UNAVAILABLE} 而不是内部错误：用户看到「知识库暂不可用」就够了，
     * 具体几维对几维只写进日志与 message（message 里不带地址、不带 key）。
     */
    private void checkDimension(float[] vector) {
        if (vector.length != dimension) {
            log.error("向量维度与配置不一致：期望 {}，实际 {}（检查 llm.embedding-model 与 llm.embedding-dim）",
                    dimension, vector.length);
            throw new AgentException(ErrorCode.RAG_UNAVAILABLE,
                    "向量模型返回 " + vector.length + " 维，与 llm.embedding-dim=" + dimension
                            + " 不一致，请改配置后重试");
        }
    }

    private String writeJson(Object payload) {
        try {
            return jsonMapper.writeValueAsString(payload);
        } catch (JacksonException e) {
            // 请求体是我们自己拼的，序列化失败属于编程错误
            throw new IllegalStateException("向量请求体序列化失败", e);
        }
    }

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
        return (value.length() <= MAX_LOGGED_BODY) ? value : value.substring(0, MAX_LOGGED_BODY) + "...";
    }

    private static String trimTrailingSlash(String url) {
        String trimmed = url;
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    private static String requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " 不能为空");
        }
        return value.trim();
    }
}
