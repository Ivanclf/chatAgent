package com.agent.agent.config;

import com.agent.agent.domain.tool.Tool;
import com.agent.agent.domain.tool.ToolRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;

/**
 * 工具装配：把容器里所有本地 {@link Tool} 收进同一个 {@link ToolRegistry}。
 *
 * <p>注册表是 domain 的具体类（无 Spring 注解），由这里声明成单例；本地工具实现自己决定
 * 是否进容器（例如 {@code ShellTool} 用 {@code @ConditionalOnProperty} 跟着
 * {@code tool.shell.enabled} 走），所以这个类不需要知道有哪些工具。
 *
 * <p>M6 起还有第二条来源：{@code McpToolProvider} 在启动末期把 MCP server 的
 * {@code tools/list} 包装成 {@link Tool}，通过同一个 {@link ToolRegistry#register} 注册。
 * 两条来源共用重名 / 名字 / 描述 / schema 校验，不静默覆盖。
 *
 * <p>重名、名字非法、描述或 schema 为空都在启动期抛异常（{@link ToolRegistry#register}），
 * 不留到第一次对话才在模型面前失败。
 */
@Configuration(proxyBeanMethods = false)
public class ToolConfig {

    /**
     * 注册全部工具 Bean。
     *
     * @param tools 容器里的工具实现；没有工具时是空列表，注册表为空
     */
    @Bean
    public ToolRegistry toolRegistry(List<Tool> tools) {
        ToolRegistry registry = new ToolRegistry();
        tools.forEach(registry::register);
        return registry;
    }
}
