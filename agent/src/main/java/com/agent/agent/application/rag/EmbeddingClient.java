package com.agent.agent.application.rag;

import java.util.List;

/**
 * 向量化端口：application 定义，adapter 实现（与 {@code LlmClient} 同一套做法）。
 *
 * <p>单独一个端口而不是塞进 {@code LlmClient}：向量模型与聊天模型经常不是同一家
 * （例如聊天用 DeepSeek、向量用别的厂商），把两者绑在一个接口上会逼着实现类同时支持两种协议。
 *
 * <p>返回值是 {@code float[]} 而不是 {@code List<Double>}：Redis 的 FLOAT32 向量是二进制
 * 小端浮点数组，用 double 还得再转一次，白白多一次分配。
 */
public interface EmbeddingClient {

    /** 向量维度；必须与 {@code llm.embedding-dim} 和 Redis 索引维度一致。 */
    int dimension();

    /**
     * 单条文本向量化（检索时用）。
     *
     * @param text 非空白
     * @return 长度等于 {@link #dimension()} 的向量
     */
    float[] embed(String text);

    /**
     * 批量向量化（入库时用）。
     *
     * <p>顺序必须与入参一一对应：调用方靠下标把向量和片段拼起来，乱序就会把向量写到别的片段上。
     *
     * @param texts 非空且每条非空白
     * @return 与 {@code texts} 等长的向量列表
     */
    List<float[]> embedAll(List<String> texts);
}
