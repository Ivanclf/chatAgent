package com.agent.agent.domain.model;

import com.agent.agent.domain.knowledge.RetrievedChunk;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 守卫引用摘要的生成规则：压平空白、截断、负分归零，以及不切断代理对。 */
class CitationTest {

    private static RetrievedChunk chunk(String content, double score) {
        return new RetrievedChunk("doc-1", "guide.md", 0, content, score);
    }

    @Test
    void shortContentIsKeptAsIs() {
        Citation citation = Citation.from(chunk("重启命令是 restart", 0.83));

        assertThat(citation.docId()).isEqualTo("doc-1");
        assertThat(citation.fileName()).isEqualTo("guide.md");
        assertThat(citation.snippet()).isEqualTo("重启命令是 restart");
        assertThat(citation.score()).isEqualTo(0.83);
    }

    @Test
    void longContentIsTruncatedWithEllipsis() {
        Citation citation = Citation.from(chunk("字".repeat(500), 0.5));

        assertThat(citation.snippet()).hasSize(Citation.MAX_SNIPPET_CHARS);
        assertThat(citation.snippet()).endsWith("…");
    }

    @Test
    void newlinesAndTabsAreFlattened() {
        // SSE 按行解析，片段里的换行会把一帧拆成两帧
        Citation citation = Citation.from(chunk("第一行\n第二行\t第三行", 0.5));

        assertThat(citation.snippet()).isEqualTo("第一行 第二行 第三行");
    }

    @Test
    void truncationNeverSplitsASurrogatePair() {
        // 第 119 个 char 是高代理位：直接 substring 会留下半个 emoji
        String content = "a".repeat(118) + "😀" + "b".repeat(10);

        Citation citation = Citation.from(chunk(content, 0.5));

        String snippet = citation.snippet();
        assertThat(Character.isHighSurrogate(snippet.charAt(snippet.length() - 2))).isFalse();
        assertThat(snippet).endsWith("…");
        assertThat(snippet).doesNotContain("😀");
    }

    @Test
    void negativeSimilarityIsClampedForDisplay() {
        // COSINE 的 1 - distance 可以是负数（方向相反），但「负相关」不该作为引用展示
        Citation citation = Citation.from(chunk("内容", -0.4));

        assertThat(citation.score()).isZero();
    }

    @Test
    void toEventDropsFieldsTheSseContractDoesNotHave() {
        AgentEvent.Citation event = Citation.from(chunk("内容", 0.7)).toEvent();

        assertThat(event.docId()).isEqualTo("doc-1");
        assertThat(event.snippet()).isEqualTo("内容");
        assertThat(event.score()).isEqualTo(0.7);
    }

    @Test
    void rejectsIncompleteCitations() {
        RetrievedChunk valid = chunk("内容", 0.5);

        assertThatThrownBy(() -> new Citation("", "f.md", "s", 0.5))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Citation("doc", " ", "s", 0.5))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Citation("doc", "f.md", "", 0.5))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Citation("doc", "f.md", "s", Double.NaN))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Citation.from(null)).isInstanceOf(IllegalArgumentException.class);
        assertThat(Citation.from(valid).docId()).isEqualTo("doc-1");
    }
}
