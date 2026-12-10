package com.agent.agent.application.rag;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 守卫固定窗口切分：窗口边界、重叠、空白处理，以及「绝不把增补字符切成半个」。
 *
 * <p>这些断言都是可复现的（不调模型、不读盘），窗口算法改坏了会直接红。
 */
class TextChunkerTest {

    @Test
    void shortTextIsASingleChunk() {
        assertThat(new TextChunker(10, 2).split("hello")).containsExactly("hello");
    }

    @Test
    void splitsOnFixedWindowWhenThereIsNoOverlap() {
        assertThat(new TextChunker(10, 0).split("0123456789abcdefghij"))
                .containsExactly("0123456789", "abcdefghij");
    }

    @Test
    void adjacentChunksShareTheOverlapRegion() {
        // 窗口 6、重叠 2：第二片从第 4 个字符开始，前一片的 "45" 在它开头重现
        assertThat(new TextChunker(6, 2).split("0123456789"))
                .containsExactly("012345", "456789");
    }

    @Test
    void lastChunkIsShorterThanTheWindow() {
        assertThat(new TextChunker(6, 0).split("0123456789ab"))
                .containsExactly("012345", "6789ab");
    }

    @Test
    void whitespaceAtWindowEdgesIsTrimmed() {
        // 窗口边界落在空格上时，片段首尾的空白不保留（否则向量化会白算几个空白字符）
        assertThat(new TextChunker(6, 0).split("abc   def"))
                .containsExactly("abc", "def");
    }

    @Test
    void whitespaceOnlyWindowsAreSkipped() {
        // 窗口 3：中间那个窗口恰好全是空格，不该变成一个空片段
        List<String> chunks = new TextChunker(3, 0).split("ab" + " ".repeat(4) + "cd");

        assertThat(chunks).containsExactly("ab", "cd");
    }

    @Test
    void blankTextYieldsNoChunks() {
        assertThat(new TextChunker(10, 2).split("")).isEmpty();
        assertThat(new TextChunker(10, 2).split("   \n\t ")).isEmpty();
        assertThat(new TextChunker(10, 2).split(null)).isEmpty();
    }

    @Test
    void neverSplitsASurrogatePairAcrossChunks() {
        // 窗口 2、重叠 0：第一个窗口正好切在 emoji 的两个 UTF-16 单元之间
        String emoji = "😀";
        List<String> chunks = new TextChunker(2, 0).split("a" + emoji + "b");

        assertThat(chunks).isNotEmpty();
        for (String chunk : chunks) {
            assertThat(Character.isLowSurrogate(chunk.charAt(0)))
                    .as("片段不能以孤立的低代理位开头：%s", chunk)
                    .isFalse();
            assertThat(Character.isHighSurrogate(chunk.charAt(chunk.length() - 1)))
                    .as("片段不能以孤立的高代理位结尾：%s", chunk)
                    .isFalse();
        }
        // 字符没有被丢掉：拼起来仍能找到 emoji
        assertThat(String.join("", chunks)).contains(emoji);
    }

    @Test
    void rejectsInvalidWindowSizes() {
        assertThatThrownBy(() -> new TextChunker(0, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TextChunker(10, -1)).isInstanceOf(IllegalArgumentException.class);
        // 重叠 ≥ 窗口会让起点不前进，直接死循环，必须在构造期拦住
        assertThatThrownBy(() -> new TextChunker(10, 10)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TextChunker(10, 20)).isInstanceOf(IllegalArgumentException.class);
    }
}
