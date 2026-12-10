package com.agent.agent.adapter.tool.shell;

import com.agent.agent.config.properties.ToolProperties;
import com.agent.agent.domain.model.ToolResult;
import com.agent.agent.domain.tool.Tool;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * 本地终端工具：执行<b>白名单内</b>的一条命令，把退出码与输出交给模型。
 *
 * <p>只在 {@code tool.shell.enabled=true} 时进容器。关闭时它不存在，
 * 模型在 {@code tools} 里看不到 {@code run_command}，也就不存在「调了被拒」这一层。
 *
 * <p><b>安全边界全在这一个类里，别往外挪</b>：
 * <ul>
 *   <li>不经过 shell（{@link CommandLine} 自己切参数），管道 / 重定向 / 变量 / 通配符一律拒绝；</li>
 *   <li>命令名必须在 {@code tool.shell.allowed-commands} 里（只比 argv[0]）；</li>
 *   <li>工作目录由配置固定，模型不能指定；</li>
 *   <li>超时到点杀<b>整棵进程树</b>——{@code mvn}、{@code git} 会派生孙进程，
 *       只杀父进程会留下孤儿继续跑。</li>
 * </ul>
 *
 * <p>超时、输出截断的<b>调用方策略</b>（{@code ToolExecutor}）不在这里；这个类自己也有一层
 * 超时，是为了保证即使没人管它，也不会留下一个跑不完的进程。
 *
 * <p>输出合并 stdout / stderr：模型看的是「这条命令发生了什么」，分开反而要它自己拼。
 * 退出码非零按正常结果返回（{@code isError=true}）——命令跑了、失败了，这是观察，
 * 不是「调用没发生」，后者才该抛异常。
 */
@Service
@ConditionalOnProperty(prefix = "tool.shell", name = "enabled", havingValue = "true")
public class ShellTool implements Tool {

    /** 工具名，同时是注册键与模型看到的 function name。 */
    public static final String NAME = "run_command";

    private static final Logger log = LoggerFactory.getLogger(ShellTool.class);

    private static final String PARAM_COMMAND = "command";

    private static final String DESCRIPTION = "在服务器本机执行一条终端命令，返回退出码与输出。"
            + "命令不经过 shell：不支持管道、重定向、变量和通配符；工作目录固定，不能切换。"
            + "只能执行白名单内的命令，不在清单里的会被拒绝。";

    private static final String PARAMETERS_SCHEMA = """
            {"type":"object",
             "properties":{"command":{"type":"string","description":"要执行的命令，例如 ls -la。命令名必须在白名单内；参数用空格分隔，含空格时用引号包住；不支持管道、重定向、变量展开与通配符"}},
             "required":["command"],
             "additionalProperties":false}
            """.strip();

    /** 进程退出后等读线程收尾的上限：孙进程攥着管道不放时不能无限等。 */
    private static final long DRAIN_JOIN_MILLIS = 1_000;

    /** 杀进程后等它真正退出的上限。 */
    private static final long KILL_JOIN_MILLIS = 2_000;

    /**
     * 结果里除命令输出之外的前缀预留：正常收尾的 {@code exit=<code>\n}（最多约 11 字符）、
     * 超时说明的「命令在 … 内未结束，已终止。」（约 23 字符）。留 32 够用，且不会让
     * 输出部分比 {@code tool.max-output-chars} 少太多。
     */
    private static final int RESULT_PREFIX_RESERVE = 32;

    private final Path workDir;
    private final Set<String> allowedCommands;
    private final List<String> allowedCommandsSorted;
    private final Charset charset;
    private final Duration timeout;
    private final int maxOutputChars;
    private final int maxCommandChars;

