package com.agent.agent.application.rag;

import com.agent.agent.adapter.parser.ParserFactory;
import com.agent.agent.common.exception.AgentException;
import com.agent.agent.common.exception.ErrorCode;
import com.agent.agent.config.properties.RagProperties;
import com.agent.agent.domain.knowledge.ChunkStore;
import com.agent.agent.domain.knowledge.ChunkVector;
import com.agent.agent.domain.knowledge.DocumentRepository;
import com.agent.agent.domain.model.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 入库用例：解析 → 切分 → 向量化 → 写索引 + 元数据。
 *
 * <p><b>失败语义</b>：入库是「要么全有、要么全无」的用户预期——上传成功却检索不到，
 * 比上传失败更让人困惑。所以任何一步失败都要回滚：先删元数据再删片段（或反过来），
 * 尽力清理，清理失败只记日志（原始错误更重要，不能被清理异常盖掉）。
 *
 * <p><b>为什么在 application 层做编排</b>：解析、切分、向量、存储分属四个 adapter，
 * 谁先谁后、失败怎么补偿是本用例的规则，放在任何一个 adapter 里都会让那个 adapter 知道太多。
 *
 * <p>知识库没启用时抛 {@code RAG_UNAVAILABLE}，而不是静默成功：
 * 静默成功会让用户以为文件已经进库，实际检索永远为空。
 */
@Service
public class IngestionService {

    private static final Logger log = LoggerFactory.getLogger(IngestionService.class);

    private final ParserFactory parserFactory;
    private final TextChunker textChunker;
    private final Optional<EmbeddingClient> embeddingClient;
    private final ChunkStore chunkStore;
    private final DocumentRepository documents;
    private final RagProperties properties;

    /**
     * @param embeddingClient 由 {@code RagConfig} 在 {@code rag.enabled=true} 时提供；
     *                        关闭知识库时为空，服务仍能装配，只是调用时报「未启用」
     */
    public IngestionService(ParserFactory parserFactory,
                            TextChunker textChunker,
                            Optional<EmbeddingClient> embeddingClient,
                            ChunkStore chunkStore,
                            DocumentRepository documents,
                            RagProperties properties) {
        this.parserFactory = parserFactory;
        this.textChunker = textChunker;
        this.embeddingClient = embeddingClient;
        this.chunkStore = chunkStore;
        this.documents = documents;
        this.properties = properties;
    }

    /**
     * 入库一份上传文件。
     *
     * @param userId 归属用户（来自鉴权上下文，不是请求参数）
     * @param file   上传文件；空文件直接拒绝
     * @return 文档元数据与片段数
     * @throws AgentException {@code DOC_FORMAT_UNSUPPORTED} 格式不认识；
     *                        {@code DOC_PARSE_FAILED} 解析失败 / 没有文本；
     *                        {@code DOC_TOO_LARGE} 片段数超上限；
     *                        {@code RAG_UNAVAILABLE} 知识库未启用或 Redis 无向量检索
     */
    public IngestionResult ingest(String userId, MultipartFile file) {
        String owner = requireText(userId, "userId");
        EmbeddingClient embedding = requireEnabled();
        String fileName = fileNameOf(file);

        // 解析失败的错误码（DOC_*）由 ParserFactory / Parser 抛，这里不重新包装，保留原文案
        String text = parserFactory.get(file).parse(file);
        List<String> pieces = textChunker.split(text);
        if (pieces.isEmpty()) {
            throw new AgentException(ErrorCode.DOC_PARSE_FAILED, "文档里没有可索引的文本");
        }
        if (pieces.size() > properties.maxChunks()) {
            throw new AgentException(ErrorCode.DOC_TOO_LARGE,
                    "文档切分后共 " + pieces.size() + " 段，超过上限（最多 " + properties.maxChunks()
                            + " 段），请拆分后再上传");
        }

        Document document = Document.create(owner, fileName, file.getSize());
        documents.save(document);
        try {
            chunkStore.upsert(vectorsOf(document, pieces, embedding));
        } catch (RuntimeException e) {
            // 元数据已经写进去了，片段没成：回滚掉元数据，别让列表里出现一篇点不开的文档
            rollback(document);
            throw e;
        }

        log.info("文档入库完成：docId={}, userId={}, fileName={}, chunks={}",
                document.id(), owner, fileName, pieces.size());
        return new IngestionResult(document, pieces.size());
    }

