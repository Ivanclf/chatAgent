package com.agent.agent.application.chat;

import com.agent.agent.common.exception.AgentException;
import com.agent.agent.common.exception.ErrorCode;
import com.agent.agent.config.properties.ChatProperties;
import com.agent.agent.domain.model.Message;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Objects;

/**
 * 对话用例：校验 {@code messages[]} 的形状与长度，再交给 {@link LlmClient}。
 *
 * <p>无状态：不生成会话 id、不保存本轮问答；历史由客户端持有（AGENT §7.5）。
 * 校验失败抛 {@link AgentException}，由全局异常处理器翻成 400 ProblemDetail。
 */
@Service
public class ChatService {

    private final LlmClient llmClient;
    private final ChatProperties properties;

    public ChatService(LlmClient llmClient, ChatProperties properties) {
        this.llmClient = Objects.requireNonNull(llmClient, "LlmClient 不能为空");
        this.properties = Objects.requireNonNull(properties, "ChatProperties 不能为空");
    }

    /**
     * 执行一次同步对话。
     *
     * @param messages 客户端带来的完整历史；最后一条必须是用户消息
     * @return 模型回复与用量
     * @throws AgentException {@link ErrorCode#CHAT_MESSAGES_INVALID} 形状不对；
     *                        {@link ErrorCode#CHAT_CONTEXT_TOO_LARGE} 超过条数或字符上限
     */
    public ChatResult chat(List<Message> messages) {
        validate(messages);
        return llmClient.chat(new ChatCommand(messages));
    }

    private void validate(List<Message> messages) {
        if (messages == null || messages.isEmpty()) {
            throw new AgentException(ErrorCode.CHAT_MESSAGES_INVALID, "messages 不能为空");
        }
        if (messages.size() > properties.maxMessages()) {
            throw new AgentException(ErrorCode.CHAT_CONTEXT_TOO_LARGE,
                    "messages 条数超过上限（最多 " + properties.maxMessages() + " 条）");
        }

        long contentChars = 0;
        for (Message message : messages) {
            if (message == null) {
                throw new AgentException(ErrorCode.CHAT_MESSAGES_INVALID, "messages 不能包含空元素");
            }
            // M3 没有工具：客户端带 tool 消息或 toolCalls 一律拒绝，别把半截工具上下文喂给模型
            if (message.role() == Message.Role.TOOL || message.hasToolCalls()) {
                throw new AgentException(ErrorCode.CHAT_MESSAGES_INVALID, "当前版本暂不支持工具消息");
            }
            if (message.role() != Message.Role.USER && message.role() != Message.Role.ASSISTANT) {
                // SYSTEM 提示词由服务端拼（模板 / RAG），不接受客户端注入
                throw new AgentException(ErrorCode.CHAT_MESSAGES_INVALID, "messages 只支持 user / assistant 角色");
            }
            contentChars += message.content().length();
        }

        if (contentChars > properties.maxContextChars()) {
            throw new AgentException(ErrorCode.CHAT_CONTEXT_TOO_LARGE,
                    "对话上下文超过上限（最多 " + properties.maxContextChars() + " 字符）");
        }
        if (messages.get(messages.size() - 1).role() != Message.Role.USER) {
            throw new AgentException(ErrorCode.CHAT_MESSAGES_INVALID, "最后一条必须是用户消息");
        }
    }
}
