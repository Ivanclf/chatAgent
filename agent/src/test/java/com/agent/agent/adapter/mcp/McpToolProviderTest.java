package com.agent.agent.adapter.mcp;

import com.agent.agent.common.exception.AgentException;
import com.agent.agent.common.exception.ErrorCode;
import com.agent.agent.config.properties.McpProperties;
import com.agent.agent.config.properties.McpServerTransport;
import com.agent.agent.domain.tool.Tool;
import com.agent.agent.domain.tool.ToolRegistry;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 守卫 {@link McpToolProvider} 的启动语义：注册、白名单、非法名、撞名、fail-fast、关闭。
 *
 * <p>MCP client 用 Mockito 替身：这里测的是「provider 怎么编排」，不是真实协议。
 */
class McpToolProviderTest {

    private ToolRegistry registry;
    private McpSchemaMapper schemaMapper;
    private McpToolInvoker invoker;

    @BeforeEach
    void setUp() {
        JsonMapper jsonMapper = JsonMapper.builder().build();
        registry = new ToolRegistry();
        schemaMapper = new McpSchemaMapper(jsonMapper);
        invoker = new McpToolInvoker(new McpResultMapper(jsonMapper));
    }

    @Test
    void registersAllToolsFromServerAndMarksSource() {
        McpSyncClient client = client(sdkTool("read_file"), sdkTool("list_directory"));
        McpToolProvider provider = provider(properties(true, List.of(), server("fs")), Map.of("fs", client));

        provider.afterSingletonsInstantiated();

        assertThat(registry.list()).extracting(Tool::name)
                .containsExactly("list_directory", "read_file");
        Tool readFile = registry.get("read_file");
        assertThat(readFile.description()).isEqualTo("read_file 说明");
        assertThat(readFile.parametersSchema()).isEqualTo("{\"type\":\"object\"}");
        assertThat(readFile.source()).isEqualTo("mcp:fs");
        verify(client).initialize();
    }

    @Test
    void whitelistFiltersRegistration() {
        McpSyncClient client = client(sdkTool("read_file"), sdkTool("write_file"));
        McpToolProvider provider = provider(
                properties(true, List.of("read_file"), server("fs")), Map.of("fs", client));

        provider.afterSingletonsInstantiated();

        assertThat(registry.list()).extracting(Tool::name).containsExactly("read_file");
    }

    @Test
    void invalidToolNameIsSkippedButValidOnesStillRegister() {
        McpSyncClient client = client(sdkTool("bad.name"), sdkTool("ok"));
        McpToolProvider provider = provider(properties(true, List.of(), server("fs")), Map.of("fs", client));

        provider.afterSingletonsInstantiated();

        assertThat(registry.list()).extracting(Tool::name).containsExactly("ok");
    }

    @Test
    void serverWithNoUsableToolsIsClosed() {
        McpSyncClient client = client(sdkTool("bad.name"));
        McpToolProvider provider = provider(properties(true, List.of(), server("fs")), Map.of("fs", client));

        provider.afterSingletonsInstantiated();

        assertThat(registry.list()).isEmpty();
        verify(client).closeGracefully();
    }

    @Test
    void duplicateToolAcrossServersFailsEvenWhenFailFastIsFalse() {
        McpSyncClient first = client(sdkTool("echo"));
        McpSyncClient second = client(sdkTool("echo"));
        McpToolProvider provider = provider(
                properties(false, List.of(), server("first"), server("second")),
                Map.of("first", first, "second", second));

        assertThatThrownBy(provider::afterSingletonsInstantiated)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("重名")
                .hasMessageContaining("echo");
        // 第二个 server 注册失败；第一个已经连上的 client 也要由 provider 关闭，不能留孤儿
        verify(first).closeGracefully();
        verify(second).closeGracefully();
    }

    @Test
    void duplicateWithLocalToolFailsAndClosesTheMcpClient() {
        Tool local = mock(Tool.class);
        when(local.name()).thenReturn("run_command");
        when(local.description()).thenReturn("本地终端");
        when(local.parametersSchema()).thenReturn("{}");
        registry.register(local);

        McpSyncClient client = client(sdkTool("run_command"));
        McpToolProvider provider = provider(properties(true, List.of(), server("fs")), Map.of("fs", client));

        assertThatThrownBy(provider::afterSingletonsInstantiated)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("重名")
                .hasMessageContaining("run_command")
                .hasCauseInstanceOf(IllegalStateException.class)
                .cause()
                .hasMessageContaining("工具名重复")
                .hasMessageContaining("run_command");
        verify(client).closeGracefully();
    }

