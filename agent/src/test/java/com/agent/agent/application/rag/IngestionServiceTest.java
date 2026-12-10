package com.agent.agent.application.rag;

import com.agent.agent.adapter.parser.Parser;
import com.agent.agent.adapter.parser.ParserFactory;
import com.agent.agent.common.exception.AgentException;
import com.agent.agent.common.exception.ErrorCode;
import com.agent.agent.config.properties.RagProperties;
import com.agent.agent.domain.knowledge.ChunkStore;
import com.agent.agent.domain.knowledge.ChunkVector;
import com.agent.agent.domain.knowledge.DocumentRepository;
import com.agent.agent.domain.model.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 守卫入库用例：解析 → 切分 → 分批向量化 → 写索引，以及失败时的回滚与错误码。
 *
 * <p>解析器、向量客户端、两个存储全用替身：这里要验的是<b>编排规则</b>
 * （顺序、顺序里的补偿、上限），真实 Redis 行为由 {@code RedisVectorStoreRedisTest} 覆盖。
 */
@ExtendWith(MockitoExtension.class)
class IngestionServiceTest {

    private static final String USER_ID = "u-1";
    private static final String FILE_NAME = "guide.md";
    /** 26 个字符，按「窗口 10 / 重叠 2」正好切三片。 */
    private static final String TEXT = "abcdefghijklmnopqrstuvwx";

    @Mock
    private ParserFactory parserFactory;

    @Mock
    private Parser parser;

    @Mock
    private EmbeddingClient embeddingClient;

    @Mock
    private ChunkStore chunkStore;

    @Mock
    private DocumentRepository documents;

    private IngestionService service;

    @BeforeEach
    void setUp() {
        RagProperties properties = new RagProperties(true, 5, 500, 80, null, 400, 16, null);
        service = new IngestionService(parserFactory, new TextChunker(10, 2),
                Optional.of(embeddingClient), chunkStore, documents, properties);
    }

    private static MultipartFile file(String text) {
        return new MockMultipartFile("file", FILE_NAME, "text/markdown",
                text.getBytes(StandardCharsets.UTF_8));
    }

    private void givenParserReturns(String text) throws Exception {
        when(parserFactory.get(any(MultipartFile.class))).thenReturn(parser);
        when(parser.parse(any(MultipartFile.class))).thenReturn(text);
    }

    private void givenEmbeddingsForEachInput() {
        when(embeddingClient.embedAll(anyList())).thenAnswer(invocation -> {
            List<String> inputs = invocation.getArgument(0);
            List<float[]> vectors = new ArrayList<>(inputs.size());
            for (int i = 0; i < inputs.size(); i++) {
                vectors.add(new float[]{1.0f, 2.0f, 3.0f});
            }
            return vectors;
        });
    }

    @Test
    void ingestsParsedTextAsChunksWithMetadata() throws Exception {
        givenParserReturns(TEXT);
        givenEmbeddingsForEachInput();

        IngestionResult result = service.ingest(USER_ID, file(TEXT));

        assertThat(result.chunkCount()).isEqualTo(3);
        assertThat(result.document().userId()).isEqualTo(USER_ID);
        assertThat(result.document().fileName()).isEqualTo(FILE_NAME);
        assertThat(result.document().size()).isEqualTo(TEXT.length());

        // 元数据先落库，片段键用同一个 docId
        ArgumentCaptor<Document> documentCaptor = ArgumentCaptor.forClass(Document.class);
        verify(documents).save(documentCaptor.capture());
        String docId = documentCaptor.getValue().id();

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<ChunkVector>> chunksCaptor = ArgumentCaptor.forClass(List.class);
        verify(chunkStore).upsert(chunksCaptor.capture());
        List<ChunkVector> chunks = chunksCaptor.getValue();
        assertThat(chunks).extracting(ChunkVector::chunkIndex).containsExactly(0, 1, 2);
        assertThat(chunks).extracting(ChunkVector::content)
                .containsExactly("abcdefghij", "ijklmnopqr", "qrstuvwx");
        assertThat(chunks).allSatisfy(chunk -> {
            assertThat(chunk.docId()).isEqualTo(docId);
            assertThat(chunk.userId()).isEqualTo(USER_ID);
            assertThat(chunk.fileName()).isEqualTo(FILE_NAME);
            assertThat(chunk.embedding()).containsExactly(1.0f, 2.0f, 3.0f);
        });
    }

    @Test
    void embeddingsAreRequestedInBatches() throws Exception {
        String longText = "x".repeat(96);
        givenParserReturns(longText);
        givenEmbeddingsForEachInput();
        RagProperties smallBatch = new RagProperties(true, 5, 500, 80, null, 400, 2, null);
        IngestionService batching = new IngestionService(parserFactory, new TextChunker(10, 2),
                Optional.of(embeddingClient), chunkStore, documents, smallBatch);

        IngestionResult result = batching.ingest(USER_ID, file(longText));

        // 90 字符按窗口 10 / 重叠 2 切 11 片，每批 2 片 → 6 次调用（最后一批只有 1 片）
        assertThat(result.chunkCount()).isEqualTo(12);
        ArgumentCaptor<List<String>> batches = ArgumentCaptor.forClass(List.class);
        verify(embeddingClient, times(6)).embedAll(batches.capture());
        assertThat(batches.getAllValues()).allSatisfy(batch -> assertThat(batch).hasSizeLessThanOrEqualTo(2));
        assertThat(batches.getAllValues().stream().mapToInt(Collection::size).sum()).isEqualTo(12);
    }

