package com.agent.agent.adapter.api;

import com.agent.agent.application.chat.ChatCommand;
import com.agent.agent.application.chat.ChatResult;

/**
 * 一家模型厂商的调用契约。
 *
 * <p>实现类由 {@code llm.providers.<vendor>.enabled} 通过 {@code @ConditionalOnProperty}
 * 决定是否加载；{@code ApiFactory} 按 {@link #provider()} 建索引。
 * 新增厂商 = 新增一个实现类 + 一段配置，工厂与上层不用改。
 */
public interface Api {

    /** 厂商业务名，与 {@code llm.providers.<vendor>} 的键一致，如 {@code deepseek}。 */
    String provider();

    /**
     * 非流式对话。
     *
     * @param command 已校验的消息列表
     * @return 模型回复与用量
     */
    ChatResult chat(ChatCommand command);
}
