package com.agent.agent.config;

import com.agent.agent.domain.model.ToolResult;
import com.agent.agent.domain.tool.Tool;
import com.agent.agent.domain.tool.ToolRegistry;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 守卫 {@link ToolConfig}：容器里的工具必须一个不落地进注册表，重名必须在启动期炸。 */
class ToolConfigTest {

    private final ToolConfig config = new ToolConfig();

    @Test
    void registersEveryToolAndSortsByName() {
        ToolRegistry registry = config.toolRegistry(List.of(tool("shell"), tool("calendar")));

        assertThat(registry.list()).extracting(Tool::name).containsExactly("calendar", "shell");
    }

    @Test
    void noToolBeansIsAnEmptyRegistry() {
        ToolRegistry registry = config.toolRegistry(List.of());

        assertThat(registry.size()).isZero();
        assertThat(registry.list()).isEmpty();
    }

    @Test
    void duplicateNamesFailAtStartup() {
        assertThatThrownBy(() -> config.toolRegistry(List.of(tool("run_command"), tool("run_command"))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("重复");
    }

    private static Tool tool(String name) {
        return new Tool() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public String description() {
                return name + " 的说明";
            }

            @Override
            public String parametersSchema() {
                return "{}";
            }

            @Override
            public ToolResult invoke(Map<String, Object> arguments) {
                return ToolResult.ok("");
            }
        };
    }
}
