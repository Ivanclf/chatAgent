package com.agent.agent.domain.knowledge;

import com.agent.agent.domain.model.Document;

import java.util.List;
import java.util.Optional;

/**
 * 文档元数据端口（正文与向量在 {@link ChunkStore} 里）。
 *
 * <p>元数据单独存一份的原因：列表页要显示「上传了什么、多大、什么时候传的」，
 * 这些信息不该为了查一次列表就去向量索引里扫片段。
 */
public interface DocumentRepository {

    /** 保存（或覆盖）一条文档元数据。 */
    void save(Document document);

    /** 按 id 查；不存在时为空。 */
    Optional<Document> findById(String id);

    /**
     * 某用户的全部文档，按上传时间倒序（新的在前）。
     *
     * <p>排序在实现里做：Redis 的集合本身无序，交给调用方排会每人写一遍。
     */
    List<Document> listByUser(String userId);

    /** 删除元数据；不存在时静默返回。 */
    void delete(String id);
}
