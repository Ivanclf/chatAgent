package com.agent.agent.application.chat;

import com.agent.agent.domain.model.Citation;
import com.agent.agent.domain.model.Message;

import java.util.List;
import java.util.Objects;

/**
 * 一次对话请求的输出。
 *
 * @param message      模型回复（ASSISTANT）；正文与思考链都在里面
 * @param usage        token 用量；上游没给时为零值，**不是 null**
 * @param finishReason 停止原因（stop / length / …）；上游没给时为 null
 * @param citations    本轮回答引用的文档来源；没走知识库时为空列表
 */
public record ChatResult(Message message, Usage usage, String finishReason, List<Citation> citations) {

    public ChatResult {
        message = Objects.requireNonNull(message, "message 不能为空");
        usage = (usage == null) ? Usage.empty() : usage;
        citations = (citations == null) ? List.of() : List.copyOf(citations);
    }

    /** 无引用：适配器（{@code Api} 实现）只负责模型调用，引用由上层补。 */
    public ChatResult(Message message, Usage usage, String finishReason) {
        this(message, usage, finishReason, List.of());
    }

    /** 补上本轮召回结果；引用是服务端状态，模型适配器不需要知道。 */
    public ChatResult withCitations(List<Citation> citations) {
        return new ChatResult(message, usage, finishReason, citations);
    }

    /**
     * token 用量。
     *
     * @param promptTokens     输入 token 数
     * @param completionTokens 输出 token 数
     * @param totalTokens      合计
     */
    public record Usage(int promptTokens, int completionTokens, int totalTokens) {

        /** 上游没返回 usage 时的零值。 */
        public static Usage empty() {
            return new Usage(0, 0, 0);
        }
    }
}
