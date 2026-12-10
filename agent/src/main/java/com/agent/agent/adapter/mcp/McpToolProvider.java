package com.agent.agent.adapter.mcp;

import com.agent.agent.config.properties.McpProperties;
import com.agent.agent.domain.tool.ToolRegistry;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 启动末期把 MCP server 的 {@code tools/list} 注册进 {@link ToolRegistry}。
 *
 * <p>选 {@link SmartInitializingSingleton} 而不是 {@code ApplicationRunner}：
 * 它在所有单例建完之后、Web 服务器开始接请求之前执行，不存在「端口已开、工具还没注册完」
 * 的窗口；失败也会让整个上下文启动失败，符合本项目「配置错误早暴露」的口径。
 *
 * <p>失败语义（M6 计划 D8）：
 * <ul>
 *   <li>连接 / 握手 / {@code tools/list} 失败：{@code mcp.fail-fast=true} 时启动失败，
 *       false 时关闭该 client 并跳过；</li>
 *   <li>工具撞名（含与本地工具撞名）：<b>始终</b>启动失败，不受 fail-fast 影响；</li>
 *   <li>工具名不合法：跳过并 WARN，不让第三方工具名把整个服务卡住。</li>
 * </ul>
 */
@Component
public class McpToolProvider implements SmartInitializingSingleton {

    private static final Logger log = LoggerFactory.getLogger(McpToolProvider.class);

    /** 防御异常的分页实现：正常 server 一页就够，50 页已经远超合理范围。 */
    static final int MAX_LIST_PAGES = 50;

    private final McpProperties properties;
    private final ToolRegistry registry;
    private final McpClientFactory clientFactory;
    private final McpSchemaMapper schemaMapper;
    private final McpToolInvoker invoker;

    /** server → 已初始化的 client；关闭时逐个 close。启动期单线程写，之后只读。 */
    private final Map<String, McpSyncClient> clients = new LinkedHashMap<>();

    /** 白名单校验用：实际注册成功的 MCP 工具名。 */
    private final Set<String> registeredMcpTools = new LinkedHashSet<>();

    public McpToolProvider(McpProperties properties,
                           ToolRegistry registry,
                           McpClientFactory clientFactory,
                           McpSchemaMapper schemaMapper,
                           McpToolInvoker invoker) {
        this.properties = properties;
        this.registry = registry;
        this.clientFactory = clientFactory;
        this.schemaMapper = schemaMapper;
        this.invoker = invoker;
    }

    @Override
    public void afterSingletonsInstantiated() {
        if (!Boolean.TRUE.equals(properties.enabled())) {
            log.info("MCP 未启用（mcp.enabled=false），不注册任何 MCP 工具");
            return;
        }
        List<McpProperties.Server> enabled = properties.servers().stream()
                .filter(server -> Boolean.TRUE.equals(server.enabled()))
                .toList();
        if (enabled.isEmpty()) {
            log.info("MCP 已启用但没有启用的 server，不注册任何 MCP 工具");
            return;
        }

        try {
            for (McpProperties.Server server : enabled) {
                connect(server);
            }
        } catch (RuntimeException e) {
            // 启动期已经连上的 client 也要关掉：否则撞名 / fail-fast 失败时留下孤儿进程
            closeAll();
            throw e;
        }
        warnUnknownAllowedTools();
    }

    private void connect(McpProperties.Server server) {
        McpSyncClient client = null;
        List<McpSchema.Tool> tools;
        try {
            client = clientFactory.create(server);
            client.initialize();
            tools = listAllTools(client);
        } catch (RuntimeException e) {
            close(client);
            if (Boolean.TRUE.equals(properties.failFast())) {
                throw new IllegalStateException("MCP server 初始化失败：" + server.name(), e);
            }
            log.warn("MCP server 初始化失败，已跳过：server={}", server.name(), e);
            return;
        }

        List<McpTool> registered = new ArrayList<>();
        try {
            for (McpSchema.Tool sdkTool : tools) {
                if (!properties.isToolAllowed(sdkTool.name())) {
                    log.debug("MCP 工具不在白名单内，跳过：server={}, tool={}", server.name(), sdkTool.name());
                    continue;
                }
                if (!ToolRegistry.isValidName(sdkTool.name())) {
                    log.warn("MCP 工具名不合法，跳过：server={}, tool={}（要求 [A-Za-z0-9_-]{1,64}）",
                            server.name(), sdkTool.name());
                    continue;
                }
                McpToolInfo info = schemaMapper.toInfo(sdkTool, server.name());
                McpTool tool = new McpTool(server.name(), info, invoker);
                try {
                    registry.register(tool);
                } catch (IllegalStateException e) {
                    throw new IllegalStateException(
                            "MCP 工具重名（server=" + server.name() + "）：" + sdkTool.name(), e);
                }
                registered.add(tool);
                registeredMcpTools.add(tool.name());
            }
        } catch (RuntimeException e) {
            // 撞名 / schema 序列化失败属于配置或协议错误，始终终止启动
            close(client);
            throw e;
        }

        if (registered.isEmpty()) {
            close(client);
            log.warn("MCP server 没有可注册的工具，已关闭：server={}", server.name());
            return;
        }

        invoker.bind(server.name(), client);
        clients.put(server.name(), client);
        log.info("MCP 就绪：server={}, 注册 {} 个工具：{}", server.name(), registered.size(),
                registered.stream().map(McpTool::name).toList());
    }

    /**
     * 拉全 {@code tools/list}。正常 server 一页返回；分页实现异常时最多翻
     * {@link #MAX_LIST_PAGES} 页就报错，避免启动卡死。
     */
    private List<McpSchema.Tool> listAllTools(McpSyncClient client) {
        List<McpSchema.Tool> all = new ArrayList<>();
        String cursor = null;
        for (int page = 0; page < MAX_LIST_PAGES; page++) {
            McpSchema.ListToolsResult result = (cursor == null)
                    ? client.listTools()
                    : client.listTools(cursor);
            if (result == null) {
                throw new IllegalStateException("MCP tools/list 返回 null");
            }
            if (result.tools() != null) {
                all.addAll(result.tools());
            }
            cursor = result.nextCursor();
            if (cursor == null || cursor.isBlank()) {
                return all;
            }
        }
        throw new IllegalStateException("MCP tools/list 分页超过 " + MAX_LIST_PAGES + " 页，疑似 server 实现异常");
    }

    /** 白名单里的名字如果没注册成功，多半是拼写错误或该 server 被跳过了；启动时提示一次。 */
    private void warnUnknownAllowedTools() {
        if (properties.allowedTools().isEmpty()) {
            return;
        }
        List<String> unknown = properties.allowedTools().stream()
                .filter(name -> !registeredMcpTools.contains(name))
                .toList();
        if (!unknown.isEmpty()) {
            log.warn("mcp.allowed-tools 里的工具没有注册成功（拼写错误或 server 被跳过）：{}", unknown);
        }
    }

    /** 关停：先解绑（请求线程不再取到），再逐个关闭 client 与 stdio 子进程。 */
    @PreDestroy
    void closeAll() {
        clients.forEach((server, client) -> {
            invoker.unbind(server);
            close(client);
        });
        clients.clear();
        registeredMcpTools.clear();
    }

    private void close(McpSyncClient client) {
        if (client == null) {
            return;
        }
        try {
            client.closeGracefully();
        } catch (RuntimeException e) {
            // 关闭失败也不能阻止应用退出；记下来即可
            log.warn("关闭 MCP client 失败", e);
        }
    }
}
