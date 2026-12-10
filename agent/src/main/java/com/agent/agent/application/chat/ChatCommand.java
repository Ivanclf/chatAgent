package com.agent.agent.application.chat;

import com.agent.agent.domain.model.Message;

import java.util.List;

/**
 * 一次对话请求的输入。
 *
 * <p>只带模型需要的消息列表：没有会话 id、没有 provider——厂商由 {@code llm.provider}
 * 配置决定，客户端无权选择。
 *
 * @param messages 完整历史，最后一条必须是用户消息（由 {@link ChatService} 校验）
 */
public record ChatCommand(List<Message> messages) {

    public ChatCommand {
        messages = (messages == null) ? List.of() : List.copyOf(messages);
    }
}
