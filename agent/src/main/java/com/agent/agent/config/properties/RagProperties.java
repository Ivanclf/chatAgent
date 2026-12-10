package com.agent.agent.config.properties;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.Locale;

/**
 * {@code rag.*} 配置载体。
 *
 * <p><b>默认关闭</b>（{@code rag.enabled=false}）：RAG 每问一次都要调一次向量模型，
 * 而向量模型不一定和聊天模型在同一家。没显式打开之前，知识库相关的服务调用
 * 一律返回「未启用」，既有对话链路的行为不变。
 *
 * <p>打开时必须配 {@code llm.embedding-model}，否则启动期直接失败（见 {@code RagConfig}）——
 * 开了 RAG 却没有向量模型，等于上传的文档永远检索不到，早失败比晚失败好。
 *
 * <p>{@code chunk-overlap} 必须小于 {@code chunk-size}：否则窗口每步不前进，切分会死循环。
 * 这条在构造期校验，不留给运行时。
 *
 * @param enabled           是否启用知识库（上传 / 检索）
 * @param topK              每次召回几条片段
 * @param chunkSize         切片窗口字符数
 * @param chunkOverlap      相邻窗口重叠字符数
 * @param indexName         Redis 向量索引名
 * @param maxChunks         单文档最多切几片；超过直接拒绝，防止一篇 20MB 文本把 Redis 写爆
 * @param embeddingBatchSize 一次请求送多少条文本给向量接口
 * @param embeddingProvider 用哪家厂商的 {@code /embeddings}；空 = 跟 {@code llm.provider} 一致。
 *                          聊天与向量不是同一家时（常见：DeepSeek 聊天 + 别家向量）填
 *                          {@code llm.providers} 里的另一个键，地址与 key 都从那里取
 */
@ConfigurationProperties(prefix = "rag")
public record RagProperties(
        Boolean enabled,
        Integer topK,
        Integer chunkSize,
        Integer chunkOverlap,
        String indexName,
        Integer maxChunks,
        Integer embeddingBatchSize,
        String embeddingProvider) {

    private static final int DEFAULT_TOP_K = 5;
    private static final int DEFAULT_CHUNK_SIZE = 500;
    private static final int DEFAULT_CHUNK_OVERLAP = 80;
    private static final String DEFAULT_INDEX_NAME = "idx:chunk";
    private static final int DEFAULT_MAX_CHUNKS = 400;
    private static final int DEFAULT_EMBEDDING_BATCH_SIZE = 16;

    /** 单个片段太小就失去上下文，太大则一条命中就顶满提示词。 */
    private static final int MIN_CHUNK_SIZE = 50;
    private static final int MAX_CHUNK_SIZE = 4000;
    private static final int MAX_TOP_K = 50;
    private static final int MAX_BATCH_SIZE = 128;

    public RagProperties {
        enabled = (enabled != null) && enabled;
        topK = (topK == null) ? DEFAULT_TOP_K : topK;
        chunkSize = (chunkSize == null) ? DEFAULT_CHUNK_SIZE : chunkSize;
        chunkOverlap = (chunkOverlap == null) ? DEFAULT_CHUNK_OVERLAP : chunkOverlap;
        indexName = (indexName == null || indexName.isBlank()) ? DEFAULT_INDEX_NAME : indexName.trim();
        maxChunks = (maxChunks == null) ? DEFAULT_MAX_CHUNKS : maxChunks;
        embeddingBatchSize = (embeddingBatchSize == null)
                ? DEFAULT_EMBEDDING_BATCH_SIZE : embeddingBatchSize;
        embeddingProvider = normalizeProvider(embeddingProvider);

        if (topK < 1 || topK > MAX_TOP_K) {
            throw new IllegalArgumentException(
                    "rag.top-k 必须在 1 ~ " + MAX_TOP_K + " 之间，实际为：" + topK);
        }
        if (chunkSize < MIN_CHUNK_SIZE || chunkSize > MAX_CHUNK_SIZE) {
            throw new IllegalArgumentException(
                    "rag.chunk-size 必须在 " + MIN_CHUNK_SIZE + " ~ " + MAX_CHUNK_SIZE
                            + " 之间，实际为：" + chunkSize);
        }
        if (chunkOverlap < 0 || chunkOverlap >= chunkSize) {
            throw new IllegalArgumentException(
                    "rag.chunk-overlap 必须在 0 ~ (chunk-size-1) 之间，实际为：" + chunkOverlap
                            + "（chunk-size=" + chunkSize + "）");
        }
        if (maxChunks < 1) {
            throw new IllegalArgumentException("rag.max-chunks 必须 ≥ 1，实际为：" + maxChunks);
        }
        if (embeddingBatchSize < 1 || embeddingBatchSize > MAX_BATCH_SIZE) {
            throw new IllegalArgumentException(
                    "rag.embedding-batch-size 必须在 1 ~ " + MAX_BATCH_SIZE
                            + " 之间，实际为：" + embeddingBatchSize);
        }
        validateIndexName(indexName);
    }

    /**
     * 向量厂商名：空串表示「跟 {@code llm.provider} 走」。
     *
     * <p>转成空串而不是 null：后续两处（配置解析、日志）都要判断，少一种空值少一类 NPE。
     */
    private static String normalizeProvider(String value) {
        if (value == null || value.isBlank()) {
            return "";
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        if (!normalized.matches("[a-z0-9_-]+")) {
            throw new IllegalArgumentException(
                    "rag.embedding-provider 只能是 llm.providers 里的键（字母、数字、下划线、短横线），实际为：" + value);
        }
        return normalized;
    }

    /**
     * 索引名会拼进 {@code FT.CREATE} / {@code FT.SEARCH}，也进日志。
     *
     * <p>只允许字母数字与 {@code : _ -}：索引名里的空白、引号、花括号会让查询语法
     * 变得需要转义，而这里没有转义它的必要——名字由我们自己配。
     */
    private static void validateIndexName(String value) {
        String normalized = value.toLowerCase(Locale.ROOT);
        if (normalized.length() > 64 || !normalized.matches("[a-z0-9:_-]+")) {
            throw new IllegalArgumentException(
                    "rag.index-name 只能含字母、数字、冒号、下划线、短横线，且不超过 64 字符，实际为：" + value);
        }
    }
}
