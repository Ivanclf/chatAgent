package com.agent.agent.config;

import com.agent.agent.adapter.mcp.McpClientFactory;
import com.agent.agent.adapter.mcp.McpResultMapper;
import com.agent.agent.adapter.mcp.McpSchemaMapper;
import com.agent.agent.adapter.mcp.McpToolInvoker;
import com.agent.agent.adapter.mcp.SdkMcpClientFactory;
import com.agent.agent.config.properties.McpProperties;
import com.agent.agent.config.properties.ToolProperties;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

/** 守卫 MCP 客户端工厂的 Bean 接线：配置类存在，但不在启动期连接任何 server。 */
class McpClientConfigTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(McpClientConfig.class, PropertiesConfig.class);

    @Test
    void exposesTheSdkFactory() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(McpClientFactory.class)).isInstanceOf(SdkMcpClientFactory.class);
            assertThat(context).hasSingleBean(McpSchemaMapper.class);
            assertThat(context).hasSingleBean(McpResultMapper.class);
            assertThat(context).hasSingleBean(McpToolInvoker.class);
        });
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties({McpProperties.class, ToolProperties.class})
    static class PropertiesConfig {

        @Bean
        JsonMapper jsonMapper() {
            return JsonMapper.builder().build();
        }
    }
}
