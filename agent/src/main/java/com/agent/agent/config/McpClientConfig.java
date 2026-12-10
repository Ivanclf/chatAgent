package com.agent.agent.config;

import com.agent.agent.adapter.mcp.McpClientFactory;
import com.agent.agent.adapter.mcp.McpResultMapper;
import com.agent.agent.adapter.mcp.McpSchemaMapper;
import com.agent.agent.adapter.mcp.McpToolInvoker;
import com.agent.agent.adapter.mcp.SdkMcpClientFactory;
import com.agent.agent.config.properties.McpProperties;
import com.agent.agent.config.properties.ToolProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

/**
 * MCP 客户端装配。
 *
 * <p>只负责把「配置 → 客户端工厂 / 映射器 / 调用器」接起来；连接时机、工具注册与关闭归
 * {@code McpToolProvider}（M6-4，在启动末期执行），这样配置类里没有业务逻辑。
 *
 * <p>工厂本身不连接 server：{@code create} 只组装 transport，{@code initialize()}
 * 才真正起子进程或建 HTTP 连接。
 */
@Configuration(proxyBeanMethods = false)
public class McpClientConfig {

    @Bean
    public McpClientFactory mcpClientFactory(McpProperties mcpProperties, ToolProperties toolProperties) {
        return new SdkMcpClientFactory(mcpProperties, toolProperties);
    }

    @Bean
    public McpSchemaMapper mcpSchemaMapper(JsonMapper jsonMapper) {
        return new McpSchemaMapper(jsonMapper);
    }

    @Bean
    public McpResultMapper mcpResultMapper(JsonMapper jsonMapper) {
        return new McpResultMapper(jsonMapper);
    }

    @Bean
    public McpToolInvoker mcpToolInvoker(McpResultMapper mcpResultMapper) {
        return new McpToolInvoker(mcpResultMapper);
    }
}
