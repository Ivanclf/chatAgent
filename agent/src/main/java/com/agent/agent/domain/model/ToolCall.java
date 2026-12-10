package com.agent.agent.domain.model;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * 模型发起的一次工具调用。
 *
 * @param id        调用 id，由模型生成，用于把结果配回这一次调用
 * @param name      工具名，须能在 {@code ToolRegistry} 中查到
 * @param arguments 已解析的参数；无参数时传空 Map，不传 null
 */
public record ToolCall(String id, String name, Map<String, Object> arguments) {

    public ToolCall {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("ToolCall.id 不能为空");
        }
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("ToolCall.name 不能为空");
        }
        Objects.requireNonNull(arguments, "ToolCall.arguments 不能为空；无参数请传空 Map");
        arguments = Collections.unmodifiableMap(new LinkedHashMap<>(arguments));
    }
}
