package com.agent.agent.adapter.data;

import com.agent.agent.common.exception.AgentException;
import com.agent.agent.common.exception.ErrorCode;
import com.agent.agent.config.properties.LlmProperties;
import com.agent.agent.config.properties.RagProperties;
import com.agent.agent.domain.knowledge.ChunkVector;
import com.agent.agent.domain.knowledge.RetrievedChunk;
import io.lettuce.core.RedisCommandExecutionException;
import io.lettuce.core.api.sync.RedisCommands;
import io.lettuce.core.search.SearchReply;
import io.lettuce.core.search.arguments.CreateArgs;
import io.lettuce.core.search.arguments.FieldArgs;
import io.lettuce.core.search.arguments.VectorFieldArgs;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 守卫 {@link RedisVectorStore} 的命令形状：索引 schema、FLOAT32 小端字节序、
 * TAG 转义（不转义就是越权过滤失效）、KNN 查询与「没有 query engine」的错误码。
 *
 * <p>用 {@code RedisCommands} 替身而不是真 Redis：真实 RediSearch 的行为由
 * {@link RedisVectorStoreRedisTest} 在 {@code -Dredis.it=true} 时覆盖。
 */
@ExtendWith(MockitoExtension.class)
class RedisVectorStoreTest {

    private static final String INDEX = "idx:chunk";
    private static final String USER_ID = "u-1";
    private static final int DIMENSION = 8;

    @Mock
    private RagRedisConnection connection;

    @Mock
    private RedisCommands<byte[], byte[]> commands;

    private RedisVectorStore store;

    @BeforeEach
    void setUp() {
        lenient().when(connection.commands()).thenReturn(commands);
        RagProperties properties = new RagProperties(true, 5, 500, 80, INDEX, 400, 16, null);
        LlmProperties llm = new LlmProperties("deepseek", Map.of(), "embedding-model", DIMENSION,
                null, null, null);
        store = new RedisVectorStore(connection, properties, llm);
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private static float[] vector() {
        float[] vector = new float[DIMENSION];
        for (int i = 0; i < DIMENSION; i++) {
            vector[i] = i + 0.5f;
        }
        return vector;
    }

    private static ChunkVector chunk(int index) {
        return new ChunkVector("doc-1", USER_ID, "guide.md", index, "片段 " + index, vector());
    }

    private void givenIndexAbsent() {
        when(commands.ftList()).thenReturn(List.of());
    }

    @Test
    void firstUpsertCreatesTheIndexWithTheConfiguredFields() {
        givenIndexAbsent();

        store.upsert(List.of(chunk(0)));

        ArgumentCaptor<List<FieldArgs>> fields = ArgumentCaptor.forClass(List.class);
        verify(commands).ftCreate(eq(INDEX), any(CreateArgs.class), fields.capture());
        assertThat(fields.getValue()).extracting(FieldArgs::getName)
                .containsExactly("userId", "docId", "fileName", "chunkIndex", "content", "embedding");
        assertThat(fields.getValue()).last().isInstanceOfSatisfying(VectorFieldArgs.class, field -> {
            assertThat(field.getAlgorithm()).contains(VectorFieldArgs.Algorithm.HNSW);
            // 维度是索引的硬约束：写错维度，入库要么报错要么把索引写坏
            assertThat(field.getAttributes().values())
                    .anyMatch(value -> Integer.toString(DIMENSION).equals(String.valueOf(value)));
        });
    }

    @Test
    void existingIndexIsReused() {
        when(commands.ftList()).thenReturn(List.of(INDEX));

        store.upsert(List.of(chunk(0)));

        verify(commands, never()).ftCreate(anyString(), any(CreateArgs.class), any());
    }

    @Test
    void upsertWritesTheHashAndTracksTheDocumentChunkKeys() {
        givenIndexAbsent();

        store.upsert(List.of(chunk(2)));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<byte[], byte[]>> fields = ArgumentCaptor.forClass(Map.class);
        verify(commands).hset(eq(bytes("chunk:doc-1:2")), fields.capture());
        Map<String, byte[]> textFields = new LinkedHashMap<>();
        fields.getValue().forEach((key, value) -> textFields.put(new String(key, StandardCharsets.UTF_8), value));
        assertThat(textFields).containsKeys("docId", "userId", "fileName", "chunkIndex", "content", "embedding");
        assertThat(new String(textFields.get("docId"), StandardCharsets.UTF_8)).isEqualTo("doc-1");
        assertThat(new String(textFields.get("chunkIndex"), StandardCharsets.UTF_8)).isEqualTo("2");
        // 向量是原始 FLOAT32 小端字节，不是 UTF-8 文本
        assertThat(textFields.get("embedding")).hasSize(DIMENSION * Float.BYTES);
        // 先登记再写正文：中途失败时 chunkdoc:* 能覆盖所有试过写入的键，回滚才删得干净
        InOrder order = inOrder(commands);
        order.verify(commands).sadd(eq(bytes("chunkdoc:doc-1")), eq(bytes("chunk:doc-1:2")));
        order.verify(commands).hset(eq(bytes("chunk:doc-1:2")), anyMap());
    }

    @Test
    void vectorIsWrittenAsLittleEndianFloat32() {
        assertThat(RedisVectorStore.toLittleEndian(new float[]{1.0f}))
                .containsExactly(0x00, 0x00, 0x80, 0x3F);
    }

    @Test
    void searchFiltersByUserAndConvertsCosineDistanceToSimilarity() {
        SearchReply<byte[]> reply = new SearchReply<>();
        SearchReply.SearchResult<byte[]> hit = new SearchReply.SearchResult<>(bytes("chunk:doc-1:2"));
        hit.addFields(Map.of(
                "docId", bytes("doc-1"),
                "fileName", bytes("guide.md"),
                "content", bytes("重启命令是 restart"),
                "chunkIndex", bytes("2"),
                "score", bytes("0.2")));
        reply.addResult(hit);
        when(commands.ftSearch(eq(INDEX), anyString(), any())).thenReturn(reply);

        List<RetrievedChunk> hits = store.search(USER_ID, vector(), 3);

        ArgumentCaptor<String> query = ArgumentCaptor.forClass(String.class);
        verify(commands).ftSearch(eq(INDEX), query.capture(), any());
        // UUID 里的短横线必须转义，否则 TAG 过滤会被解析成别的表达式（越权入口）
        assertThat(query.getValue()).isEqualTo("(@userId:{u\\-1})=>[KNN 3 @embedding $vec AS score]");
        assertThat(hits).singleElement().satisfies(chunk -> {
            assertThat(chunk.docId()).isEqualTo("doc-1");
            assertThat(chunk.fileName()).isEqualTo("guide.md");
            assertThat(chunk.chunkIndex()).isEqualTo(2);
            assertThat(chunk.content()).isEqualTo("重启命令是 restart");
            assertThat(chunk.score()).isEqualTo(0.8);
        });
    }

    @Test
    void resultsWithMissingFieldsAreSkippedInsteadOfFailingTheWholeSearch() {
        SearchReply<byte[]> reply = new SearchReply<>();
        SearchReply.SearchResult<byte[]> broken = new SearchReply.SearchResult<>(bytes("chunk:doc-x:0"));
        broken.addFields(Map.of("content", bytes("只有正文")));
        reply.addResult(broken);
        when(commands.ftSearch(eq(INDEX), anyString(), any())).thenReturn(reply);

        assertThat(store.search(USER_ID, vector(), 3)).isEmpty();
    }

    @Test
    void searchOnAMissingIndexMeansNoHits() {
        when(commands.ftSearch(eq(INDEX), anyString(), any()))
                .thenThrow(new RedisCommandExecutionException("-no such index idx:chunk"));

        assertThat(store.search(USER_ID, vector(), 3)).isEmpty();
    }

    @Test
    void unknownFtCommandMeansTheRedisHasNoQueryEngine() {
        when(commands.ftList())
                .thenThrow(new RedisCommandExecutionException("ERR unknown command 'FT.LIST'"));

        assertThatThrownBy(() -> store.upsert(List.of(chunk(0))))
                .isInstanceOfSatisfying(AgentException.class, ex -> {
                    assertThat(ex.errorCode()).isEqualTo(ErrorCode.RAG_UNAVAILABLE);
                    assertThat(ex.getMessage()).contains("Redis Stack");
                });
    }

    @Test
    void searchFailureTranslatesToStorageUnavailable() {
        when(commands.ftSearch(eq(INDEX), anyString(), any()))
                .thenThrow(new io.lettuce.core.RedisCommandTimeoutException("timeout"));

        assertThatThrownBy(() -> store.search(USER_ID, vector(), 3))
                .isInstanceOfSatisfying(AgentException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.STORAGE_UNAVAILABLE));
    }

