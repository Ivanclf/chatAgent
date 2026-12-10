package com.agent.agent.adapter.mcp;

import com.agent.agent.config.properties.McpProperties;
import com.agent.agent.config.properties.McpServerTransport;
import com.agent.agent.config.properties.ToolProperties;
import io.modelcontextprotocol.client.McpSyncClient;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 守卫 {@link SdkMcpClientFactory} 的「create 只组装、不连接」约定。
 *
 * <p>真正的连接/握手放在 {@code initialize()}，这样启动失败可以统一由
 * {@code McpToolProvider} 处理（fail-fast 或跳过），而不是在工厂里半途起进程。
 */
class SdkMcpClientFactoryTest {

    private static final ToolProperties TOOL_PROPERTIES =
            new ToolProperties(null, null, null, Duration.ofSeconds(5), null, null);

    @Test
    void stdioCreateDoesNotStartTheProcess() {
        McpProperties.Server server = new McpProperties.Server("filesystem", true, McpServerTransport.STDIO,
                javaExecutable(), List.of("-version"), Map.of(), null, Map.of());
        SdkMcpClientFactory factory = new SdkMcpClientFactory(properties(server), TOOL_PROPERTIES);
        long childrenBefore = ProcessHandle.current().children().count();

        McpSyncClient client = factory.create(server);
        try {
            assertThat(client).isNotNull();
            assertThat(ProcessHandle.current().children().count()).isEqualTo(childrenBefore);
        } finally {
            client.close();
        }
    }

    @Test
    void httpCreateBuildsAClientWithoutConnecting() {
        McpProperties.Server server = new McpProperties.Server("remote", true, McpServerTransport.HTTP,
                null, List.of(), Map.of(), "https://example.com/mcp",
                Map.of("Authorization", "Bearer test-token"));
        SdkMcpClientFactory factory = new SdkMcpClientFactory(properties(server), TOOL_PROPERTIES);

        McpSyncClient client = factory.create(server);
        try {
            assertThat(client).isNotNull();
        } finally {
            client.close();
        }
    }

    private static McpProperties properties(McpProperties.Server server) {
        return new McpProperties(true, true, Duration.ofSeconds(2), null, List.of(server));
    }

    private static String javaExecutable() {
        boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        return Path.of(System.getProperty("java.home"), "bin", windows ? "java.exe" : "java")
                .toAbsolutePath().toString();
    }
}
