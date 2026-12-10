package com.agent.agent.domain.model;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 守卫 {@link Message} 的角色-字段配套关系：这些错本该在上游 400 之前就炸。
 */
class MessageTest {

    private static final ToolCall CALL = new ToolCall("call-1", "read_file", Map.of("path", "/tmp/a.txt"));

    @Test
    void userMessageHasOnlyRoleAndContent() {
        Message message = Message.user("你好");

        assertThat(message.role()).isEqualTo(Message.Role.USER);
        assertThat(message.content()).isEqualTo("你好");
        assertThat(message.reasoning()).isNull();
        assertThat(message.toolCalls()).isEmpty();
        assertThat(message.toolCallId()).isNull();
        assertThat(message.hasToolCalls()).isFalse();
    }

    @Test
    void blankReasoningIsNormalizedToNull() {
        // 「没有思考过程」只有一种表示：null。空串会和「模型吐了空白思考」混淆
        assertThat(Message.assistant("答案", "   ").reasoning()).isNull();
        assertThat(Message.assistant("答案", null).reasoning()).isNull();
        assertThat(Message.assistant("答案", "先算再答").reasoning()).isEqualTo("先算再答");
    }

    @Test
    void assistantMayCallToolsWithEmptyContent() {
        Message message = Message.assistantCallingTools(List.of(CALL), "需要读文件");

        assertThat(message.role()).isEqualTo(Message.Role.ASSISTANT);
        assertThat(message.content()).isEmpty();
        assertThat(message.hasToolCalls()).isTrue();
        assertThat(message.toolCalls()).containsExactly(CALL);
    }

    @Test
    void toolMessageCarriesCallIdAndAllowsEmptyOutput() {
        Message message = Message.tool("call-1", "");

        assertThat(message.role()).isEqualTo(Message.Role.TOOL);
        assertThat(message.toolCallId()).isEqualTo("call-1");
        assertThat(message.content()).isEmpty();
    }

    @Test
    void rejectsBlankUserContent() {
        assertThatThrownBy(() -> Message.user("   "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("content");
    }

    @Test
    void rejectsToolMessageWithoutCallId() {
        assertThatThrownBy(() -> Message.tool(null, "结果"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("toolCallId");
    }

    @Test
    void rejectsCallIdOnNonToolRole() {
        assertThatThrownBy(() -> new Message(Message.Role.USER, "你好", null, List.of(), "call-1"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("toolCallId");
    }

    @Test
    void rejectsToolCallsOnNonAssistantRole() {
        assertThatThrownBy(() -> new Message(Message.Role.USER, "你好", null, List.of(CALL), null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("toolCalls");
    }

    @Test
    void rejectsAssistantMessageWithNothing() {
        assertThatThrownBy(() -> Message.assistantCallingTools(List.of(), null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("空回复");
    }

    @Test
    void toolCallsAreImmutable() {
        Message message = Message.assistantCallingTools(new ArrayList<>(List.of(CALL)), null);

        assertThatThrownBy(() -> message.toolCalls().add(CALL))
                .isInstanceOf(UnsupportedOperationException.class);
    }
}
