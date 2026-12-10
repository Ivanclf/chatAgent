package com.agent.agent.adapter.tool.shell;

import com.agent.agent.config.properties.ToolProperties;
import com.agent.agent.domain.model.ToolResult;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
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
 * 用真实的 JDK 进程验证 {@link ShellTool}：退出码、合并输出、工作目录、超时杀进程、截断。
 *
 * <p>不用 mock 进程：这里要防的正是「真实起进程」才会出现的问题——管道不读会卡死、
 * 超时不杀会留孤儿、输出太大会撑爆上下文。命令统一用当前 JDK 的 {@code java}，
 * 不依赖 PATH 里的其它工具。
 */
class ShellToolTest {

    private static final boolean WINDOWS =
            System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");

    private static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(10);
    private static final int DEFAULT_MAX_OUTPUT = 8_000;

    @TempDir
    Path workDir;

    @Test
    void exposesMetadataAndValidSchema() {
        ShellTool tool = new ShellTool(properties(true, List.of(javaExecutable()), workDir,
                DEFAULT_TIMEOUT, DEFAULT_MAX_OUTPUT));

        assertThat(tool.name()).isEqualTo("run_command");
        assertThat(tool.description()).isNotBlank();

        JsonNode schema = JsonMapper.builder().build().readTree(tool.parametersSchema());
        assertThat(schema.path("type").asString()).isEqualTo("object");
        assertThat(schema.path("required").path(0).asString()).isEqualTo("command");
        assertThat(schema.path("properties").path("command").path("type").asString()).isEqualTo("string");
    }

    @Test
    void runsAllowedCommandAndMergesStdoutAndStderr() {
        ShellTool tool = tool();

        // -version 写的是 stderr：能读到就说明 redirectErrorStream 生效
        ToolResult result = tool.invoke(Map.of("command", quoted(javaExecutable()) + " -version"));

        assertThat(result.isError()).isFalse();
        assertThat(result.content()).startsWith("exit=0");
        assertThat(result.content().toLowerCase(Locale.ROOT)).contains("version");
    }

    @Test
    void nonZeroExitIsAnErrorResultNotAnException() {
        ShellTool tool = tool();

        ToolResult result = tool.invoke(Map.of("command",
                quoted(javaExecutable()) + " -XX:+NoSuchFlagForShellToolTest"));

        assertThat(result.isError()).isTrue();
        assertThat(result.content()).startsWith("exit=");
        assertThat(result.content()).doesNotStartWith("exit=0");
    }

    @Test
    void rejectsCommandOutsideAllowlist() {
        ShellTool tool = new ShellTool(properties(true, List.of("echo"), workDir,
                DEFAULT_TIMEOUT, DEFAULT_MAX_OUTPUT));

        ToolResult result = tool.invoke(Map.of("command", "rm -rf /"));

        assertThat(result.isError()).isTrue();
        assertThat(result.content()).contains("白名单").contains("rm").contains("echo");
    }

    @Test
    void rejectsShellMetacharactersBeforeAllowlistCheck() {
        ShellTool tool = tool();

        ToolResult result = tool.invoke(Map.of("command", quoted(javaExecutable()) + " -version | cat"));

        assertThat(result.isError()).isTrue();
        assertThat(result.content()).contains("shell 元字符");
    }

    @Test
    void missingCommandParameterIsAnErrorResult() {
        ShellTool tool = tool();

        assertThat(tool.invoke(Map.of()).content()).contains("command");
        assertThat(tool.invoke(Map.of("command", "  ")).isError()).isTrue();
    }

    @Test
    void appliesConfiguredWorkDir() {
        ShellTool tool = tool();

        ToolResult result = tool.invoke(Map.of("command",
                quoted(javaExecutable()) + " -XshowSettings:properties -version"));

        assertThat(result.isError()).isFalse();
        assertThat(result.content()).contains("user.dir = " + workDir.toAbsolutePath());
    }

    @Test
    void truncatesLongOutputAndSaysSo() {
        ShellTool tool = new ShellTool(properties(true, List.of(javaExecutable()), workDir,
                DEFAULT_TIMEOUT, 10));

        ToolResult result = tool.invoke(Map.of("command", quoted(javaExecutable()) + " -version"));

        assertThat(result.isError()).isFalse();
        assertThat(result.content()).contains("输出已截断");
    }

    @Test
    void killsProcessOnTimeout() {
        Assumptions.assumeTrue(sleepCommandAvailable(), "本机没有可用于超时测试的 sleep 命令");

        ShellTool tool = new ShellTool(properties(true, List.of(sleepCommandName()), workDir,
                Duration.ofMillis(300), DEFAULT_MAX_OUTPUT));

        long startedAt = System.nanoTime();
        ToolResult result = tool.invoke(Map.of("command", sleepCommand()));
        long elapsedMillis = (System.nanoTime() - startedAt) / 1_000_000;

        assertThat(result.isError()).isTrue();
        assertThat(result.content()).contains("未结束");
        assertThat(elapsedMillis).isLessThan(5_000);
    }

    @Test
    void failsAtStartupWhenWorkDirDoesNotExist() {
        Path missing = workDir.resolve("missing");

        assertThatThrownBy(() -> new ShellTool(properties(true, List.of(javaExecutable()), missing,
                DEFAULT_TIMEOUT, DEFAULT_MAX_OUTPUT)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("work-dir");
    }

    @Test
    void failsAtStartupWhenNothingIsAllowed() {
        assertThatThrownBy(() -> new ShellTool(properties(true, List.of(), workDir,
                DEFAULT_TIMEOUT, DEFAULT_MAX_OUTPUT)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("allowed-commands");
    }

    @Test
    void disablingTheToolMeansItShouldNotBeConstructed() {
        assertThatThrownBy(() -> new ShellTool(properties(false, List.of(javaExecutable()), workDir,
                DEFAULT_TIMEOUT, DEFAULT_MAX_OUTPUT)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("enabled");
    }

    private ShellTool tool() {
        return new ShellTool(properties(true, List.of(javaExecutable()), workDir,
                DEFAULT_TIMEOUT, DEFAULT_MAX_OUTPUT));
    }

    private static ToolProperties properties(boolean enabled, List<String> allowed, Path workDir,
                                             Duration timeout, int maxOutputChars) {
        return new ToolProperties(List.of(), 5, null, timeout, maxOutputChars,
                new ToolProperties.Shell(enabled, allowed, workDir.toString(), "UTF-8", 2_000));
    }

    private static String javaExecutable() {
        String executable = WINDOWS ? "java.exe" : "java";
        return Path.of(System.getProperty("java.home"), "bin", executable).toAbsolutePath().toString();
    }

    private static String quoted(String value) {
        return "\"" + value + "\"";
    }

    private static String sleepCommandName() {
        return WINDOWS ? "ping" : "sleep";
    }

    private static String sleepCommand() {
        return WINDOWS ? "ping -n 4 127.0.0.1" : "sleep 3";
    }

    private static boolean sleepCommandAvailable() {
        if (WINDOWS) {
            return Files.exists(Path.of("C:\\Windows\\System32\\ping.exe"));
        }
        return Files.isExecutable(Path.of("/bin/sleep")) || Files.isExecutable(Path.of("/usr/bin/sleep"));
    }
}
