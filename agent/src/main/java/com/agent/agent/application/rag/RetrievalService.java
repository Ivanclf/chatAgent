package com.agent.agent.application.rag;

import com.agent.agent.config.properties.RagProperties;
import com.agent.agent.domain.knowledge.ChunkStore;
import com.agent.agent.domain.knowledge.RetrievedChunk;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;

/**
 * 检索用例：问题 → 向量 → 按用户过滤的 KNN → 命中片段。
 *
 * <p>只做召回，不拼提示词：拼装是 {@link RagPromptComposer} 的事，
 * 这样「召回几条」与「怎么塞进提示词」可以各自单测，也方便以后换拼接格式。
 *
 * <p><b>失败会抛</b>（{@code RAG_UNAVAILABLE} / {@code STORAGE_UNAVAILABLE} / {@code LLM_*}），
 * 由调用方决定降级：对话链路选择「记日志、本轮不带资料继续回答」——
 * 知识库坏了不该让整个对话 502，但也不能假装检索成功。
 */
@Service
public class RetrievalService {

    private static final Logger log = LoggerFactory.getLogger(RetrievalService.class);

    /**
     * 查询文本上限。
     *
     * <p>用户消息可以很长（整段粘贴），而向量模型的输入长度有限；取前 2000 字符已经
     * 包含问题意图，截断比让上游 400 更好——上游一失败，这一轮就没有资料可用了。
     */
    private static final int MAX_QUERY_CHARS = 2000;

    private final Optional<EmbeddingClient> embeddingClient;
    private final ChunkStore chunkStore;
    private final RagProperties properties;

    public RetrievalService(Optional<EmbeddingClient> embeddingClient,
                            ChunkStore chunkStore,
                            RagProperties properties) {
        this.embeddingClient = embeddingClient;
        this.chunkStore = chunkStore;
        this.properties = properties;
    }

    /**
     * 召回该用户最相关的片段。
     *
     * @param userId 归属用户；知识库没有「公共文档」的概念，必须按用户过滤
     * @param query  用户问题
     * @return 按相似度降序的片段；未启用 / 空问题 / 没命中都返回空列表，**不是 null**
     * @throws com.agent.agent.common.exception.AgentException 向量化或 Redis 出错
     */
    public List<RetrievedChunk> retrieve(String userId, String query) {
        if (!enabled() || userId == null || userId.isBlank() || query == null || query.isBlank()) {
            return List.of();
        }
        String truncated = truncate(query.strip());
        float[] vector = embeddingClient.get().embed(truncated);
        List<RetrievedChunk> hits = chunkStore.search(userId, vector, properties.topK());
        if (hits.isEmpty()) {
            log.debug("知识库无命中：userId={}, queryLength={}", userId, truncated.length());
        } else {
            log.debug("知识库召回 {} 条：userId={}", hits.size(), userId);
        }
        return hits;
    }

    /** 知识库是否可用；不可用时 {@link #retrieve} 直接返回空，不算错误。 */
    public boolean enabled() {
        return Boolean.TRUE.equals(properties.enabled()) && embeddingClient.isPresent();
    }

    private static String truncate(String query) {
        if (query.length() <= MAX_QUERY_CHARS) {
            return query;
        }
        int end = MAX_QUERY_CHARS;
        // 别把代理对切开
        if (end > 0 && Character.isHighSurrogate(query.charAt(end - 1))) {
            end--;
        }
        return query.substring(0, end);
    }
}
