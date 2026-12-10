package com.agent.agent.adapter.controller;

import com.agent.agent.application.chat.StreamAbortedException;
import com.agent.agent.common.exception.ErrorCode;
import com.agent.agent.domain.model.AgentEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 把 {@link AgentEvent} 翻成 SSE 帧，并记住这条流已经以什么方式收尾。
 *
 * <p>状态只有两个，别混：
 * <ul>
 *   <li><b>finished</b>：已经发过 {@code done} 或 {@code error}，流逻辑上结束。
 *       之后再来的事件忽略——适配器多吐一片不该把已经收尾的连接写坏。</li>
 *   <li><b>aborted</b>：{@code emitter.send} 抛了 {@link IOException}，客户端走了。
 *       此后每次 {@code emit} 都继续抛 {@link StreamAbortedException}，让上层的读循环
 *       立刻停下来，而不是安静地继续读上游、白烧 token。</li>
 * </ul>
 *
 * <p>事件名与载荷严格按 AGENT §8：{@code reasoning}/{@code content} 是 {@code {"delta"}}，
 * {@code done} 是 {@code {"finishReason"}}，{@code error} 是 {@code {"code","message"}}；
 * {@code tool_call} / {@code tool_result} 由 M5 的 {@code ReActLoop} 产生。
 * {@code switch} 对 sealed 接口穷举，新增事件类型时这里不补齐就编译不过。
 */
final class SseStreamBridge {

    private static final Logger log = LoggerFactory.getLogger(SseStreamBridge.class);

    private final SseEmitter emitter;
    private final AtomicBoolean finished = new AtomicBoolean(false);
    private final AtomicBoolean aborted = new AtomicBoolean(false);
    private final AtomicBoolean completed = new AtomicBoolean(false);

    SseStreamBridge(SseEmitter emitter) {
        this.emitter = Objects.requireNonNull(emitter, "emitter 不能为空");
    }

    /**
     * 流是否已经结束：正常收尾、出错收尾、客户端断开、或连接已关闭。
     * 心跳线程靠它决定什么时候退出。
     */
    boolean isClosed() {
        return aborted.get() || finished.get() || completed.get();
    }

    /**
     * 发一个事件。
     *
     * @throws StreamAbortedException 客户端已断开（或此前已断开）
     */
    synchronized void emit(AgentEvent event) {
        if (aborted.get()) {
            throw new StreamAbortedException();
        }
        if (isClosed()) {
            log.warn("流已收尾，忽略多余事件：{}", event.getClass().getSimpleName());
            return;
        }
        try {
            emitter.send(toSse(event));
        } catch (IOException e) {
            aborted.set(true);
            throw new StreamAbortedException(e);
        }
        if (event instanceof AgentEvent.Done || event instanceof AgentEvent.Failed) {
            finished.set(true);
        }
    }

    /**
     * 发一条 SSE 注释帧（{@code :ping}），只为在长时间没有数据时保活连接。
     *
     * <p>按 SSE 规范，客户端必须忽略注释行；它不是业务事件，不影响 {@code done}/{@code error} 的语义。
     * 与 {@link #emit} 共用一个锁：心跳和数据不能交错写同一个响应。
     */
    synchronized void heartbeat() {
        if (isClosed()) {
            return;
        }
        try {
            emitter.send(SseEmitter.event().comment("ping"));
        } catch (IOException e) {
            // 心跳发现连接已断：标记掉，下一次 emit 就会让上游读循环停下来
            aborted.set(true);
            log.debug("SSE 心跳写失败，客户端可能已断开", e);
        }
    }

    /**
     * 发 {@code error} 事件收尾；已经收尾或客户端已走时什么都不做。
     *
     * <p>不抛异常：调用方正处在异常分支里，再抛会把原始错误盖掉。
     */
    void fail(ErrorCode code, String message) {
        if (isClosed()) {
            return;
        }
        try {
            emit(new AgentEvent.Failed(code.name(), message));
        } catch (RuntimeException e) {
            log.debug("写 error 事件失败（客户端可能已断开）", e);
        }
    }

    /** 关闭 SSE 连接；重复调用与「客户端已断开后调用」都不该抛。 */
    synchronized void complete() {
        completed.set(true);
        try {
            emitter.complete();
        } catch (RuntimeException e) {
            log.debug("SSE 收尾时连接已断开", e);
        }
    }

    private static SseEmitter.SseEventBuilder toSse(AgentEvent event) {
        return switch (event) {
            case AgentEvent.Reasoning e -> SseEmitter.event()
                    .name("reasoning").data(Map.of("delta", e.delta()));
            case AgentEvent.Content e -> SseEmitter.event()
                    .name("content").data(Map.of("delta", e.delta()));
            case AgentEvent.ToolCallRequested e -> SseEmitter.event()
                    .name("tool_call")
                    .data(Map.of("id", e.call().id(),
                            "name", e.call().name(),
                            "arguments", e.call().arguments()));
            case AgentEvent.ToolCallFinished e -> SseEmitter.event()
                    .name("tool_result")
                    .data(Map.of("id", e.callId(),
                            "result", e.result().content(),
                            "isError", e.result().isError()));
            case AgentEvent.Citation e -> SseEmitter.event()
                    .name("citation")
                    .data(Map.of("docId", e.docId(),
                            "snippet", e.snippet(),
                            "score", e.score()));
            case AgentEvent.Done e -> SseEmitter.event()
                    .name("done").data(Map.of("finishReason", e.finishReason()));
            case AgentEvent.Failed e -> SseEmitter.event()
                    .name("error").data(Map.of("code", e.code(), "message", e.message()));
        };
    }
}
