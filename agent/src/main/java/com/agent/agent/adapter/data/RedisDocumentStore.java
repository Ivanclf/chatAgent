package com.agent.agent.adapter.data;

import com.agent.agent.common.exception.AgentException;
import com.agent.agent.common.exception.ErrorCode;
import com.agent.agent.domain.knowledge.DocumentRepository;
import com.agent.agent.domain.model.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.SetOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Repository;

import java.time.DateTimeException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * 文档元数据的 Redis 实现：{@code doc:<id>} 存字段，{@code doc:user:<userId>} 存该用户的文档 id 集合。
 *
 * <p>为什么要有「用户 → 文档」这个集合：列表页按用户查，没有它就只能 {@code SCAN doc:*}
 * 再逐条过滤归属，文档一多就把 Redis 扫穿。
 *
 * <p>为什么列表用 N 次 {@code HGETALL} 而不是 pipeline：文档量是「一个人上传过几份」的量级，
 * 十几次往返可以接受；为它引入 pipeline 只会多一层难测的代码。
 */
@Repository
public class RedisDocumentStore implements DocumentRepository {

    private static final Logger log = LoggerFactory.getLogger(RedisDocumentStore.class);

    static final String DOC_KEY_PREFIX = "doc:";
    static final String USER_DOCS_KEY_PREFIX = "doc:user:";

    static final String FIELD_ID = "id";
    static final String FIELD_USER_ID = "userId";
    static final String FIELD_FILE_NAME = "fileName";
    static final String FIELD_SIZE = "size";
    static final String FIELD_CREATED_AT = "createdAt";

    private final StringRedisTemplate redis;

    public RedisDocumentStore(StringRedisTemplate redis) {
        this.redis = Objects.requireNonNull(redis, "StringRedisTemplate 不能为空");
    }

    @Override
    public void save(Document document) {
        Objects.requireNonNull(document, "document 不能为空");
        String userKey = userDocsKey(document.userId());
        // 先登记到「用户 → 文档」集合再写记录：反过来的话，记录写成功、集合写失败时
        // 文档会永远不出现在列表里（查得到但列不出来），比残留一个查不到的 id 更难发现。
        try {
            sets().add(userKey, document.id());
        } catch (DataAccessException e) {
            throw storageUnavailable("登记用户文档索引失败（id=" + document.id() + "）", e);
        }
        try {
            hash().putAll(docKey(document.id()), toRecord(document));
        } catch (DataAccessException e) {
            releaseUserIndex(userKey, document.id());
            throw storageUnavailable("写入文档元数据失败（id=" + document.id() + "）", e);
        }
    }

    @Override
    public Optional<Document> findById(String id) {
        if (id == null || id.isBlank()) {
            return Optional.empty();
        }
        Map<String, String> record;
        try {
            record = hash().entries(docKey(id));
        } catch (DataAccessException e) {
            throw storageUnavailable("读取文档元数据失败（id=" + id + "）", e);
        }
        if (record == null || record.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(toDocument(id, record));
    }

    @Override
    public List<Document> listByUser(String userId) {
        if (userId == null || userId.isBlank()) {
            return List.of();
        }
        Set<String> ids;
        try {
            ids = sets().members(userDocsKey(userId));
        } catch (DataAccessException e) {
            throw storageUnavailable("读取用户文档列表失败（userId=" + userId + "）", e);
        }
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        List<Document> documents = new ArrayList<>(ids.size());
        for (String id : ids) {
            // 集合里可能有已删除文档的残留 id：查不到就跳过，而不是让列表整体失败
            findById(id).ifPresent(documents::add);
        }
        documents.sort(Comparator.comparing(Document::createdAt).reversed());
        return List.copyOf(documents);
    }

    @Override
    public void delete(String id) {
        if (id == null || id.isBlank()) {
            return;
        }
        Optional<Document> existing = findById(id);
        try {
            redis.delete(docKey(id));
            existing.ifPresent(document -> sets().remove(userDocsKey(document.userId()), id));
        } catch (DataAccessException e) {
            throw storageUnavailable("删除文档元数据失败（id=" + id + "）", e);
        }
    }

    private static Map<String, String> toRecord(Document document) {
        return Map.of(
                FIELD_ID, document.id(),
                FIELD_USER_ID, document.userId(),
                FIELD_FILE_NAME, document.fileName(),
                FIELD_SIZE, Long.toString(document.size()),
                FIELD_CREATED_AT, document.createdAt().toString());
    }

    /**
     * 字段缺失 / 数字或时间坏了 = 数据被改坏或旧版本残留。
     *
     * <p>这时报 {@code STORAGE_UNAVAILABLE} 而不是返回空：静默当作「文档不存在」
     * 会让用户以为文件被删了，排查方向从「Redis 数据坏了」变成「谁删了我的文档」。
     */
    private static Document toDocument(String id, Map<String, String> record) {
        String userId = record.get(FIELD_USER_ID);
        String fileName = record.get(FIELD_FILE_NAME);
        String sizeText = record.get(FIELD_SIZE);
        String createdAtText = record.get(FIELD_CREATED_AT);
        if (isBlank(userId) || isBlank(fileName) || isBlank(sizeText) || isBlank(createdAtText)) {
            log.error("文档元数据字段不完整，id={}，实际字段={}", id, record.keySet());
            throw new AgentException(ErrorCode.STORAGE_UNAVAILABLE, "文档数据不完整，请联系运维检查 Redis");
        }
        try {
            long size = Long.parseLong(sizeText.trim());
            Instant createdAt = Instant.parse(createdAtText.trim());
            return new Document(id, userId, fileName, size, createdAt);
        } catch (IllegalArgumentException | DateTimeException e) {
            // NumberFormatException / Document 的不变量校验属于前者，DateTimeParseException 属于后者
            log.error("文档元数据不合法，id={}：{}", id, e.getMessage());
            throw new AgentException(ErrorCode.STORAGE_UNAVAILABLE, "文档数据不完整，请联系运维检查 Redis", e);
        }
    }

    private static String docKey(String id) {
        return DOC_KEY_PREFIX + id;
    }

    /** 回滚索引登记；失败只记日志，别盖住原始异常。 */
    private void releaseUserIndex(String userKey, String documentId) {
        try {
            sets().remove(userKey, documentId);
        } catch (DataAccessException e) {
            log.warn("回滚文档索引失败，需手工从 {} 移除 {}", userKey, documentId, e);
        }
    }

    private static String userDocsKey(String userId) {
        return USER_DOCS_KEY_PREFIX + userId;
    }

    private HashOperations<String, String, String> hash() {
        return redis.<String, String>opsForHash();
    }

    private SetOperations<String, String> sets() {
        return redis.opsForSet();
    }

    private static AgentException storageUnavailable(String action, DataAccessException cause) {
        log.warn("Redis 文档存储异常：{}", action, cause);
        return new AgentException(ErrorCode.STORAGE_UNAVAILABLE, null, cause);
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
