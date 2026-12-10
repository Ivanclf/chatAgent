package com.agent.agent.adapter.controller.dto;

import com.agent.agent.application.chat.ChatResult;
import com.agent.agent.domain.model.Message;

import java.util.Objects;

/**
 * 对话响应体。
 *
 * <p>只回答案本身：没有会话 id、没有 usage、没有 provider——后端无状态，
 * token 用量属于服务端成本，不暴露给客户端。
 *
 * @param content      答案正文
 * @param reasoning    思考链；模型不返回时为 null
 * @param finishReason 停止原因（stop / length / …）；上游没给时为 null
 */
public record ChatResponse(String content, String reasoning, String finishReason) {

    public static ChatResponse of(ChatResult result) {
        Objects.requireNonNull(result, "result 不能为空");
        Message message = result.message();
        return new ChatResponse(message.content(), message.reasoning(), result.finishReason());
    }
}
