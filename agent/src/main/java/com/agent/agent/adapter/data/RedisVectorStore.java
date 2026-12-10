package com.agent.agent.adapter.data;

import com.agent.agent.common.exception.AgentException;
import com.agent.agent.common.exception.ErrorCode;
import com.agent.agent.config.properties.LlmProperties;
import com.agent.agent.config.properties.RagProperties;
import com.agent.agent.domain.knowledge.ChunkStore;
import com.agent.agent.domain.knowledge.ChunkVector;
import com.agent.agent.domain.knowledge.RetrievedChunk;
import io.lettuce.core.RedisCommandExecutionException;
import io.lettuce.core.api.sync.RedisCommands;
import io.lettuce.core.search.FieldValue;
import io.lettuce.core.search.SearchReply;
import io.lettuce.core.search.arguments.CreateArgs;
import io.lettuce.core.search.arguments.FieldArgs;
import io.lettuce.core.search.arguments.NumericFieldArgs;
import io.lettuce.core.search.arguments.QueryDialects;
import io.lettuce.core.search.arguments.SearchArgs;
import io.lettuce.core.search.arguments.TagFieldArgs;
import io.lettuce.core.search.arguments.TextFieldArgs;
import io.lettuce.core.search.arguments.VectorFieldArgs;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Repository;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Redis（RediSearch）向量库实现：{@code FT.CREATE} + {@code FT.SEARCH KNN}。
 *
 * <p>索引 schema（一个片段一条 Hash，键 {@code chunk:<docId>:<index>}）：
 * <table>
 *   <caption>字段</caption>
 *   <tr><td>userId</td><td>TAG</td><td>检索过滤，保证只召回本人文档</td></tr>
 *   <tr><td>docId</td><td>TAG</td><td>删除与引用</td></tr>
 *   <tr><td>fileName</td><td>TEXT</td><td>引用展示，避免召回后再查文档</td></tr>
 *   <tr><td>chunkIndex</td><td>NUMERIC</td><td>片段序号</td></tr>
 *   <tr><td>content</td><td>TEXT</td><td>片段正文</td></tr>
 *   <tr><td>embedding</td><td>VECTOR HNSW FLOAT32 COSINE</td><td>向量</td></tr>
 * </table>
 *
 * <p><b>为什么不把向量和文档元数据放一个 Hash</b>：索引只能挂一种前缀，
 * 文档元数据（{@code doc:*}）不参与检索，混进索引只是白占内存。
 *
 * <p><b>索引是懒建的</b>：第一次入库时先 {@code FT.LIST} 看有没有，没有才 {@code FT.CREATE}。
 * 不在启动期建，是因为启动期建就等于「Redis 不可用 → 应用起不来」，而知识库不可用
 * 不该拖垮登录与对话。
 */
@Repository
public class RedisVectorStore implements ChunkStore {

    private static final Logger log = LoggerFactory.getLogger(RedisVectorStore.class);

    /** 片段键前缀；索引的 PREFIX 也是它。 */
    static final String CHUNK_KEY_PREFIX = "chunk:";

    /** 文档 → 片段键集合，删除时用；故意不用 {@code chunk:} 前缀，免得被索引当成片段。 */
    static final String DOC_CHUNKS_KEY_PREFIX = "chunkdoc:";

    static final String FIELD_USER_ID = "userId";
    static final String FIELD_DOC_ID = "docId";
    static final String FIELD_FILE_NAME = "fileName";
    static final String FIELD_CHUNK_INDEX = "chunkIndex";
    static final String FIELD_CONTENT = "content";
    static final String FIELD_EMBEDDING = "embedding";

    /** KNN 距离的别名；召回时按它读出余弦距离。 */
    static final String SCORE_ALIAS = "score";

    /** 查询参数名，与 {@code $vec} 对应。 */
    private static final String PARAM_VECTOR = "vec";

