package com.agent.agent.adapter.controller.dto;

import tools.jackson.databind.JsonNode;

/**
 * 工具清单里的一条。
 *
 * <p>{@code parameters} 是<b>解析后的 JSON Schema 对象</b>，不是字符串：工具端口里存的是
 * schema 原文（domain 不引 Jackson），这里转成对象，客户端拿到就能直接用，不用二次解析。
 *
 * @param name        工具名（注册键，也是模型 function call 的名字）
 * @param description 给模型看的一句说明
 * @param parameters  参数的 JSON Schema
 * @param source      来源：本地工具为 {@code local}，MCP 工具为 {@code mcp:<server>}
 */
public record ToolInfoResponse(String name, String description, JsonNode parameters, String source) {
}
