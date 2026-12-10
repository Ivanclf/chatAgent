package com.agent.agent.adapter.mcp;

import com.agent.agent.common.exception.AgentException;
import com.agent.agent.common.exception.ErrorCode;
import com.agent.agent.domain.model.ToolResult;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpTransportException;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 守卫 MCP 调用的异常翻译：server 报错 → isError 结果；传输/超时 → 带码异常。 */
class McpToolInvokerTest {

    private final McpSyncClient client = mock(McpSyncClient.class);
    private final McpToolInvoker invoker =
            new McpToolInvoker(new McpResultMapper(JsonMapper.builder().build()));

    @Test
    void successfulCallMapsTextResult() {
        when(client.callTool(any())).thenReturn(
                new McpSchema.CallToolResult(List.of(new McpSchema.TextContent("目录内容")), false));
        invoker.bind("fs", client);

        ToolResult result = invoker.invoke("fs", "list_directory", Map.of("path", "."));

        assertThat(result.isError()).isFalse();
        assertThat(result.content()).isEqualTo("目录内容");
    }

    @Test
    void nullArgumentsBecomeEmptyMap() {
        when(client.callTool(any())).thenReturn(
                new McpSchema.CallToolResult(List.of(new McpSchema.TextContent("ok")), false));
        invoker.bind("fs", client);

        invoker.invoke("fs", "echo", null);

        ArgumentCaptor<McpSchema.CallToolRequest> captor =
                ArgumentCaptor.forClass(McpSchema.CallToolRequest.class);
        verify(client).callTool(captor.capture());
        assertThat(captor.getValue().name()).isEqualTo("echo");
        assertThat(captor.getValue().arguments()).isEmpty();
    }

    @Test
    void jsonRpcErrorBecomesAnErrorResultForTheModel() {
        when(client.callTool(any())).thenThrow(new McpError(
                new McpSchema.JSONRPCResponse.JSONRPCError(-32602, "invalid params", null)));
        invoker.bind("fs", client);

        ToolResult result = invoker.invoke("fs", "read_file", Map.of());

        assertThat(result.isError()).isTrue();
        assertThat(result.content()).contains("code=-32602", "invalid params");
    }

    @Test
    void transportFailureBecomesToolCallFailed() {
        when(client.callTool(any())).thenThrow(new McpTransportException("连接断了"));
        invoker.bind("fs", client);

        assertThatThrownBy(() -> invoker.invoke("fs", "read_file", Map.of()))
                .isInstanceOfSatisfying(AgentException.class, ex -> {
                    assertThat(ex.errorCode()).isEqualTo(ErrorCode.TOOL_CALL_FAILED);
                    assertThat(ex.getCause()).hasMessage("连接断了");
                });
    }

    @Test
    void timeoutBecomesToolTimeout() {
        when(client.callTool(any())).thenThrow(new IllegalStateException("Timeout on blocking read"));
        invoker.bind("fs", client);

        assertThatThrownBy(() -> invoker.invoke("fs", "read_file", Map.of()))
                .isInstanceOfSatisfying(AgentException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.TOOL_TIMEOUT));
    }

    @Test
    void unboundServerIsToolCallFailed() {
        assertThatThrownBy(() -> invoker.invoke("missing", "read_file", Map.of()))
                .isInstanceOfSatisfying(AgentException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.TOOL_CALL_FAILED));
    }

    @Test
    void unbindMakesFurtherCallsFail() {
        when(client.callTool(any())).thenReturn(
                new McpSchema.CallToolResult(List.of(new McpSchema.TextContent("ok")), false));
        invoker.bind("fs", client);
        invoker.unbind("fs");

        assertThatThrownBy(() -> invoker.invoke("fs", "echo", Map.of()))
                .isInstanceOf(AgentException.class);
    }
}
