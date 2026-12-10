package com.agent.agent.application.react;

import com.agent.agent.common.exception.AgentException;
import com.agent.agent.common.exception.ErrorCode;
import com.agent.agent.common.security.UserContext;
import com.agent.agent.config.properties.ToolProperties;
import com.agent.agent.domain.model.ToolCall;
import com.agent.agent.domain.model.ToolResult;
import com.agent.agent.domain.tool.Tool;
import com.agent.agent.domain.tool.ToolRegistry;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 工具调用的统一入口：查表 → 白名单 → 超时 → 截断 → 审计。
 *
 * <p>这些策略<b>不放进</b> {@link Tool} 实现：M6 的 MCP 工具也要同一套，
 * 放进每个工具里就得各写一遍，且总会漏一个。工具只负责「怎么执行」。
 *
 * <p><b>两种失败要分清</b>（AGENT §5.4）：
 * <ul>
 *   <li>工具跑完了但报错（命令退出码非零、白名单拒绝）→ 返回 {@code isError=true} 的结果，
 *       模型能看到原因并自己改；</li>
 *   <li>调用压根没跑成（工具名不存在、工具线程不响应中断、工具抛异常）→ 抛
 *       {@link AgentException}，带上 {@code TOOL_*} 码。</li>
 * </ul>
 *
 * <p>超时采用「两段式」：工具自己按 {@code tool.call-timeout} 收尾（{@code ShellTool} 会杀进程
 * 并返回一条错误结果）；执行器再多等 {@link #TIMEOUT_GRACE} 才判超时。这样正常超时走的是
 * 「模型看到原因」的那条路，只有工具真的不响应中断才升级成 504。
 *
 * <p>审计日志带 {@code userId}：流式请求里 {@code UserContext} 不会自动跨线程，
 * 由 {@code ChatController} 在建连线程取好、在推流线程里 set/clear（见该类注释）。
 */
@Component
public class ToolExecutor {

    private static final Logger log = LoggerFactory.getLogger(ToolExecutor.class);

    /**
     * 工具自身超时之后的宽限：{@code ShellTool} 到点会杀进程并返回错误结果，
     * 这条路径需要一点时间写结果。超过宽限还没回来，说明工具没响应中断。
     */
    static final Duration TIMEOUT_GRACE = Duration.ofSeconds(2);

    /** 审计日志里参数最多保留的字符数：命令可能很长，别把日志刷爆。 */
    private static final int MAX_LOGGED_ARGUMENTS = 200;

    private final ToolRegistry registry;
    private final ToolProperties properties;
    private final ExecutorService executor;

    public ToolExecutor(ToolRegistry registry, ToolProperties properties) {
        this.registry = Objects.requireNonNull(registry, "ToolRegistry 不能为空");
        this.properties = Objects.requireNonNull(properties, "ToolProperties 不能为空");
        // 一次调用一条虚拟线程：工具是阻塞 IO（起进程 / 走网络），不需要线程池
        this.executor = Executors.newVirtualThreadPerTaskExecutor();
    }

    /**
     * 执行一次工具调用。
     *
     * @param call 模型发起的调用
     * @return 工具结果；输出超过 {@code tool.max-output-chars} 会被截断
     * @throws AgentException 工具不存在 / 超时 / 抛异常
     */
    public ToolResult execute(ToolCall call) {
        Objects.requireNonNull(call, "ToolCall 不能为空");

        String userId = UserContext.currentUserId().orElse("unknown");
        // 查一次表：日志里要带工具来源（local / mcp:xxx），但白名单与「不存在」的判断仍归 invoke
        Tool tool = registry.contains(call.name()) ? registry.get(call.name()) : null;
        String source = (tool == null) ? "unknown" : String.valueOf(tool.source());
        long startedAt = System.nanoTime();
        try {
            ToolResult result = invoke(call, tool);
            log.info("工具调用完成：user={}, tool={}, source={}, args={}, isError={}, {}ms",
                    userId, call.name(), source, abbreviate(call.arguments()),
                    result.isError(), elapsedMillis(startedAt));
            return truncate(result);
        } catch (AgentException e) {
            log.warn("工具调用失败：user={}, tool={}, source={}, args={}, code={}, {}ms",
                    userId, call.name(), source, abbreviate(call.arguments()),
                    e.errorCode(), elapsedMillis(startedAt));
            throw e;
        }
    }

    private ToolResult invoke(ToolCall call, Tool tool) {
        if (tool == null) {
            // 模型编了个不存在的工具名：这是观察结果，不是服务端故障，让它换个工具再试
            return ToolResult.error("工具不存在：" + call.name());
        }
        if (!properties.isToolAllowed(call.name())) {
            return ToolResult.error("工具不在允许清单内：" + call.name());
        }

        Future<ToolResult> future = executor.submit(() -> tool.invoke(call.arguments()));
        long waitMillis = properties.callTimeout().plus(TIMEOUT_GRACE).toMillis();
        try {
            return future.get(waitMillis, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            throw new AgentException(ErrorCode.TOOL_TIMEOUT,
                    "工具 " + call.name() + " 超过 " + properties.callTimeout() + " 仍未返回，已放弃", e);
        } catch (InterruptedException e) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw new AgentException(ErrorCode.TOOL_CALL_FAILED, "工具调用被中断", e);
        } catch (ExecutionException e) {
            // 工具自己抛了异常。MCP 调用器会抛出带码的 AgentException（如 TOOL_TIMEOUT），
            // 原样上抛保住码；其它异常（代码 bug 或依赖不可用）才按服务端错误收场。
            if (e.getCause() instanceof AgentException agentException) {
                throw agentException;
            }
            throw new AgentException(ErrorCode.TOOL_CALL_FAILED,
                    "工具 " + call.name() + " 执行失败", e.getCause());
        }
    }

    /** 兜底截断：M6 的 MCP 工具不一定自己限长，出口统一收一次。 */
    private ToolResult truncate(ToolResult result) {
        int max = properties.maxOutputChars();
        if (result.content().length() <= max) {
            return result;
        }
        return new ToolResult(result.content().substring(0, max)
                + "\n…[工具输出已截断：共 " + result.content().length() + " 字符，仅保留前 " + max + "]",
                result.isError());
    }

    private static long elapsedMillis(long startedAt) {
        return (System.nanoTime() - startedAt) / 1_000_000;
    }

    private static String abbreviate(Map<String, Object> arguments) {
        String text = String.valueOf(arguments);
        return text.length() <= MAX_LOGGED_ARGUMENTS ? text : text.substring(0, MAX_LOGGED_ARGUMENTS) + "…";
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }
}
