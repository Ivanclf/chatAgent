package com.agent.agent.application.chat;

import com.agent.agent.config.properties.PromptProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

/**
 * 服务端 system prompt 的来源。
 *
 * <p>启动时解析一次并缓存在字段里：提示词是配置，不该每次请求都读盘。
 * 解析顺序：{@code prompt.system} 非空 → 用它；否则读 {@code prompt.file}；
 * 都没有 / 文件不存在 / 内容为空白 → {@link Optional#empty()}，请求就不带 system 消息。
 *
 * <p>文件读失败（存在但读不出来）属于部署问题，启动期直接抛异常；文件不存在只记 warn，
 * 因为「不配提示词」本身是合法状态。
 */
@Component
public class SystemPromptProvider {

    private static final Logger log = LoggerFactory.getLogger(SystemPromptProvider.class);

    private final String systemPrompt;

    public SystemPromptProvider(PromptProperties properties, ResourceLoader resourceLoader) {
        this.systemPrompt = resolve(properties, resourceLoader);
    }

    /** 要注入到每条请求最前面的 system 文本；无提示词时为空。 */
    public Optional<String> systemPrompt() {
        return Optional.ofNullable(systemPrompt);
    }

    private static String resolve(PromptProperties properties, ResourceLoader resourceLoader) {
        if (properties == null) {
            return null;
        }
        if (!properties.system().isBlank()) {
            return properties.system().strip();
        }
        if (properties.file().isBlank()) {
            return null;
        }

        Resource resource = resourceLoader.getResource(properties.file());
        if (!resource.exists()) {
            log.warn("system prompt 模板不存在，按无提示词处理：{}", properties.file());
            return null;
        }
        try (InputStream in = resource.getInputStream()) {
            String text = new String(in.readAllBytes(), StandardCharsets.UTF_8).strip();
            return text.isEmpty() ? null : text;
        } catch (IOException e) {
            // 配了路径却读不出来：打包/权限问题，别带着半个提示词静默跑
            throw new IllegalStateException("system prompt 模板读取失败：" + properties.file(), e);
        }
    }
}
