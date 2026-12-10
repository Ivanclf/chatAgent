package com.agent.agent.config.properties;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 守卫 {@link McpProperties} 的缺省值、启动期校验与打码。
 *
 * <p>MCP 的配置错误必须在启动期炸：连不上/写错命令，等到第一次对话才失败的话，
 * 模型会先收到一个空工具列表，排查成本高得多。
 */
class McpPropertiesTest {

    private static final String SECRET = "must-never-be-logged";
    private static final String TOKEN = "Bearer also-never-logged";

    private static McpProperties.Server stdio(String name, String command) {
        return new McpProperties.Server(name, true, McpServerTransport.STDIO,
                command, List.of("-y", "server"), Map.of(), null, Map.of());
    }

    private static McpProperties.Server http(String name, String url) {
        return new McpProperties.Server(name, true, McpServerTransport.HTTP,
                null, List.of(), Map.of(), url, Map.of());
    }

    @Test
    void defaultsWhenMissing() {
        McpProperties properties = new McpProperties(null, null, null, null, null);

        assertThat(properties.enabled()).isTrue();
        assertThat(properties.failFast()).isTrue();
        assertThat(properties.initTimeout()).isEqualTo(Duration.ofSeconds(30));
        assertThat(properties.allowedTools()).isEmpty();
        assertThat(properties.servers()).isEmpty();
    }

    @Test
    void nonPositiveInitTimeoutFallsBackToDefault() {
        McpProperties properties = new McpProperties(true, true, Duration.ZERO, null, null);

        assertThat(properties.initTimeout()).isEqualTo(Duration.ofSeconds(30));
    }

    @Test
    void disabledServerIsNotValidated() {
        McpProperties properties = new McpProperties(true, true, null, null,
                List.of(new McpProperties.Server("broken", false, McpServerTransport.STDIO,
                        null, null, null, null, null)));

        assertThat(properties.servers()).hasSize(1);
        assertThat(properties.servers().getFirst().enabled()).isFalse();
        assertThat(properties.servers().getFirst().args()).isEmpty();
        assertThat(properties.servers().getFirst().env()).isEmpty();
    }

