package com.agent.agent.adapter.controller.dto;

import com.agent.agent.domain.model.Citation;

/**
 * 引用来源的响应形状（同步 {@code /chat} 用；流式走 SSE 的 {@code citation} 事件）。
 *
 * <p>比 SSE 事件多一个 {@code fileName}：同步接口一次返回全部引用，给文件名能让客户端
 * 直接列表展示；SSE 每帧尽量小，载荷按 AGENT §8 保持三字段。
 *
 * @param docId    文档 id
 * @param fileName 原始文件名
 * @param snippet  正文摘要
 * @param score    相似度
 */
public record CitationDto(String docId, String fileName, String snippet, double score) {

    public static CitationDto of(Citation citation) {
        return new CitationDto(citation.docId(), citation.fileName(), citation.snippet(), citation.score());
    }
}
