package com.agent.agent.adapter.controller;

import com.agent.agent.common.exception.GlobalExceptionHandler;
import com.agent.agent.domain.model.ToolResult;
import com.agent.agent.domain.tool.Tool;
import com.agent.agent.domain.tool.ToolRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

import java.util.Map;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 守卫 {@code GET /api/v1/tools} 的线上形状：schema 必须是<b>对象</b>，不是被转义的字符串。
 *
 * <p>standalone MockMvc：鉴权由 {@code AuthConfig} 统一拦 {@code /**}，不在这里重复测。
 */
class ToolControllerMvcTest {

    private static final String SCHEMA = """
            {"type":"object",
             "properties":{"command":{"type":"string"}},
             "required":["command"]}
            """;

    private ToolRegistry registry;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        registry = new ToolRegistry();
        mockMvc = MockMvcBuilders.standaloneSetup(new ToolController(registry, JsonMapper.builder().build()))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void listsRegisteredToolsWithParsedSchema() throws Exception {
        registry.register(tool("run_command", SCHEMA));

        mockMvc.perform(get("/api/v1/tools"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].name").value("run_command"))
                .andExpect(jsonPath("$[0].description").value("run_command 的说明"))
                .andExpect(jsonPath("$[0].source").value("local"))
                // schema 原文是字符串，接口必须把它还原成对象，客户端才不用二次解析
                .andExpect(jsonPath("$[0].parameters.type").value("object"))
                .andExpect(jsonPath("$[0].parameters.required[0]").value("command"))
                .andExpect(jsonPath("$[0].parameters.properties.command.type").value("string"));
    }

    @Test
    void exposesMcpToolSource() throws Exception {
        registry.register(tool("read_file", SCHEMA, "mcp:filesystem"));

        mockMvc.perform(get("/api/v1/tools"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].name").value("read_file"))
                .andExpect(jsonPath("$[0].source").value("mcp:filesystem"));
    }

    @Test
    void emptyRegistryReturnsEmptyArray() throws Exception {
        mockMvc.perform(get("/api/v1/tools"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isArray())
                .andExpect(jsonPath("$").isEmpty());
    }

    @Test
    void invalidSchemaIsAServerErrorNotSilentlyEmpty() throws Exception {
        registry.register(tool("broken", "not-json"));

        mockMvc.perform(get("/api/v1/tools"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"));
    }

    private static Tool tool(String name, String schema) {
        return tool(name, schema, "local");
    }

    private static Tool tool(String name, String schema, String source) {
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
                return schema;
            }

            @Override
            public String source() {
                return source;
            }

            @Override
            public ToolResult invoke(Map<String, Object> arguments) {
                return ToolResult.ok("");
            }
        };
    }
}
