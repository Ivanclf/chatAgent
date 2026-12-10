package com.agent.agent.config.properties;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * {@code prompt.*}：服务端自己的系统提示词。
 *
 * <p>优先级：{@link #system()} 非空 → 用它；否则读 {@link #file()}；两者都空 → 不发
 * {@code system} 消息（等价 M3 行为）。
 *
 * <p>客户端传来的 {@code system} 消息一律拒绝（见 {@code ChatRequest}），
 * 提示词只能由服务端提供，避免被覆盖。
 *
 * @param system 直接写在配置里的提示词（方便本机调试或临时覆盖）
 * @param file   提示词模板路径，支持 {@code classpath:} 前缀，如 {@code classpath:prompts/system.md}
 */
@ConfigurationProperties(prefix = "prompt")
public record PromptProperties(String system, String file) {

    public PromptProperties {
        system = (system == null) ? "" : system;
        file = (file == null) ? "" : file;
    }
}