    /**
     * RediSearch 的 TAG 查询里需要转义的特殊字符。
     *
     * <p>userId 是 UUID，带着短横线；不转义的话 {@code @userId:{a-b}} 会被解析成
     * 「a 或 -b」之类的表达式，过滤直接失效——这是越权读别人文档的入口，必须转义。
     */
    private static final String TAG_SPECIALS = ",.<>{}[]\"':;!@#$%^&*()-+=~ ";

    private final RagRedisConnection connection;
    private final String indexName;
    private final int dimension;

    private volatile boolean indexReady;

    public RedisVectorStore(RagRedisConnection connection, RagProperties properties, LlmProperties llmProperties) {
        this.connection = Objects.requireNonNull(connection, "RagRedisConnection 不能为空");
        this.indexName = Objects.requireNonNull(properties, "RagProperties 不能为空").indexName();
        this.dimension = Objects.requireNonNull(llmProperties, "LlmProperties 不能为空").embeddingDim();
    }

    @Override
    public void upsert(List<ChunkVector> chunks) {
        if (chunks == null || chunks.isEmpty()) {
            return;
        }
        ensureIndex();
        try {
            for (ChunkVector chunk : chunks) {
                byte[] key = bytes(CHUNK_KEY_PREFIX + chunk.docId() + ":" + chunk.chunkIndex());
                // 先登记再写正文：中途失败时回滚能通过 chunkdoc:* 找到所有「试过写入」的键；
                // 反过来会漏掉「正文写了、登记没写」的那一条，删除时就删不干净。
                commands().sadd(bytes(DOC_CHUNKS_KEY_PREFIX + chunk.docId()), key);
                commands().hset(key, fieldsOf(chunk));
            }
        } catch (RuntimeException e) {
            throw translate("写入片段失败（docId=" + chunks.get(0).docId() + "）", e);
        }
    }

    @Override
    public List<RetrievedChunk> search(String userId, float[] queryVector, int topK) {
        if (userId == null || userId.isBlank()) {
            throw new IllegalArgumentException("userId 不能为空");
        }
        if (queryVector == null || queryVector.length != dimension) {
            throw new IllegalArgumentException("查询向量维度必须是 " + dimension
                    + "，实际为：" + (queryVector == null ? 0 : queryVector.length));
        }
        if (topK < 1) {
            return List.of();
        }

        // DIALECT 2 才支持 KNN 与 PARAMS；过滤条件写在 KNN 之前，先按用户收窄再算距离
        String query = "(@userId:{" + escapeTag(userId) + "})=>[KNN " + topK
                + " @" + FIELD_EMBEDDING + " $" + PARAM_VECTOR + " AS " + SCORE_ALIAS + "]";
        SearchArgs<byte[]> args = SearchArgs.<byte[]>builder()
                .param(PARAM_VECTOR, toLittleEndian(queryVector))
                .returnField(FIELD_DOC_ID)
                .returnField(FIELD_FILE_NAME)
                .returnField(FIELD_CONTENT)
                .returnField(FIELD_CHUNK_INDEX)
                .returnField(SCORE_ALIAS)
                .limit(0, topK)
                .dialect(QueryDialects.DIALECT2)
                .build();

        SearchReply<byte[]> reply;
        try {
            reply = commands().ftSearch(indexName, query, args);
        } catch (RedisCommandExecutionException e) {
            if (isMissingIndex(e)) {
                // 一篇文档都没传过时索引不存在，这不是故障：按「没检索到」处理
                log.debug("向量索引尚不存在，按无命中处理：{}", indexName);
                return List.of();
            }
            throw translate("检索片段失败（userId=" + userId + "）", e);
        } catch (RuntimeException e) {
            throw translate("检索片段失败（userId=" + userId + "）", e);
        }
        return toChunks(reply);
    }

