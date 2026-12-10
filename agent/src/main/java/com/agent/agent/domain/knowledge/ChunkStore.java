package com.agent.agent.domain.knowledge;

import java.util.List;

/**
 * 片段向量的存储与检索端口。
 *
 * <p>放在 domain 而不是 application：它描述的是「知识库怎么存、怎么找」这个业务能力，
 * 换 Redis 实现还是换别的向量库，用例层不该知道。
 *
 * <p><b>用户隔离由实现负责</b>：{@link #search} 必须只返回 {@code userId} 名下的片段。
 * 把过滤条件放在这一层，而不是让调用方拿全量结果再筛——后者一旦漏筛就是越权读别人的文档。
 */
public interface ChunkStore {

    /**
     * 写入（或覆盖）一批片段。
     *
     * @param chunks 非空；同一 {@code docId + chunkIndex} 会被覆盖，重复入库不会产生重复片段
     */
    void upsert(List<ChunkVector> chunks);

    /**
     * 按向量召回最相关的片段。
     *
     * @param userId      只在该用户名下检索
     * @param queryVector 查询向量，长度必须等于索引维度
     * @param topK        最多返回几条；实现按相似度降序返回
     * @return 命中片段；没有命中或索引还没建立时为空列表，**不是 null**
     */
    List<RetrievedChunk> search(String userId, float[] queryVector, int topK);

    /**
     * 删除某文档的全部片段。
     *
     * <p>文档不存在时静默返回：删除是幂等的，重复删除不该报错。
     */
    void deleteByDocument(String docId);
}
