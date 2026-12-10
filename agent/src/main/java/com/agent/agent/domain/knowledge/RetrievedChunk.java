package com.agent.agent.domain.knowledge;

/**
 * 一次检索命中的文档片段。
 *
 * <p>与 {@code Citation} 的区别：这里带着<b>完整片段正文</b>，是拼提示词用的；
 * {@code Citation} 是要推给客户端的展示信息（正文会被截成短摘要）。
 * 两者不合成一个类型：模型需要原文，界面只需要一行摘要，混用就会在某一侧丢信息。
 *
 * @param docId      所属文档 id
 * @param fileName   原始文件名，用于提示词与引用展示
 * @param chunkIndex 片段在文档里的序号（从 0 开始），便于回溯
 * @param content    片段正文（未截断）
 * @param score      相似度，越大越相关；COSINE 距离换算成 {@code 1 - distance}
 */
public record RetrievedChunk(String docId, String fileName, int chunkIndex, String content, double score) {

    public RetrievedChunk {
        if (docId == null || docId.isBlank()) {
            throw new IllegalArgumentException("docId 不能为空");
        }
        if (fileName == null || fileName.isBlank()) {
            throw new IllegalArgumentException("fileName 不能为空");
        }
        if (chunkIndex < 0) {
            throw new IllegalArgumentException("chunkIndex 不能为负数，实际为：" + chunkIndex);
        }
        if (content == null || content.isBlank()) {
            throw new IllegalArgumentException("content 不能为空白");
        }
        if (!Double.isFinite(score)) {
            throw new IllegalArgumentException("score 必须是有限数，实际为：" + score);
        }
    }
}
