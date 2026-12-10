package com.agent.agent.application.chat;

import com.agent.agent.domain.model.AgentEvent;

import java.util.function.Consumer;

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

    /**
     * 流式对话：阻塞到整条流结束，每片增量通过 {@code sink} 实时交出去。
     *
     * <p>与 {@link #chat(ChatCommand)} 一样是阻塞调用，调用方负责给它一条线程（本项目用虚拟线程）。
     *
     * <p><b>事件约定</b>：
     * <ul>
     *   <li>正常时发 {@link AgentEvent.Reasoning} / {@link AgentEvent.Content}；</li>
     *   <li>模型要调工具时，发 {@link AgentEvent.ToolCallRequested}，且<b>这一轮不发</b>
     *       {@link AgentEvent.Done}——工具还没执行，done 由 {@code ReActLoop} 在最后一轮发，
     *       否则客户端会提前以为流结束了；</li>
     *   <li>没有工具调用的轮次，结尾恰好一个 {@link AgentEvent.Done}；</li>
     *   <li>出错时抛 {@code AgentException}，<b>不发</b> {@link AgentEvent.Failed}——错误码翻成
     *       SSE 只在一个地方做，避免两处各写一份。</li>
     * </ul>
     *
     * <p><b>客户端断开</b>：{@code sink} 抛出运行时异常即表示下游已断，
     * 实现必须立刻停止读上游并让异常继续上抛，别把它当成上游故障吞掉。
     *
     * @param command 已校验的消息列表（含本次可用工具）
     * @param sink    事件消费者；在实现方的读取线程上被调用
     */
    void chatStream(ChatCommand command, Consumer<AgentEvent> sink);
}
