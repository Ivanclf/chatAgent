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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 守卫 {@link ReActLoop}：轮次上限、消息追加顺序、流式事件顺序，以及 done 只发一次。
 *
 * <p>模型与工具都换成替身：这里测的是「循环怎么走」，不是「上游协议怎么解析」。
 */
@ExtendWith(MockitoExtension.class)
class ReActLoopTest {

    @Mock
    private LlmClient llmClient;

    @Mock
    private ToolExecutor toolExecutor;

    private ReActLoop loop(int maxRounds) {
        return loop(maxRounds, 4);
    }

    private ReActLoop loop(int maxRounds, int maxCallsPerRound) {
        return new ReActLoop(llmClient, toolExecutor,
                new ToolProperties(List.of(), maxRounds, maxCallsPerRound, Duration.ofSeconds(5), 8_000, null));
    }

    private static ToolCall call(String id) {
        return new ToolCall(id, "run_command", Map.of("command", "ls"));
    }

    private static ChatResult reply(String content) {
        return new ChatResult(Message.assistant(content, null), ChatResult.Usage.empty(), "stop");
    }

    private static ChatResult wantsTools(ToolCall... calls) {
        return new ChatResult(Message.assistantCallingTools(List.of(calls), null),
                ChatResult.Usage.empty(), "tool_calls");
    }

    @Test
    void returnsDirectlyWhenModelDoesNotCallTools() {
        ChatResult expected = reply("你好");
        when(llmClient.chat(any(ChatCommand.class))).thenReturn(expected);

        ChatResult actual = loop(2).chat(new ChatCommand(List.of(Message.user("hi"))));

        assertThat(actual).isSameAs(expected);
        verifyNoInteractions(toolExecutor);
        verify(llmClient, times(1)).chat(any(ChatCommand.class));
    }

    @Test
    void executesToolAndFeedsResultBack() {
        ToolCall call = call("c1");
        when(llmClient.chat(any(ChatCommand.class))).thenReturn(wantsTools(call), reply("done"));
        when(toolExecutor.execute(call)).thenReturn(ToolResult.ok("out"));

        ChatResult result = loop(3).chat(new ChatCommand(List.of(Message.user("hi"))));

        assertThat(result.message().content()).isEqualTo("done");

        ArgumentCaptor<ChatCommand> captor = ArgumentCaptor.forClass(ChatCommand.class);
        verify(llmClient, times(2)).chat(captor.capture());
        List<Message> secondRound = captor.getAllValues().get(1).messages();
        assertThat(secondRound).hasSize(3);
        assertThat(secondRound.get(1).role()).isEqualTo(Message.Role.ASSISTANT);
        assertThat(secondRound.get(1).toolCalls()).containsExactly(call);
        assertThat(secondRound.get(2).role()).isEqualTo(Message.Role.TOOL);
        assertThat(secondRound.get(2).toolCallId()).isEqualTo("c1");
        assertThat(secondRound.get(2).content()).isEqualTo("out");
    }

