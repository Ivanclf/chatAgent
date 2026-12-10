package com.agent.agent.adapter.mcp;

import com.agent.agent.common.exception.AgentException;
import com.agent.agent.common.exception.ErrorCode;
import com.agent.agent.domain.model.ToolResult;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpTransportException;

import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeoutException;

/**
 * 执行一次 MCP {@code tools/call}，并把结果 / 异常翻译成本项目的口径。
 *
 * <p><b>两类失败要分清</b>（与 {@code ToolExecutor} 的约定一致）：
 * <ul>
 *   <li>server 明确回了 JSON-RPC 错误（参数不对、工具内部报错）→ {@code isError=true} 的结果，
 *       模型能看到原因并自己改参数；</li>
 *   <li>传输断了 / 超时 / 没绑定 → {@link AgentException}，这不是模型能修的问题。</li>
 * </ul>
 *
 * <p>白名单与审计不在这里：注册期白名单在 {@code McpToolProvider}，调用期白名单 / 超时 /
 * 截断 / 审计在 {@code ToolExecutor}。
 */
public final class McpToolInvoker {

    private final McpResultMapper resultMapper;
    private final Map<String, McpSyncClient> clients = new ConcurrentHashMap<>();

    public McpToolInvoker(McpResultMapper resultMapper) {
        this.resultMapper = Objects.requireNonNull(resultMapper, "McpResultMapper 不能为空");
    }

    /** server 初始化成功后绑定；同名 server 覆盖没有意义，但调用方已保证名字唯一。 */
    public void bind(String server, McpSyncClient client) {
        clients.put(Objects.requireNonNull(server, "server 不能为空"),
                Objects.requireNonNull(client, "client 不能为空"));
    }

    /** 关停时先解绑，避免关闭后的 client 还被请求线程取到。 */
    public void unbind(String server) {
        if (server != null) {
            clients.remove(server);
        }
    }

    /**
     * @param server    配置里的 server 名
     * @param toolName  MCP 原名
     * @param arguments 已解析的参数；null 按空对象处理（模型不传参数时）
     */
    public ToolResult invoke(String server, String toolName, Map<String, Object> arguments) {
        Objects.requireNonNull(server, "server 不能为空");
        Objects.requireNonNull(toolName, "toolName 不能为空");

        McpSyncClient client = clients.get(server);
        if (client == null) {
            throw new AgentException(ErrorCode.TOOL_CALL_FAILED, "MCP server 未连接：" + server);
        }

        Map<String, Object> safeArguments = (arguments == null) ? Map.of() : arguments;
        try {
            McpSchema.CallToolResult result = client.callTool(
                    new McpSchema.CallToolRequest(toolName, safeArguments));
            return resultMapper.toToolResult(result);
        } catch (McpError e) {
            // server 收到了请求、明确回了错误：让模型看到原因，可能换个参数就能成
            return ToolResult.error("MCP 工具返回错误：" + describe(e));
        } catch (McpTransportException e) {
            throw new AgentException(ErrorCode.TOOL_CALL_FAILED,
                    "MCP 工具 " + toolName + " 调用失败（传输层）", e);
        } catch (RuntimeException e) {
            if (isTimeout(e)) {
                throw new AgentException(ErrorCode.TOOL_TIMEOUT, "MCP 工具 " + toolName + " 调用超时", e);
            }
            throw new AgentException(ErrorCode.TOOL_CALL_FAILED,
                    "MCP 工具 " + toolName + " 调用失败", e);
        }
    }

    private static String describe(McpError error) {
        McpSchema.JSONRPCResponse.JSONRPCError jsonRpcError = error.getJsonRpcError();
        if (jsonRpcError == null) {
            return String.valueOf(error.getMessage());
        }
        return "code=" + jsonRpcError.code() + "，message=" + jsonRpcError.message();
    }

    /**
     * SDK 的超时表现不稳定：可能是 {@link TimeoutException}，也可能是
     * {@code Mono.block(Duration)} 抛的「Timeout on blocking read」。按 cause 链识别，
     * 识别不了就按普通失败处理——外层 {@code ToolExecutor} 还有自己的硬超时兜底。
     */
    private static boolean isTimeout(Throwable error) {
        for (Throwable current = error; current != null; current = current.getCause()) {
            if (current instanceof TimeoutException) {
                return true;
            }
            String message = current.getMessage();
            if (current instanceof IllegalStateException
                    && message != null
                    && message.toLowerCase(Locale.ROOT).contains("timeout")) {
                return true;
            }
        }
        return false;
    }
}
