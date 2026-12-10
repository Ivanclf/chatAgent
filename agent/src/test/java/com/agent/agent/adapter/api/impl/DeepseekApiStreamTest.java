package com.agent.agent.adapter.api.impl;

import com.agent.agent.application.chat.ChatCommand;
import com.agent.agent.common.exception.AgentException;
import com.agent.agent.common.exception.ErrorCode;
import com.agent.agent.config.properties.LlmProperties;
import com.agent.agent.domain.model.AgentEvent;
import com.agent.agent.domain.model.Message;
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
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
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
 * 守卫 {@link DeepseekApiImpl#chatStream} 的协议细节：请求带 {@code stream:true}、
 * SSE 逐片解析、思考链与正文分流、结束标记与各类断流/上游错误的错误码转译。
 */
class DeepseekApiStreamTest {

    private static final String BASE_URL = "https://api.deepseek.test";
    private static final String ENDPOINT = BASE_URL + "/chat/completions";

    private MockRestServiceServer server;
    private DeepseekApiImpl api;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        RestClient client = builder.build();
        // 流式与非流式在本测试里共用同一个 mock server：这里验协议，不验两个超时档
        api = new DeepseekApiImpl(properties("sk-test"), client, client, JsonMapper.builder().build());
    }

    private static LlmProperties properties(String apiKey) {
        return new LlmProperties("deepseek",
                Map.of("deepseek", new LlmProperties.Provider(true, BASE_URL, apiKey, "deepseek-reasoner")),
                null, null, null, null, null);
    }

    private static ChatCommand oneUserMessage() {
        return new ChatCommand(List.of(Message.user("hi")));
    }

    /** 把若干 JSON 片段拼成一条以 {@code [DONE]} 收尾的 SSE 响应体。 */
    private static String sse(String... chunks) {
        return sseWithoutDone(chunks) + "data: [DONE]\n\n";
    }

    private static String sseWithoutDone(String... chunks) {
        StringBuilder body = new StringBuilder();
        for (String chunk : chunks) {
            body.append("data: ").append(chunk).append("\n\n");
        }
        return body.toString();
    }

    @Test
    void emitsReasoningContentThenDone() {
        server.expect(requestTo(ENDPOINT))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header(HttpHeaders.ACCEPT, MediaType.TEXT_EVENT_STREAM_VALUE))
                .andExpect(content().json("""
                        {"model":"deepseek-reasoner",
                         "messages":[{"role":"user","content":"hi"}],
                         "stream":true,
                         "reasoning_effort":"medium"}
                        """))
                .andRespond(withSuccess(sse(
                        "{\"choices\":[{\"delta\":{\"reasoning_content\":\"先想\"},\"finish_reason\":null}]}",
                        "{\"choices\":[{\"delta\":{\"content\":\"答案\"},\"finish_reason\":null}]}",
                        "{\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}"
                ), MediaType.TEXT_EVENT_STREAM));

        List<AgentEvent> events = new ArrayList<>();
        api.chatStream(oneUserMessage(), events::add);

        assertThat(events).containsExactly(
                new AgentEvent.Reasoning("先想"),
                new AgentEvent.Content("答案"),
                new AgentEvent.Done("stop"));
        server.verify();
    }

    @Test
    void contentOnlyResponseOmitsReasoning() {
        server.expect(requestTo(ENDPOINT))
                .andRespond(withSuccess(sse(
                        "{\"choices\":[{\"delta\":{\"content\":\"hello\"},\"finish_reason\":null}]}",
                        "{\"choices\":[{\"delta\":{},\"finish_reason\":\"length\"}]}"
                ), MediaType.TEXT_EVENT_STREAM));

        List<AgentEvent> events = new ArrayList<>();
        api.chatStream(oneUserMessage(), events::add);

        assertThat(events).containsExactly(
                new AgentEvent.Content("hello"),
                new AgentEvent.Done("length"));
    }

    @Test
    void ignoresCommentsBlankLinesAndEmptyChoices() {
        String body = ": keep-alive\n\n"
                + "\n"
                + "data: {\"choices\":[],\"usage\":{\"total_tokens\":3}}\n\n"
                + "event: message\n"
                + "data: {\"choices\":[{\"delta\":{\"content\":\"x\"},\"finish_reason\":null}]}\n\n"
                + "data: [DONE]\n\n";

        server.expect(requestTo(ENDPOINT))
                .andRespond(withSuccess(body, MediaType.TEXT_EVENT_STREAM));

        List<AgentEvent> events = new ArrayList<>();
        api.chatStream(oneUserMessage(), events::add);

        assertThat(events).containsExactly(new AgentEvent.Content("x"), new AgentEvent.Done("stop"));
    }

    @Test
    void missingFinishReasonFallsBackToStop() {
        server.expect(requestTo(ENDPOINT))
                .andRespond(withSuccess(sse(
                        "{\"choices\":[{\"delta\":{\"content\":\"x\"},\"finish_reason\":null}]}"
                ), MediaType.TEXT_EVENT_STREAM));

        List<AgentEvent> events = new ArrayList<>();
        api.chatStream(oneUserMessage(), events::add);

        assertThat(events).last().isEqualTo(new AgentEvent.Done("stop"));
    }

    @Test
    void streamEndingBeforeDoneIsRejected() {
        server.expect(requestTo(ENDPOINT))
                .andRespond(withSuccess(sseWithoutDone(
                        "{\"choices\":[{\"delta\":{\"content\":\"x\"},\"finish_reason\":null}]}"
                ), MediaType.TEXT_EVENT_STREAM));

        assertThatThrownBy(() -> api.chatStream(oneUserMessage(), event -> { }))
                .isInstanceOfSatisfying(AgentException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.LLM_UPSTREAM_ERROR))
                .hasMessageContaining("未正常结束");
    }

    @Test
    void streamWithoutAnyContentIsRejected() {
        server.expect(requestTo(ENDPOINT))
                .andRespond(withSuccess(sse(
                        "{\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}"
                ), MediaType.TEXT_EVENT_STREAM));

        assertThatThrownBy(() -> api.chatStream(oneUserMessage(), event -> { }))
                .isInstanceOfSatisfying(AgentException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.LLM_UPSTREAM_ERROR))
                .hasMessageContaining("空内容");
    }

    @Test
    void upstreamErrorStatusIsTranslated() {
        server.expect(requestTo(ENDPOINT))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR).body("upstream down"));

        assertThatThrownBy(() -> api.chatStream(oneUserMessage(), event -> { }))
                .isInstanceOfSatisfying(AgentException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.LLM_UPSTREAM_ERROR));
    }

    @Test
    void errorObjectInsideStreamIsTranslated() {
        server.expect(requestTo(ENDPOINT))
                .andRespond(withSuccess(sse(
                        "{\"error\":{\"message\":\"quota\"}}"
                ), MediaType.TEXT_EVENT_STREAM));

        assertThatThrownBy(() -> api.chatStream(oneUserMessage(), event -> { }))
                .isInstanceOfSatisfying(AgentException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.LLM_UPSTREAM_ERROR));
    }

    @Test
    void malformedChunkIsTranslated() {
        server.expect(requestTo(ENDPOINT))
                .andRespond(withSuccess(sse("not-json"), MediaType.TEXT_EVENT_STREAM));

        assertThatThrownBy(() -> api.chatStream(oneUserMessage(), event -> { }))
                .isInstanceOfSatisfying(AgentException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.LLM_UPSTREAM_ERROR));
    }

    @Test
    void sinkFailureIsNotSwallowed() {
        server.expect(requestTo(ENDPOINT))
                .andRespond(withSuccess(sse(
                        "{\"choices\":[{\"delta\":{\"content\":\"x\"},\"finish_reason\":null}]}"
                ), MediaType.TEXT_EVENT_STREAM));

        // 客户端断开：sink 的异常必须原样冒出，不能被翻成“上游错误”
        assertThatThrownBy(() -> api.chatStream(oneUserMessage(), event -> {
            throw new IllegalStateException("client gone");
        }))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("client gone");
    }

    @Test
    void aggregatesToolCallDeltasAndSkipsDone() {
        // arguments 是逐片到达的字符串：第一片只有前半截，第二片补完
        String first = """
                {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_1","type":"function","function":{"name":"run_command","arguments":"{\\"command\\":"}}]},"finish_reason":null}]}
                """;
        String second = """
                {"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"\\"ls -la\\"}"}}]},"finish_reason":null}]}
                """;
        String last = "{\"choices\":[{\"delta\":{},\"finish_reason\":\"tool_calls\"}]}";

        server.expect(requestTo(ENDPOINT))
                .andExpect(jsonBody(root -> assertThat(
                        root.path("tools").path(0).path("function").path("name").asString())
                        .isEqualTo("run_command")))
                .andRespond(withSuccess(sse(first, second, last), MediaType.TEXT_EVENT_STREAM));

        List<AgentEvent> events = new ArrayList<>();
        api.chatStream(new ChatCommand(List.of(Message.user("hi")), List.of(runCommand())), events::add);

        // 工具轮次不发 done：客户端不能提前以为流结束，done 由 ReActLoop 在最后一轮发
        assertThat(events).singleElement().isInstanceOfSatisfying(AgentEvent.ToolCallRequested.class, requested -> {
            assertThat(requested.call().id()).isEqualTo("call_1");
            assertThat(requested.call().name()).isEqualTo("run_command");
            assertThat(requested.call().arguments()).containsEntry("command", "ls -la");
        });
        server.verify();
    }

    @Test
    void contentBeforeToolCallIsStillStreamed() {
        String content = "{\"choices\":[{\"delta\":{\"content\":\"我先看看\"},\"finish_reason\":null}]}";
        String call = """
                {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_1","type":"function","function":{"name":"run_command","arguments":"{\\"command\\":\\"ls\\"}"}}]},"finish_reason":"tool_calls"}]}
                """;

        server.expect(requestTo(ENDPOINT))
                .andRespond(withSuccess(sse(content, call), MediaType.TEXT_EVENT_STREAM));

        List<AgentEvent> events = new ArrayList<>();
        api.chatStream(new ChatCommand(List.of(Message.user("hi")), List.of(runCommand())), events::add);

        assertThat(events).extracting(event -> event.getClass().getSimpleName())
                .containsExactly("Content", "ToolCallRequested");
    }

    @Test
    void incompleteToolCallFragmentIsNotHandedToTheTool() {
        // 缺 id / name 的片段拼不成调用：宁可按空回答失败，也不把半截参数交给工具
        server.expect(requestTo(ENDPOINT))
                .andRespond(withSuccess(sse(
                        "{\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"function\":{\"arguments\":\"{}\"}}]},\"finish_reason\":\"tool_calls\"}]}"
                ), MediaType.TEXT_EVENT_STREAM));

        assertThatThrownBy(() -> api.chatStream(new ChatCommand(List.of(Message.user("hi"))), event -> { }))
                .isInstanceOfSatisfying(AgentException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.LLM_UPSTREAM_ERROR))
                .hasMessageContaining("空内容");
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
                return "{\"type\":\"object\"}";
            }

            @Override
            public ToolResult invoke(Map<String, Object> arguments) {
                return ToolResult.ok("");
            }
        };
    }
}
