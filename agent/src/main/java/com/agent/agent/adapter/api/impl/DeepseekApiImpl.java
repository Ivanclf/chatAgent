package com.agent.agent.adapter.api.impl;

import com.agent.agent.application.chat.ChatCommand;
import com.agent.agent.application.chat.ChatResult;
import com.agent.agent.common.exception.AgentException;
import com.agent.agent.common.exception.ErrorCode;
import com.agent.agent.config.LlmConfig;
import com.agent.agent.config.properties.LlmProperties;
import com.agent.agent.domain.model.AgentEvent;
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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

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

    /** OpenAI 兼容的思考强度参数；DeepSeek 接受 none / low / medium / high / max。 */
    private static final String PARAM_REASONING_EFFORT = "reasoning_effort";

    /** 关闭思考时发的值：DeepSeek 用它显式切到非思考模式。 */
    private static final String EFFORT_NONE = "none";

    private final LlmProperties.Thinking thinking;

    public DeepseekApiImpl(LlmProperties properties,
                           @Qualifier(LlmConfig.REST_CLIENT) RestClient restClient,
                           @Qualifier(LlmConfig.STREAM_REST_CLIENT) RestClient streamRestClient,
                           JsonMapper jsonMapper) {
        super("deepseek", properties.providers().get("deepseek"),
                restClient, streamRestClient, jsonMapper, DEFAULT_BASE_URL, DEFAULT_MODEL);
        this.thinking = properties.thinking();
    }

    @Override
    public ChatResult chat(ChatCommand command) {
        Objects.requireNonNull(command, "command 不能为空");

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("model", model());
        payload.put("messages", toWireMessages(command.messages()));
        payload.put("stream", false);
        applyThinking(payload);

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

    /**
     * {@inheritDoc}
     *
     * <p>OpenAI 兼容的流式分片长这样：
     * {@code {"choices":[{"delta":{"content":"…"},"finish_reason":null}]}}。
     * 思考链走 {@code delta.reasoning_content}，与正文分开发（§7.2）；{@code finish_reason}
     * 只在最后一片出现，所以先缓存，等 {@code [DONE]} 到了再发 {@link AgentEvent.Done}。
     */
    @Override
    public void chatStream(ChatCommand command, Consumer<AgentEvent> sink) {
        Objects.requireNonNull(command, "command 不能为空");
        Objects.requireNonNull(sink, "sink 不能为空");

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("model", model());
        payload.put("messages", toWireMessages(command.messages()));
        payload.put("stream", true);
        applyThinking(payload);

        AtomicReference<String> finishReason = new AtomicReference<>();
        AtomicBoolean sawContent = new AtomicBoolean(false);

        boolean completed = streamJson("/chat/completions", payload, chunk -> {
            if (hasError(chunk)) {
                throw new AgentException(ErrorCode.LLM_UPSTREAM_ERROR, "模型流返回错误");
            }
            JsonNode choice = chunk.path("choices").path(0);
            if (choice.isMissingNode() || choice.isNull()) {
                // usage-only 之类的空 choices 分片，忽略
                return;
            }
            JsonNode delta = choice.path("delta");
            String reasoning = textOrNull(delta.path("reasoning_content"));
            String content = textOrNull(delta.path("content"));
            String finish = textOrNull(choice.path("finish_reason"));

            if (reasoning != null) {
                sink.accept(new AgentEvent.Reasoning(reasoning));
            }
            if (content != null) {
                sawContent.set(true);
                sink.accept(new AgentEvent.Content(content));
            }
            if (finish != null) {
                finishReason.set(finish);
            }
        });

        if (!completed) {
            throw new AgentException(ErrorCode.LLM_UPSTREAM_ERROR, "上游流未正常结束");
        }
        if (!sawContent.get()) {
            // 与同步路径同一口径：整条流一个字都没吐，算上游异常而不是正常空回答
            throw new AgentException(ErrorCode.LLM_UPSTREAM_ERROR, "模型返回空内容");
        }
        String finish = finishReason.get();
        sink.accept(new AgentEvent.Done(finish == null ? "stop" : finish));
    }

    /**
     * 把 {@code llm.thinking.*} 落成请求体的 {@code reasoning_effort}。
     *
     * <p>DeepSeek 的约定：{@code none} 关闭思考，{@code low/medium/high/max} 开启并指定强度
     * （{@code medium} 由上游映射为 high）。关闭时也显式发 {@code none}，而不是省略参数——
     * 省略会回到上游默认值（当前默认开启思考），「关了却还在想」比多发一个字段更难排查。
     *
     * <p>思考强度只影响「想多久」，不保证一定有 {@code reasoning_content}：模型不支持时
     * 响应侧留空，不在响应里伪造。
     */
    private void applyThinking(Map<String, Object> payload) {
        payload.put(PARAM_REASONING_EFFORT,
                thinking.enabled() ? thinking.reasoningEffort() : EFFORT_NONE);
    }

    private static boolean hasError(JsonNode chunk) {
        JsonNode error = chunk.path("error");
        return !error.isMissingNode() && !error.isNull();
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
