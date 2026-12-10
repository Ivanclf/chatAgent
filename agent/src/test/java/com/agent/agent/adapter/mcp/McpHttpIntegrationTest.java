package com.agent.agent.adapter.mcp;

import com.agent.agent.application.react.ToolExecutor;
import com.agent.agent.config.properties.McpProperties;
import com.agent.agent.config.properties.McpServerTransport;
import com.agent.agent.config.properties.ToolProperties;
import com.agent.agent.domain.model.ToolCall;
import com.agent.agent.domain.model.ToolResult;
import com.agent.agent.domain.tool.Tool;
import com.agent.agent.domain.tool.ToolRegistry;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.server.transport.HttpServletStreamableServerTransportProvider;
import io.modelcontextprotocol.spec.McpSchema;
import org.apache.catalina.Context;
import org.apache.catalina.startup.Tomcat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * M6 的 Streamable HTTP 端到端：真实 Servlet 容器 + 真实 HTTP 客户端。
 *
 * <p>为什么不用 mock：{@code SdkMcpClientFactoryTest} 只证明「HTTP client 能构造」，
 * 证明不了 initialize 的握手、session id、POST/SSE 响应解析与自定义 header 真的能走通。
 * 这里用 Tomcat 起一个最小的 MCP HTTP server，客户端走真实的
 * {@code McpToolProvider → ToolExecutor → HttpClientStreamableHttpTransport}。
 *
 * <p>默认跳过，和 stdio 集成测试同一开关：
 * <pre>{@code ./mvnw test -Dmcp.it=true}</pre>
 */
@EnabledIfSystemProperty(named = "mcp.it", matches = "true")
class McpHttpIntegrationTest {

    private static final int MAX_OUTPUT = 8_000;

    @Test
    @Timeout(60)
    void registersAndInvokesToolOverRealStreamableHttp(@TempDir Path tempDir) throws Exception {
        HttpServletStreamableServerTransportProvider transport =
                HttpServletStreamableServerTransportProvider.builder()
                        .jsonMapper(McpJsonMapper.getDefault())
                        .mcpEndpoint("/mcp")
                        // 把请求头放进 transportContext，工具里读出来，验证客户端 headers 真的发出去了
                        .contextExtractor(request -> McpTransportContext.create(
                                Map.of("X-Test", String.valueOf(request.getHeader("X-Test")))))
                        .build();

        McpSyncServer server = McpServer.sync(transport)
                .serverInfo("mcp-http-fixture", "1.0.0")
                .tool(tool("http_echo", "回显 text 并带出请求头",
                                Map.of("text", Map.of("type", "string")), List.of("text")),
                        (exchange, arguments) -> new McpSchema.CallToolResult(
                                "http:" + arguments.get("text")
                                        + ",header=" + exchange.transportContext().get("X-Test"), false))
                .build();

        Tomcat tomcat = new Tomcat();
        tomcat.setBaseDir(tempDir.toString());
        tomcat.setPort(0);
        tomcat.getConnector();
        Context context = tomcat.addContext("", tempDir.toString());
        Tomcat.addServlet(context, "mcp", transport);
        context.addServletMappingDecoded("/mcp", "mcp");
        tomcat.start();
        int port = tomcat.getConnector().getLocalPort();

        McpProperties.Server serverConfig = new McpProperties.Server(
                "remote", true, McpServerTransport.HTTP,
                null, List.of(), Map.of(),
                "http://127.0.0.1:" + port + "/mcp",
                Map.of("X-Test", "header-ok"));
        McpProperties properties = new McpProperties(
                true, true, Duration.ofSeconds(10), List.of(), List.of(serverConfig));
        ToolProperties toolProperties = new ToolProperties(
                null, 3, 4, Duration.ofSeconds(5), MAX_OUTPUT, null);

        JsonMapper jsonMapper = JsonMapper.builder().build();
        ToolRegistry registry = new ToolRegistry();
        McpToolInvoker invoker = new McpToolInvoker(new McpResultMapper(jsonMapper));
        McpToolProvider provider = new McpToolProvider(properties, registry,
                new SdkMcpClientFactory(properties, toolProperties),
                new McpSchemaMapper(jsonMapper), invoker);
        ToolExecutor executor = new ToolExecutor(registry, toolProperties);

        try {
            provider.afterSingletonsInstantiated();

            assertThat(registry.list()).extracting(Tool::name).containsExactly("http_echo");
            assertThat(registry.get("http_echo").source()).isEqualTo("mcp:remote");

            ToolResult result = executor.execute(
                    new ToolCall("c1", "http_echo", Map.of("text", "hello")));

            assertThat(result.isError()).isFalse();
            assertThat(result.content()).isEqualTo("http:hello,header=header-ok");
        } finally {
            provider.closeAll();
            server.closeGracefully();
            tomcat.stop();
            tomcat.destroy();
        }
    }

    private static McpSchema.Tool tool(String name, String description,
                                       Map<String, Object> properties, List<String> required) {
        McpSchema.JsonSchema schema = new McpSchema.JsonSchema(
                "object", properties, required, false, null, null);
        return McpSchema.Tool.builder()
                .name(name)
                .description(description)
                .inputSchema(schema)
                .build();
    }
}
