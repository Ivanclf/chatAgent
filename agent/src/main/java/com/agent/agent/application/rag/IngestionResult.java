package com.agent.agent.application.rag;

import com.agent.agent.domain.model.Document;

/**
 * 一次入库的结果。
 *
 * @param document   落库的文档元数据（id 由领域生成）
 * @param chunkCount 实际写入的片段数
 */
public record IngestionResult(Document document, int chunkCount) {

    public IngestionResult {
        if (document == null) {
            throw new IllegalArgumentException("document 不能为空");
        }
        if (chunkCount < 1) {
            throw new IllegalArgumentException("chunkCount 必须 ≥ 1，实际为：" + chunkCount);
        }
    }
}