    public ShellTool(ToolProperties properties) {
        Objects.requireNonNull(properties, "ToolProperties 不能为空");
        ToolProperties.Shell shell = properties.shell();

        if (!shell.enabled()) {
            // 装配条件保证走不到这里；直接 new 出来属于编程错误，别让它静默可用
            throw new IllegalStateException("ShellTool 只在 tool.shell.enabled=true 时装配");
        }

        this.workDir = shell.workDirPath();
        if (!Files.isDirectory(workDir)) {
            throw new IllegalStateException("tool.shell.work-dir 不存在或不是目录：" + workDir);
        }

        this.allowedCommands = Set.copyOf(shell.allowedCommands());
        if (allowedCommands.isEmpty()) {
            // 「开了工具但一条命令都没允许」是配置错误：宁可起不来，也别让模型每条命令都撞墙
            throw new IllegalStateException(
                    "tool.shell.enabled=true 时必须配置 tool.shell.allowed-commands（空列表会导致所有命令被拒）");
        }
        this.allowedCommandsSorted = allowedCommands.stream().sorted().toList();

        this.charset = shell.outputCharset();
        this.timeout = properties.callTimeout();
        this.maxOutputChars = properties.maxOutputChars();
        this.maxCommandChars = shell.maxCommandChars();
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public String description() {
        return DESCRIPTION;
    }

    @Override
    public String parametersSchema() {
        return PARAMETERS_SCHEMA;
    }

    @Override
    public ToolResult invoke(Map<String, Object> arguments) {
        Object rawCommand = (arguments == null) ? null : arguments.get(PARAM_COMMAND);
        if (!(rawCommand instanceof String command) || command.isBlank()) {
            return ToolResult.error("缺少参数 command：需要一条要执行的命令，例如 ls -la");
        }

        CommandLine commandLine;
        try {
            commandLine = CommandLine.parse(command, maxCommandChars);
        } catch (InvalidCommandException e) {
            return ToolResult.error(e.getMessage());
        }

        if (!allowedCommands.contains(commandLine.executable())) {
            return ToolResult.error("命令不在白名单内：" + commandLine.executable()
                    + "（允许：" + String.join(", ", allowedCommandsSorted) + "）");
        }

        Process process;
        try {
            process = new ProcessBuilder(commandLine.argv())
                    .directory(workDir.toFile())
                    .redirectErrorStream(true)
                    .start();
        } catch (IOException e) {
            // 命令名确实存在但起不来（没权限、解释器缺失、路径写错）：这也是「没跑成」
            log.warn("启动终端命令失败：{}", commandLine.raw(), e);
            return ToolResult.error("命令启动失败：" + e.getMessage());
        }

        long startedAt = System.nanoTime();
        OutputCollector collector = new OutputCollector(process.getInputStream(), charset, outputBudget());
        Thread reader = Thread.ofVirtual().name("shell-output-" + process.pid()).start(collector);

        boolean finished;
        try {
            finished = process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            // 调用方（ToolExecutor）取消了这个任务：先杀进程，再把中断标志还回去
            kill(process);
            awaitDrain(reader);
            Thread.currentThread().interrupt();
            log.info("终端命令被中断：{}", commandLine.raw());
            return ToolResult.error("命令被中断：调用方超时或已取消");
        }

        if (!finished) {
            kill(process);
            awaitDrain(reader);
            log.warn("终端命令超时 {}：{}", timeout, commandLine.raw());
            return ToolResult.error("命令在 " + timeout.toMillis() + "ms 内未结束，已终止。\n"
                    + outputBlock(collector.text()));
        }

        awaitDrain(reader);
        int exitCode = process.exitValue();
        long elapsedMillis = (System.nanoTime() - startedAt) / 1_000_000;

        if (log.isInfoEnabled()) {
            // 审计在 ToolExecutor 里还会记一条带 userId 的；这里留命令本身，便于对照
            log.info("终端命令执行完毕：exit={}, {}ms, command={}", exitCode, elapsedMillis,
                    abbreviate(commandLine.raw()));
        }
        return new ToolResult("exit=" + exitCode + "\n" + outputBlock(collector.text()), exitCode != 0);
    }

    /** 无输出时给一句明确的占位，别让模型面对「exit=0 后面什么都没有」猜。 */
    private static String outputBlock(String output) {
        return output.isEmpty() ? "（无输出）" : output;
    }

    /**
     * 命令输出可用的字符数：从 {@code tool.max-output-chars} 里扣掉退出码 / 超时说明的前缀。
     *
     * <p>{@code ToolExecutor} 用同一个上限做兜底，这里多留一段就够保证最终结果整体不超限，
     * 不会被执行器再截一次。上限小到不够扣时就不扣（极端配置，交给执行器兜底）。
     */
    private int outputBudget() {
        return (maxOutputChars > RESULT_PREFIX_RESERVE * 2)
                ? maxOutputChars - RESULT_PREFIX_RESERVE
                : maxOutputChars;
    }

    /** 命令串进日志要截断，别让一条超长命令把日志刷爆。 */
    private static String abbreviate(String command) {
        return command.length() <= 200 ? command : command.substring(0, 200) + "…";
    }

    /**
     * 杀掉整棵进程树：先子孙、后父进程。
     *
     * <p>顺序不能反——父进程先死，孙进程会被 reparent 走，再按 {@code descendants()} 找就找不到了。
     */
    private static void kill(Process process) {
        process.descendants().forEach(ProcessHandle::destroyForcibly);
        process.destroyForcibly();
        try {
            process.waitFor(KILL_JOIN_MILLIS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void awaitDrain(Thread reader) {
        try {
            reader.join(DRAIN_JOIN_MILLIS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * 读子进程输出：只保留前 {@code maxChars} 个字符，其余继续读但丢弃。
     *
     * <p>「继续读」是必须的：不读管道，子进程写满缓冲区就会阻塞在 write 上，
     * 看起来像卡死，超时后还会被误判成「命令太慢」。
     */
    private static final class OutputCollector implements Runnable {

        private final InputStream input;
        private final Charset charset;
        private final int maxChars;
        private final StringBuilder kept = new StringBuilder();
        private long totalChars;

        private OutputCollector(InputStream input, Charset charset, int maxChars) {
            this.input = input;
            this.charset = charset;
            this.maxChars = maxChars;
        }

        @Override
        public void run() {
            try (Reader reader = new InputStreamReader(input, charset)) {
                char[] buffer = new char[4_096];
                int read;
                while ((read = reader.read(buffer)) != -1) {
                    synchronized (this) {
                        totalChars += read;
                        int room = maxChars - kept.length();
                        if (room > 0) {
                            kept.append(buffer, 0, Math.min(room, read));
                        }
                    }
                }
            } catch (IOException e) {
                // 进程被杀时管道会先断，这不影响已经读到的内容
                log.debug("读取终端输出时连接已断开", e);
            }
        }

        synchronized String text() {
            String output = kept.toString().stripTrailing();
            if (totalChars <= kept.length()) {
                return output;
            }
            return truncatedWithNote(output, totalChars, maxChars);
        }
    }

    /**
     * 按 {@code maxChars} 截断，并把「被截断了」的标注也算进这个上限里。
     *
     * <p>为什么标注也要占额度：{@code ToolExecutor} 用同一个 {@code tool.max-output-chars} 兜底，
     * 这里如果返回 {@code maxChars + 标注}，执行器会再截一次——把标注本身切掉，报出的总字符数
     * 也变成「标注后的长度」，模型看到的反而更糊涂。
     */
    private static String truncatedWithNote(String keptText, long totalChars, int maxChars) {
        int keep = keptText.length();
        String note = truncationNote(totalChars, keep);
        // 标注里「保留前 N」的位数会随 keep 变化，迭代几次即可收敛
        for (int attempt = 0; attempt < 4 && keep > 0 && keep + note.length() > maxChars; attempt++) {
            keep = Math.max(0, maxChars - note.length());
            note = truncationNote(totalChars, keep);
        }
        if (note.length() >= maxChars) {
            // 上限小到连标注都放不下（只可能出现在测试或极端配置里）：至少让模型知道被截断
            return note.substring(0, maxChars);
        }
        return keptText.substring(0, Math.min(keep, keptText.length())) + note;
    }

    private static String truncationNote(long totalChars, int keptChars) {
        return "\n…[输出已截断：共 " + totalChars + " 字符，仅保留前 " + keptChars + "]";
    }
}
