package com.agent.agent.adapter.controller.dto;

import com.agent.agent.application.chat.ChatResult;
import com.agent.agent.domain.model.Message;

import java.util.List;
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
 * @param citations    本轮引用的文档来源；没走知识库时为空数组（不省略字段：
 *                     客户端可以稳定地按数组遍历，不用判 null）
 */
public record ChatResponse(String content, String reasoning, String finishReason, List<CitationDto> citations) {

    public ChatResponse {
        citations = (citations == null) ? List.of() : List.copyOf(citations);
    }

    public static ChatResponse of(ChatResult result) {
        Objects.requireNonNull(result, "result 不能为空");
        Message message = result.message();
        List<CitationDto> citations = result.citations().stream().map(CitationDto::of).toList();
        return new ChatResponse(message.content(), message.reasoning(), result.finishReason(), citations);
    }

    /** 无引用的响应：M3 / M4 的测试与调用方按这个形状构造。 */
    public ChatResponse(String content, String reasoning, String finishReason) {
        this(content, reasoning, finishReason, List.of());
    }
}
