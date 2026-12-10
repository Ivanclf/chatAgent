package com.agent.agent.adapter.mcp;

import com.agent.agent.common.exception.AgentException;
import com.agent.agent.common.exception.ErrorCode;
import com.agent.agent.config.properties.McpProperties;
import com.agent.agent.config.properties.McpServerTransport;
import com.agent.agent.config.properties.ToolProperties;
import com.agent.agent.domain.model.ToolCall;
import com.agent.agent.domain.model.ToolResult;
import com.agent.agent.domain.tool.Tool;
import com.agent.agent.domain.tool.ToolRegistry;
import com.agent.agent.application.react.ToolExecutor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * M6-6：真实 stdio 端到端。
 *
 * <p>用独立 JVM 跑 {@code McpFixtureServer}（SDK 的 server 端），客户端走真实的
 * {@code SdkMcpClientFactory} → {@code McpToolProvider} → {@code ToolExecutor}，
 * 覆盖单测替身覆盖不到的「进程 + 协议 + 序列化」，以及显式 env 透传和真实杀子进程。
 *
 * <p>默认不跑（与 {@code -Dredis.it=true} 同一模式）：
 * <pre>{@code ./mvnw test -Dmcp.it=true}</pre>
 */
@EnabledIfSystemProperty(named = "mcp.it", matches = "true")
class McpStdioIntegrationTest {

    private static final int MAX_OUTPUT = 8_000;

    @Test
    @Timeout(90)
    void registersAndInvokesToolsOverRealStdio() throws Exception {
        JsonMapper jsonMapper = JsonMapper.builder().build();
        ToolRegistry registry = new ToolRegistry();
        McpToolInvoker invoker = new McpToolInvoker(new McpResultMapper(jsonMapper));
        McpProperties properties = properties();
        ToolProperties toolProperties = new ToolProperties(
                null, 3, 4, Duration.ofSeconds(10), MAX_OUTPUT, null);

        McpToolProvider provider = new McpToolProvider(properties, registry,
                new SdkMcpClientFactory(properties, toolProperties),
                new McpSchemaMapper(jsonMapper), invoker);
        ToolExecutor executor = new ToolExecutor(registry, toolProperties);
        try {
            provider.afterSingletonsInstantiated();

            assertThat(registry.list()).extracting(Tool::name)
                    .contains("echo", "fail", "big", "image", "env_probe")
                    .doesNotContain("bad.name");
            assertThat(registry.get("echo").source()).isEqualTo("mcp:fixture");

            ToolResult echo = executor.execute(new ToolCall("c1", "echo", Map.of("text", "hi")));
            assertThat(echo.isError()).isFalse();
            assertThat(echo.content()).isEqualTo("echo:hi");

            ToolResult fail = executor.execute(new ToolCall("c2", "fail", Map.of()));
            assertThat(fail.isError()).isTrue();
            assertThat(fail.content()).contains("fixture failure");

            // big 返回 10000 字符，执行器按 tool.max-output-chars 截断
            ToolResult big = executor.execute(new ToolCall("c3", "big", Map.of()));
            assertThat(big.content()).contains("工具输出已截断");
            assertThat(big.content().length()).isLessThanOrEqualTo(MAX_OUTPUT + 100);

            // 图片只出占位符，base64 不能进上下文
            ToolResult image = executor.execute(new ToolCall("c4", "image", Map.of()));
            assertThat(image.content())
                    .contains("图片", "image/png", "base64 4 字符")
                    .doesNotContain("QUJD");

            // stdio 子进程只继承运行必需的环境变量，服务端密钥不可见
            ToolResult env = executor.execute(new ToolCall("c5", "env_probe", Map.of()));
            assertThat(env.content())
                    .contains("LLM_API_KEY=absent", "JWT_SECRET=absent");
        } finally {
            provider.closeAll();
        }

        awaitFixtureExit();
        assertThat(fixtureAlive()).isFalse();
    }

    /**
     * 显式配置的 {@code mcp.servers[].env} 必须真的传进子进程；只验证「秘密不可见」不够，
     * 否则哪天白名单过滤把显式 env 也吞掉，测试仍然是绿的。
     */
    @Test
    @Timeout(30)
    void passesExplicitEnvironmentToChild() throws Exception {
        JsonMapper jsonMapper = JsonMapper.builder().build();
        ToolRegistry registry = new ToolRegistry();
        McpToolInvoker invoker = new McpToolInvoker(new McpResultMapper(jsonMapper));
        McpProperties properties = properties(Map.of("MCP_FIXTURE_ENV", "hello-from-test"));
        ToolProperties toolProperties = new ToolProperties(
                null, 3, 4, Duration.ofSeconds(10), MAX_OUTPUT, null);

        McpToolProvider provider = new McpToolProvider(properties, registry,
                new SdkMcpClientFactory(properties, toolProperties),
                new McpSchemaMapper(jsonMapper), invoker);
        ToolExecutor executor = new ToolExecutor(registry, toolProperties);
        try {
            provider.afterSingletonsInstantiated();

            ToolResult env = executor.execute(new ToolCall("c-env", "env_probe", Map.of()));

            assertThat(env.content()).contains("MCP_FIXTURE_ENV=hello-from-test");
        } finally {
            provider.closeAll();
        }
        awaitFixtureExit();
    }

