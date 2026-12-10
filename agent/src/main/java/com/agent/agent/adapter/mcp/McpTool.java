package com.agent.agent.adapter.mcp;

import com.agent.agent.domain.model.ToolResult;
import com.agent.agent.domain.tool.Tool;

import java.util.Map;
import java.util.Objects;

/**
 * 把一个 MCP server 的工具包装成本项目的 {@link Tool}。
 *
 * <p>不在这里做白名单 / 超时 / 截断 / 审计：那些是调用方（{@code ToolExecutor}）的职责，
 * MCP 工具与本地工具必须走同一套护栏（AGENT §5.4）。本类只负责「把名字与参数转给
 * {@link McpToolInvoker}」。
 */
final class McpTool implements Tool {

    private final String server;
    private final McpToolInfo info;
    private final McpToolInvoker invoker;

    McpTool(String server, McpToolInfo info, McpToolInvoker invoker) {
        this.server = Objects.requireNonNull(server, "server 不能为空");
        this.info = Objects.requireNonNull(info, "info 不能为空");
        this.invoker = Objects.requireNonNull(invoker, "invoker 不能为空");
    }

    @Override
    public String name() {
        return info.name();
    }

    @Override
    public String description() {
        return info.description();
    }

    @Override
    public String parametersSchema() {
        return info.schema();
    }

    @Override
    public String source() {
        return "mcp:" + server;
    }

    @Override
    public ToolResult invoke(Map<String, Object> arguments) {
        return invoker.invoke(server, info.name(), arguments);
    }
}