    @Override
    public void deleteByDocument(String docId) {
        if (docId == null || docId.isBlank()) {
            return;
        }
        byte[] chunksKey = bytes(DOC_CHUNKS_KEY_PREFIX + docId);
        try {
            Set<byte[]> chunkKeys = commands().smembers(chunksKey);
            // 一次 DEL 把片段和「文档 → 片段」集合一起删掉：分两次发命令，中间失败会留下孤立的集合
            List<byte[]> keys = new ArrayList<>();
            if (chunkKeys != null) {
                keys.addAll(chunkKeys);
            }
            keys.add(chunksKey);
            commands().del(keys.toArray(byte[][]::new));
        } catch (RuntimeException e) {
            throw translate("删除片段失败（docId=" + docId + "）", e);
        }
    }

    private RedisCommands<byte[], byte[]> commands() {
        return connection.commands();
    }

    /** 片段 → Hash 字段。向量按小端 FLOAT32 写，RediSearch 只认这个字节序。 */
    private Map<byte[], byte[]> fieldsOf(ChunkVector chunk) {
        Map<byte[], byte[]> fields = new LinkedHashMap<>();
        fields.put(bytes(FIELD_DOC_ID), bytes(chunk.docId()));
        fields.put(bytes(FIELD_USER_ID), bytes(chunk.userId()));
        fields.put(bytes(FIELD_FILE_NAME), bytes(chunk.fileName()));
        fields.put(bytes(FIELD_CHUNK_INDEX), bytes(Integer.toString(chunk.chunkIndex())));
        fields.put(bytes(FIELD_CONTENT), bytes(chunk.content()));
        fields.put(bytes(FIELD_EMBEDDING), toLittleEndian(chunk.embedding()));
        return fields;
    }

    /**
     * 索引不存在就建一个。
     *
     * <p>双重检查 + {@code synchronized}：并发入库时最多建一次；
     * 建失败不置位，下次入库会重试（Redis 起晚了的场景能自愈）。
     */
    private void ensureIndex() {
        if (indexReady) {
            return;
        }
        synchronized (this) {
            if (indexReady) {
                return;
            }
            try {
                if (commands().ftList().contains(indexName)) {
                    indexReady = true;
                    return;
                }
                commands().ftCreate(indexName, createArgs(), indexFields());
                indexReady = true;
                log.info("已创建向量索引：{}（维度 {}，HNSW / FLOAT32 / COSINE）", indexName, dimension);
            } catch (RedisCommandExecutionException e) {
                if (isIndexExists(e)) {
                    // 并发/集群下可能别人先建好了，视同成功
                    indexReady = true;
                    return;
                }
                throw translate("创建向量索引失败", e);
            } catch (RuntimeException e) {
                throw translate("创建向量索引失败", e);
            }
        }
    }

    private static CreateArgs createArgs() {
        return CreateArgs.builder()
                .on(CreateArgs.TargetType.HASH)
                .withPrefix(CHUNK_KEY_PREFIX)
                .build();
    }

    private List<FieldArgs> indexFields() {
        return List.of(
                TagFieldArgs.builder().name(FIELD_USER_ID).build(),
                TagFieldArgs.builder().name(FIELD_DOC_ID).build(),
                TextFieldArgs.builder().name(FIELD_FILE_NAME).build(),
                NumericFieldArgs.builder().name(FIELD_CHUNK_INDEX).build(),
                // 正文不排序、不参与过滤，只要可检索
                TextFieldArgs.builder().name(FIELD_CONTENT).build(),
                VectorFieldArgs.builder()
                        .name(FIELD_EMBEDDING)
                        .hnsw()
                        .type(VectorFieldArgs.VectorType.FLOAT32)
                        .dimensions(dimension)
                        .distanceMetric(VectorFieldArgs.DistanceMetric.COSINE)
                        .build());
    }