    @Test
    void executesMultipleCallsInOrder() {
        ToolCall first = call("a");
        ToolCall second = call("b");
        when(llmClient.chat(any(ChatCommand.class))).thenReturn(wantsTools(first, second), reply("done"));
        when(toolExecutor.execute(first)).thenReturn(ToolResult.ok("A"));
        when(toolExecutor.execute(second)).thenReturn(ToolResult.ok("B"));

        loop(3).chat(new ChatCommand(List.of(Message.user("hi"))));

        InOrder order = inOrder(toolExecutor);
        order.verify(toolExecutor).execute(first);
        order.verify(toolExecutor).execute(second);

        ArgumentCaptor<ChatCommand> captor = ArgumentCaptor.forClass(ChatCommand.class);
        verify(llmClient, times(2)).chat(captor.capture());
        List<Message> secondRound = captor.getAllValues().get(1).messages();
        assertThat(secondRound).filteredOn(m -> m.role() == Message.Role.TOOL)
                .extracting(Message::toolCallId, Message::content)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("a", "A"),
                        org.assertj.core.groups.Tuple.tuple("b", "B"));
    }

    @Test
    void failsAfterMaxToolRounds() {
        when(llmClient.chat(any(ChatCommand.class))).thenReturn(wantsTools(call("c1")));
        when(toolExecutor.execute(any(ToolCall.class))).thenReturn(ToolResult.ok("out"));

        assertThatThrownBy(() -> loop(2).chat(new ChatCommand(List.of(Message.user("hi")))))
                .isInstanceOfSatisfying(AgentException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.TOOL_LOOP_EXCEEDED));

        // 允许 2 轮工具调用；第 3 次模型仍要调工具时直接失败，不再执行
        verify(toolExecutor, times(2)).execute(any(ToolCall.class));
        verify(llmClient, times(3)).chat(any(ChatCommand.class));
    }

    @Test
    void toolFailurePropagates() {
        ToolCall call = call("c1");
        when(llmClient.chat(any(ChatCommand.class))).thenReturn(wantsTools(call));
        when(toolExecutor.execute(call)).thenThrow(new AgentException(ErrorCode.TOOL_TIMEOUT));

        assertThatThrownBy(() -> loop(3).chat(new ChatCommand(List.of(Message.user("hi")))))
                .isInstanceOfSatisfying(AgentException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.TOOL_TIMEOUT));
    }

    @Test
    void streamEmitsToolCallToolResultAndSingleDone() {
        ToolCall call = call("c1");
        AtomicInteger round = new AtomicInteger();
        doAnswer(invocation -> {
            Consumer<AgentEvent> sink = invocation.getArgument(1);
            if (round.getAndIncrement() == 0) {
                sink.accept(new AgentEvent.Reasoning("想"));
                sink.accept(new AgentEvent.Content("先看看"));
                sink.accept(new AgentEvent.ToolCallRequested(call));
            } else {
                sink.accept(new AgentEvent.Content("答"));
                sink.accept(new AgentEvent.Done("stop"));
            }
            return null;
        }).when(llmClient).chatStream(any(ChatCommand.class), any());
        when(toolExecutor.execute(call)).thenReturn(ToolResult.ok("out"));

        List<AgentEvent> events = new ArrayList<>();
        loop(3).stream(new ChatCommand(List.of(Message.user("hi"))), events::add);

        assertThat(events).extracting(event -> event.getClass().getSimpleName())
                .containsExactly("Reasoning", "Content", "ToolCallRequested", "ToolCallFinished", "Content", "Done");
        assertThat(events.get(3)).isInstanceOfSatisfying(AgentEvent.ToolCallFinished.class, finished -> {
            assertThat(finished.callId()).isEqualTo("c1");
            assertThat(finished.result().content()).isEqualTo("out");
            assertThat(finished.result().isError()).isFalse();
        });
        assertThat(events.get(5)).isInstanceOfSatisfying(AgentEvent.Done.class,
                done -> assertThat(done.finishReason()).isEqualTo("stop"));

        // 第二轮请求里的 assistant 消息必须带上第一轮累积的思考链（DeepSeek thinking 模式的硬要求）
        ArgumentCaptor<ChatCommand> captor = ArgumentCaptor.forClass(ChatCommand.class);
        verify(llmClient, times(2)).chatStream(captor.capture(), any());
        Message assistant = captor.getAllValues().get(1).messages().get(1);
        assertThat(assistant.role()).isEqualTo(Message.Role.ASSISTANT);
        assertThat(assistant.reasoning()).isEqualTo("想");
    }

    @Test
    void streamSwallowsDoneFromAToolCallingRound() {
        ToolCall call = call("c1");
        AtomicInteger round = new AtomicInteger();
        doAnswer(invocation -> {
            Consumer<AgentEvent> sink = invocation.getArgument(1);
            if (round.getAndIncrement() == 0) {
                // 适配器的防御测试：即使这一轮多发了一个 done，也不能让客户端提前收尾
                sink.accept(new AgentEvent.ToolCallRequested(call));
                sink.accept(new AgentEvent.Done("tool_calls"));
            } else {
                sink.accept(new AgentEvent.Done("stop"));
            }
            return null;
        }).when(llmClient).chatStream(any(ChatCommand.class), any());
        when(toolExecutor.execute(call)).thenReturn(ToolResult.ok("out"));

        List<AgentEvent> events = new ArrayList<>();
        loop(3).stream(new ChatCommand(List.of(Message.user("hi"))), events::add);

        assertThat(events).filteredOn(event -> event instanceof AgentEvent.Done)
                .singleElement()
                .isInstanceOfSatisfying(AgentEvent.Done.class,
                        done -> assertThat(done.finishReason()).isEqualTo("stop"));
    }

    @Test
    void streamKeepsAssistantContentInHistoryBeforeToolCalls() {
        // 模型边说话边调工具时，正文与 tool_calls 都要回放给下一轮；只留 tool_calls 会让
        // 模型在下一轮「没说过刚才那句话」，与客户端已经看到的内容对不上。
        ToolCall call = call("c1");
        AtomicInteger round = new AtomicInteger();
        doAnswer(invocation -> {
            Consumer<AgentEvent> sink = invocation.getArgument(1);
            if (round.getAndIncrement() == 0) {
                sink.accept(new AgentEvent.Content("我先看看目录"));
                sink.accept(new AgentEvent.ToolCallRequested(call));
            } else {
                sink.accept(new AgentEvent.Content("答"));
                sink.accept(new AgentEvent.Done("stop"));
            }
            return null;
        }).when(llmClient).chatStream(any(ChatCommand.class), any());
        when(toolExecutor.execute(call)).thenReturn(ToolResult.ok("out"));

        loop(3).stream(new ChatCommand(List.of(Message.user("hi"))), events -> { });

        ArgumentCaptor<ChatCommand> captor = ArgumentCaptor.forClass(ChatCommand.class);
        verify(llmClient, times(2)).chatStream(captor.capture(), any());
        Message assistant = captor.getAllValues().get(1).messages().get(1);
        assertThat(assistant.role()).isEqualTo(Message.Role.ASSISTANT);
        assertThat(assistant.content()).isEqualTo("我先看看目录");
        assertThat(assistant.toolCalls()).containsExactly(call);
    }

    @Test
    void streamGivesPendingCallsAnErrorResultWhenAToolFails() {
        // 流式里工具抛异常（超时 / 工具实现炸了）时，客户端已经收到 tool_call；
        // 不能让它悬空，否则前端会一直显示「执行中」。
        ToolCall first = call("c1");
        ToolCall second = call("c2");
        doAnswer(invocation -> {
            Consumer<AgentEvent> sink = invocation.getArgument(1);
            sink.accept(new AgentEvent.ToolCallRequested(first));
            sink.accept(new AgentEvent.ToolCallRequested(second));
            return null;
        }).when(llmClient).chatStream(any(ChatCommand.class), any());
        when(toolExecutor.execute(first)).thenThrow(new AgentException(ErrorCode.TOOL_TIMEOUT, "工具超时"));

        List<AgentEvent> events = new ArrayList<>();

        assertThatThrownBy(() -> loop(3).stream(new ChatCommand(List.of(Message.user("hi"))), events::add))
                .isInstanceOfSatisfying(AgentException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.TOOL_TIMEOUT));

        // 第一个真正失败、第二个没执行：两个都要有 isError=true 的 tool_result
        assertThat(events).filteredOn(event -> event instanceof AgentEvent.ToolCallFinished)
                .hasSize(2)
                .allSatisfy(event -> assertThat(((AgentEvent.ToolCallFinished) event).result().isError()).isTrue());
        assertThat(events).last().isInstanceOf(AgentEvent.ToolCallFinished.class);
        verify(toolExecutor, times(1)).execute(any(ToolCall.class));
    }

    @Test
    void streamFailsAfterMaxRoundsButAnswersPendingCalls() {
        ToolCall first = call("c1");
        ToolCall second = call("c2");
        AtomicInteger round = new AtomicInteger();
        doAnswer(invocation -> {
            Consumer<AgentEvent> sink = invocation.getArgument(1);
            sink.accept(new AgentEvent.ToolCallRequested(round.getAndIncrement() == 0 ? first : second));
            return null;
        }).when(llmClient).chatStream(any(ChatCommand.class), any());
        when(toolExecutor.execute(first)).thenReturn(ToolResult.ok("ok"));

        List<AgentEvent> events = new ArrayList<>();

        assertThatThrownBy(() -> loop(1).stream(new ChatCommand(List.of(Message.user("hi"))), events::add))
                .isInstanceOfSatisfying(AgentException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.TOOL_LOOP_EXCEEDED));

        // 第二轮没有执行，但也要给 c2 补一条错误结果，客户端不会看到悬空的 tool_call
        assertThat(events.get(events.size() - 1)).isInstanceOfSatisfying(AgentEvent.ToolCallFinished.class,
                finished -> {
                    assertThat(finished.callId()).isEqualTo("c2");
                    assertThat(finished.result().isError()).isTrue();
                    assertThat(finished.result().content()).contains("超过最大工具轮次");
                });
    }

    @Test
    void syncCapsCallsPerRoundAndExplainsWhy() {
        ToolCall first = call("c1");
        ToolCall second = call("c2");
        ToolCall third = call("c3");
        when(llmClient.chat(any(ChatCommand.class))).thenReturn(
                wantsTools(first, second, third), reply("done"));
        when(toolExecutor.execute(first)).thenReturn(ToolResult.ok("A"));
        when(toolExecutor.execute(second)).thenReturn(ToolResult.ok("B"));

        ChatResult result = loop(3, 2).chat(new ChatCommand(List.of(Message.user("hi"))));

        assertThat(result.message().content()).isEqualTo("done");
        verify(toolExecutor).execute(first);
        verify(toolExecutor).execute(second);
        verify(toolExecutor, never()).execute(third);

        ArgumentCaptor<ChatCommand> captor = ArgumentCaptor.forClass(ChatCommand.class);
        verify(llmClient, times(2)).chat(captor.capture());
        List<Message> secondRound = captor.getAllValues().get(1).messages();
        assertThat(secondRound).filteredOn(message -> message.role() == Message.Role.TOOL)
                .hasSize(3)
                .extracting(Message::toolCallId)
                .containsExactly("c1", "c2", "c3");
        assertThat(secondRound).filteredOn(message -> message.role() == Message.Role.TOOL)
                .extracting(Message::content)
                .anySatisfy(content -> assertThat(content).contains("单轮工具调用超过上限"));
    }

    @Test
    void streamCapsCallsPerRoundAndStillAnswersEveryToolCall() {
        ToolCall first = call("c1");
        ToolCall second = call("c2");
        ToolCall third = call("c3");
        AtomicInteger round = new AtomicInteger();
        doAnswer(invocation -> {
            Consumer<AgentEvent> sink = invocation.getArgument(1);
            if (round.getAndIncrement() == 0) {
                sink.accept(new AgentEvent.ToolCallRequested(first));
                sink.accept(new AgentEvent.ToolCallRequested(second));
                sink.accept(new AgentEvent.ToolCallRequested(third));
            } else {
                sink.accept(new AgentEvent.Done("stop"));
            }
            return null;
        }).when(llmClient).chatStream(any(ChatCommand.class), any());
        when(toolExecutor.execute(first)).thenReturn(ToolResult.ok("A"));
        when(toolExecutor.execute(second)).thenReturn(ToolResult.ok("B"));

        List<AgentEvent> events = new ArrayList<>();
        loop(3, 2).stream(new ChatCommand(List.of(Message.user("hi"))), events::add);

        verify(toolExecutor, never()).execute(third);
        List<AgentEvent.ToolCallFinished> finished = events.stream()
                .filter(AgentEvent.ToolCallFinished.class::isInstance)
                .map(AgentEvent.ToolCallFinished.class::cast)
                .toList();
        assertThat(finished).hasSize(3);
        assertThat(finished).extracting(AgentEvent.ToolCallFinished::callId)
                .containsExactly("c1", "c2", "c3");
        assertThat(finished.get(2).result().isError()).isTrue();
        assertThat(finished.get(2).result().content()).contains("单轮工具调用超过上限");
        // 超限的调用也补了结果，done 仍然只有最后一条
        assertThat(events).filteredOn(event -> event instanceof AgentEvent.Done).hasSize(1);
        assertThat(events.get(events.size() - 1)).isInstanceOf(AgentEvent.Done.class);
    }
}