    @Test
    void disabledKnowledgeBaseIsRejectedBeforeParsing() {
        RagProperties disabled = new RagProperties(false, 5, 500, 80, null, 400, 16, null);
        IngestionService closed = new IngestionService(parserFactory, new TextChunker(10, 2),
                Optional.empty(), chunkStore, documents, disabled);

        assertThat(closed.enabled()).isFalse();
        assertThatThrownBy(() -> closed.ingest(USER_ID, file(TEXT)))
                .isInstanceOfSatisfying(AgentException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.RAG_UNAVAILABLE));
        verifyNoInteractions(parserFactory, chunkStore, documents);
    }

    @Test
    void emptyFileIsRejectedWithAParseError() {
        MultipartFile empty = new MockMultipartFile("file", FILE_NAME, "text/markdown", new byte[0]);

        assertThatThrownBy(() -> service.ingest(USER_ID, empty))
                .isInstanceOfSatisfying(AgentException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.DOC_PARSE_FAILED));
        verifyNoInteractions(parserFactory, documents, chunkStore);
    }

    @Test
    void parsedButEmptyTextIsRejected() throws Exception {
        givenParserReturns("   \n\t ");

        assertThatThrownBy(() -> service.ingest(USER_ID, file("x")))
                .isInstanceOfSatisfying(AgentException.class, ex -> {
                    assertThat(ex.errorCode()).isEqualTo(ErrorCode.DOC_PARSE_FAILED);
                    assertThat(ex.getMessage()).contains("可索引");
                });
        verify(documents, never()).save(any());
    }

    @Test
    void tooManyChunksIsRejectedBeforeWritingAnything() throws Exception {
        givenParserReturns("x".repeat(200));
        RagProperties small = new RagProperties(true, 5, 500, 80, null, 3, 16, null);
        IngestionService limited = new IngestionService(parserFactory, new TextChunker(10, 2),
                Optional.of(embeddingClient), chunkStore, documents, small);

        assertThatThrownBy(() -> limited.ingest(USER_ID, file("x".repeat(200))))
                .isInstanceOfSatisfying(AgentException.class, ex -> {
                    assertThat(ex.errorCode()).isEqualTo(ErrorCode.DOC_TOO_LARGE);
                    assertThat(ex.getMessage()).contains("最多 3 段");
                });
        verify(documents, never()).save(any());
        verifyNoInteractions(chunkStore);
    }

    @Test
    void parseFailurePropagatesWithoutWritingMetadata() {
        when(parserFactory.get(any(MultipartFile.class)))
                .thenThrow(new AgentException(ErrorCode.DOC_FORMAT_UNSUPPORTED, "不支持的文件格式"));

        assertThatThrownBy(() -> service.ingest(USER_ID, file(TEXT)))
                .isInstanceOfSatisfying(AgentException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.DOC_FORMAT_UNSUPPORTED));
        verify(documents, never()).save(any());
    }

    @Test
    void metadataIsRolledBackWhenChunkWriteFails() throws Exception {
        givenParserReturns(TEXT);
        givenEmbeddingsForEachInput();
        AgentException storageDown = new AgentException(ErrorCode.STORAGE_UNAVAILABLE);
        doThrow(storageDown).when(chunkStore).upsert(anyList());

        assertThatThrownBy(() -> service.ingest(USER_ID, file(TEXT))).isSameAs(storageDown);

        ArgumentCaptor<Document> saved = ArgumentCaptor.forClass(Document.class);
        verify(documents).save(saved.capture());
        // 先清片段再清元数据：列表里不能留下「点不开的文档」
        verify(chunkStore).deleteByDocument(saved.getValue().id());
        verify(documents).delete(saved.getValue().id());
    }

    @Test
    void embeddingFailureRollsBackMetadataToo() throws Exception {
        givenParserReturns(TEXT);
        when(embeddingClient.embedAll(anyList()))
                .thenThrow(new AgentException(ErrorCode.LLM_UPSTREAM_ERROR));

        assertThatThrownBy(() -> service.ingest(USER_ID, file(TEXT)))
                .isInstanceOfSatisfying(AgentException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.LLM_UPSTREAM_ERROR));

        ArgumentCaptor<Document> saved = ArgumentCaptor.forClass(Document.class);
        verify(documents).save(saved.capture());
        verify(documents).delete(saved.getValue().id());
        verify(chunkStore).deleteByDocument(saved.getValue().id());
    }

    @Test
    void deleteRemovesChunksThenMetadata() {
        Document document = Document.create(USER_ID, FILE_NAME, 10);
        when(documents.findById(document.id())).thenReturn(Optional.of(document));

        service.delete(USER_ID, document.id());

        verify(chunkStore).deleteByDocument(document.id());
        verify(documents).delete(document.id());
    }

    @Test
    void deleteOfAnotherUsersDocumentIsNotFound() {
        Document document = Document.create("someone-else", FILE_NAME, 10);
        when(documents.findById(document.id())).thenReturn(Optional.of(document));

        assertThatThrownBy(() -> service.delete(USER_ID, document.id()))
                .isInstanceOfSatisfying(AgentException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.DOC_NOT_FOUND));
        verify(chunkStore, never()).deleteByDocument(anyString());
        verify(documents, never()).delete(anyString());
    }

    @Test
    void deleteOfMissingDocumentIsNotFound() {
        when(documents.findById("missing")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.delete(USER_ID, "missing"))
                .isInstanceOfSatisfying(AgentException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.DOC_NOT_FOUND));
        verifyNoInteractions(chunkStore);
    }
}
