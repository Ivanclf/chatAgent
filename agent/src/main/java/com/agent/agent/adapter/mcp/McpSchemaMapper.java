package com.agent.agent.adapter.mcp;

import io.modelcontextprotocol.spec.McpSchema;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 把 MCP 的 {@code tools/list} 条目翻成本项目的工具元数据。
 *
 * <p>三件事必须在这里定死：
 * <ul>
 *   <li><b>描述非空</b>：{@code ToolRegistry.register} 会拒绝空描述，而 MCP server 只给
 *       {@code title} 或什么都不给是合法的；这里兜底成「来自 MCP server X 的工具 Y」。</li>
 *   <li><b>schema 是 JSON 原文</b>：domain 不引 Jackson，注册表只存字符串，由
 *       {@code DeepseekApiImpl} 在发请求时解析。这里用 Jackson 3 把 SDK 的
 *       {@code JsonSchema} 重新序列化，字段顺序固定，避免同一工具每次请求的提示词抖动。</li>
 *   <li><b>不用 Jackson 2</b>：SDK 内部用 {@code McpJsonMapper} 是它的事；本项目的
 *       对象树一律走注入的 Jackson 3 {@code JsonMapper}（§11 #2）。</li>
 * </ul>
 */
public final class McpSchemaMapper {

    private final JsonMapper jsonMapper;

    public McpSchemaMapper(JsonMapper jsonMapper) {
        this.jsonMapper = Objects.requireNonNull(jsonMapper, "JsonMapper 不能为空");
    }

    /**
     * @param tool       MCP server 暴露的工具
     * @param serverName 配置里的 server 名，仅用于描述兜底与排障
     */
    public McpToolInfo toInfo(McpSchema.Tool tool, String serverName) {
        Objects.requireNonNull(tool, "tool 不能为空");
        String name = tool.name();
        String description = firstNonBlank(
                tool.description(),
                tool.title(),
                "来自 MCP server " + serverName + " 的工具 " + name);
        return new McpToolInfo(name, description, schemaJson(tool.inputSchema()));
    }

    /**
     * 把 SDK 的 schema 对象重新序列化为 JSON 字符串。
     *
     * <p>无参数、或 server 没给 schema 时返回 {@code "{}"}（注册表要求非空；模型看到空对象
     * 就知道这个工具不需要参数）。
     */
    public String schemaJson(McpSchema.JsonSchema schema) {
        if (schema == null) {
            return "{}";
        }

        Map<String, Object> wire = new LinkedHashMap<>();
        wire.put("type", isBlank(schema.type()) ? "object" : schema.type());
        putIfNotEmpty(wire, "properties", schema.properties());
        putIfNotEmpty(wire, "required", schema.required());
        if (schema.additionalProperties() != null) {
            wire.put("additionalProperties", schema.additionalProperties());
        }
        putIfNotEmpty(wire, "$defs", schema.defs());
        putIfNotEmpty(wire, "definitions", schema.definitions());

        try {
            return jsonMapper.writeValueAsString(wire);
        } catch (JacksonException e) {
            // schema 来自外部 server，但走到这里说明对象树本身不可序列化，属实现/协议异常
            throw new IllegalStateException("MCP 工具 schema 序列化失败", e);
        }
    }

    private static void putIfNotEmpty(Map<String, Object> target, String key, Map<String, Object> value) {
        if (value != null && !value.isEmpty()) {
            target.put(key, value);
        }
    }

    private static void putIfNotEmpty(Map<String, Object> target, String key, List<String> value) {
        if (value != null && !value.isEmpty()) {
            target.put(key, value);
        }
    }

    private static String firstNonBlank(String... candidates) {
        for (String candidate : candidates) {
            if (!isBlank(candidate)) {
                return candidate;
            }
        }
        return "MCP 工具";
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