    @Test
    void deleteRemovesEveryTrackedChunkKeyAndTheSet() {
        when(commands.smembers(bytes("chunkdoc:doc-1"))).thenReturn(Set.of(
                bytes("chunk:doc-1:0"), bytes("chunk:doc-1:1")));

        store.deleteByDocument("doc-1");

        List<String> deleted = deletedKeys();
        assertThat(deleted).containsExactlyInAnyOrder(
                "chunk:doc-1:0", "chunk:doc-1:1", "chunkdoc:doc-1");
    }

    @Test
    void deleteWithoutAnyTrackedChunkStillClearsTheSet() {
        when(commands.smembers(bytes("chunkdoc:doc-1"))).thenReturn(Set.of());

        store.deleteByDocument("doc-1");

        assertThat(deletedKeys()).containsExactly("chunkdoc:doc-1");
    }

    /** DEL 只发一次：一次删完，避免「片段删了、集合没删」的中间态。 */
    private List<String> deletedKeys() {
        ArgumentCaptor<byte[][]> keys = ArgumentCaptor.forClass(byte[][].class);
        verify(commands).del(keys.capture());
        return java.util.Arrays.stream(keys.getValue())
                .map(key -> new String(key, StandardCharsets.UTF_8))
                .toList();
    }

    @Test
    void searchRejectsVectorsOfTheWrongDimension() {
        assertThatThrownBy(() -> store.search(USER_ID, new float[]{1.0f}, 3))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("维度");
        verifyNoInteractions(commands);
    }

    @Test
    void tagEscapingCoversEverySpecialCharacter() {
        assertThat(RedisVectorStore.escapeTag("a-b.c d"))
                .isEqualTo("a\\-b\\.c\\ d");
        assertThat(RedisVectorStore.escapeTag("plain")).isEqualTo("plain");
    }

    @Test
    void emptyUpsertDoesNothing() {
        store.upsert(List.of());

        verifyNoInteractions(commands);
    }
}
