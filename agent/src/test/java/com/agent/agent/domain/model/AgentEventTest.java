package com.agent.agent.domain.model;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 守卫 {@link AgentEvent} 的封闭集合与各事件的必填字段。 */
class AgentEventTest {

    /**
     * 穷举 switch：这里不补 {@code default} 是有意的——以后新增事件类型，
     * 本方法会编译不过，迫使所有分发处同步更新。
     */
    private static String sseName(AgentEvent event) {
        return switch (event) {
            case AgentEvent.Reasoning ignored -> "reasoning";
            case AgentEvent.Content ignored -> "content";
            case AgentEvent.ToolCallRequested ignored -> "tool_call";
            case AgentEvent.ToolCallFinished ignored -> "tool_result";
            case AgentEvent.Citation ignored -> "citation";
            case AgentEvent.Done ignored -> "done";
            case AgentEvent.Failed ignored -> "error";
        };
    }

    @Test
    void everyEventMapsToOneSseName() {
        ToolCall call = new ToolCall("call-1", "read_file", Map.of());
        List<AgentEvent> events = List.of(
                new AgentEvent.Reasoning("想一下"),
                new AgentEvent.Content("答案"),
                new AgentEvent.ToolCallRequested(call),
                new AgentEvent.ToolCallFinished("call-1", ToolResult.ok("内容")),
                new AgentEvent.Citation("doc-1", "片段", 0.87),
                new AgentEvent.Done("stop"),
                new AgentEvent.Failed("LLM_UPSTREAM_ERROR", "上游超时"));

        assertThat(events).extracting(AgentEventTest::sseName)
                .containsExactly("reasoning", "content", "tool_call", "tool_result",
                        "citation", "done", "error");
    }

    @Test
    void doneAndFailedCarryFinishReasonOrCode() {
        assertThat(new AgentEvent.Done("length").finishReason()).isEqualTo("length");
        AgentEvent.Failed failed = new AgentEvent.Failed("DOC_FORMAT_UNSUPPORTED", "不支持的格式");
        assertThat(failed.code()).isEqualTo("DOC_FORMAT_UNSUPPORTED");
        assertThat(failed.message()).contains("不支持");
    }

    @Test
    void rejectsMissingRequiredFields() {
        assertThatThrownBy(() -> new AgentEvent.Done("  "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("finishReason");
        assertThatThrownBy(() -> new AgentEvent.Failed(null, "x"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("code");
        assertThatThrownBy(() -> new AgentEvent.Content(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("delta");
        assertThatThrownBy(() -> new AgentEvent.ToolCallFinished("  ", ToolResult.ok("x")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("callId");
        assertThatThrownBy(() -> new AgentEvent.Citation(null, "片段", 0.5))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("docId");
        assertThatThrownBy(() -> new AgentEvent.Citation("doc-1", null, 0.5))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("snippet");
    }
}
