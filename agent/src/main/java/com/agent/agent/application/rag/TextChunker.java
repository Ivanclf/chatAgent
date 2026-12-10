package com.agent.agent.application.rag;

import java.util.ArrayList;
import java.util.List;

/**
 * 固定窗口切分：每 {@code chunkSize} 个字符一片，相邻片段重叠 {@code chunkOverlap} 个字符。
 *
 * <p><b>为什么不用语义切分</b>：语义切分要先调模型判段落归属，入库成本翻倍，
 * 而且本项目本期不做 rerank，切得再准也抵不过召回质量的上限（AGENT §7.4 明确本期不做）。
 * 固定窗口的好处是可预测：同样输入永远是同样的片段，测试能钉死。
 *
 * <p><b>为什么保留重叠</b>：一句话恰好跨在两个窗口边界上时，两个窗口各拿半句，
 * 单独看都不完整；重叠 80 字符保证这类句子至少在一个片段里是完整的。
 *
 * <p>按字符而不是 token 切：中文里 1 个字 ≈ 1 个字符，token 数不固定；按字符更容易解释，
 * 上限也稳定（不会因为英文缩写被 tokenizer 切成很多 token 而爆炸）。
 */
public final class TextChunker {

    private final int chunkSize;
    private final int overlap;

    /**
     * @param chunkSize 窗口字符数，必须 &gt; 0
     * @param overlap   重叠字符数，必须 ≥ 0 且小于 {@code chunkSize}
     */
    public TextChunker(int chunkSize, int overlap) {
        if (chunkSize <= 0) {
            throw new IllegalArgumentException("chunkSize 必须大于 0，实际为：" + chunkSize);
        }
        if (overlap < 0 || overlap >= chunkSize) {
            throw new IllegalArgumentException(
                    "overlap 必须在 0 ~ (chunkSize-1) 之间，实际为：" + overlap + "（chunkSize=" + chunkSize + "）");
        }
        this.chunkSize = chunkSize;
        this.overlap = overlap;
    }

    /**
     * 切分。
     *
     * <p>每个片段都会 {@code strip()}：窗口边界常落在空格或换行上，留着只会让
     * 向量化多算几个空白字符；片段内部的缩进与换行保持不变。
     *
     * @param text 已经解析好的全文；null / 空白返回空列表
     * @return 不可变列表；空文档返回空列表，不会返回含空串的列表
     */
    public List<String> split(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        int length = text.length();
        int step = chunkSize - overlap;
        List<String> chunks = new ArrayList<>(Math.max(1, length / step + 1));

        for (int start = 0; start < length; start += step) {
            int end = Math.min(start + chunkSize, length);
            String piece = text.substring(alignFrom(text, start), alignTo(text, end)).strip();
            // 全空白的窗口（原文里连续空行）不产生片段：空片段没法向量化，也没法引用
            if (!piece.isBlank()) {
                chunks.add(piece);
            }
            if (end >= length) {
                break;
            }
        }
        return List.copyOf(chunks);
    }

    /**
     * 起点落在低代理位时回退一位，把整个增补字符带进来。
     *
     * <p>宁可和前一片重叠一个字符，也不要在这一片开头放半个字符——前者只是重复，
     * 后者是坏数据。
     */
    private static int alignFrom(String text, int from) {
        if (from > 0 && from < text.length() && Character.isLowSurrogate(text.charAt(from))) {
            return from - 1;
        }
        return from;
    }

    /**
     * 终点切在高代理位之后时前进一位，把低代理位一起收下。
     *
     * <p>与 {@link #alignFrom} 同理：边界可以比窗口宽一个字符，但不能把一个字符劈成两半。
     * 增补字符（emoji、部分生僻字）在 UTF-16 里占两个 char，按 char 切就会切坏。
     */
    private static int alignTo(String text, int to) {
        if (to > 0 && to < text.length() && Character.isHighSurrogate(text.charAt(to - 1))) {
            return to + 1;
        }
        return to;
    }
}