    private List<RetrievedChunk> toChunks(SearchReply<byte[]> reply) {
        if (reply == null || reply.getResults() == null || reply.getResults().isEmpty()) {
            return List.of();
        }
        List<RetrievedChunk> chunks = new ArrayList<>(reply.getResults().size());
        for (SearchReply.SearchResult<byte[]> result : reply.getResults()) {
            Map<String, FieldValue> fields = result.getFields();
            String docId = text(fields, FIELD_DOC_ID);
            String fileName = text(fields, FIELD_FILE_NAME);
            String content = text(fields, FIELD_CONTENT);
            if (docId == null || fileName == null || content == null) {
                // 索引里的字段对不上（被手工改过/旧版本 schema）：跳过这一条，别拖垮整次检索
                log.warn("跳过字段不完整的召回结果：key={}", keyOf(result));
                continue;
            }
            int chunkIndex = parseInt(text(fields, FIELD_CHUNK_INDEX));
            double score = similarity(text(fields, SCORE_ALIAS));
            chunks.add(new RetrievedChunk(docId, fileName, chunkIndex, content, score));
        }
        // RediSearch 已经按距离升序返回；这里再排一次是防御，避免换了命令参数后顺序悄悄变了
        chunks.sort(Comparator.comparingDouble(RetrievedChunk::score).reversed());
        return List.copyOf(chunks);
    }

    private static String keyOf(SearchReply.SearchResult<byte[]> result) {
        Object id = result.getId();
        return (id instanceof byte[] bytes) ? new String(bytes, StandardCharsets.UTF_8) : String.valueOf(id);
    }

    /** 余弦距离 → 相似度。RediSearch 的 COSINE 返回的是距离（0 最相似），展示与比较都要翻过来。 */
    private static double similarity(String rawDistance) {
        if (rawDistance == null) {
            return 0.0;
        }
        try {
            return 1.0 - Double.parseDouble(rawDistance.trim());
        } catch (NumberFormatException e) {
            return 0.0;
        }
    }

    private static int parseInt(String raw) {
        if (raw == null) {
            return 0;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static String text(Map<String, FieldValue> fields, String name) {
        FieldValue value = fields.get(name);
        if (value == null || value.isNull()) {
            return null;
        }
        String text = value.asString();
        return (text == null || text.isEmpty()) ? null : text;
    }

    /** 查询里的 TAG 值必须转义，见 {@link #TAG_SPECIALS}。 */
    static String escapeTag(String value) {
        StringBuilder escaped = new StringBuilder(value.length() + 8);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '\\' || TAG_SPECIALS.indexOf(c) >= 0) {
                escaped.append('\\');
            }
            escaped.append(c);
        }
        return escaped.toString();
    }

    /** FLOAT32 小端字节序；RediSearch 的向量 blob 就这个格式。 */
    static byte[] toLittleEndian(float[] vector) {
        ByteBuffer buffer = ByteBuffer.allocate(vector.length * Float.BYTES)
                .order(ByteOrder.LITTLE_ENDIAN);
        for (float value : vector) {
            buffer.putFloat(value);
        }
        return buffer.array();
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private static boolean isMissingIndex(RedisCommandExecutionException e) {
        String message = e.getMessage();
        return message != null && message.toLowerCase().contains("no such index");
    }

    private static boolean isIndexExists(RedisCommandExecutionException e) {
        String message = e.getMessage();
        return message != null && message.toLowerCase().contains("index already exists");
    }

    /** Redis 没有 query engine 时命令整个不认识；这与「Redis 挂了」是两种不同的运维动作。 */
    private static boolean isQueryEngineMissing(Throwable error) {
        for (Throwable current = error; current != null; current = current.getCause()) {
            String message = current.getMessage();
            if (message != null) {
                String lower = message.toLowerCase();
                if (lower.contains("unknown command") && lower.contains("ft.")) {
                    return true;
                }
            }
            if (current.getCause() == current) {
                break;
            }
        }
        return false;
    }

    private static RuntimeException translate(String action, RuntimeException cause) {
        if (isQueryEngineMissing(cause)) {
            log.error("Redis 没有 query engine，向量检索不可用：{}（需要 Redis Stack 或 Redis ≥ 8）", action, cause);
            return new AgentException(ErrorCode.RAG_UNAVAILABLE,
                    "Redis 没有向量检索能力（需要 Redis Stack 或 Redis ≥ 8）", cause);
        }
        log.warn("Redis 向量存储异常：{}", action, cause);
        return new AgentException(ErrorCode.STORAGE_UNAVAILABLE, null, cause);
    }
}
