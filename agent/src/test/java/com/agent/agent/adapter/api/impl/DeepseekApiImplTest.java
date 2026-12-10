package com.agent.agent.adapter.api.impl;

import com.agent.agent.application.chat.ChatCommand;
import com.agent.agent.application.chat.ChatResult;
import com.agent.agent.common.exception.AgentException;
import com.agent.agent.common.exception.ErrorCode;
import com.agent.agent.config.properties.LlmProperties;
import com.agent.agent.domain.model.Message;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

import java.net.http.HttpTimeoutException;
import java.util.List;
import java.util.Map;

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
}
