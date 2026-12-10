package com.agent.agent.domain.tool;

import com.agent.agent.domain.model.ToolResult;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 守卫 {@link ToolRegistry} 的三条不变量：名字合法、不重名、查不到就抛。
 *
 * <p>这些错都发生在启动期，测试的目的就是让它们在启动期炸，而不是上线后模型调错工具。
 */
class ToolRegistryTest {

    @Test
    void registersAndFindsByName() {
        ToolRegistry registry = new ToolRegistry();
        Tool tool = tool("read_file", "读取文本文件", "{}");

        registry.register(tool);

        assertThat(registry.get("read_file")).isSameAs(tool);
        assertThat(registry.contains("read_file")).isTrue();
        assertThat(registry.size()).isEqualTo(1);
    }

    @Test
    void rejectsDuplicateName() {
        ToolRegistry registry = new ToolRegistry();
        registry.register(tool("read_file", "读文件", "{}"));

        assertThatThrownBy(() -> registry.register(tool("read_file", "另一个读文件的实现", "{}")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("read_file");
    }

    @Test
    void rejectsIllegalName() {
        ToolRegistry registry = new ToolRegistry();

        // 空格、中文、超长、空串都会被上游拒绝或让模型拼错，必须在这里拦住
        assertThatThrownBy(() -> registry.register(tool("read file", "读文件", "{}")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("工具名");
        assertThatThrownBy(() -> registry.register(tool("读文件", "读文件", "{}")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("工具名");
        assertThatThrownBy(() -> registry.register(tool("a".repeat(65), "读文件", "{}")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("工具名");
        assertThatThrownBy(() -> registry.register(tool("", "读文件", "{}")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("工具名");
    }

    @Test
    void rejectsBlankDescription() {
        assertThatThrownBy(() -> new ToolRegistry().register(tool("read_file", "   ", "{}")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("description");
    }

    @Test
    void rejectsNullSchema() {
        assertThatThrownBy(() -> new ToolRegistry().register(tool("read_file", "读文件", null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("parametersSchema");
    }

    @Test
    void missingToolThrowsInsteadOfReturningNull() {
        assertThatThrownBy(() -> new ToolRegistry().get("nope"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("nope");
        assertThatThrownBy(() -> new ToolRegistry().get(null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(new ToolRegistry().contains("nope")).isFalse();
        assertThat(new ToolRegistry().contains(null)).isFalse();
    }

    @Test
    void listIsSortedByName() {
        ToolRegistry registry = new ToolRegistry();
        registry.register(tool("write_file", "写文件", "{}"));
        registry.register(tool("read_file", "读文件", "{}"));
        registry.register(tool("list_dir", "列目录", "{}"));

        assertThat(registry.list()).extracting(Tool::name)
                .containsExactly("list_dir", "read_file", "write_file");
    }

    @Test
    void listIsImmutable() {
        ToolRegistry registry = new ToolRegistry();
        registry.register(tool("read_file", "读文件", "{}"));

        assertThatThrownBy(() -> registry.list().add(tool("other", "别的", "{}")))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    /** 只为测试注册表而存在的最小工具实现。 */
    private static Tool tool(String name, String description, String schema) {
        return new Tool() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public String description() {
                return description;
            }

            @Override
            public String parametersSchema() {
                return schema;
            }

            @Override
            public ToolResult invoke(Map<String, Object> arguments) {
                return ToolResult.ok("ok:" + name);
            }
        };
    }
}