    @Test
    void failFastTrueThrowsAndClosesTheFailedClient() {
        McpSyncClient client = mock(McpSyncClient.class);
        when(client.initialize()).thenThrow(new IllegalStateException("连接失败"));
        McpToolProvider provider = provider(properties(true, List.of(), server("fs")), Map.of("fs", client));

        assertThatThrownBy(provider::afterSingletonsInstantiated)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("fs");
        verify(client).closeGracefully();
    }

    @Test
    void failFastFalseSkipsBrokenServerAndKeepsOthers() {
        McpSyncClient broken = mock(McpSyncClient.class);
        when(broken.initialize()).thenThrow(new IllegalStateException("连接失败"));
        McpSyncClient healthy = client(sdkTool("echo"));
        McpToolProvider provider = provider(
                properties(false, List.of(), server("broken"), server("healthy")),
                Map.of("broken", broken, "healthy", healthy));

        provider.afterSingletonsInstantiated();

        assertThat(registry.list()).extracting(Tool::name).containsExactly("echo");
        verify(broken).closeGracefully();
    }

    @Test
    void paginationIsFollowedToTheLastCursor() {
        McpSyncClient client = mock(McpSyncClient.class);
        when(client.listTools()).thenReturn(new McpSchema.ListToolsResult(List.of(sdkTool("first")), "next"));
        when(client.listTools("next")).thenReturn(new McpSchema.ListToolsResult(List.of(sdkTool("second")), null));
        McpToolProvider provider = provider(properties(true, List.of(), server("fs")), Map.of("fs", client));

        provider.afterSingletonsInstantiated();

        assertThat(registry.list()).extracting(Tool::name).containsExactly("first", "second");
        verify(client).listTools("next");
    }

    @Test
    void disabledMcpDoesNotTouchTheFactory() {
        McpClientFactory factory = mock(McpClientFactory.class);
        McpToolProvider provider = new McpToolProvider(
                new McpProperties(false, true, null, null, null), registry, factory, schemaMapper, invoker);

        provider.afterSingletonsInstantiated();

        verifyNoInteractions(factory);
        assertThat(registry.list()).isEmpty();
    }

    @Test
    void closeAllClosesTheClientAndUnbindsTheInvoker() {
        McpSyncClient client = client(sdkTool("echo"));
        McpToolProvider provider = provider(properties(true, List.of(), server("fs")), Map.of("fs", client));
        provider.afterSingletonsInstantiated();

        provider.closeAll();

        verify(client).closeGracefully();
        assertThatThrownBy(() -> invoker.invoke("fs", "echo", Map.of()))
                .isInstanceOfSatisfying(AgentException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.TOOL_CALL_FAILED));
    }

    @Test
    void listToolsNullIsAnInitializationFailure() {
        McpSyncClient client = mock(McpSyncClient.class);
        when(client.listTools()).thenReturn(null);
        McpToolProvider provider = provider(properties(true, List.of(), server("fs")), Map.of("fs", client));

        assertThatThrownBy(provider::afterSingletonsInstantiated)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("fs");
    }

    @Test
    void closeAllWithoutAnyServerIsSafe() {
        McpToolProvider provider = provider(new McpProperties(false, true, null, null, null), Map.of());

        provider.closeAll();
    }

    private McpToolProvider provider(McpProperties properties, Map<String, McpSyncClient> clients) {
        McpClientFactory factory = server -> {
            McpSyncClient client = clients.get(server.name());
            if (client == null) {
                throw new IllegalStateException("测试没有为 server 准备 client：" + server.name());
            }
            return client;
        };
        return new McpToolProvider(properties, registry, factory, schemaMapper, invoker);
    }

    private static McpProperties properties(boolean failFast, List<String> allowedTools,
                                            McpProperties.Server... servers) {
        return new McpProperties(true, failFast, Duration.ofSeconds(1), allowedTools, List.of(servers));
    }

    private static McpProperties.Server server(String name) {
        return new McpProperties.Server(name, true, McpServerTransport.STDIO,
                "java", List.of(), Map.of(), null, Map.of());
    }

    private static McpSyncClient client(McpSchema.Tool... tools) {
        McpSyncClient client = mock(McpSyncClient.class);
        when(client.listTools()).thenReturn(new McpSchema.ListToolsResult(List.of(tools), null));
        return client;
    }

    private static McpSchema.Tool sdkTool(String name) {
        return McpSchema.Tool.builder()
                .name(name)
                .description(name + " 说明")
                .inputSchema(new McpSchema.JsonSchema("object", Map.of(), List.of(), null, null, null))
                .build();
    }
}
