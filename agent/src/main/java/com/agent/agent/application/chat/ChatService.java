package com.agent.agent.application.chat;

import com.agent.agent.application.react.ReActLoop;
import com.agent.agent.common.exception.AgentException;
import com.agent.agent.common.exception.ErrorCode;
import com.agent.agent.config.properties.ChatProperties;
import com.agent.agent.config.properties.ToolProperties;
import com.agent.agent.domain.model.AgentEvent;
import com.agent.agent.domain.model.Message;
import com.agent.agent.domain.tool.Tool;
import com.agent.agent.domain.tool.ToolRegistry;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * 对话用例：校验 {@code messages[]} 的形状与长度、拼服务端提示词、附上可用工具，
 * 再交给 {@link ReActLoop} 跑「思考 → 工具 → 观察」。
 *
 * <p>无状态：不生成会话 id、不保存本轮问答；历史由客户端持有（AGENT §7.5）。
 * 校验失败抛 {@link AgentException}，由全局异常处理器翻成 400 ProblemDetail。
 *
 * <p>工具清单在这一层定：{@code ToolRegistry} 里注册成功的、且通过
 * {@code tool.allowed-tools} 过滤的，才会随命令发给模型。客户端无法指定工具。
 */
@Service
public class ChatService {

    private final ChatProperties properties;
    private final SystemPromptProvider systemPrompt;
    private final ToolRegistry toolRegistry;
    private final ToolProperties toolProperties;
    private final ReActLoop reactLoop;

    public ChatService(ChatProperties properties,
                       SystemPromptProvider systemPrompt,
                       ToolRegistry toolRegistry,
                       ToolProperties toolProperties,
                       ReActLoop reactLoop) {
        this.properties = Objects.requireNonNull(properties, "ChatProperties 不能为空");
        this.systemPrompt = Objects.requireNonNull(systemPrompt, "SystemPromptProvider 不能为空");
        this.toolRegistry = Objects.requireNonNull(toolRegistry, "ToolRegistry 不能为空");
        this.toolProperties = Objects.requireNonNull(toolProperties, "ToolProperties 不能为空");
        this.reactLoop = Objects.requireNonNull(reactLoop, "ReActLoop 不能为空");
    }

    /**
     * 执行一次同步对话（可能包含多轮工具调用）。
     *
     * @param messages 客户端带来的完整历史；最后一条必须是用户消息
     * @return 模型回复与用量
     * @throws AgentException {@link ErrorCode#CHAT_MESSAGES_INVALID} 形状不对；
     *                        {@link ErrorCode#CHAT_CONTEXT_TOO_LARGE} 超过条数或字符上限
     */
    public ChatResult chat(List<Message> messages) {
        return reactLoop.chat(prepare(messages));
    }

    /**
     * 校验请求并转成命令，**不触发模型调用**。
     *
     * <p>流式接口需要它：SSE 一旦建连，响应头就发出去了，400 再也塞不回去。
     * 所以控制器先调 {@code prepare}，让校验失败仍然是普通的 400 ProblemDetail，
     * 而不是「200 + 一条 error 事件」。
     *
     * <p>校验只针对<b>客户端带来的</b> {@code messages[]}；服务端 system prompt 在校验之后
     * 插到最前面，因此不占 {@code chat.max-messages} / {@code chat.max-context-chars} 的额度。
     *
     * @param messages 客户端带来的完整历史
     * @return 校验通过的命令（已插入 system 消息、带上可用工具）
     * @throws AgentException 校验失败，码同 {@link #chat(List)}
     */
    public ChatCommand prepare(List<Message> messages) {
        validate(messages);
        return new ChatCommand(withSystemPrompt(messages), availableTools());
    }

    /**
     * 执行一次流式对话：阻塞到整条流结束，增量经 {@code sink} 交出。
     *
     * <p>不重复校验——调用方应先用 {@link #prepare(List)} 拿到命令。
     *
     * @param command 已校验的命令
     * @param sink    事件消费者；{@code sink} 抛异常表示客户端断开，异常会原样上抛
     */
    public void stream(ChatCommand command, Consumer<AgentEvent> sink) {
        reactLoop.stream(command, sink);
    }

    /** 本次请求允许模型调用的工具：注册成功 + 通过 {@code tool.allowed-tools}。 */
    private List<Tool> availableTools() {
        return toolRegistry.list().stream()
                .filter(tool -> toolProperties.isToolAllowed(tool.name()))
                .toList();
    }

    /**
     * 把服务端 system prompt 插到最前面。
     *
     * <p>客户端传来的 system 消息在 {@code ChatRequest} 就被拒了，这里是提示词的唯一来源
     * （§7.5：客户端不允许覆盖服务端提示词）。
     */
    private List<Message> withSystemPrompt(List<Message> messages) {
        return systemPrompt.systemPrompt()
                .map(prompt -> {
                    List<Message> withSystem = new ArrayList<>(messages.size() + 1);
                    withSystem.add(Message.system(prompt));
                    withSystem.addAll(messages);
                    return withSystem;
                })
                .orElseGet(() -> List.copyOf(messages));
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
            // 工具上下文只由 ReActLoop 在服务端这一轮里拼，客户端带 tool 消息或 toolCalls 一律拒绝
            if (message.role() == Message.Role.TOOL || message.hasToolCalls()) {
                throw new AgentException(ErrorCode.CHAT_MESSAGES_INVALID, "当前版本暂不支持客户端提供工具消息");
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
