package com.agent.agent.adapter.mcp;

import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** 守卫 MCP schema → 本项目工具元数据的转换：描述兜底、schema 字段、JSON 原文。 */
class McpSchemaMapperTest {

    private final JsonMapper jsonMapper = JsonMapper.builder().build();
    private final McpSchemaMapper mapper = new McpSchemaMapper(jsonMapper);

    @Test
    void descriptionFallsBackToServerAndName() {
        McpSchema.Tool tool = McpSchema.Tool.builder()
                .name("read_file")
                .description(null)
                .inputSchema(emptySchema())
                .build();

        McpToolInfo info = mapper.toInfo(tool, "filesystem");

        assertThat(info.description()).contains("filesystem", "read_file").isNotBlank();
    }

    @Test
    void descriptionFallsBackToTitleThenOriginal() {
        McpSchema.Tool withTitle = McpSchema.Tool.builder()
                .name("list_directory")
                .title("List directory")
                .description(" ")
                .inputSchema(emptySchema())
                .build();
        McpSchema.Tool withDescription = McpSchema.Tool.builder()
                .name("read_file")
                .title("ignored title")
                .description("读文件")
                .inputSchema(emptySchema())
                .build();

        assertThat(mapper.toInfo(withTitle, "fs").description()).isEqualTo("List directory");
        assertThat(mapper.toInfo(withDescription, "fs").description()).isEqualTo("读文件");
    }

    @Test
    void schemaIsSerializedWithStableFields() throws Exception {
        McpSchema.JsonSchema schema = new McpSchema.JsonSchema(
                "object",
                Map.of("path", Map.of("type", "string")),
                List.of("path"),
                false,
                Map.of("Path", Map.of("type", "string")),
                Map.of("legacy", Map.of("type", "number")));
        McpSchema.Tool tool = McpSchema.Tool.builder()
                .name("read_file")
                .description("读文件")
                .inputSchema(schema)
                .build();

        McpToolInfo info = mapper.toInfo(tool, "fs");
        JsonNode tree = jsonMapper.readTree(info.schema());

        assertThat(tree.path("type").asString()).isEqualTo("object");
        assertThat(tree.path("properties").path("path").path("type").asString()).isEqualTo("string");
        assertThat(tree.path("required").get(0).asString()).isEqualTo("path");
        assertThat(tree.path("additionalProperties").asBoolean()).isFalse();
        assertThat(tree.path("$defs").path("Path").path("type").asString()).isEqualTo("string");
        assertThat(tree.path("definitions").path("legacy").path("type").asString()).isEqualTo("number");
        assertThat(info.schema()).startsWith("{\"type\":\"object\"");
    }

    @Test
    void emptySchemaBecomesEmptyObject() {
        assertThat(mapper.schemaJson(null)).isEqualTo("{}");

        McpSchema.JsonSchema empty = new McpSchema.JsonSchema(null, null, null, null, null, null);
        assertThat(mapper.schemaJson(empty)).isEqualTo("{\"type\":\"object\"}");
    }

    @Test
    void emptyPropertiesAndRequiredAreOmitted() {
        McpSchema.JsonSchema schema = new McpSchema.JsonSchema(
                null, Map.of(), List.of(), null, Map.of(), Map.of());

        assertThat(mapper.schemaJson(schema)).isEqualTo("{\"type\":\"object\"}");
    }

    private static McpSchema.JsonSchema emptySchema() {
        return new McpSchema.JsonSchema("object", Map.of(), List.of(), null, null, null);
    }
}
