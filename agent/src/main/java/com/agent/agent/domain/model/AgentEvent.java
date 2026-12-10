package com.agent.agent.domain.model;

import java.util.Objects;

/**
 * 对话过程中向客户端推送的一个事件（SSE 分片内容）。
 *
 * <p>用 <b>sealed 接口</b>而不是「一个类 + 枚举 + 一堆可空字段」：
 * 七种事件携带的载荷互不相同（增量文本、工具调用、引用、终止原因、错误码），
 * 塞进同一个类就只能靠字段可空来表达「这个事件没有那个字段」，等于把校验推给每个读取方。
 * sealed 让 {@code switch} 能穷举编译期检查——以后加一种事件，所有分发处不补齐就编译不过。
 *
 * <p>与 SSE 事件名的对应（AGENT.md §8）：
 * <table>
 *   <caption>事件映射</caption>
 *   <tr><td>{@code reasoning}</td><td>{@link Reasoning}</td></tr>
 *   <tr><td>{@code content}</td><td>{@link Content}</td></tr>
 *   <tr><td>{@code tool_call}</td><td>{@link ToolCallRequested}</td></tr>
 *   <tr><td>{@code tool_result}</td><td>{@link ToolCallFinished}</td></tr>
 *   <tr><td>{@code citation}</td><td>{@link Citation}</td></tr>
 *   <tr><td>{@code done}</td><td>{@link Done}</td></tr>
 *   <tr><td>{@code error}</td><td>{@link Failed}</td></tr>
 * </table>
 *
 * <p>{@link Done} 与 {@link Failed} 互斥，且都是流的最后一个事件——流不能无声结束，
 * 否则客户端只能靠超时猜「是答完了还是断了」。
 */
public sealed interface AgentEvent {

    /** 思考链增量。与 {@link Content} 分开发，前端才能折叠展示。 */
    record Reasoning(String delta) implements AgentEvent {
        public Reasoning {
            Objects.requireNonNull(delta, "delta 不能为空");
        }
    }

    /** 答案增量。 */
    record Content(String delta) implements AgentEvent {
        public Content {
            Objects.requireNonNull(delta, "delta 不能为空");
        }
    }

    /** 模型要求调用某个工具。 */
    record ToolCallRequested(ToolCall call) implements AgentEvent {
        public ToolCallRequested {
            Objects.requireNonNull(call, "call 不能为空");
        }
    }

    /** 工具执行完毕，结果即将回灌给模型。 */
    record ToolCallFinished(String callId, ToolResult result) implements AgentEvent {
        public ToolCallFinished {
            if (callId == null || callId.isBlank()) {
                throw new IllegalArgumentException("callId 不能为空");
            }
            Objects.requireNonNull(result, "result 不能为空");
        }
    }

    /** RAG 引用来源：回答里的某句话出自哪个文档片段。 */
    record Citation(String docId, String snippet, double score) implements AgentEvent {
        public Citation {
            if (docId == null || docId.isBlank()) {
                throw new IllegalArgumentException("docId 不能为空");
            }
            Objects.requireNonNull(snippet, "snippet 不能为空");
        }
    }

    /** 正常结束，必发。{@code finishReason} 取上游原值（如 {@code stop} / {@code length}）。 */
    record Done(String finishReason) implements AgentEvent {
        public Done {
            if (finishReason == null || finishReason.isBlank()) {
                throw new IllegalArgumentException("finishReason 不能为空");
            }
        }
    }

    /**
     * 出错结束，与 {@link Done} 互斥。
     *
     * @param code 本项目错误码名（如 {@code LLM_UPSTREAM_ERROR}），不是上游原始报错
     */
    record Failed(String code, String message) implements AgentEvent {
        public Failed {
            if (code == null || code.isBlank()) {
                throw new IllegalArgumentException("code 不能为空");
            }
            Objects.requireNonNull(message, "message 不能为空");
        }
    }
}