    /**
     * 删除一篇文档：片段与元数据一起删。
     *
     * @throws AgentException {@link ErrorCode#DOC_NOT_FOUND} 文档不存在或不属于该用户
     *                        （两种情况同一个码，不暴露别人的文档是否存在）
     */
    public void delete(String userId, String documentId) {
        String owner = requireText(userId, "userId");
        Document document = documents.findById(documentId)
                .filter(found -> found.userId().equals(owner))
                .orElseThrow(() -> new AgentException(ErrorCode.DOC_NOT_FOUND));
        // 先删片段：元数据没了但片段还在，用户看不出问题却白占内存；反过来更糟
        chunkStore.deleteByDocument(document.id());
        documents.delete(document.id());
        log.info("文档已删除：docId={}, userId={}", document.id(), owner);
    }

    /** 知识库是否可用（供上层决定要不要提示「上传」入口）。 */
    public boolean enabled() {
        return Boolean.TRUE.equals(properties.enabled()) && embeddingClient.isPresent();
    }

    private EmbeddingClient requireEnabled() {
        if (!enabled()) {
            throw new AgentException(ErrorCode.RAG_UNAVAILABLE,
                    "知识库未启用：请设置 rag.enabled=true 并配置 llm.embedding-model");
        }
        return embeddingClient.get();
    }

    /**
     * 分批向量化。
     *
     * <p>批量而不是逐条：一篇 400 段的文档逐条调就是 400 次 HTTP；批量 16 条一次，只剩 25 次。
     * 上限固定在配置里，避免一次请求体过大被上游拒绝。
     *
     * <p>{@code start + i} 作为片段序号：分批不改变原文顺序，检索时按序号能回到原文。
     */
    private List<ChunkVector> vectorsOf(Document document, List<String> pieces, EmbeddingClient embedding) {
        int batchSize = properties.embeddingBatchSize();
        List<ChunkVector> vectors = new ArrayList<>(pieces.size());
        for (int start = 0; start < pieces.size(); start += batchSize) {
            List<String> slice = pieces.subList(start, Math.min(start + batchSize, pieces.size()));
            List<float[]> embeddings = embedding.embedAll(slice);
            if (embeddings.size() != slice.size()) {
                throw new IllegalStateException("向量条数与片段条数不一致：期望 " + slice.size()
                        + "，实际 " + embeddings.size());
            }
            for (int i = 0; i < slice.size(); i++) {
                vectors.add(new ChunkVector(document.id(), document.userId(), document.fileName(),
                        start + i, slice.get(i), embeddings.get(i)));
            }
        }
        return vectors;
    }

    /** 回滚：两步都要尽力，任何一步失败只记日志。 */
    private void rollback(Document document) {
        try {
            chunkStore.deleteByDocument(document.id());
        } catch (RuntimeException e) {
            log.warn("入库失败后清理片段失败，需手工删除 chunk:{}:* 与 chunkdoc:{}", document.id(), document.id(), e);
        }
        try {
            documents.delete(document.id());
        } catch (RuntimeException e) {
            log.warn("入库失败后清理文档元数据失败，需手工删除 doc:{}", document.id(), e);
        }
    }

    /**
     * 文件名必须在进解析器之前拿到：解析器按扩展名选实现，没有名字就没法判断格式。
     *
     * <p>空文件在这里也一并拦掉：让它进解析器只会得到「解析失败（文件可能已损坏）」这种
     * 误导性的文案。
     */
    private static String fileNameOf(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new AgentException(ErrorCode.DOC_PARSE_FAILED, "文件是空的");
        }
        String name = file.getOriginalFilename();
        if (name == null || name.isBlank()) {
            throw new AgentException(ErrorCode.DOC_PARSE_FAILED, "文件名不能为空");
        }
        return name.trim();
    }

    private static String requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " 不能为空");
        }
        return value.trim();
    }
}
