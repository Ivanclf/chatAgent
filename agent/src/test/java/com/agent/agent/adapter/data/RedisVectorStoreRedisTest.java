package com.agent.agent.adapter.data;

import com.agent.agent.config.properties.LlmProperties;
import com.agent.agent.config.properties.RagProperties;
import com.agent.agent.domain.knowledge.ChunkVector;
import com.agent.agent.domain.knowledge.RetrievedChunk;
import io.lettuce.core.api.sync.RedisCommands;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.mock.env.MockEnvironment;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * 真实 Redis 上的向量检索验证：{@code FT.CREATE} 建索引、KNN 召回、按用户过滤、删除片段。
 *
 * <p>这是唯一能证明「命令拼出来 Redis 真的认」的测试——Mockito 只能证明我们发了什么参数。
 * 索引 schema、TAG 转义、FLOAT32 小端字节序这三处只要错一处，单测全绿而线上一条都检索不到。
 *
 * <p><b>默认不跑</b>：需要本机 Redis Stack / Redis ≥ 8（默认 {@code 127.0.0.1:6379}）。
 * 手动执行：
 * <pre>{@code ./mvnw test -Dtest=RedisVectorStoreRedisTest -Dredis.it=true}</pre>
 * 每次用独立的索引名（{@code idx:it-<uuid>}），结束后 {@code FT.DROPINDEX ... DD} 清掉自己的数据。
 * 连不上或没有 query engine 时跳过，不让「本机没装 Redis Stack」把构建弄红。
 */
@EnabledIfSystemProperty(named = "redis.it", matches = "true")
class RedisVectorStoreRedisTest {

    private static final int DIMENSION = 4;
    private static final String USER_A = "user-a";
    private static final String USER_B = "user-b";

    private final String indexName = "idx:it-" + UUID.randomUUID();

    private RagRedisConnection connection;
    private RedisVectorStore store;

    @BeforeEach
    void setUp() {
        MockEnvironment environment = new MockEnvironment()
                .withProperty("spring.data.redis.host", "127.0.0.1")
                .withProperty("spring.data.redis.port", "6379")
                .withProperty("spring.data.redis.timeout", "3s");
        connection = new RagRedisConnection(environment);
        store = new RedisVectorStore(connection,
                new RagProperties(true, 5, 500, 80, indexName, 400, 16, null),
                new LlmProperties("deepseek", Map.of(), "it-embedding", DIMENSION, null, null, null));

        Assumptions.assumeTrue(hasQueryEngine(), "需要 Redis Stack / Redis ≥ 8（本机 Redis 没有 query engine）");
    }

    @AfterEach
    void tearDown() {
        if (connection != null) {
            try {
                // dd=true 连文档一起删，别给下一次运行留脏数据
                connection.commands().ftDropindex(indexName, true);
            } catch (RuntimeException ignored) {
                // 索引没建出来（或 Redis 已断）时无需清理
            }
            connection.close();
        }
    }

    private boolean hasQueryEngine() {
        try {
            connection.commands().ftList();
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static float[] vector(float... values) {
        return values;
    }

    private static ChunkVector chunk(String docId, String userId, int index, String content, float[] embedding) {
        return new ChunkVector(docId, userId, "guide.md", index, content, embedding);
    }

    @Test
    void searchReturnsOnlyTheRequestingUsersChunks() {
        // 两篇文档用完全相同的向量：能区分它们的只有 userId 过滤
        store.upsert(List.of(
                chunk("doc-a", USER_A, 0, "重启命令是 restart", vector(1, 0, 0, 0)),
                chunk("doc-b", USER_B, 0, "这是别人的文档", vector(1, 0, 0, 0))));

        List<RetrievedChunk> mine = store.search(USER_A, vector(1, 0, 0, 0), 5);
        List<RetrievedChunk> others = store.search(USER_B, vector(1, 0, 0, 0), 5);

        assertThat(mine).singleElement().satisfies(hit -> {
            assertThat(hit.docId()).isEqualTo("doc-a");
            assertThat(hit.content()).isEqualTo("重启命令是 restart");
            // 同一方向的向量：余弦距离 0 → 相似度 1
            assertThat(hit.score()).isCloseTo(1.0, within(0.01));
        });
        assertThat(others).singleElement()
                .satisfies(hit -> assertThat(hit.docId()).isEqualTo("doc-b"));
    }

    @Test
    void searchRanksTheCloserChunkFirst() {
        store.upsert(List.of(
                chunk("doc-a", USER_A, 0, "方向一致", vector(1, 0, 0, 0)),
                chunk("doc-a", USER_A, 1, "方向垂直", vector(0, 1, 0, 0))));

        List<RetrievedChunk> hits = store.search(USER_A, vector(1, 0, 0, 0), 5);

        assertThat(hits).hasSize(2);
        assertThat(hits.get(0).chunkIndex()).isZero();
        assertThat(hits.get(0).score()).isGreaterThan(hits.get(1).score());
    }

    @Test
    void upsertOverwritesTheSameChunkKey() {
        store.upsert(List.of(chunk("doc-a", USER_A, 0, "旧内容", vector(1, 0, 0, 0))));
        store.upsert(List.of(chunk("doc-a", USER_A, 0, "新内容", vector(1, 0, 0, 0))));

        List<RetrievedChunk> hits = store.search(USER_A, vector(1, 0, 0, 0), 5);

        assertThat(hits).singleElement()
                .satisfies(hit -> assertThat(hit.content()).isEqualTo("新内容"));
    }

    @Test
    void deleteByDocumentRemovesChunksAndTheirKeys() {
        store.upsert(List.of(
                chunk("doc-a", USER_A, 0, "第一段", vector(1, 0, 0, 0)),
                chunk("doc-a", USER_A, 1, "第二段", vector(0, 1, 0, 0))));

        store.deleteByDocument("doc-a");

        assertThat(store.search(USER_A, vector(1, 0, 0, 0), 5)).isEmpty();
        RedisCommands<byte[], byte[]> commands = connection.commands();
        assertThat(commands.exists(key("chunk:doc-a:0"), key("chunk:doc-a:1"))).isZero();
        assertThat(commands.exists(key("chunkdoc:doc-a"))).isZero();
    }

    @Test
    void searchingAnIndexThatWasNeverCreatedMeansNoHits() {
        // 一篇文档都没传过：不是故障，按「没检索到」处理
        assertThat(store.search(USER_A, vector(1, 0, 0, 0), 5)).isEmpty();
    }

    private static byte[] key(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }
}
