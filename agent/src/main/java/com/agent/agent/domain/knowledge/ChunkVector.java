package com.agent.agent.domain.knowledge;

/**
 * 待入库的一个片段：正文 + 已算好的向量 + 归属信息。
 *
 * <p>为什么把向量和正文放一起：向量库是「一个 Hash 一条片段」，写的时候必须一次写全，
 * 分两次传（先正文、再向量）就会在中途失败时留下一条没有向量的残片。
 *
 * <p>{@code userId} 冗余在每条片段上（而不是只挂在文档上）：
 * 检索时必须按用户过滤，多存一份才能让索引自己完成隔离，不用回表查文档归属。
 *
 * @param docId      所属文档 id
 * @param userId     归属用户；检索时的过滤条件
 * @param fileName   原始文件名，直接存进索引，召回后不用再查文档
 * @param chunkIndex 片段序号
 * @param content    片段正文
 * @param embedding  向量；长度必须等于索引维度
 */
public record ChunkVector(String docId, String userId, String fileName,
                          int chunkIndex, String content, float[] embedding) {

    public ChunkVector {
        if (docId == null || docId.isBlank()) {
            throw new IllegalArgumentException("docId 不能为空");
        }
        if (userId == null || userId.isBlank()) {
            throw new IllegalArgumentException("userId 不能为空");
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
        if (embedding == null || embedding.length == 0) {
            throw new IllegalArgumentException("embedding 不能为空");
        }
        for (float value : embedding) {
            if (!Float.isFinite(value)) {
                throw new IllegalArgumentException("embedding 含非法值（NaN / Infinity）");
            }
        }
        // 数组是可变对象：调用方之后改它不该影响已经「入库」的数据
        embedding = embedding.clone();
    }

    /** 返回副本：record 的浅拷贝会把这个数组直接漏出去。 */
    @Override
    public float[] embedding() {
        return embedding.clone();
    }
}
