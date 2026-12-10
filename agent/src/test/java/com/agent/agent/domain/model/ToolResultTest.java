package com.agent.agent.domain.model;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 守卫 {@link ToolResult} 的两种结果语义：成功、工具报告的错误。 */
class ToolResultTest {

    @Test
    void okMarksSuccess() {
        ToolResult result = ToolResult.ok("文件内容");

        assertThat(result.content()).isEqualTo("文件内容");
        assertThat(result.isError()).isFalse();
    }

    @Test
    void errorMarksFailureWithMessage() {
        ToolResult result = ToolResult.error("文件不存在：/tmp/a.txt");

        assertThat(result.content()).contains("文件不存在");
        assertThat(result.isError()).isTrue();
    }

    @Test
    void allowsEmptyContentButNotNull() {
        // 工具执行成功但没有输出，是合法状态；null 则说明实现漏了返回值
        assertThat(ToolResult.ok("").content()).isEmpty();
        assertThatThrownBy(() -> new ToolResult(null, false))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("content");
    }
}
