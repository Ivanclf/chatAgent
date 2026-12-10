package com.agent.agent.domain.model;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * 知识库文档的元数据（正文与向量不在这里：正文已切分进向量库，见 AGENT.md §7.4）。
 *
 * @param id        UUID，删除与分块归属都用它
 * @param userId    归属用户，必填
 * @param fileName  原始文件名（含扩展名），仅用于展示与判断格式
 * @param size      原始文件字节数，≥ 0
 * @param createdAt 入库时间
 */
public record Document(String id, String userId, String fileName, long size, Instant createdAt) {

    public Document {
        id = requireText(id, "id");
        userId = requireText(userId, "userId");
        fileName = requireText(fileName, "fileName");
        if (size < 0) {
            throw new IllegalArgumentException("size 不能为负数，实际为：" + size);
        }
        createdAt = Objects.requireNonNull(createdAt, "createdAt 不能为空");
    }

    /**
     * 新建文档元数据：{@code id} 与 {@code createdAt} 由领域生成，与 {@code User.create} 同一套做法。
     *
     * @param userId   归属用户
     * @param fileName 原始文件名
     * @param size     字节数
     */
    public static Document create(String userId, String fileName, long size) {
        return new Document(UUID.randomUUID().toString(), userId, fileName, size, Instant.now());
    }

    private static String requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " 不能为空");
        }
        return value.trim();
    }
}
