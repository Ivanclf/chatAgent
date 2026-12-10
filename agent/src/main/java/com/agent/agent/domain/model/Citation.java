package com.agent.agent.domain.model;

import com.agent.agent.domain.knowledge.RetrievedChunk;

/**
 * 回答里引用的文档来源（展示用）。
 *
 * <p>与 {@link AgentEvent.Citation} 是两种东西：本类是<b>领域里的引用</b>
 * （带文件名、正文摘要，同步接口与流式接口共用）；{@link AgentEvent.Citation} 是
 * <b>SSE 事件</b>，载荷按 AGENT §8 只有 {@code docId / snippet / score}。
 * 分开是为了让 SSE 契约不被领域字段牵着走。
 *
 * @param docId    文档 id
 * @param fileName 原始文件名
 * @param snippet  正文摘要（压平空白、截断到 {@value #MAX_SNIPPET_CHARS} 字符）
 * @param score    相似度，越大越相关
 */
public record Citation(String docId, String fileName, String snippet, double score) {

    /** 摘要上限：客户端只用来展示「出自哪一段」，不需要整段正文。 */
    public static final int MAX_SNIPPET_CHARS = 120;

    /** 省略号也算一个字符，截断后总长不会明显超出上限。 */
    private static final String ELLIPSIS = "…";

    public Citation {
        if (docId == null || docId.isBlank()) {
            throw new IllegalArgumentException("docId 不能为空");
        }
        if (fileName == null || fileName.isBlank()) {
            throw new IllegalArgumentException("fileName 不能为空");
        }
        if (snippet == null || snippet.isBlank()) {
            throw new IllegalArgumentException("snippet 不能为空白");
        }
        if (!Double.isFinite(score)) {
            throw new IllegalArgumentException("score 必须是有限数，实际为：" + score);
        }
    }

    /**
     * 由命中片段生成引用：压平换行/制表符后截断，避免 SSE 里出现多行载荷。
     *
     * <p>相似度下限截到 0：COSINE 的 {@code 1 - distance} 可能为负（方向相反），
     * 但「负相关」不该以引用形式展示给用户。
     */
    public static Citation from(RetrievedChunk chunk) {
        if (chunk == null) {
            throw new IllegalArgumentException("chunk 不能为空");
        }
        return new Citation(chunk.docId(), chunk.fileName(),
                snippetOf(chunk.content()), Math.max(0.0, chunk.score()));
    }

    /** 转成 SSE 事件（snippet 已截断，score 已归一到非负）。 */
    public AgentEvent.Citation toEvent() {
        return new AgentEvent.Citation(docId, snippet, Math.max(0.0, score));
    }

    private static String snippetOf(String content) {
        // \s 覆盖换行、制表符与中英文全角空格之外的常见空白；SSE 按行解析，载荷里不能有换行
        String flat = content.strip().replaceAll("\\s+", " ");
        if (flat.length() <= MAX_SNIPPET_CHARS) {
            return flat;
        }
        int end = MAX_SNIPPET_CHARS - ELLIPSIS.length();
        // 不要把一个代理对（emoji 等）切成两半，否则截出来的字符串是坏的
        if (end > 0 && Character.isHighSurrogate(flat.charAt(end - 1))) {
            end--;
        }
        return flat.substring(0, end) + ELLIPSIS;
    }
}
