package com.agent.agent.adapter.data;

import com.agent.agent.common.exception.AgentException;
import com.agent.agent.common.exception.ErrorCode;
import com.agent.agent.domain.user.User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Instant;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 守卫 {@link RedisUserStore} 的键布局与 SETNX 语义。
 *
 * <p>用 Mockito 替身而不是嵌入式 Redis：要验的是「发了什么命令、拿到什么结果怎么解释」，
 * 真实 Redis 上的端到端行为由 {@link RedisUserStoreRedisTest} 覆盖。
 */
@ExtendWith(MockitoExtension.class)
class RedisUserStoreTest {

    private static final String USER_ID = "u-1";
    private static final String USERNAME = "alice";
    private static final String ID_KEY = "user:" + USER_ID;
    private static final String NAME_KEY = "user:name:" + USERNAME;
    private static final Instant CREATED_AT = Instant.parse("2026-01-02T03:04:05Z");

    /** 形状合法的 BCrypt 串：{@code User} 只校验「$2 开头 + 60 字符」，这里不需要真能比对。 */
    private static final String BCRYPT = "$2a$10$" + "x".repeat(53);

    @Mock
    private StringRedisTemplate redis;

    @Mock
    private ValueOperations<String, String> values;

    @Mock
    private HashOperations<String, String, String> hash;

    @Captor
    private ArgumentCaptor<Map<String, String>> recordCaptor;

    private RedisUserStore store;

    @BeforeEach
    void setUp() {
        lenient().when(redis.opsForValue()).thenReturn(values);
        lenient().when(redis.<String, String>opsForHash()).thenReturn(hash);
        store = new RedisUserStore(redis);
    }

    private static User user() {
        return new User(USER_ID, USERNAME, BCRYPT, CREATED_AT);
    }

    private static Map<String, String> storedRecord() {
        return Map.of(
                "id", USER_ID,
                "username", USERNAME,
                "passwordHash", BCRYPT,
                "createdAt", CREATED_AT.toString());
    }

    // ---------- 建号 ----------

    @Test
    void createIfAbsentClaimsNameThenWritesRecord() {
        when(values.setIfAbsent(NAME_KEY, USER_ID)).thenReturn(true);

        assertThat(store.createIfAbsent(user())).isTrue();

        verify(hash).putAll(eq(ID_KEY), recordCaptor.capture());
        assertThat(recordCaptor.getValue()).isEqualTo(storedRecord());
    }

    @Test
    void createIfAbsentReturnsFalseAndWritesNothingWhenNameTaken() {
        // 用户名已被占用：绝不能覆盖 user:{id}，否则等于「改配置就把密码重置了」
        when(values.setIfAbsent(NAME_KEY, USER_ID)).thenReturn(false);

        assertThat(store.createIfAbsent(user())).isFalse();

        verifyNoInteractions(hash);
    }

    @Test
    void createIfAbsentTreatsNullAnswerAsTaken() {
        // setIfAbsent 理论上只回 true/false，但接口签名允许 null；宁可按「已存在」处理
        when(values.setIfAbsent(NAME_KEY, USER_ID)).thenReturn(null);

        assertThat(store.createIfAbsent(user())).isFalse();
        verifyNoInteractions(hash);
    }

    @Test
    void createIfAbsentRollsBackNameKeyWhenRecordWriteFails() {
        when(values.setIfAbsent(NAME_KEY, USER_ID)).thenReturn(true);
        doThrow(new DataAccessResourceFailureException("boom")).when(hash).putAll(eq(ID_KEY), anyMap());

        assertThatThrownBy(() -> store.createIfAbsent(user()))
                .isInstanceOfSatisfying(AgentException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.STORAGE_UNAVAILABLE));

