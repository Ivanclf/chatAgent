package com.agent.agent.config.properties;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Objects;

/**
 * {@code tool.*} 配置载体：本地工具的轮次与护栏，以及终端工具的白名单。
 *
 * <p>M5 只有 {@code run_command} 一个工具，但超时 / 输出上限 / 轮次属于<b>调用方</b>策略
 * （{@code ToolExecutor}、{@code ReActLoop}），不挂在工具实现里——M6 的 MCP 工具直接复用。
 *
 * <p>终端工具默认关闭：{@code tool.shell.enabled=false} 时它根本不会注册，
 * 模型在 {@code tools} 列表里看不到，也就不存在「拒绝了调用」这一步。
 *
 * @param allowedTools   允许模型调用的工具名；空 = 不额外限制（按注册结果）
 * @param maxRounds      一次请求里「模型 → 工具」的最大轮次
 * @param maxCallsPerRound 单轮里最多执行几个工具调用；超出部分不执行，直接给模型错误结果
 * @param callTimeout    单次工具调用的硬超时（执行器中断 + 工具内杀进程共用）
 * @param maxOutputChars 工具输出保留的最大字符数，超出截断
 * @param shell          终端工具配置
 */
@ConfigurationProperties(prefix = "tool")
public record ToolProperties(List<String> allowedTools, Integer maxRounds, Integer maxCallsPerRound,
                             Duration callTimeout, Integer maxOutputChars, Shell shell) {

    /** 默认轮次：够「看一眼 → 再确认一眼」，又不至于让一次请求无限烧 token。 */
    public static final int DEFAULT_MAX_ROUNDS = 5;

    /**
     * 默认单轮调用条数：模型偶尔会一次要求读多个文件，4 条够用；
     * MCP 接进来后，单轮条数直接放大最坏耗时（N × 超时），必须有上限。
     */
    public static final int DEFAULT_MAX_CALLS_PER_ROUND = 4;

    /** 默认单次调用超时。 */
    public static final Duration DEFAULT_CALL_TIMEOUT = Duration.ofSeconds(15);

    /** 默认输出上限：约 8000 字，够看清一条命令的结果，不会把上下文撑爆。 */
    public static final int DEFAULT_MAX_OUTPUT_CHARS = 8_000;

    public ToolProperties {
        allowedTools = normalizeNames(allowedTools);
        maxRounds = (maxRounds == null || maxRounds <= 0) ? DEFAULT_MAX_ROUNDS : maxRounds;
        maxCallsPerRound = (maxCallsPerRound == null || maxCallsPerRound <= 0)
                ? DEFAULT_MAX_CALLS_PER_ROUND
                : maxCallsPerRound;
        callTimeout = (callTimeout == null || callTimeout.isZero() || callTimeout.isNegative())
                ? DEFAULT_CALL_TIMEOUT
                : callTimeout;
        maxOutputChars = (maxOutputChars == null || maxOutputChars <= 0)
                ? DEFAULT_MAX_OUTPUT_CHARS
                : maxOutputChars;
        shell = (shell == null) ? Shell.disabled() : shell;
    }

    /**
     * 工具名是否允许调用。
     *
     * <p>空清单表示「不额外限制」：能调到什么由注册结果决定（注册本身是显式配置出来的），
     * 这里再拦一层是为了以后加工具时不用改 {@code ReActLoop}。
     */
    public boolean isToolAllowed(String name) {
        return allowedTools.isEmpty() || allowedTools.contains(name);
    }

    /**
     * 终端工具配置。
     *
     * @param enabled         是否注册 {@code run_command}
     * @param allowedCommands 允许执行的命令（比 argv[0]，即命令名，不是整行）
     * @param workDir         命令的工作目录；{@code enabled=true} 时在启动期校验存在
     * @param charset         读子进程输出的编码；Windows 控制台常是 GBK
     * @param maxCommandChars 单条命令的长度上限
     */
    public record Shell(Boolean enabled, List<String> allowedCommands, String workDir,
                        String charset, Integer maxCommandChars) {

        /** 单条命令默认长度上限，防止模型把整段脚本塞进一个参数。 */
        public static final int DEFAULT_MAX_COMMAND_CHARS = 2_000;

        public Shell {
            enabled = Boolean.TRUE.equals(enabled);
            allowedCommands = normalizeNames(allowedCommands);
            workDir = (workDir == null || workDir.isBlank())
                    ? System.getProperty("user.dir")
                    : workDir.strip();

            String charsetName = (charset == null || charset.isBlank())
                    ? StandardCharsets.UTF_8.name()
                    : charset.strip();
            try {
                // 存规范名：配置写 utf8 / UTF-8 都能用，且非法名在启动期就失败，不留到第一次调用
                charset = Charset.forName(charsetName).name();
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("tool.shell.charset 不是受支持的字符集：" + charsetName, e);
            }

            maxCommandChars = (maxCommandChars == null || maxCommandChars <= 0)
                    ? DEFAULT_MAX_COMMAND_CHARS
                    : maxCommandChars;
        }

        /** 关闭状态：终端工具不注册。 */
        public static Shell disabled() {
            return new Shell(false, List.of(), null, null, null);
        }

        /** 工作目录的绝对路径；存在性由 {@code ShellTool} 在启动期校验。 */
        public Path workDirPath() {
            return Path.of(workDir).toAbsolutePath().normalize();
        }

        /** 读子进程输出用的字符集。 */
        public Charset outputCharset() {
            return Charset.forName(charset);
        }
    }

    private static List<String> normalizeNames(List<String> names) {
        if (names == null || names.isEmpty()) {
            return List.of();
        }
        return names.stream()
                .filter(Objects::nonNull)
                .map(String::strip)
                .filter(name -> !name.isEmpty())
                .distinct()
                .toList();
    }
}
