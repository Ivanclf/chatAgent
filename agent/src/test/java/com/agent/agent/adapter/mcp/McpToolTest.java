package com.agent.agent.adapter.mcp;

import com.agent.agent.domain.model.ToolResult;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 守卫 {@link McpTool} 的委托：名字 / 描述 / schema 原样，调用转给 invoker。 */
class McpToolTest {

    @Test
    void delegatesMetadataAndInvoke() {
        McpSyncClient client = mock(McpSyncClient.class);
        when(client.callTool(any())).thenReturn(
                new McpSchema.CallToolResult(List.of(new McpSchema.TextContent("ok")), false));
        McpToolInvoker invoker = new McpToolInvoker(
                new McpResultMapper(JsonMapper.builder().build()));
        invoker.bind("fs", client);

        McpTool tool = new McpTool("fs", new McpToolInfo("echo", "回显", "{\"type\":\"object\"}"), invoker);

        assertThat(tool.name()).isEqualTo("echo");
        assertThat(tool.description()).isEqualTo("回显");
        assertThat(tool.parametersSchema()).isEqualTo("{\"type\":\"object\"}");
        assertThat(tool.source()).isEqualTo("mcp:fs");

        ToolResult result = tool.invoke(Map.of("text", "hi"));

        assertThat(result.content()).isEqualTo("ok");
        ArgumentCaptor<McpSchema.CallToolRequest> captor =
                ArgumentCaptor.forClass(McpSchema.CallToolRequest.class);
        verify(client).callTool(captor.capture());
        assertThat(captor.getValue().name()).isEqualTo("echo");
        assertThat(captor.getValue().arguments()).containsEntry("text", "hi");
    }
}
