package com.agent.agent.application.chat;

import com.agent.agent.domain.model.Message;

import java.util.Objects;

/**
 * 一次对话请求的输出。
 *
 * @param message      模型回复（ASSISTANT）；正文与思考链都在里面
 * @param usage        token 用量；上游没给时为零值，**不是 null**
 * @param finishReason 停止原因（stop / length / …）；上游没给时为 null
 */
public record ChatResult(Message message, Usage usage, String finishReason) {

    public ChatResult {
        message = Objects.requireNonNull(message, "message 不能为空");
        usage = (usage == null) ? Usage.empty() : usage;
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
