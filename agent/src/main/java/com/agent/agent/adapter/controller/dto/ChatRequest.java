package com.agent.agent.adapter.controller.dto;

import com.agent.agent.common.exception.AgentException;
import com.agent.agent.common.exception.ErrorCode;
import com.agent.agent.domain.model.Message;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 对话请求体：{@code {"messages":[{"role":"user","content":"..."}]}}。
 *
 * <p>只暴露 {@code role} / {@code content}，不暴露 {@code reasoning} / {@code toolCalls}：
 * 历史由客户端持有，但客户端不该能伪造工具调用或思考链。形状不对在这里就拦成
 * {@code CHAT_MESSAGES_INVALID}，不留给 {@code ChatService} 去猜。
 *
 * @param messages 完整历史；非空、最后一条必须是 user（最后一条由 {@code ChatService} 校验）
 */
public record ChatRequest(List<@Valid ChatMessage> messages) {

    /**
     * 转成领域消息。
     *
     * @throws AgentException {@link ErrorCode#CHAT_MESSAGES_INVALID} 列表为空 / 含空元素 / role 不认识
     */
    public List<Message> toMessages() {
        if (messages == null || messages.isEmpty()) {
            throw new AgentException(ErrorCode.CHAT_MESSAGES_INVALID, "messages 不能为空");
        }
        List<Message> result = new ArrayList<>(messages.size());
        for (ChatMessage message : messages) {
            if (message == null) {
                throw new AgentException(ErrorCode.CHAT_MESSAGES_INVALID, "messages 不能包含空元素");
            }
            result.add(message.toMessage());
        }
        return result;
    }

    /**
     * 线上消息形状。
     *
     * @param role    只接受 user / assistant；system 由服务端拼，tool 属于 M5 之后
     * @param content 正文
     */
    public record ChatMessage(
            @NotBlank(message = "role 不能为空") String role,
            @NotBlank(message = "content 不能为空") String content) {

        private Message toMessage() {
            String normalized = role.trim().toLowerCase(Locale.ROOT);
            return switch (normalized) {
                case "user" -> Message.user(content);
                // M3 没有工具调用，assistant 历史只保留正文；reasoning 不回灌
                case "assistant" -> Message.assistant(content, null);
                default -> throw new AgentException(ErrorCode.CHAT_MESSAGES_INVALID,
                        "不支持的 role：" + role + "（当前只支持 user / assistant）");
            };
        }
    }
}
