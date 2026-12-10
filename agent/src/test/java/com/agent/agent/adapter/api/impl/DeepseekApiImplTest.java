package com.agent.agent.adapter.api.impl;

import com.agent.agent.application.chat.ChatCommand;
import com.agent.agent.application.chat.ChatResult;
import com.agent.agent.common.exception.AgentException;
import com.agent.agent.common.exception.ErrorCode;
import com.agent.agent.config.properties.LlmProperties;
import com.agent.agent.domain.model.Message;
import com.agent.agent.domain.model.ToolCall;
import com.agent.agent.domain.model.ToolResult;
import com.agent.agent.domain.tool.Tool;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.RequestMatcher;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.http.HttpTimeoutException;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * 守卫 {@link DeepseekApiImpl} 的协议细节：请求形状、reasoning 解析、
 * 上游错误与超时的错误码转译、空 key 的启动期失败。
 */
class DeepseekApiImplTest {

    private static final String BASE_URL = "https://api.deepseek.test";
    private static final String ENDPOINT = BASE_URL + "/chat/completions";

    private MockRestServiceServer server;
    private RestClient client;
    private DeepseekApiImpl api;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        client = builder.build();
        // 非流式与流式在本测试里指向同一个 mock server：这里只验证协议，不区分两个超时档
        api = new DeepseekApiImpl(properties("sk-test"), client, client, JsonMapper.builder().build());
    }

    private static LlmProperties properties(String apiKey) {
        return properties(apiKey, null);
    }

    private static LlmProperties properties(String apiKey, LlmProperties.Thinking thinking) {
        return new LlmProperties("deepseek",
                Map.of("deepseek", new LlmProperties.Provider(true, BASE_URL, apiKey, "deepseek-reasoner")),
                null, null, null, null, thinking);
    }

    private static ChatCommand oneUserMessage() {
        return new ChatCommand(List.of(Message.user("hi")));
    }

    @Test
    void parsesContentReasoningAndUsage() {
        server.expect(requestTo(ENDPOINT))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer sk-test"))
                .andExpect(content().json("""
                        {"model":"deepseek-reasoner",
                         "messages":[{"role":"user","content":"hi"}],
                         "stream":false,
                         "reasoning_effort":"medium"}
                        """))
                .andRespond(withSuccess("""
                        {"choices":[{"message":{"content":"hello","reasoning_content":"think"},
                                     "finish_reason":"stop"}],
                         "usage":{"prompt_tokens":1,"completion_tokens":2,"total_tokens":3}}
                        """, MediaType.APPLICATION_JSON));

        ChatResult result = api.chat(oneUserMessage());

        assertThat(result.message().content()).isEqualTo("hello");
        assertThat(result.message().reasoning()).isEqualTo("think");
        assertThat(result.finishReason()).isEqualTo("stop");
        assertThat(result.usage().totalTokens()).isEqualTo(3);
        server.verify();
    }

    @Test
    void absentReasoningBecomesNull() {
        server.expect(requestTo(ENDPOINT))
                .andRespond(withSuccess("""
                        {"choices":[{"message":{"content":"hello"},"finish_reason":"stop"}]}
                        """, MediaType.APPLICATION_JSON));

        ChatResult result = api.chat(oneUserMessage());

        assertThat(result.message().content()).isEqualTo("hello");
        assertThat(result.message().reasoning()).isNull();
        assertThat(result.usage().totalTokens()).isZero();
    }

    @Test
    void sendsConfiguredReasoningEffort() {
        api = new DeepseekApiImpl(properties("sk-test", new LlmProperties.Thinking(true, "high")),
                client, client, JsonMapper.builder().build());
        server.expect(requestTo(ENDPOINT))
                .andExpect(content().json("""
                        {"reasoning_effort":"high"}
                        """))
                .andRespond(withSuccess("""
                        {"choices":[{"message":{"content":"hello"},"finish_reason":"stop"}]}
                        """, MediaType.APPLICATION_JSON));

        api.chat(oneUserMessage());

        server.verify();
    }

    @Test
    void disabledThinkingSendsNone() {
        api = new DeepseekApiImpl(properties("sk-test", new LlmProperties.Thinking(false, "high")),
                client, client, JsonMapper.builder().build());
        server.expect(requestTo(ENDPOINT))
                .andExpect(content().json("""
                        {"reasoning_effort":"none"}
                        """))
                .andRespond(withSuccess("""
                        {"choices":[{"message":{"content":"hello"},"finish_reason":"stop"}]}
                        """, MediaType.APPLICATION_JSON));

        api.chat(oneUserMessage());

        server.verify();
    }

    @Test
    void upstreamErrorIsTranslatedToUpstreamError() {
        server.expect(requestTo(ENDPOINT))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR).body("upstream down"));

        assertThatThrownBy(() -> api.chat(oneUserMessage()))
                .isInstanceOfSatisfying(AgentException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.LLM_UPSTREAM_ERROR));
    }

    @Test
    void timeoutIsTranslatedToLlmTimeout() {
        server.expect(requestTo(ENDPOINT))
                .andRespond(request -> {
                    throw new ResourceAccessException("read timeout", new HttpTimeoutException("timeout"));
                });

        assertThatThrownBy(() -> api.chat(oneUserMessage()))
                .isInstanceOfSatisfying(AgentException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.LLM_TIMEOUT));
    }

    @Test
    void emptyContentIsRejected() {
        server.expect(requestTo(ENDPOINT))
                .andRespond(withSuccess("""
                        {"choices":[{"message":{"content":""},"finish_reason":"stop"}]}
                        """, MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> api.chat(oneUserMessage()))
                .isInstanceOfSatisfying(AgentException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.LLM_UPSTREAM_ERROR));
    }

    @Test
    void missingApiKeyFailsAtStartup() {
        assertThatThrownBy(() -> new DeepseekApiImpl(
                properties("  "),
                RestClient.builder().build(),
                RestClient.builder().build(),
                JsonMapper.builder().build()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("llm.providers.deepseek.api-key");
    }

    @Test
    void omitsToolsFieldWhenNoToolsAreAvailable() {
        server.expect(requestTo(ENDPOINT))
                .andExpect(jsonBody(root -> assertThat(root.path("tools").isMissingNode()).isTrue()))
                .andRespond(withSuccess("""
                        {"choices":[{"message":{"content":"hello"},"finish_reason":"stop"}]}
                        """, MediaType.APPLICATION_JSON));

        api.chat(oneUserMessage());

        server.verify();
    }

    @Test
    void sendsToolsAndParsesToolCalls() {
        ChatCommand command = new ChatCommand(List.of(Message.user("hi")), List.of(runCommand()));
        server.expect(requestTo(ENDPOINT))
                .andExpect(jsonBody(root -> {
                    JsonNode tool = root.path("tools").path(0);
                    assertThat(tool.path("type").asString()).isEqualTo("function");
                    assertThat(tool.path("function").path("name").asString()).isEqualTo("run_command");
                    assertThat(tool.path("function").path("parameters").path("type").asString()).isEqualTo("object");
                }))
                .andRespond(withSuccess("""
                        {"choices":[{"message":{"content":null,
                          "tool_calls":[{"id":"call_1","type":"function",
                            "function":{"name":"run_command","arguments":"{\\"command\\":\\"ls -la\\"}"}}]},
                          "finish_reason":"tool_calls"}]}
                        """, MediaType.APPLICATION_JSON));

        ChatResult result = api.chat(command);

        // 带工具调用时正文可以为空，不能按「空回答」拒绝
        assertThat(result.message().content()).isEmpty();
        assertThat(result.message().toolCalls()).singleElement().satisfies(call -> {
            assertThat(call.id()).isEqualTo("call_1");
            assertThat(call.name()).isEqualTo("run_command");
            assertThat(call.arguments()).containsEntry("command", "ls -la");
        });
        assertThat(result.finishReason()).isEqualTo("tool_calls");
        server.verify();
    }

    @Test
    void sendsAssistantToolCallsAndToolResultsInWireFormat() {
        ToolCall call = new ToolCall("call_1", "run_command", Map.of("command", "ls"));
        ChatCommand command = new ChatCommand(
                List.of(Message.user("hi"),
                        Message.assistantCallingTools("", List.of(call), "先看看目录"),
                        Message.tool("call_1", "out")),
                List.of(runCommand()));

        server.expect(requestTo(ENDPOINT))
                .andExpect(jsonBody(root -> {
                    JsonNode messages = root.path("messages");
                    assertThat(messages.size()).isEqualTo(3);

                    JsonNode assistant = messages.path(1);
                    assertThat(assistant.path("role").asString()).isEqualTo("assistant");
                    // thinking 模式下带 tool_calls 的 assistant 必须回传 reasoning_content，否则上游 400
                    assertThat(assistant.path("reasoning_content").asString()).isEqualTo("先看看目录");
                    JsonNode wireCall = assistant.path("tool_calls").path(0);
                    assertThat(wireCall.path("id").asString()).isEqualTo("call_1");
                    assertThat(wireCall.path("type").asString()).isEqualTo("function");
                    // arguments 必须是 JSON 字符串，不能是对象：OpenAI 兼容协议如此
                    assertThat(wireCall.path("function").path("arguments").isString()).isTrue();
                    assertThat(wireCall.path("function").path("arguments").asString())
                            .isEqualTo("{\"command\":\"ls\"}");

                    JsonNode toolMessage = messages.path(2);
                    assertThat(toolMessage.path("role").asString()).isEqualTo("tool");
                    assertThat(toolMessage.path("tool_call_id").asString()).isEqualTo("call_1");
                    assertThat(toolMessage.path("content").asString()).isEqualTo("out");
                }))
                .andRespond(withSuccess("""
                        {"choices":[{"message":{"content":"done"},"finish_reason":"stop"}]}
                        """, MediaType.APPLICATION_JSON));

        ChatResult result = api.chat(command);

        assertThat(result.message().content()).isEqualTo("done");
        server.verify();
    }

    @Test
    void dropsReasoningForPlainAssistantMessages() {
        ChatCommand command = new ChatCommand(List.of(
                Message.user("hi"),
                Message.assistant("hello", "想过"),
                Message.user("again")));

        server.expect(requestTo(ENDPOINT))
                .andExpect(jsonBody(root -> assertThat(
                        root.path("messages").path(1).path("reasoning_content").isMissingNode()).isTrue()))
                .andRespond(withSuccess("""
                        {"choices":[{"message":{"content":"ok"},"finish_reason":"stop"}]}
                        """, MediaType.APPLICATION_JSON));

        api.chat(command);

        server.verify();
    }

    private static RequestMatcher jsonBody(Consumer<JsonNode> assertions) {
        return request -> {
            String body = ((MockClientHttpRequest) request).getBodyAsString();
            assertions.accept(JsonMapper.builder().build().readTree(body));
        };
    }

    private static Tool runCommand() {
        return new Tool() {
            @Override
            public String name() {
                return "run_command";
            }

            @Override
            public String description() {
                return "执行白名单内的终端命令";
            }

            @Override
            public String parametersSchema() {
                return """
                        {"type":"object","properties":{"command":{"type":"string"}},"required":["command"]}
                        """.strip();
            }

            @Override
            public ToolResult invoke(Map<String, Object> arguments) {
                return ToolResult.ok("");
            }
        };
    }
}
