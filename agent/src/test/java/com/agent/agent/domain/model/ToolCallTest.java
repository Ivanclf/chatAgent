package com.agent.agent.domain.model;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 守卫 {@link ToolCall} 的校验与参数不可变性。 */
class ToolCallTest {

    @Test
    void keepsIdNameAndArguments() {
        ToolCall call = new ToolCall("call-1", "read_file", Map.of("path", "/tmp/a.txt"));

        assertThat(call.id()).isEqualTo("call-1");
        assertThat(call.name()).isEqualTo("read_file");
        assertThat(call.arguments()).containsEntry("path", "/tmp/a.txt");
    }

    @Test
    void argumentsAllowNullValuesAndKeepOrder() {
        // JSON 里 null 是合法参数值；键顺序影响回放时的提示词稳定
        Map<String, Object> raw = new LinkedHashMap<>();
        raw.put("b", 1);
        raw.put("a", null);

        ToolCall call = new ToolCall("call-1", "t", raw);

        assertThat(call.arguments().keySet()).containsExactly("b", "a");
        assertThat(call.arguments()).containsEntry("a", null);
    }

    @Test
    void argumentsAreSnapshotAndImmutable() {
        Map<String, Object> raw = new LinkedHashMap<>();
        raw.put("path", "/tmp/a.txt");
        ToolCall call = new ToolCall("call-1", "read_file", raw);

        raw.put("path", "/etc/passwd");

        assertThat(call.arguments()).containsEntry("path", "/tmp/a.txt");
        assertThatThrownBy(() -> call.arguments().put("x", 1))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void rejectsBlankIdOrName() {
        assertThatThrownBy(() -> new ToolCall("  ", "read_file", Map.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("id");
        assertThatThrownBy(() -> new ToolCall("call-1", "", Map.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("name");
    }

    @Test
    void rejectsNullArguments() {
        assertThatThrownBy(() -> new ToolCall("call-1", "read_file", null))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("arguments");
    }
}
