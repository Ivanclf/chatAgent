package com.agent.agent.application.react;

import com.agent.agent.adapter.api.impl.DeepseekApiImpl;
import com.agent.agent.application.chat.ChatCommand;
import com.agent.agent.application.chat.ChatResult;
import com.agent.agent.application.chat.LlmClient;
import com.agent.agent.config.properties.LlmProperties;
import com.agent.agent.config.properties.ToolProperties;
import com.agent.agent.domain.model.AgentEvent;
import com.agent.agent.domain.model.Message;
import com.agent.agent.domain.model.ToolResult;
import com.agent.agent.domain.tool.Tool;
import com.agent.agent.domain.tool.ToolRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.RequestMatcher;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * M5 的端到端回路：真实的 {@link DeepseekApiImpl}（对 mock 上游）+ 真实
 * {@link ToolExecutor} / {@link ReActLoop}，只有工具本身换成 echo。
 *
 * <p>证明的是：请求带上了 {@code tools}、响应里的 {@code tool_calls} 被解析并执行、
 * 工具结果按 {@code role=tool} 回灌、第二轮能拿到最终回答。协议细节的边界
 * （断流、错误码）由两个 Deepseek 测试各自覆盖。
 */
class ToolCallRoundTripTest {

    private static final String BASE_URL = "https://api.deepseek.test";
    private static final String ENDPOINT = BASE_URL + "/chat/completions";

    private MockRestServiceServer server;
    private ToolExecutor executor;
    private ReActLoop loop;
    private List<Tool> tools;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        RestClient client = builder.build();

        LlmProperties llm = new LlmProperties("deepseek",
                Map.of("deepseek", new LlmProperties.Provider(true, BASE_URL, "sk-test", "deepseek-chat")),
                null, null, null, null, null);
        DeepseekApiImpl api = new DeepseekApiImpl(llm, client, client, JsonMapper.builder().build());
        LlmClient llmClient = new LlmClient() {
            @Override
            public ChatResult chat(ChatCommand command) {
                return api.chat(command);
            }

            @Override
            public void chatStream(ChatCommand command, Consumer<AgentEvent> sink) {
                api.chatStream(command, sink);
            }
        };

        ToolProperties properties = new ToolProperties(List.of(), 5, null, Duration.ofSeconds(5), 8_000, null);
        ToolRegistry registry = new ToolRegistry();
        registry.register(echoTool());
        tools = registry.list();

        executor = new ToolExecutor(registry, properties);
        loop = new ReActLoop(llmClient, executor, properties);
    }

    @AfterEach
    void tearDown() {
        executor.shutdown();
    }

    @Test
    void syncRoundTripRunsToolThenAnswers() {
        server.expect(requestTo(ENDPOINT))
                .andExpect(jsonBody(root -> {
                    assertThat(root.path("tools").path(0).path("function").path("name").asString())
                            .isEqualTo("echo");
                    assertThat(root.path("messages").size()).isEqualTo(1);
                }))
                .andRespond(withSuccess("""
                        {"choices":[{"message":{"content":null,"reasoning_content":"想看看目录",
                          "tool_calls":[{"id":"call_1","type":"function",
                            "function":{"name":"echo","arguments":"{\\"text\\":\\"hi\\"}"}}]},
                          "finish_reason":"tool_calls"}]}
                        """, MediaType.APPLICATION_JSON));

        server.expect(requestTo(ENDPOINT))
                .andExpect(jsonBody(root -> {
                    JsonNode messages = root.path("messages");
                    assertThat(messages.size()).isEqualTo(3);
                    assertThat(messages.path(1).path("tool_calls").path(0).path("function").path("name").asString())
                            .isEqualTo("echo");
                    // thinking 模式下必须回传思考链，否则真实上游会 400
                    assertThat(messages.path(1).path("reasoning_content").asString()).isEqualTo("想看看目录");

                    JsonNode toolMessage = messages.path(2);
                    assertThat(toolMessage.path("role").asString()).isEqualTo("tool");
                    assertThat(toolMessage.path("tool_call_id").asString()).isEqualTo("call_1");
                    assertThat(toolMessage.path("content").asString()).isEqualTo("echo: hi");
                }))
                .andRespond(withSuccess("""
                        {"choices":[{"message":{"content":"完成了"},"finish_reason":"stop"}]}
                        """, MediaType.APPLICATION_JSON));

        ChatResult result = loop.chat(new ChatCommand(List.of(Message.user("跑一下")), tools));

        assertThat(result.message().content()).isEqualTo("完成了");
        server.verify();
    }

    @Test
    void streamRoundTripEmitsToolCallThenAnswer() {
        String callFirst = """
                {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_1","type":"function","function":{"name":"echo","arguments":"{\\"text\\":"}}]},"finish_reason":null}]}
                """;
        String callSecond = """
                {"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"\\"hi\\"}"}}]},"finish_reason":null}]}
                """;
        String reasoning = "{\"choices\":[{\"delta\":{\"reasoning_content\":\"我想想\"},\"finish_reason\":null}]}";
        String callEnd = "{\"choices\":[{\"delta\":{},\"finish_reason\":\"tool_calls\"}]}";

        server.expect(requestTo(ENDPOINT))
                .andRespond(withSuccess(sse(reasoning, callFirst, callSecond, callEnd),
                        MediaType.TEXT_EVENT_STREAM));

        String answer = "{\"choices\":[{\"delta\":{\"content\":\"完成了\"},\"finish_reason\":null}]}";
        String stop = "{\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}";
        server.expect(requestTo(ENDPOINT))
                .andExpect(jsonBody(root -> {
                    JsonNode messages = root.path("messages");
                    assertThat(messages.path(1).path("reasoning_content").asString()).isEqualTo("我想想");
                    assertThat(messages.path(2).path("content").asString()).isEqualTo("echo: hi");
                }))
                .andRespond(withSuccess(sse(answer, stop), MediaType.TEXT_EVENT_STREAM));

        List<AgentEvent> events = new ArrayList<>();
        loop.stream(new ChatCommand(List.of(Message.user("跑一下")), tools), events::add);

        assertThat(events).extracting(event -> event.getClass().getSimpleName())
                .containsExactly("Reasoning", "ToolCallRequested", "ToolCallFinished", "Content", "Done");
        assertThat(events.get(2)).isInstanceOfSatisfying(AgentEvent.ToolCallFinished.class,
                finished -> assertThat(finished.result().content()).isEqualTo("echo: hi"));
        server.verify();
    }

    private static String sse(String... chunks) {
        StringBuilder body = new StringBuilder();
        for (String chunk : chunks) {
            body.append("data: ").append(chunk).append("\n\n");
        }
        return body.append("data: [DONE]\n\n").toString();
    }

    private static RequestMatcher jsonBody(Consumer<JsonNode> assertions) {
        return request -> {
            String body = ((MockClientHttpRequest) request).getBodyAsString();
            assertions.accept(JsonMapper.builder().build().readTree(body));
        };
    }

    private static Tool echoTool() {
        return new Tool() {
            @Override
            public String name() {
                return "echo";
            }

            @Override
            public String description() {
                return "把 text 原样返回，用于测试";
            }

            @Override
            public String parametersSchema() {
                return """
                        {"type":"object","properties":{"text":{"type":"string"}},"required":["text"]}
                        """.strip();
            }

            @Override
            public ToolResult invoke(Map<String, Object> arguments) {
                return ToolResult.ok("echo: " + arguments.get("text"));
            }
        };
    }
}
