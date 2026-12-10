package com.agent.agent.application.react;

import com.agent.agent.adapter.tool.shell.ShellTool;
import com.agent.agent.common.exception.AgentException;
import com.agent.agent.common.exception.ErrorCode;
import com.agent.agent.config.properties.ToolProperties;
import com.agent.agent.domain.model.ToolCall;
import com.agent.agent.domain.model.ToolResult;
import com.agent.agent.domain.tool.Tool;
import com.agent.agent.domain.tool.ToolRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 守卫 {@link ToolExecutor} 的护栏：白名单、超时、截断，以及「哪些失败是结果、哪些是异常」。
 *
 * <p>超时用例故意让工具忽略中断：正常工具（{@code ShellTool}）会自己到点返回错误结果，
 * 执行器多等的 2s 宽限只针对「不响应中断」的工具。
 */
class ToolExecutorTest {

    private static final Duration CALL_TIMEOUT = Duration.ofMillis(200);

    private ToolRegistry registry;
    private ToolExecutor executor;

    @BeforeEach
    void setUp() {
        registry = new ToolRegistry();
        executor = new ToolExecutor(registry, properties(List.of(), 20));
    }

    @AfterEach
    void tearDown() {
        executor.shutdown();
    }

    @Test
    void returnsToolResultAndTruncatesLongOutput() {
        registry.register(tool("run_command", args -> ToolResult.ok("x".repeat(100))));

        ToolResult result = executor.execute(call("run_command"));

        assertThat(result.isError()).isFalse();
        assertThat(result.content()).startsWith("x".repeat(20));
        assertThat(result.content()).contains("工具输出已截断").contains("共 100 字符");
        // 截断后不应保留原文剩余部分
        assertThat(result.content()).doesNotContain("x".repeat(21));
    }

    @Test
    void unknownToolIsAnErrorResultNotAnException() {
        ToolResult result = executor.execute(call("not_registered"));

        assertThat(result.isError()).isTrue();
        assertThat(result.content()).contains("工具不存在").contains("not_registered");
    }

    @Test
    void toolOutsideAllowedListIsAnErrorResult() {
        registry.register(tool("run_command", args -> ToolResult.ok("ok")));
        ToolExecutor restricted = new ToolExecutor(registry, properties(List.of("other"), 20));

        try {
            ToolResult result = restricted.execute(call("run_command"));

            assertThat(result.isError()).isTrue();
            assertThat(result.content()).contains("允许清单");
        } finally {
            restricted.shutdown();
        }
    }

    @Test
    void toolThatThrowsBecomesToolCallFailed() {
        registry.register(tool("boom", args -> {
            throw new IllegalStateException("工具内部炸了");
        }));

        assertThatThrownBy(() -> executor.execute(call("boom")))
                .isInstanceOfSatisfying(AgentException.class, ex -> {
                    assertThat(ex.errorCode()).isEqualTo(ErrorCode.TOOL_CALL_FAILED);
                    assertThat(ex.getCause()).hasMessage("工具内部炸了");
                });
    }

    @Test
    void toolThatThrowsAgentExceptionKeepsItsCode() {
        registry.register(tool("mcp_timeout", args -> {
            throw new AgentException(ErrorCode.TOOL_TIMEOUT, "MCP 工具超时");
        }));

        // MCP 调用器已经翻译好的码不能被执行器再改写成 TOOL_CALL_FAILED
        assertThatThrownBy(() -> executor.execute(call("mcp_timeout")))
                .isInstanceOfSatisfying(AgentException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.TOOL_TIMEOUT));
    }

    @Test
    void toolIgnoringInterruptBecomesToolTimeout() {
        registry.register(tool("stuck", args -> {
            try {
                Thread.sleep(3_000);
            } catch (InterruptedException e) {
                // 故意不响应中断，模拟「工具实现有 bug」
            }
            return ToolResult.ok("too late");
        }));

        long startedAt = System.nanoTime();
        assertThatThrownBy(() -> executor.execute(call("stuck")))
                .isInstanceOfSatisfying(AgentException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.TOOL_TIMEOUT));
        long elapsedMillis = (System.nanoTime() - startedAt) / 1_000_000;

        // 超时 = call-timeout(200ms) + 宽限(2s)，不该等到工具自己睡完 3s
        assertThat(elapsedMillis).isLessThan(3_000);
    }

    @Test
    void passesArgumentsThroughToTheTool() {
        registry.register(tool("echo", args -> ToolResult.ok(String.valueOf(args.get("command")))));

        ToolResult result = executor.execute(new ToolCall("c1", "echo", Map.of("command", "ls -la")));

        assertThat(result.content()).isEqualTo("ls -la");
    }

    @Test
    void doesNotTruncateAnAlreadyTruncatedShellResultAgain(@TempDir Path workDir) {
        // ShellTool 与 ToolExecutor 用同一个 tool.max-output-chars。工具已经按上限截断并加了标注时，
        // 执行器不能再截一次：否则标注被切掉，报出的总字符数也变成「标注后的长度」。
        ToolProperties properties = new ToolProperties(List.of(), 5, null, Duration.ofSeconds(10), 80,
                new ToolProperties.Shell(true, List.of(javaExecutable()), workDir.toString(), "UTF-8", 2_000));
        ToolRegistry shellRegistry = new ToolRegistry();
        shellRegistry.register(new ShellTool(properties));
        ToolExecutor shellExecutor = new ToolExecutor(shellRegistry, properties);

        try {
            ToolResult result = shellExecutor.execute(new ToolCall("c1", ShellTool.NAME,
                    Map.of("command", "\"" + javaExecutable() + "\" -version")));

            assertThat(result.content()).contains("输出已截断");
            assertThat(result.content()).doesNotContain("工具输出已截断");
            assertThat(result.content().length()).isLessThanOrEqualTo(80);
        } finally {
            shellExecutor.shutdown();
        }
    }

    private static String javaExecutable() {
        boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        return Path.of(System.getProperty("java.home"), "bin", windows ? "java.exe" : "java")
                .toAbsolutePath().toString();
    }

    private static ToolProperties properties(List<String> allowedTools, int maxOutputChars) {
        return new ToolProperties(allowedTools, 5, null, CALL_TIMEOUT, maxOutputChars, null);
    }

    private static ToolCall call(String name) {
        return new ToolCall("call-1", name, Map.of());
    }

    private static Tool tool(String name, Function<Map<String, Object>, ToolResult> body) {
        return new Tool() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public String description() {
                return name + " 的说明";
            }

            @Override
            public String parametersSchema() {
                return "{}";
            }

            @Override
            public ToolResult invoke(Map<String, Object> arguments) {
                return body.apply(arguments);
            }
        };
    }
}
