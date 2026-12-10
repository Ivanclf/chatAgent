package com.agent.agent.application.rag;

import com.agent.agent.common.exception.AgentException;
import com.agent.agent.common.exception.ErrorCode;
import com.agent.agent.config.properties.RagProperties;
import com.agent.agent.domain.knowledge.ChunkStore;
import com.agent.agent.domain.knowledge.RetrievedChunk;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 守卫检索用例：查询向量化、按用户 + topK 召回、空问题短路，以及错误原样上抛
 * （降级由 {@code ChatService} 决定，这里不吞异常）。
 */
@ExtendWith(MockitoExtension.class)
class RetrievalServiceTest {

    private static final String USER_ID = "u-1";
    private static final String QUERY = "怎么重启";
    private static final float[] VECTOR = {0.1f, 0.2f, 0.3f};

    @Mock
    private EmbeddingClient embeddingClient;

    @Mock
    private ChunkStore chunkStore;

    private RagProperties properties;
    private RetrievalService service;

    @BeforeEach
    void setUp() {
        properties = new RagProperties(true, 4, 500, 80, null, 400, 16, null);
        service = new RetrievalService(Optional.of(embeddingClient), chunkStore, properties);
    }

    @Test
    void embedsTheQueryAndSearchesWithTopK() {
        when(embeddingClient.embed(QUERY)).thenReturn(VECTOR);
        List<RetrievedChunk> hits = List.of(
                new RetrievedChunk("doc-1", "guide.md", 0, "重启命令是 restart", 0.9));
        when(chunkStore.search(USER_ID, VECTOR, 4)).thenReturn(hits);

        assertThat(service.retrieve(USER_ID, QUERY)).isEqualTo(hits);
    }

    @Test
    void blankOrMissingQueryNeverTouchesTheStore() {
        assertThat(service.retrieve(USER_ID, "   ")).isEmpty();
        assertThat(service.retrieve(USER_ID, null)).isEmpty();
        assertThat(service.retrieve(null, QUERY)).isEmpty();

        verifyNoInteractions(embeddingClient, chunkStore);
    }

    @Test
    void disabledKnowledgeBaseReturnsEmptyWithoutCallingAnything() {
        RetrievalService closed = new RetrievalService(Optional.empty(), chunkStore,
                new RagProperties(false, null, null, null, null, null, null, null));

        assertThat(closed.enabled()).isFalse();
        assertThat(closed.retrieve(USER_ID, QUERY)).isEmpty();
        verifyNoInteractions(embeddingClient, chunkStore);
    }

    @Test
    void queryIsTruncatedToTheEmbeddingInputLimit() {
        when(embeddingClient.embed(anyString())).thenReturn(VECTOR);
        when(chunkStore.search(anyString(), any(float[].class), anyInt())).thenReturn(List.of());

        service.retrieve(USER_ID, "问".repeat(5000));

        ArgumentCaptor<String> query = ArgumentCaptor.forClass(String.class);
        verify(embeddingClient).embed(query.capture());
        // 5000 字的粘贴内容不能整段丢给向量模型：取前 2000 字足够表达问题
        assertThat(query.getValue()).hasSize(2000);
    }

    @Test
    void storageFailureIsPropagatedToTheCaller() {
        when(embeddingClient.embed(QUERY)).thenReturn(VECTOR);
        AgentException unavailable = new AgentException(ErrorCode.RAG_UNAVAILABLE);
        when(chunkStore.search(anyString(), any(float[].class), anyInt())).thenThrow(unavailable);

        assertThatThrownBy(() -> service.retrieve(USER_ID, QUERY)).isSameAs(unavailable);
        verify(chunkStore, never()).deleteByDocument(anyString());
    }

    @Test
    void embeddingFailureIsPropagated() {
        when(embeddingClient.embed(QUERY)).thenThrow(new AgentException(ErrorCode.LLM_TIMEOUT));

        assertThatThrownBy(() -> service.retrieve(USER_ID, QUERY))
                .isInstanceOfSatisfying(AgentException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.LLM_TIMEOUT));
        verifyNoInteractions(chunkStore);
    }

    @Test
    void whitespaceAroundTheQueryIsStripped() {
        when(embeddingClient.embed("怎么重启")).thenReturn(VECTOR);
        when(chunkStore.search(anyString(), any(float[].class), anyInt())).thenReturn(List.of());

        service.retrieve(USER_ID, "  怎么重启  ");

        verify(embeddingClient).embed("怎么重启");
    }
}
