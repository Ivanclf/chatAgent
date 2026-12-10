package com.agent.agent.adapter.api;

import com.agent.agent.application.chat.ChatCommand;
import com.agent.agent.application.chat.ChatResult;
import com.agent.agent.domain.model.AgentEvent;

import java.util.function.Consumer;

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

    /**
     * 流式对话：阻塞到整条流结束，增量经 {@code sink} 实时交出。
     *
     * <p>事件约定与异常行为见 {@code LlmClient#chatStream}：正常发 reasoning / content；
     * 模型要调工具时发 {@code ToolCallRequested} 且<b>不发</b> done（由 {@code ReActLoop}
     * 在最后一轮发）；错误以异常上抛，由上层翻译。
     *
     * @param command 已校验的消息列表（含本次可用工具）
     * @param sink    事件消费者
     */
    void chatStream(ChatCommand command, Consumer<AgentEvent> sink);
}
