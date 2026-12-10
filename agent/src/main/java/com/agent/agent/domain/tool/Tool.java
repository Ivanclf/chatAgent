package com.agent.agent.domain.tool;

import com.agent.agent.domain.model.ToolResult;

import java.util.Map;

/**
 * 工具端口：模型可以主动调用的一次能力。
 */
public interface Tool {

    /**
     * 工具名，同时是注册键与模型看到的 function name。
     *
     * <p>约束与 OpenAI function calling 一致：{@code [A-Za-z0-9_-]{1,64}}。
     * 名字里的空格、中文、点号都会被上游拒绝或让模型拼错，由 {@link ToolRegistry#register}
     * 在启动期拦下，而不是等到线上调用失败。
     */
    String name();

    /** 给模型看的一句话说明：这个工具做什么、什么时候该用。别写成函数签名。 */
    String description();

    /** 参数的 JSON Schema 原文；无参数时返回 {@code "{}"}，不要返回 {@code null}。 */
    String parametersSchema();

    /**
     * 工具来源，只用于审计日志与 {@code GET /tools} 的诊断展示。
     *
     * <p>不参与注册键：注册键始终是 {@link #name()}。本地工具用默认值 {@code local}；
     * MCP 工具返回 {@code mcp:<server>}，这样审计日志一眼能看出是哪条链路在跑。
     */
    default String source() {
        return "local";
    }

    /**
     * 执行工具。
     *
     * @param arguments 已解析的参数，键为参数名；无参数时为空 Map
     * @return 工具输出
     */
    ToolResult invoke(Map<String, Object> arguments);
}
