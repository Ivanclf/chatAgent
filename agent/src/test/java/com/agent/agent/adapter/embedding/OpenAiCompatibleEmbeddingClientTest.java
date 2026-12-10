package com.agent.agent.adapter.embedding;

import com.agent.agent.common.exception.AgentException;
import com.agent.agent.common.exception.ErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * 守卫向量客户端的协议与容错：请求体形状、按 index 归位、维度校验、上游错误码。
 *
 * <p>「按 index 归位」这条最容易被忽略：OpenAI 协议允许乱序返回，
 * 顺序错了会把 A 片段的向量写到 B 片段上，检索结果全错而且很难发现。
 */
class OpenAiCompatibleEmbeddingClientTest {

    private static final String BASE_URL = "https://embed.test";
    private static final String ENDPOINT = BASE_URL + "/embeddings";
    private static final String MODEL = "text-embedding-3-small";
    private static final int DIMENSION = 8;

    private MockRestServiceServer server;
    private OpenAiCompatibleEmbeddingClient client;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        client = new OpenAiCompatibleEmbeddingClient(builder.build(), JsonMapper.builder().build(),
                BASE_URL + "/", MODEL, DIMENSION);
    }

    /** 8 维向量：从 base 开始递增，便于断言顺序。 */
    private static String vectorJson(int base) {
        return IntStream.range(0, DIMENSION)
                .mapToObj(i -> String.valueOf(base + i))
                .collect(Collectors.joining(",", "[", "]"));
    }

    private static String response(int... indexes) {
        StringBuilder data = new StringBuilder("{\"data\":[");
        for (int i = 0; i < indexes.length; i++) {
            if (i > 0) {
                data.append(',');
            }
            data.append("{\"index\":").append(indexes[i])
                    .append(",\"embedding\":").append(vectorJson(indexes[i] * 100)).append('}');
        }
        return data.append("]}").toString();
    }

    @Test
    void sendsModelInputAndEncodingFormat() {
        server.expect(requestTo(ENDPOINT))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().json("""
                        {"model":"text-embedding-3-small","input":["第一段","第二段"],"encoding_format":"float"}
                        """))
                .andRespond(withSuccess(response(0, 1), MediaType.APPLICATION_JSON));

        List<float[]> vectors = client.embedAll(List.of("第一段", "第二段"));

        assertThat(vectors).hasSize(2);
        assertThat(vectors.get(0)).hasSize(DIMENSION).containsExactly(0f, 1f, 2f, 3f, 4f, 5f, 6f, 7f);
        assertThat(vectors.get(1)[0]).isEqualTo(100f);
        server.verify();
    }

    @Test
    void vectorsArePlacedByTheirIndexNotByArrayOrder() {
        // 上游把 index=1 的向量放在前面：按数组顺序取就会把两段向量写反
        server.expect(requestTo(ENDPOINT))
                .andRespond(withSuccess(response(1, 0), MediaType.APPLICATION_JSON));

        List<float[]> vectors = client.embedAll(List.of("a", "b"));

        assertThat(vectors.get(0)[0]).isEqualTo(0f);
        assertThat(vectors.get(1)[0]).isEqualTo(100f);
    }

    @Test
    void singleEmbedReturnsTheFirstVector() {
        server.expect(requestTo(ENDPOINT))
                .andRespond(withSuccess(response(0), MediaType.APPLICATION_JSON));

        assertThat(client.embed("查询")).hasSize(DIMENSION);
    }

    @Test
    void dimensionMismatchFailsWithRagUnavailable() {
        server.expect(requestTo(ENDPOINT))
                .andRespond(withSuccess("""
                        {"data":[{"index":0,"embedding":[0.1,0.2,0.3]}]}
                        """, MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> client.embed("查询"))
                .isInstanceOfSatisfying(AgentException.class, ex -> {
                    assertThat(ex.errorCode()).isEqualTo(ErrorCode.RAG_UNAVAILABLE);
                    assertThat(ex.getMessage()).contains("8").contains("3");
                });
    }

    @Test
    void upstreamErrorIsTranslatedWithoutLeakingTheBody() {
        server.expect(requestTo(ENDPOINT))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("{\"error\":\"invalid api key sk-secret\"}"));

        assertThatThrownBy(() -> client.embed("查询"))
                .isInstanceOfSatisfying(AgentException.class, ex -> {
                    assertThat(ex.errorCode()).isEqualTo(ErrorCode.LLM_UPSTREAM_ERROR);
                    assertThat(ex.getMessage()).doesNotContain("sk-secret");
                });
    }

    @Test
    void missingVectorsFailLoudlyInsteadOfReturningShortLists() {
        // 要两条只回一条：调用方会按下标拼片段，少一条就会错位
        server.expect(requestTo(ENDPOINT))
                .andRespond(withSuccess("""
                        {"data":[{"index":0,"embedding":[0,1,2,3,4,5,6,7]}]}
                        """, MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> client.embedAll(List.of("a", "b")))
                .isInstanceOfSatisfying(AgentException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.LLM_UPSTREAM_ERROR));
    }

    @Test
    void emptyInputNeverReachesTheUpstream() {
        assertThat(client.embedAll(List.of())).isEmpty();
        assertThat(client.embedAll(null)).isEmpty();
        server.verify();
    }

    @Test
    void blankInputIsRejectedBeforeCallingTheUpstream() {
        assertThatThrownBy(() -> client.embed("   ")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> client.embedAll(List.of("a", " "))).isInstanceOf(IllegalArgumentException.class);
        server.verify();
    }

    @Test
    void dimensionIsExposedForTheIndexSchema() {
        assertThat(client.dimension()).isEqualTo(DIMENSION);
    }

    @Test
    void rejectsConstructionWithoutAModel() {
        assertThatThrownBy(() -> new OpenAiCompatibleEmbeddingClient(RestClient.create(), JsonMapper.builder().build(),
                BASE_URL, "  ", DIMENSION))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("llm.embedding-model");
    }
}
