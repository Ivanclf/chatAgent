package com.agent.agent.application.react;

import com.agent.agent.application.chat.ChatCommand;
import com.agent.agent.application.chat.ChatResult;
import com.agent.agent.application.chat.LlmClient;
import com.agent.agent.common.exception.AgentException;
import com.agent.agent.common.exception.ErrorCode;
import com.agent.agent.config.properties.ToolProperties;
import com.agent.agent.domain.model.AgentEvent;
import com.agent.agent.domain.model.Message;
import com.agent.agent.domain.model.ToolCall;
import com.agent.agent.domain.model.ToolResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * ReAct 循环：模型思考 → 调工具 → 看结果 → 再思考，直到它给出最终回答。
 *
 * <p><b>状态只活在这一轮请求里</b>：{@code messages} 是本地副本，工具调用与结果追加进去后
 * 随请求结束丢弃。客户端永远看不到 {@code role=tool} 的消息，也传不进来（{@code ChatService}
 * 会拒），所以历史仍然只由客户端持有（AGENT §7.5）。
 *
 * <p><b>终止条件只有三个</b>：
 * <ol>
 *   <li>模型不再要求调工具 → 正常返回 / 发 {@code done}；</li>
 *   <li>工具轮次超过 {@code tool.max-rounds} → 抛 {@code TOOL_LOOP_EXCEEDED}；</li>
 *   <li>下游断开 / 上游异常 → 原样上抛，由控制器收尾。</li>
 * </ol>
 *
 * <p><b>流式的 {@code done} 只发一次</b>：有工具调用的轮次里适配器不发 {@code done}
 * （这一轮还没完），由本类在最后一轮转发。见 {@code LlmClient#chatStream} 的约定。
 */
@Service
public class ReActLoop {

    private static final Logger log = LoggerFactory.getLogger(ReActLoop.class);

    private final LlmClient llmClient;
    private final ToolExecutor toolExecutor;
    private final ToolProperties properties;

    public ReActLoop(LlmClient llmClient, ToolExecutor toolExecutor, ToolProperties properties) {
        this.llmClient = Objects.requireNonNull(llmClient, "LlmClient 不能为空");
        this.toolExecutor = Objects.requireNonNull(toolExecutor, "ToolExecutor 不能为空");
        this.properties = Objects.requireNonNull(properties, "ToolProperties 不能为空");
    }

    /**
     * 执行一次同步对话，内部可能经历多轮工具调用。
     *
     * @param command 已校验的命令（含可用工具）
     * @return 最后一轮的模型回复；中间轮的工具调用不出现在返回值里
     * @throws AgentException 轮次超限、工具超时或工具实现抛异常
     */
    public ChatResult chat(ChatCommand command) {
        Objects.requireNonNull(command, "command 不能为空");

        List<Message> messages = new ArrayList<>(command.messages());
        int toolRounds = 0;

        while (true) {
            ChatResult result = llmClient.chat(command.withMessages(messages));
            List<ToolCall> calls = result.message().toolCalls();
            if (calls.isEmpty()) {
                return result;
            }
            if (toolRounds >= properties.maxRounds()) {
                throw loopExceeded();
            }
            toolRounds++;
            log.debug("ReAct 第 {} 轮：模型要求调用 {} 个工具", toolRounds, calls.size());

            messages.add(Message.assistantCallingTools(
                    result.message().content(), calls, result.message().reasoning()));
            int maxCalls = properties.maxCallsPerRound();
            if (calls.size() > maxCalls) {
                log.warn("模型单轮要求 {} 个工具调用，超过上限 {}，超出部分不执行", calls.size(), maxCalls);
            }
            for (int i = 0; i < calls.size(); i++) {
                ToolCall call = calls.get(i);
                // 超出上限的调用不执行：单轮条数直接放大最坏耗时（N × 超时），必须封顶。
                // 仍然回灌一条 role=tool 消息，让模型知道「为什么没执行」，而不是凭空消失。
                ToolResult toolResult = (i < maxCalls)
                        ? toolExecutor.execute(call)
                        : ToolResult.error(callsPerRoundExceeded(maxCalls));
                messages.add(Message.tool(call.id(), toolResult.content()));
            }
        }
    }

    /**
     * 执行一次流式对话：思考与答案增量实时交给 {@code sink}，工具结果也会作为事件推送。
     *
     * <p>客户端会在工具执行前先收到 {@code tool_call}、执行后收到 {@code tool_result}，
     * 所以「跑命令」这段等待是可见的，不是黑箱卡住。
     *
     * @param command 已校验的命令（含可用工具）
     * @param sink    事件消费者；抛异常表示客户端已断开，会立刻停止后续工具执行
     * @throws AgentException 轮次超限、工具超时或工具实现抛异常
     */
    public void stream(ChatCommand command, Consumer<AgentEvent> sink) {
        Objects.requireNonNull(command, "command 不能为空");
        Objects.requireNonNull(sink, "sink 不能为空");

        List<Message> messages = new ArrayList<>(command.messages());
        int toolRounds = 0;

        while (true) {
            List<ToolCall> calls = new ArrayList<>();
            // 工具轮次的 assistant 消息要把思考链与正文都带回上游：thinking 模式要求回传
            // reasoning_content，且模型「边说话边调工具」时说出的正文不能在下一轮凭空消失。
            StringBuilder reasoning = new StringBuilder();
            StringBuilder content = new StringBuilder();
            llmClient.chatStream(command.withMessages(messages), event -> {
                if (event instanceof AgentEvent.Reasoning reasoningEvent) {
                    reasoning.append(reasoningEvent.delta());
                    sink.accept(reasoningEvent);
                } else if (event instanceof AgentEvent.Content contentEvent) {
                    content.append(contentEvent.delta());
                    sink.accept(contentEvent);
                } else if (event instanceof AgentEvent.ToolCallRequested requested) {
                    calls.add(requested.call());
                    sink.accept(requested);
                } else if (event instanceof AgentEvent.Done done) {
                    // 有工具调用的轮次还没结束，done 由最后一轮发；这里吞掉，避免客户端提前收尾
                    if (calls.isEmpty()) {
                        sink.accept(done);
                    }
                } else {
                    sink.accept(event);
                }
            });

            if (calls.isEmpty()) {
                return; // 适配器已经在结尾发过 done
            }
            if (toolRounds >= properties.maxRounds()) {
                // 先把这轮调用补上错误结果，客户端不会看到「有 tool_call 没 tool_result」的断流
                for (ToolCall call : calls) {
                    sink.accept(new AgentEvent.ToolCallFinished(call.id(),
                            ToolResult.error("超过最大工具轮次（" + properties.maxRounds() + "），未执行")));
                }
                throw loopExceeded();
            }
            toolRounds++;
            log.debug("ReAct 第 {} 轮：模型要求调用 {} 个工具", toolRounds, calls.size());

            String roundReasoning = reasoning.isEmpty() ? null : reasoning.toString();
            messages.add(Message.assistantCallingTools(content.toString(), calls, roundReasoning));
            int maxCalls = properties.maxCallsPerRound();
            if (calls.size() > maxCalls) {
                log.warn("模型单轮要求 {} 个工具调用，超过上限 {}，超出部分不执行", calls.size(), maxCalls);
            }
            for (int i = 0; i < calls.size(); i++) {
                ToolCall call = calls.get(i);
                ToolResult toolResult;
                if (i >= maxCalls) {
                    // 不执行也要补 tool_result：这些 tool_call 已经推给客户端了，
                    // 少了结果前端会一直显示「执行中」。
                    toolResult = ToolResult.error(callsPerRoundExceeded(maxCalls));
                } else {
                    try {
                        toolResult = toolExecutor.execute(call);
                    } catch (AgentException e) {
                        // 客户端已经看到 tool_call：本次与后续没执行的调用都要补一条错误结果，
                        // 否则前端会留下永远转圈的「执行中」，直到 error 事件到达。
                        for (int pending = i; pending < calls.size(); pending++) {
                            sink.accept(new AgentEvent.ToolCallFinished(calls.get(pending).id(),
                                    ToolResult.error("工具调用失败，未完成：" + e.getMessage())));
                        }
                        throw e;
                    }
                }
                sink.accept(new AgentEvent.ToolCallFinished(call.id(), toolResult));
                messages.add(Message.tool(call.id(), toolResult.content()));
            }
        }
    }

    private AgentException loopExceeded() {
        return new AgentException(ErrorCode.TOOL_LOOP_EXCEEDED,
                "工具调用轮次超过上限（最多 " + properties.maxRounds() + " 轮）");
    }

    /** 单轮条数超限时回给模型的说明：不执行，但要让模型知道下一步该收窄。 */
    private static String callsPerRoundExceeded(int maxCalls) {
        return "单轮工具调用超过上限（最多 " + maxCalls + " 个），本条未执行";
    }
}
