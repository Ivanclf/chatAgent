package com.agent.agent.adapter.api.impl;

import com.agent.agent.application.chat.ChatCommand;
import com.agent.agent.application.chat.ChatResult;
import com.agent.agent.common.exception.AgentException;
import com.agent.agent.common.exception.ErrorCode;
import com.agent.agent.config.LlmConfig;
import com.agent.agent.config.properties.LlmProperties;
import com.agent.agent.domain.model.Message;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * DeepSeek（OpenAI 兼容协议）的非流式实现。
 *
 * <p>只有 {@code llm.providers.deepseek.enabled=true} 时才进容器；没配这个开关
 * 或没配 key，服务起不来——这是有意的，见 AGENT §9。
 *
 * <p>思维链：DeepSeek 的 {@code deepseek-reasoner} 会在 {@code reasoning_content}
 * 里返回思考过程；{@code llm.providers.deepseek.model} 配成它即可。回灌历史时
 * <b>不</b>把 reasoning 发回上游（AGENT §7.2）。
 */
@Service
@ConditionalOnProperty(prefix = "llm.providers.deepseek", name = "enabled", havingValue = "true")
public class DeepseekApiImpl extends AbstractApiImpl {

    private static final Logger log = LoggerFactory.getLogger(DeepseekApiImpl.class);

    private static final String DEFAULT_BASE_URL = "https://api.deepseek.com";
    private static final String DEFAULT_MODEL = "deepseek-chat";

    public DeepseekApiImpl(LlmProperties properties,
                           @Qualifier(LlmConfig.REST_CLIENT) RestClient restClient,
                           JsonMapper jsonMapper) {
        super("deepseek", properties.providers().get("deepseek"),
                restClient, jsonMapper, DEFAULT_BASE_URL, DEFAULT_MODEL);
    }

    @Override
    public ChatResult chat(ChatCommand command) {
        Objects.requireNonNull(command, "command 不能为空");

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("model", model());
        payload.put("messages", toWireMessages(command.messages()));
        payload.put("stream", false);

        JsonNode root = postJson("/chat/completions", payload);
        JsonNode choice = root.path("choices").path(0);
        JsonNode message = choice.path("message");
        String content = textOrNull(message.path("content"));
        String reasoning = textOrNull(message.path("reasoning_content"));
        String finishReason = textOrNull(choice.path("finish_reason"));

        if (content == null || content.isBlank()) {
            // 空正文没法组装 ASSISTANT 消息；把 finishReason 留在日志里便于判断是 length 还是上游异常
            log.warn("DeepSeek 返回空正文：finish_reason={}, 响应={}", finishReason, root);
            throw new AgentException(ErrorCode.LLM_UPSTREAM_ERROR, "模型返回空内容");
        }

        return new ChatResult(Message.assistant(content, reasoning), parseUsage(root.path("usage")), finishReason);
    }

    /** 只发 role + content：reasoning 不回灌，toolCalls 在 M3 不发送。 */
    private static List<Map<String, Object>> toWireMessages(List<Message> messages) {
        List<Map<String, Object>> wire = new ArrayList<>(messages.size());
        for (Message message : messages) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("role", message.role().name().toLowerCase(Locale.ROOT));
            entry.put("content", message.content());
            wire.add(entry);
        }
        return wire;
    }

    private static ChatResult.Usage parseUsage(JsonNode usage) {
        if (usage == null || usage.isMissingNode() || usage.isNull()) {
            return ChatResult.Usage.empty();
        }
        return new ChatResult.Usage(
                usage.path("prompt_tokens").asInt(0),
                usage.path("completion_tokens").asInt(0),
                usage.path("total_tokens").asInt(0));
    }

    private static String textOrNull(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return null;
        }
        String value = node.asString("");
        return value.isBlank() ? null : value;
    }
}