    @Test
    void stdioRequiresCommand() {
        assertThatThrownBy(() -> new McpProperties(true, true, null, null,
                List.of(stdio("filesystem", "  "))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("command")
                .hasMessageContaining("filesystem");
    }

    @Test
    void httpRequiresHttpUrl() {
        assertThatThrownBy(() -> new McpProperties(true, true, null, null,
                List.of(http("remote", "file:///tmp/mcp"))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("url")
                .hasMessageContaining("remote");

        assertThatThrownBy(() -> new McpProperties(true, true, null, null,
                List.of(http("remote", null))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("url");
    }

    @Test
    void duplicateServerNamesFail() {
        assertThatThrownBy(() -> new McpProperties(true, true, null, null,
                List.of(stdio("filesystem", "npx.cmd"), stdio("filesystem", "npx.cmd"))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("重复")
                .hasMessageContaining("filesystem");
    }

    @Test
    void invalidServerNameFails() {
        assertThatThrownBy(() -> new McpProperties(true, true, null, null,
                List.of(stdio("file system", "npx.cmd"))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("name");
    }

    @Test
    void missingTransportFails() {
        assertThatThrownBy(() -> new McpProperties(true, true, null, null,
                List.of(new McpProperties.Server("filesystem", true, null,
                        "npx.cmd", null, null, null, null))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("transport");
    }

    @Test
    void toStringMasksEnvAndHeaderValues() {
        McpProperties.Server server = new McpProperties.Server("remote", true, McpServerTransport.HTTP,
                null, List.of(), Map.of("SECRET_KEY", SECRET), "https://example.com/mcp",
                Map.of("Authorization", TOKEN));

        String text = new McpProperties(true, true, null, List.of("read_file"), List.of(server)).toString();

        assertThat(text)
                .doesNotContain(SECRET)
                .doesNotContain(TOKEN)
                .contains("SECRET_KEY", "Authorization", "***");
    }

    @Test
    void allowedToolsAreNormalizedAndEmptyMeansUnrestricted() {
        McpProperties unrestricted = new McpProperties(true, true, null, null, null);
        McpProperties restricted = new McpProperties(true, true, null,
                Arrays.asList(" read_file ", "", null, "read_file"), null);

        assertThat(restricted.allowedTools()).containsExactly("read_file");
        assertThat(restricted.isToolAllowed("read_file")).isTrue();
        assertThat(restricted.isToolAllowed("write_file")).isFalse();
        assertThat(unrestricted.isToolAllowed("anything")).isTrue();
    }

    @Test
    void argsKeepEmptyStringsAndDropNulls() {
        McpProperties.Server server = new McpProperties.Server("filesystem", true, McpServerTransport.STDIO,
                "npx.cmd", Arrays.asList("-y", null, ""), null, null, null);

        assertThat(server.args()).containsExactly("-y", "");
    }

    @Test
    void emptyMapKeyFails() {
        assertThatThrownBy(() -> new McpProperties.Server("remote", true, McpServerTransport.HTTP,
                null, null, Map.of(" ", "value"), "https://example.com/mcp", null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("key");
    }

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(PropertiesConfig.class);

    @Test
    void bindsNestedServersFromYamlLikeProperties() {
        runner.withPropertyValues(
                        "mcp.enabled=true",
                        "mcp.fail-fast=false",
                        "mcp.init-timeout=45s",
                        "mcp.allowed-tools[0]=read_file",
                        "mcp.servers[0].name=filesystem",
                        "mcp.servers[0].transport=stdio",
                        "mcp.servers[0].command=npx.cmd",
                        "mcp.servers[0].args[0]=-y",
                        "mcp.servers[0].args[1]=server",
                        "mcp.servers[0].env.KEY=value",
                        "mcp.servers[1].name=remote",
                        "mcp.servers[1].transport=http",
                        "mcp.servers[1].url=https://example.com/mcp",
                        "mcp.servers[1].headers.Authorization=Bearer test")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    McpProperties properties = context.getBean(McpProperties.class);

                    assertThat(properties.failFast()).isFalse();
                    assertThat(properties.initTimeout()).isEqualTo(Duration.ofSeconds(45));
                    assertThat(properties.allowedTools()).containsExactly("read_file");

                    McpProperties.Server filesystem = properties.servers().get(0);
                    assertThat(filesystem.transport()).isEqualTo(McpServerTransport.STDIO);
                    assertThat(filesystem.command()).isEqualTo("npx.cmd");
                    assertThat(filesystem.args()).containsExactly("-y", "server");
                    assertThat(filesystem.env()).containsEntry("KEY", "value");

                    McpProperties.Server remote = properties.servers().get(1);
                    assertThat(remote.transport()).isEqualTo(McpServerTransport.HTTP);
                    assertThat(remote.url()).isEqualTo("https://example.com/mcp");
                    assertThat(remote.headers()).containsEntry("Authorization", "Bearer test");
                });
    }

    @Test
    void disabledServerBindsWithoutCommand() {
        runner.withPropertyValues(
                        "mcp.servers[0].name=broken",
                        "mcp.servers[0].enabled=false",
                        "mcp.servers[0].transport=stdio")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    McpProperties properties = context.getBean(McpProperties.class);

                    assertThat(properties.servers()).hasSize(1);
                    assertThat(properties.servers().getFirst().enabled()).isFalse();
                });
    }

    @Test
    void unknownTransportFailsAtStartup() {
        runner.withPropertyValues(
                        "mcp.servers[0].name=broken",
                        "mcp.servers[0].transport=sse",
                        "mcp.servers[0].command=npx.cmd")
                .run(context -> assertThat(context).hasFailed());
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(McpProperties.class)
    static class PropertiesConfig {
    }
}
