package com.agent.agent.adapter.mcp;

import com.agent.agent.config.properties.McpProperties;
import com.agent.agent.config.properties.ToolProperties;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.client.transport.ServerParameters;
import io.modelcontextprotocol.client.transport.StdioClientTransport;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.spec.McpClientTransport;
import io.modelcontextprotocol.spec.McpSchema;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Objects;

/**
 * 用 MCP Java SDK 的 <b>sync</b> 客户端组装 transport。
 *
 * <p>三种超时的分工（与 AGENT §9 / M6 计划 D4 一致）：
 * <ul>
 *   <li>{@code mcp.init-timeout} → SDK 的 {@code initializationTimeout}，覆盖握手与
 *       npx 首次下载包；</li>
 *   <li>{@code tool.call-timeout} → SDK 的 {@code requestTimeout}，覆盖 {@code tools/list}
 *       与 {@code tools/call}，同时执行器还会再加宽限兜底；</li>
 *   <li>{@code mcp.servers[].headers} 里的值可以来自环境变量，但代码里不打印。</li>
 * </ul>
 *
 * <p>业务代码不碰 Reactor：SDK 的 sync 外观内部用 Reactor，这里只用阻塞 API。
 */
public final class SdkMcpClientFactory implements McpClientFactory {

    private static final Logger log = LoggerFactory.getLogger(SdkMcpClientFactory.class);

    /** 上报给 MCP server 的客户端标识，排障时能看出是谁连的。 */
    static final String CLIENT_NAME = "chatAgent";
    static final String CLIENT_VERSION = "0.0.1";

    private final McpProperties mcpProperties;
    private final ToolProperties toolProperties;

    public SdkMcpClientFactory(McpProperties mcpProperties, ToolProperties toolProperties) {
        this.mcpProperties = Objects.requireNonNull(mcpProperties, "McpProperties 不能为空");
        this.toolProperties = Objects.requireNonNull(toolProperties, "ToolProperties 不能为空");
    }

    @Override
    public McpSyncClient create(McpProperties.Server server) {
        Objects.requireNonNull(server, "server 不能为空");
        McpClientTransport transport = switch (Objects.requireNonNull(
                server.transport(), "server.transport 不能为空")) {
            case STDIO -> stdio(server);
            case HTTP -> http(server);
        };

        return McpClient.sync(transport)
                .requestTimeout(toolProperties.callTimeout())
                .initializationTimeout(mcpProperties.initTimeout())
                .clientInfo(new McpSchema.Implementation(CLIENT_NAME, CLIENT_VERSION))
                .build();
    }

    private McpClientTransport stdio(McpProperties.Server server) {
        ServerParameters parameters = ServerParameters.builder(server.command())
                .args(server.args())
                .env(server.env())
                .build();
        StdioClientTransport transport = new ConfinedStdioClientTransport(parameters, McpJsonMapper.getDefault());
        // stderr 必须有人读：管道写满会把子进程卡死。SDK 默认 handler 逐行打 INFO，
        // npx 第一次下载包时的提示会刷屏，这里降到 DEBUG。
        transport.setStdErrorHandler(line -> log.debug("[mcp:{}] {}", server.name(), line));
        return transport;
    }

    private McpClientTransport http(McpProperties.Server server) {
        return HttpClientStreamableHttpTransport.builder(server.url())
                .jsonMapper(McpJsonMapper.getDefault())
                .customizeRequest(request -> server.headers().forEach(request::header))
                .connectTimeout(mcpProperties.initTimeout())
                .build();
    }
}