    /**
     * 真实杀掉 stdio server 后，下一次调用必须失败且有界，而不是把请求线程无限挂起。
     *
     * <p>fixture 通过 {@code MCP_FIXTURE_PID_FILE} 把自己的 PID 写出来；测试据此精确杀进程，
     * 不靠命令行匹配，也不会误伤测试 JVM 的其他子进程。
     */
    @Test
    @Timeout(60)
    void killedChildFailsNextCallInsteadOfHanging(@TempDir Path tempDir) throws Exception {
        Path pidFile = tempDir.resolve("fixture.pid");
        JsonMapper jsonMapper = JsonMapper.builder().build();
        ToolRegistry registry = new ToolRegistry();
        McpToolInvoker invoker = new McpToolInvoker(new McpResultMapper(jsonMapper));
        McpProperties properties = properties(Map.of("MCP_FIXTURE_PID_FILE", pidFile.toString()));
        ToolProperties toolProperties = new ToolProperties(
                null, 3, 4, Duration.ofSeconds(5), MAX_OUTPUT, null);

        McpToolProvider provider = new McpToolProvider(properties, registry,
                new SdkMcpClientFactory(properties, toolProperties),
                new McpSchemaMapper(jsonMapper), invoker);
        ToolExecutor executor = new ToolExecutor(registry, toolProperties);
        try {
            provider.afterSingletonsInstantiated();
            assertThat(executor.execute(new ToolCall("c-before", "echo", Map.of("text", "before-kill")))
                    .content()).isEqualTo("echo:before-kill");

            long pid = awaitPid(pidFile);
            ProcessHandle child = ProcessHandle.of(pid)
                    .orElseThrow(() -> new AssertionError("fixture 进程已经不存在：pid=" + pid));
            child.destroyForcibly();
            awaitExit(child);

            long startedAt = System.nanoTime();
            assertThatThrownBy(() -> executor.execute(
                    new ToolCall("c-after", "echo", Map.of("text", "after-kill"))))
                    .isInstanceOfSatisfying(AgentException.class, ex -> {
                        // SDK 可能立即发现子进程 EOF（TOOL_CALL_FAILED），也可能等到
                        // requestTimeout 才抛「Timeout on blocking read」（TOOL_TIMEOUT）。
                        // 两种都属于有界失败；关键是耗时不能无限增长。
                        assertThat(ex.errorCode())
                                .isIn(ErrorCode.TOOL_CALL_FAILED, ErrorCode.TOOL_TIMEOUT);
                        assertThat(ex.getMessage()).contains("echo");
                    });
            assertThat(Duration.ofNanos(System.nanoTime() - startedAt))
                    .as("server 已死，调用应由 tool.call-timeout 兜底，不应无限挂起")
                    .isLessThan(Duration.ofSeconds(15));
        } finally {
            provider.closeAll();
        }
        awaitFixtureExit();
        assertThat(fixtureAlive()).isFalse();
    }

    private static McpProperties properties() {
        return properties(Map.of());
    }

    private static McpProperties properties(Map<String, String> env) {
        McpProperties.Server server = new McpProperties.Server(
                "fixture", true, McpServerTransport.STDIO,
                javaExecutable(),
                List.of("-cp", testClasspath(), "com.agent.agent.adapter.mcp.fixture.McpFixtureServer"),
                env, null, Map.of());
        return new McpProperties(true, true, Duration.ofSeconds(30), List.of(), List.of(server));
    }

    private static String javaExecutable() {
        boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        return Path.of(System.getProperty("java.home"), "bin", windows ? "java.exe" : "java")
                .toAbsolutePath().toString();
    }

    /**
     * Surefire 分叉时 {@code java.class.path} 通常是一个带 Class-Path manifest 的 booter jar，
     * 很短，直接传给子 JVM 即可；IDE 里跑则是完整的测试 classpath。
     */
    private static String testClasspath() {
        return System.getProperty("java.class.path", "");
    }

    /** 等 fixture 把 PID 写出来；写文件发生在 initialize 之前，正常只需几十毫秒。 */
    private static long awaitPid(Path pidFile) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (System.nanoTime() < deadline) {
            if (Files.isRegularFile(pidFile)) {
                String text = Files.readString(pidFile).trim();
                if (!text.isEmpty()) {
                    return Long.parseLong(text);
                }
            }
            Thread.sleep(50);
        }
        throw new AssertionError("fixture 没有写出 PID 文件：" + pidFile);
    }

    private static void awaitExit(ProcessHandle process) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (process.isAlive() && System.nanoTime() < deadline) {
            Thread.sleep(50);
        }
        assertThat(process.isAlive()).as("fixture 子进程应已退出").isFalse();
    }

    /** fixture 是本测试 JVM 的直接子进程；关闭 client 后它必须退出。 */
    private static boolean fixtureAlive() {
        return ProcessHandle.current().children().anyMatch(ProcessHandle::isAlive);
    }

    private static void awaitFixtureExit() throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (fixtureAlive() && System.nanoTime() < deadline) {
            Thread.sleep(100);
        }
    }
}
