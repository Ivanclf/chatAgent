package com.agent.agent.adapter.api.impl;

import com.agent.agent.application.chat.ChatCommand;
import com.agent.agent.application.chat.ChatResult;
import com.agent.agent.common.exception.AgentException;
import com.agent.agent.common.exception.ErrorCode;
import com.agent.agent.config.LlmConfig;
import com.agent.agent.config.properties.LlmProperties;
import com.agent.agent.domain.model.AgentEvent;
import com.agent.agent.domain.model.Message;
import com.agent.agent.domain.model.ToolCall;
import com.agent.agent.domain.tool.Tool;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * DeepSeek（OpenAI 兼容协议）的实现。
 *
 * <p>只有 {@code llm.providers.deepseek.enabled=true} 时才进容器；没配这个开关
 * 或没配 key，服务起不来——这是有意的，见 AGENT §9。
 *
 * <p>思维链：DeepSeek 的 {@code deepseek-reasoner} 会在 {@code reasoning_content}
 * 里返回思考过程；{@code llm.providers.deepseek.model} 配成它即可。回灌历史时
 * <b>不</b>把 reasoning 发回上游（AGENT §7.2）。
 *
 * <p>工具调用（M5）：请求体带 {@code tools}（仅在 {@code ChatCommand.tools()} 非空时），
 * 响应侧读 {@code message.tool_calls}；流式把 {@code delta.tool_calls} 按 {@code index}
 * 聚合后再发 {@link AgentEvent.ToolCallRequested}——分片里的 {@code arguments} 是**字符串片段**，
 * 每片都不完整，必须在本地拼完才能交给工具。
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
        applyTools(payload, command);

        JsonNode root = postJson("/chat/completions", payload);
        JsonNode choice = root.path("choices").path(0);
        JsonNode message = choice.path("message");
        String content = textOrNull(message.path("content"));
        String reasoning = textOrNull(message.path("reasoning_content"));
        String finishReason = textOrNull(choice.path("finish_reason"));
        List<ToolCall> toolCalls = parseToolCalls(message.path("tool_calls"));

        if (toolCalls.isEmpty()) {
            if (content == null || content.isBlank()) {
                // 空正文没法组装 ASSISTANT 消息；把 finishReason 留在日志里便于判断是 length 还是上游异常
                log.warn("DeepSeek 返回空正文：finish_reason={}, 响应={}", finishReason, root);
                throw new AgentException(ErrorCode.LLM_UPSTREAM_ERROR, "模型返回空内容");
            }
            return new ChatResult(Message.assistant(content, reasoning),
                    parseUsage(root.path("usage")), finishReason);
        }

        // 带工具调用的回复正文可以为空；正文与 toolCalls 都要回放给下一轮
        return new ChatResult(Message.assistantCallingTools(content, toolCalls, reasoning),
                parseUsage(root.path("usage")), finishReason);
    }

    /**
     * {@inheritDoc}
     *
     * <p>OpenAI 兼容的流式分片长这样：
     * {@code {"choices":[{"delta":{"content":"…"},"finish_reason":null}]}}。
     * 思考链走 {@code delta.reasoning_content}，与正文分开发（§7.2）；{@code finish_reason}
     * 只在最后一片出现，所以先缓存，等 {@code [DONE]} 到了再发 {@link AgentEvent.Done}。
     *
     * <p>工具调用分片长这样（{@code arguments} 是**字符串片段**）：
     * <pre>{@code
     * {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_1","type":"function",
     *   "function":{"name":"run_command","arguments":"{\"command\":"}}]}}]}
     * }</pre>
     * 后续分片只带 {@code arguments} 的增量，按 {@code index} 拼完才发
     * {@link AgentEvent.ToolCallRequested}；这一轮<b>不发</b> {@code Done}——工具还没执行，
     * 由 {@code ReActLoop} 在最后一轮发。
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
        applyTools(payload, command);

        AtomicReference<String> finishReason = new AtomicReference<>();
        AtomicBoolean sawContent = new AtomicBoolean(false);
        // index → 未完成的调用；TreeMap 保证按 index 顺序发事件
        Map<Integer, ToolCallBuilder> toolCallBuilders = new TreeMap<>();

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
            collectToolCallDeltas(delta.path("tool_calls"), toolCallBuilders);
            if (finish != null) {
                finishReason.set(finish);
            }
        });

        if (!completed) {
            throw new AgentException(ErrorCode.LLM_UPSTREAM_ERROR, "上游流未正常结束");
        }

        List<ToolCall> toolCalls = buildToolCalls(toolCallBuilders);
        if (!toolCalls.isEmpty()) {
            toolCalls.forEach(call -> sink.accept(new AgentEvent.ToolCallRequested(call)));
            // 这一轮还没结束：工具执行与 done 由 ReActLoop 负责
            return;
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

    /**
     * 把本次可用工具写进请求体；没有工具时<b>不加</b>这个字段。
     *
     * <p>空列表也照发 {@code "tools":[]} 有的厂商会直接 400，所以宁可省略。
     * schema 原文在这里解析成对象：{@code Tool.parametersSchema()} 是字符串（domain 不引 Jackson）。
     */
    private void applyTools(Map<String, Object> payload, ChatCommand command) {
        if (command.tools().isEmpty()) {
            return;
        }
        List<Map<String, Object>> wireTools = new ArrayList<>(command.tools().size());
        for (Tool tool : command.tools()) {
            Map<String, Object> function = new LinkedHashMap<>();
            function.put("name", tool.name());
            function.put("description", tool.description());
            function.put("parameters", schemaOf(tool));

            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("type", "function");
            entry.put("function", function);
            wireTools.add(entry);
        }
        payload.put("tools", wireTools);
    }

    private JsonNode schemaOf(Tool tool) {
        try {
            return jsonMapper.readTree(tool.parametersSchema());
        } catch (JacksonException e) {
            throw new IllegalStateException("工具 " + tool.name() + " 的 parametersSchema 不是合法 JSON", e);
        }
    }

    /** 非流式响应里的 {@code message.tool_calls}。 */
    private List<ToolCall> parseToolCalls(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull() || !node.isArray()) {
            return List.of();
        }
        List<ToolCall> calls = new ArrayList<>(node.size());
        for (JsonNode item : node) {
            String id = textOrNull(item.path("id"));
            JsonNode function = item.path("function");
            String name = textOrNull(function.path("name"));
            if (id == null || name == null) {
                log.warn("忽略不完整的工具调用：id={}, name={}", id, name);
                continue;
            }
            calls.add(new ToolCall(id, name, parseArguments(function.path("arguments"))));
        }
        return calls;
    }

    /** 流式：把 {@code delta.tool_calls} 按 index 累加（id / name 通常只在第一片出现）。 */
    private static void collectToolCallDeltas(JsonNode node, Map<Integer, ToolCallBuilder> builders) {
        if (node == null || node.isMissingNode() || node.isNull() || !node.isArray()) {
            return;
        }
        for (JsonNode item : node) {
            int index = item.path("index").asInt(0);
            builders.computeIfAbsent(index, ignored -> new ToolCallBuilder()).accept(item);
        }
    }

    /** 拼完的调用才交给上层；缺 id 或 name 的片段丢掉，别把半截参数喂给工具。 */
    private List<ToolCall> buildToolCalls(Map<Integer, ToolCallBuilder> builders) {
        List<ToolCall> calls = new ArrayList<>(builders.size());
        for (Map.Entry<Integer, ToolCallBuilder> entry : builders.entrySet()) {
            ToolCallBuilder builder = entry.getValue();
            if (builder.id == null || builder.name == null) {
                log.warn("忽略不完整的工具调用：index={}, id={}, name={}",
                        entry.getKey(), builder.id, builder.name);
                continue;
            }
            calls.add(new ToolCall(builder.id, builder.name, parseArguments(builder.arguments.toString())));
        }
        return calls;
    }

    /**
     * 工具参数解析：标准形态是 JSON <b>字符串</b>，个别厂商会直接给对象。
     *
     * <p>解析失败不抛异常：参数写坏是模型的问题，返回空 Map 让工具自己报「缺少参数」，
     * 模型还有机会重试；抛出去会把整轮对话打死。
     */
    @SuppressWarnings("unchecked")
    private Map<String, Object> parseArguments(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return Map.of();
        }
        if (node.isObject()) {
            try {
                return jsonMapper.convertValue(node, Map.class);
            } catch (IllegalArgumentException e) {
                log.warn("工具参数无法转成对象：{}", abbreviate(node.toString()));
                return Map.of();
            }
        }
        return parseArguments(node.asString(""));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> parseArguments(String raw) {
        String trimmed = (raw == null) ? "" : raw.strip();
        if (trimmed.isEmpty()) {
            return Map.of();
        }
        try {
            return jsonMapper.readValue(trimmed, Map.class);
        } catch (JacksonException e) {
            log.warn("工具参数不是合法 JSON：{}", abbreviate(trimmed));
            return Map.of();
        }
    }

    private static boolean hasError(JsonNode chunk) {
        JsonNode error = chunk.path("error");
        return !error.isMissingNode() && !error.isNull();
    }

    /**
     * 消息 → OpenAI 兼容的 wire 格式。
     *
     * <p>三条与纯文本时代不同的规则：
     * <ul>
     *   <li>{@code ASSISTANT} 带 {@code toolCalls} 时补 {@code tool_calls}（{@code arguments}
     *       必须是 JSON <b>字符串</b>，不是对象）；</li>
     *   <li>{@code TOOL} 消息带 {@code tool_call_id}，不能只有 role + content；</li>
     *   <li>{@code reasoning} 一律不发（§7.2）。</li>
     * </ul>
     */
    private List<Map<String, Object>> toWireMessages(List<Message> messages) {
        List<Map<String, Object>> wire = new ArrayList<>(messages.size());
        for (Message message : messages) {
            Map<String, Object> entry = new LinkedHashMap<>();
            switch (message.role()) {
                case TOOL -> {
                    entry.put("role", "tool");
                    entry.put("tool_call_id", message.toolCallId());
                    entry.put("content", message.content());
                }
                case ASSISTANT -> {
                    entry.put("role", "assistant");
                    entry.put("content", message.content());
                    if (message.hasToolCalls()) {
                        entry.put("tool_calls", wireToolCalls(message.toolCalls()));
                        // 实测（2026-12-10）：thinking 模式下回灌带 tool_calls 的 assistant 消息，
                        // 必须把 reasoning_content 原样带上，否则上游直接 400
                        // （The reasoning_content in the thinking mode must be passed back）。
                        // 普通回答仍然不回灌（§7.2），只有工具轮次是例外。
                        if (message.reasoning() != null) {
                            entry.put("reasoning_content", message.reasoning());
                        }
                    }
                }
                default -> {
                    entry.put("role", message.role().name().toLowerCase(Locale.ROOT));
                    entry.put("content", message.content());
                }
            }
            wire.add(entry);
        }
        return wire;
    }

    private List<Map<String, Object>> wireToolCalls(List<ToolCall> calls) {
        List<Map<String, Object>> wire = new ArrayList<>(calls.size());
        for (ToolCall call : calls) {
            Map<String, Object> function = new LinkedHashMap<>();
            function.put("name", call.name());
            function.put("arguments", writeArguments(call.arguments()));

            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("id", call.id());
            entry.put("type", "function");
            entry.put("function", function);
            wire.add(entry);
        }
        return wire;
    }

    private String writeArguments(Map<String, Object> arguments) {
        try {
            return jsonMapper.writeValueAsString(arguments);
        } catch (JacksonException e) {
            // 参数是我们自己解析出来的 Map，序列化失败属于编程错误
            throw new IllegalStateException("工具参数序列化失败", e);
        }
    }

    private static String abbreviate(String value) {
        return (value.length() <= 300) ? value : value.substring(0, 300) + "…";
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

    /** 流式工具调用的累加器：{@code arguments} 是逐片追加的字符串。 */
    private static final class ToolCallBuilder {

        private String id;
        private String name;
        private final StringBuilder arguments = new StringBuilder();

        private void accept(JsonNode item) {
            String chunkId = textOrNull(item.path("id"));
            if (chunkId != null) {
                this.id = chunkId;
            }
            JsonNode function = item.path("function");
            String chunkName = textOrNull(function.path("name"));
            if (chunkName != null) {
                this.name = chunkName;
            }
            String chunkArguments = textOrNull(function.path("arguments"));
            if (chunkArguments != null) {
                this.arguments.append(chunkArguments);
            }
        }
    }
}
