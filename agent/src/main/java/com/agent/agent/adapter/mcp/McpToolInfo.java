package com.agent.agent.adapter.mcp;

/**
 * 一个 MCP 工具在注册前的元数据。
 *
 * <p>单独成一个 record，是为了让 {@link McpSchemaMapper} 保持纯函数：它只把 SDK 的
 * {@code McpSchema.Tool} 翻成本项目的名字 / 描述 / schema 原文，不碰 invoker 与注册表。
 *
 * @param name        工具名，原样来自 MCP（也是模型看到的 function name）
 * @param description 给模型看的说明；原描述为空时由 mapper 兜底，保证非空
 * @param schema      参数的 JSON Schema 原文；无参数时为 {@code "{}"}
 */
public record McpToolInfo(String name, String description, String schema) {
}
