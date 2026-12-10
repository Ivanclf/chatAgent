package com.agent.agent.adapter.mcp;

import com.agent.agent.config.properties.McpProperties;
import io.modelcontextprotocol.client.McpSyncClient;

/**
 * 按配置创建一个尚未初始化的 MCP 同步客户端。
 *
 * <p>接口只为测试替身存在：{@code McpToolProvider} 依赖它而不是直接 {@code new}
 * 真实 transport，这样启动/关闭/失败语义都能在单测里覆盖，不用起子进程。
 *
 * <p>实现约定：{@link #create} 只组装对象，<b>不</b>连接 server、<b>不</b>启动子进程；
 * 真正的握手发生在调用方执行 {@link McpSyncClient#initialize()} 时。
 */
public interface McpClientFactory {

    /**
     * @param server 已通过 {@code McpProperties} 校验的 server 配置
     * @return 未初始化的客户端
     */
    McpSyncClient create(McpProperties.Server server);
}
