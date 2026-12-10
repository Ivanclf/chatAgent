package com.agent.agent.application.chat;

import com.agent.agent.domain.model.Message;
import com.agent.agent.domain.tool.Tool;

import java.util.List;

/**
 * 一次对话请求的输入。
 *
 * <p>只带模型需要的东西：没有会话 id、没有 provider——厂商由 {@code llm.provider}
 * 配置决定，客户端无权选择。
 *
 * @param messages 完整历史，最后一条必须是用户消息（由 {@link ChatService} 校验）
 * @param tools    本次允许模型调用的工具；空列表表示这一轮不给工具。由服务端按
 *                 {@code ToolRegistry} + {@code tool.allowed-tools} 决定，客户端无法注入
 */
public record ChatCommand(List<Message> messages, List<Tool> tools) {

    public ChatCommand {
        messages = (messages == null) ? List.of() : List.copyOf(messages);
        tools = (tools == null) ? List.of() : List.copyOf(tools);
    }

    /** 不给工具的命令：M3 / M4 的调用方与测试仍按这个形状构造。 */
    public ChatCommand(List<Message> messages) {
        this(messages, List.of());
    }

    /** 工具不变、只换消息：{@code ReActLoop} 每轮追加工具结果时用。 */
    public ChatCommand withMessages(List<Message> messages) {
        return new ChatCommand(messages, tools);
    }
}
