package com.agent.agent.adapter.controller;

import com.agent.agent.application.chat.StreamAbortedException;
import com.agent.agent.common.exception.ErrorCode;
import com.agent.agent.domain.model.AgentEvent;
import com.agent.agent.domain.model.ToolCall;
import com.agent.agent.domain.model.ToolResult;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 守卫 {@link SseStreamBridge} 的状态机：收尾后忽略多余事件、写失败后持续拒绝、
 * 以及七种事件都能写出（sealed 穷举的映射不会在运行时炸）。
 */
class SseStreamBridgeTest {

    /** 只数帧，不碰真实响应。 */
    private static final class RecordingEmitter extends SseEmitter {
        private int sent;

        @Override
        public void send(SseEventBuilder builder) {
            sent++;
        }

        @Override
        public void complete() {
            // 测试里不需要真的收尾
        }
    }

    /** 每次写都像客户端已断开。 */
    private static final class BrokenEmitter extends SseEmitter {
        private int attempts;

        @Override
        public void send(SseEventBuilder builder) throws IOException {
            attempts++;
            throw new IOException("gone");
        }

        @Override
        public void complete() {
            throw new IllegalStateException("already closed");
        }
    }

    @Test
    void contentAndDoneAreWritten() {
        RecordingEmitter emitter = new RecordingEmitter();
        SseStreamBridge bridge = new SseStreamBridge(emitter);

        bridge.emit(new AgentEvent.Reasoning("想"));
        bridge.emit(new AgentEvent.Content("答"));
        bridge.emit(new AgentEvent.Done("stop"));

        assertThat(emitter.sent).isEqualTo(3);
    }

    @Test
    void eventsAfterDoneAreIgnored() {
        RecordingEmitter emitter = new RecordingEmitter();
        SseStreamBridge bridge = new SseStreamBridge(emitter);

        bridge.emit(new AgentEvent.Content("x"));
        bridge.emit(new AgentEvent.Done("stop"));
        bridge.emit(new AgentEvent.Content("late"));

        assertThat(emitter.sent).isEqualTo(2);
    }

    @Test
    void eventsAfterFailureAreIgnored() {
        RecordingEmitter emitter = new RecordingEmitter();
        SseStreamBridge bridge = new SseStreamBridge(emitter);

        bridge.fail(ErrorCode.LLM_UPSTREAM_ERROR, "boom");
        bridge.fail(ErrorCode.LLM_TIMEOUT, "again");

        assertThat(emitter.sent).isEqualTo(1);
    }

    @Test
    void writeFailureAbortsAndKeepsRejecting() {
        BrokenEmitter emitter = new BrokenEmitter();
        SseStreamBridge bridge = new SseStreamBridge(emitter);

        assertThatThrownBy(() -> bridge.emit(new AgentEvent.Content("x")))
                .isInstanceOf(StreamAbortedException.class);
        // 已经知道客户端走了，后续每次 emit 都要继续抛，让上游读循环停下来
        assertThatThrownBy(() -> bridge.emit(new AgentEvent.Content("y")))
                .isInstanceOf(StreamAbortedException.class);
        assertThat(emitter.attempts).isEqualTo(1);
    }

    @Test
    void failAfterAbortIsSilent() {
        BrokenEmitter emitter = new BrokenEmitter();
        SseStreamBridge bridge = new SseStreamBridge(emitter);

        assertThatThrownBy(() -> bridge.emit(new AgentEvent.Content("x")))
                .isInstanceOf(StreamAbortedException.class);

        assertThatCode(() -> bridge.fail(ErrorCode.LLM_UPSTREAM_ERROR, "boom"))
                .doesNotThrowAnyException();
        assertThat(emitter.attempts).isEqualTo(1);
    }

    @Test
    void completeSwallowsAlreadyClosedEmitter() {
        SseStreamBridge bridge = new SseStreamBridge(new BrokenEmitter());

        assertThatCode(bridge::complete).doesNotThrowAnyException();
    }

    @Test
    void heartbeatWritesCommentWhileStreamIsActive() {
        RecordingEmitter emitter = new RecordingEmitter();
        SseStreamBridge bridge = new SseStreamBridge(emitter);

        bridge.heartbeat();

        assertThat(emitter.sent).isEqualTo(1);
        assertThat(bridge.isClosed()).isFalse();
    }

    @Test
    void heartbeatIsIgnoredAfterDone() {
        RecordingEmitter emitter = new RecordingEmitter();
        SseStreamBridge bridge = new SseStreamBridge(emitter);
        bridge.emit(new AgentEvent.Done("stop"));

        bridge.heartbeat();

        assertThat(emitter.sent).isEqualTo(1);
    }

    @Test
    void heartbeatFailureMarksStreamAborted() {
        BrokenEmitter emitter = new BrokenEmitter();
        SseStreamBridge bridge = new SseStreamBridge(emitter);

        // 心跳失败不抛异常，只做标记；下一次业务事件才会让上游读循环停下来
        assertThatCode(bridge::heartbeat).doesNotThrowAnyException();
        assertThat(bridge.isClosed()).isTrue();
        assertThatThrownBy(() -> bridge.emit(new AgentEvent.Content("x")))
                .isInstanceOf(StreamAbortedException.class);
    }

    @Test
    void heartbeatIsIgnoredAfterComplete() {
        RecordingEmitter emitter = new RecordingEmitter();
        SseStreamBridge bridge = new SseStreamBridge(emitter);
        bridge.complete();

        bridge.heartbeat();

        assertThat(emitter.sent).isZero();
    }

    @Test
    void everyAgentEventTypeCanBeWritten() {
        List<AgentEvent> events = List.of(
                new AgentEvent.Reasoning("r"),
                new AgentEvent.Content("c"),
                new AgentEvent.ToolCallRequested(new ToolCall("call-1", "echo", Map.of("text", "hi"))),
                new AgentEvent.ToolCallFinished("call-1", ToolResult.ok("ok")),
                new AgentEvent.Citation("doc-1", "snip", 0.5),
                new AgentEvent.Done("stop"),
                new AgentEvent.Failed(ErrorCode.LLM_TIMEOUT.name(), "timeout"));

        for (AgentEvent event : events) {
            RecordingEmitter emitter = new RecordingEmitter();
            new SseStreamBridge(emitter).emit(event);
            assertThat(emitter.sent).as(event.getClass().getSimpleName()).isEqualTo(1);
        }
    }
}
