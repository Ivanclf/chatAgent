package com.agent.agent.domain.model;

import java.util.List;
import java.util.Objects;

/**
 * 一条对话消息（发送给模型、或从模型收到的）。
 *
 * @param role       说话者
 * @param content    正文；ASSISTANT 只调工具时为空串
 * @param reasoning  思考链；无则为 null，**回灌上游时要剔除**
 * @param toolCalls  本次要发起的工具调用；仅 ASSISTANT 可非空
 * @param toolCallId 仅 TOOL 使用：这条结果对应哪次调用
 */
public record Message(Role role, String content, String reasoning,
                      List<ToolCall> toolCalls, String toolCallId) {

    /** 说话者。取值与 OpenAI 兼容协议的 role 一一对应。 */
    public enum Role {
        SYSTEM,
        USER,
        ASSISTANT,
        TOOL
    }

    public Message {
        Objects.requireNonNull(role, "role 不能为空");
        Objects.requireNonNull(content, "content 不能为空；无文本请传空字符串");
        reasoning = (reasoning == null || reasoning.isBlank()) ? null : reasoning;
        toolCalls = (toolCalls == null) ? List.of() : List.copyOf(toolCalls);

        if (role == Role.TOOL) {
            if (toolCallId == null || toolCallId.isBlank()) {
                throw new IllegalArgumentException("role=TOOL 的消息必须带 toolCallId");
            }
        } else if (toolCallId != null) {
            throw new IllegalArgumentException("只有 role=TOOL 的消息可以带 toolCallId，实际 role=" + role);
        }

        if (role != Role.ASSISTANT && !toolCalls.isEmpty()) {
            throw new IllegalArgumentException("只有 role=ASSISTANT 的消息可以带 toolCalls，实际 role=" + role);
        }

        if ((role == Role.SYSTEM || role == Role.USER) && content.isBlank()) {
            throw new IllegalArgumentException(role + " 消息的 content 不能为空白");
        }

        if (role == Role.ASSISTANT && content.isBlank() && toolCalls.isEmpty()) {
            throw new IllegalArgumentException("ASSISTANT 消息既没有正文也没有 toolCalls，等于空回复");
        }
    }

    /** 系统提示词。由服务端拼（模板 + RAG 召回）。 */
    public static Message system(String content) {
        return new Message(Role.SYSTEM, content, null, List.of(), null);
    }

    /** 用户消息。 */
    public static Message user(String content) {
        return new Message(Role.USER, content, null, List.of(), null);
    }

    /**
     * 模型的普通回答。
     *
     * @param reasoning 思考链，模型不支持时传 null
     */
    public static Message assistant(String content, String reasoning) {
        return new Message(Role.ASSISTANT, content, reasoning, List.of(), null);
    }

    /** 模型决定调工具（常见于正文为空、只有 tool_calls 的响应）。 */
    public static Message assistantCallingTools(List<ToolCall> toolCalls, String reasoning) {
        return new Message(Role.ASSISTANT, "", reasoning, toolCalls, null);
    }

    /**
     * 模型边说话边调工具：正文与 {@code toolCalls} 同时存在。
     *
     * <p>{@code ReActLoop} 回放同步响应时用：既保留模型说的话，也保留它要调的调用，
     * 不能只留一半。
     */
    public static Message assistantCallingTools(String content, List<ToolCall> toolCalls, String reasoning) {
        return new Message(Role.ASSISTANT, content == null ? "" : content, reasoning, toolCalls, null);
    }

    /** 工具执行结果回灌给模型的那条消息。 */
    public static Message tool(String toolCallId, String content) {
        return new Message(Role.TOOL, content, null, List.of(), toolCallId);
    }

    /** 是否在请求调工具。{@code ReActLoop} 用它判断是继续循环还是收尾。 */
    public boolean hasToolCalls() {
        return !toolCalls.isEmpty();
    }
}
