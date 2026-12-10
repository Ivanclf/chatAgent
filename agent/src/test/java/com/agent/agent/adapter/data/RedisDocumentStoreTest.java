package com.agent.agent.adapter.data;

import com.agent.agent.common.exception.AgentException;
import com.agent.agent.common.exception.ErrorCode;
import com.agent.agent.domain.model.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.SetOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Instant;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 守卫 {@link RedisDocumentStore} 的键布局与读回规则：{@code doc:<id>} + {@code doc:user:<uid>}，
 * 字段坏了要报错而不是当作「文档不存在」。
 */
@ExtendWith(MockitoExtension.class)
class RedisDocumentStoreTest {

    private static final String DOC_ID = "doc-1";
    private static final String USER_ID = "u-1";
    private static final Instant CREATED_AT = Instant.parse("2026-12-10T10:00:00Z");
    private static final String DOC_KEY = "doc:" + DOC_ID;
    private static final String USER_KEY = "doc:user:" + USER_ID;

    @Mock
    private StringRedisTemplate redis;

    @Mock
    private HashOperations<String, String, String> hash;

    @Mock
    private SetOperations<String, String> sets;

    private RedisDocumentStore store;

    @BeforeEach
    void setUp() {
        lenient().when(redis.<String, String>opsForHash()).thenReturn(hash);
        lenient().when(redis.opsForSet()).thenReturn(sets);
        store = new RedisDocumentStore(redis);
    }

    private static Document document() {
        return new Document(DOC_ID, USER_ID, "guide.md", 42, CREATED_AT);
    }

    private static Map<String, String> record() {
        return Map.of(
                "id", DOC_ID,
                "userId", USER_ID,
                "fileName", "guide.md",
                "size", "42",
                "createdAt", CREATED_AT.toString());
    }

    @Test
    void saveWritesBothTheRecordAndTheUserIndex() {
        store.save(document());

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, String>> fields = ArgumentCaptor.forClass(Map.class);
        verify(hash).putAll(eq(DOC_KEY), fields.capture());
        assertThat(fields.getValue()).containsEntry("userId", USER_ID)
                .containsEntry("fileName", "guide.md")
                .containsEntry("size", "42");
        verify(sets).add(USER_KEY, DOC_ID);
    }

    @Test
    void findByIdMapsStoredFieldsBackToADocument() {
        when(hash.entries(DOC_KEY)).thenReturn(record());

        Document loaded = store.findById(DOC_ID).orElseThrow();

        assertThat(loaded).isEqualTo(document());
    }

    @Test
    void findByIdReturnsEmptyWhenTheKeyIsGone() {
        when(hash.entries(DOC_KEY)).thenReturn(Map.of());

        assertThat(store.findById(DOC_ID)).isEmpty();
    }

    @Test
    void findByIdReturnsEmptyForBlankIdWithoutHittingRedis() {
        assertThat(store.findById(null)).isEmpty();
        assertThat(store.findById(" ")).isEmpty();

        verifyNoInteractions(hash, sets);
    }

    @Test
    void findByIdRejectsIncompleteRecordsInsteadOfPretendingTheDocumentIsGone() {
        // 少字段 = 数据坏了。返回 empty 会让用户以为文件被删了，排查方向全错
        when(hash.entries(DOC_KEY)).thenReturn(Map.of("userId", USER_ID, "fileName", "guide.md"));

        assertThatThrownBy(() -> store.findById(DOC_ID))
                .isInstanceOfSatisfying(AgentException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.STORAGE_UNAVAILABLE));
    }

    @Test
    void findByIdRejectsUnparseableSizeOrTimestamp() {
        when(hash.entries(DOC_KEY)).thenReturn(Map.of(
                "userId", USER_ID, "fileName", "guide.md", "size", "not-a-number",
                "createdAt", CREATED_AT.toString()));
        assertThatThrownBy(() -> store.findById(DOC_ID))
                .isInstanceOf(AgentException.class);

        when(hash.entries(DOC_KEY)).thenReturn(Map.of(
                "userId", USER_ID, "fileName", "guide.md", "size", "42",
                "createdAt", "2026-13-45 99:99"));
        assertThatThrownBy(() -> store.findById(DOC_ID))
                .isInstanceOf(AgentException.class);
    }

    @Test
    void listByUserReturnsNewestFirstAndSkipsDanglingIds() {
        Document older = new Document("doc-old", USER_ID, "old.md", 1, CREATED_AT.minusSeconds(60));
        Document newer = new Document("doc-new", USER_ID, "new.md", 1, CREATED_AT);
        when(sets.members(USER_KEY)).thenReturn(Set.of("doc-old", "doc-new", "doc-gone"));
        when(hash.entries("doc:doc-old")).thenReturn(Map.of(
                "userId", USER_ID, "fileName", "old.md", "size", "1",
                "createdAt", older.createdAt().toString()));
        when(hash.entries("doc:doc-new")).thenReturn(Map.of(
                "userId", USER_ID, "fileName", "new.md", "size", "1",
                "createdAt", newer.createdAt().toString()));
        when(hash.entries("doc:doc-gone")).thenReturn(Map.of());

        assertThat(store.listByUser(USER_ID)).extracting(Document::id)
                .containsExactly("doc-new", "doc-old");
    }

    @Test
    void listByUserIsEmptyForUnknownUser() {
        when(sets.members(USER_KEY)).thenReturn(Set.of());

        assertThat(store.listByUser(USER_ID)).isEmpty();
        assertThat(store.listByUser("  ")).isEmpty();
    }

    @Test
    void deleteRemovesTheRecordAndTheUserIndexEntry() {
        when(hash.entries(DOC_KEY)).thenReturn(record());

        store.delete(DOC_ID);

        verify(redis).delete(DOC_KEY);
        verify(sets).remove(USER_KEY, DOC_ID);
    }

    @Test
    void deleteOfAMissingDocumentIsANoOp() {
        when(hash.entries(DOC_KEY)).thenReturn(Map.of());

        store.delete(DOC_ID);

        verify(redis).delete(DOC_KEY);
        verify(sets, never()).remove(eq(USER_KEY), eq(DOC_ID));
    }

    @Test
    void saveTranslatesRedisFailures() {
        doThrow(new DataAccessResourceFailureException("down")).when(hash).putAll(eq(DOC_KEY), anyMap());

        assertThatThrownBy(() -> store.save(document()))
                .isInstanceOfSatisfying(AgentException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.STORAGE_UNAVAILABLE));
    }

    @Test
    void saveRollsBackTheUserIndexWhenTheRecordWriteFails() {
        doThrow(new DataAccessResourceFailureException("down")).when(hash).putAll(eq(DOC_KEY), anyMap());

        assertThatThrownBy(() -> store.save(document())).isInstanceOf(AgentException.class);

        // 记录没写成，列表里就不能留下一个查不到的 id
        verify(sets).remove(USER_KEY, DOC_ID);
    }

    @Test
    void findByIdTranslatesRedisFailures() {
        when(hash.entries(DOC_KEY)).thenThrow(new DataAccessResourceFailureException("down"));

        assertThatThrownBy(() -> store.findById(DOC_ID))
                .isInstanceOfSatisfying(AgentException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.STORAGE_UNAVAILABLE));
    }
}
