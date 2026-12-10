package com.agent.agent.application.chat;

/**
 * LLM 出站端口：application 定义，adapter 实现。
 *
 * <p>放这一层而不是 domain：它描述的是"应用需要外部模型提供什么"，
 * 不是业务概念；domain 只留 {@code Message} / {@code User} 这些模型。
 * 具体厂商的选择（{@code @ConditionalOnProperty} + {@code llm.provider}）在 adapter 里完成。
 */
public interface LlmClient {

    /**
     * 同步对话。
     *
     * @param command 已校验的消息列表
     * @return 模型回复与用量
     */
    ChatResult chat(ChatCommand command);
}