        // 名字占位必须释放，否则这个用户名永远「已存在但登录不了」
        verify(redis).delete(NAME_KEY);
    }

    @Test
    void createIfAbsentTranslatesRedisFailure() {
        DataAccessResourceFailureException cause = new DataAccessResourceFailureException("down");
        when(values.setIfAbsent(NAME_KEY, USER_ID)).thenThrow(cause);

        assertThatThrownBy(() -> store.createIfAbsent(user()))
                .isInstanceOfSatisfying(AgentException.class, ex -> {
                    assertThat(ex.errorCode()).isEqualTo(ErrorCode.STORAGE_UNAVAILABLE);
                    assertThat(ex.getCause()).isSameAs(cause);
                });
        verifyNoInteractions(hash);
    }

    @Test
    void createIfAbsentRejectsNullUser() {
        assertThatThrownBy(() -> store.createIfAbsent(null)).isInstanceOf(NullPointerException.class);
    }

    // ---------- 按 id 查 ----------

    @Test
    void findByIdMapsStoredFieldsBackToUser() {
        when(hash.entries(ID_KEY)).thenReturn(storedRecord());

        User loaded = store.findById(USER_ID).orElseThrow();

        assertThat(loaded.username()).isEqualTo(USERNAME);
        assertThat(loaded.passwordHash()).isEqualTo(BCRYPT);
        assertThat(loaded.createdAt()).isEqualTo(CREATED_AT);
    }

    @Test
    void findByIdReturnsEmptyWhenRecordMissing() {
        when(hash.entries(ID_KEY)).thenReturn(Map.of());

        assertThat(store.findById(USER_ID)).isEmpty();
    }

    @Test
    void findByIdReturnsEmptyForBlankIdWithoutHittingRedis() {
        assertThat(store.findById(null)).isEmpty();
        assertThat(store.findById("  ")).isEmpty();

        verifyNoInteractions(values, hash);
    }

    @Test
    void findByIdRejectsIncompleteRecordInsteadOfPretendingUserMissing() {
        // 少字段意味着「账号在、但永远登录不了」。静默返回 empty 会让排查从
        // 「Redis 里数据坏了」变成「这账号是不是被删了？」
        Map<String, String> broken = Map.of("username", USERNAME, "createdAt", CREATED_AT.toString());
        when(hash.entries(ID_KEY)).thenReturn(broken);

        assertThatThrownBy(() -> store.findById(USER_ID))
                .isInstanceOfSatisfying(AgentException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.STORAGE_UNAVAILABLE));
    }

    @Test
    void findByIdRejectsUnparseableCreatedAt() {
        Map<String, String> broken = Map.of(
                "username", USERNAME,
                "passwordHash", BCRYPT,
                "createdAt", "2026-13-45 99:99");
        when(hash.entries(ID_KEY)).thenReturn(broken);

        assertThatThrownBy(() -> store.findById(USER_ID))
                .isInstanceOfSatisfying(AgentException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.STORAGE_UNAVAILABLE));
    }

    @Test
    void findByIdRejectsPlaintextPasswordInStore() {
        Map<String, String> broken = Map.of(
                "username", USERNAME,
                "passwordHash", "plaintext-in-redis",
                "createdAt", CREATED_AT.toString());
        when(hash.entries(ID_KEY)).thenReturn(broken);

        assertThatThrownBy(() -> store.findById(USER_ID))
                .isInstanceOfSatisfying(AgentException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.STORAGE_UNAVAILABLE));
    }

    @Test
    void findByIdTranslatesRedisFailure() {
        when(hash.entries(ID_KEY)).thenThrow(new DataAccessResourceFailureException("down"));

        assertThatThrownBy(() -> store.findById(USER_ID))
                .isInstanceOfSatisfying(AgentException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.STORAGE_UNAVAILABLE));
    }

    // ---------- 按用户名查 ----------

    @Test
    void findByUsernameFollowsIndexThenLoadsUser() {
        when(values.get(NAME_KEY)).thenReturn(USER_ID);
        when(hash.entries(ID_KEY)).thenReturn(storedRecord());

        assertThat(store.findByUsername(USERNAME).orElseThrow().id()).isEqualTo(USER_ID);
    }

    @Test
    void findByUsernameTrimsBeforeBuildingKey() {
        when(values.get(NAME_KEY)).thenReturn(USER_ID);
        when(hash.entries(ID_KEY)).thenReturn(storedRecord());

        assertThat(store.findByUsername("  " + USERNAME + " ")).isPresent();
    }

    @Test
    void findByUsernameReturnsEmptyWhenIndexMissing() {
        when(values.get(NAME_KEY)).thenReturn(null);

        assertThat(store.findByUsername(USERNAME)).isEmpty();
        verifyNoInteractions(hash);
    }

    @Test
    void findByUsernameReturnsEmptyForBlankUsernameWithoutHittingRedis() {
        assertThat(store.findByUsername(" ")).isEmpty();

        verifyNoInteractions(values, hash);
    }

    @Test
    void findByUsernameReturnsEmptyWhenIndexDangles() {
        // 索引在、记录没了：登录表现为「用户不存在」，但日志里必须留下线索
        when(values.get(NAME_KEY)).thenReturn(USER_ID);
        when(hash.entries(ID_KEY)).thenReturn(Map.of());

        assertThat(store.findByUsername(USERNAME)).isEmpty();
    }
}
