package com.agent.agent;

import com.agent.agent.application.chat.ChatCommand;
import com.agent.agent.application.chat.ChatResult;
import com.agent.agent.application.chat.LlmClient;
import com.agent.agent.application.login.TokenService;
import com.agent.agent.domain.model.AgentEvent;
import com.agent.agent.domain.model.Message;
import com.agent.agent.domain.user.RefreshTokenStore;
import com.agent.agent.domain.user.UserRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * M3 验收回归：真实 token 走完 `AuthInterceptor → ChatController → ChatService`，
 * 只有最外层的模型调用换成替身（不连外网、不需要 Redis）。
 *
 * <p>与 {@code ChatControllerMvcTest} 的分工：那边测 HTTP 契约，这里证明
 * "带 token 的请求确实能到 ChatService、无 token 进不来"。
 */
@SpringBootTest
@AutoConfigureMockMvc
class ChatFlowIntegrationTest {

    /** 启动期 Seeder 会写用户存储；换成替身，测试不碰 Redis。 */
    @MockitoBean
    private UserRepository userRepository;

    /** 登录/签发 token 会写刷新令牌；换成替身，测试不碰 Redis。 */
    @MockitoBean
    private RefreshTokenStore refreshTokenStore;

    /** 模型调用换成替身；ApiFactory 的启动校验仍由真实配置覆盖。 */
    @MockitoBean
    private LlmClient llmClient;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private TokenService tokenService;

    private String bearerToken() {
        return "Bearer " + tokenService.issue("u-1").accessToken();
    }

    @Test
    void validTokenAndHistoryReachChatService() throws Exception {
        when(llmClient.chat(any(ChatCommand.class))).thenReturn(new ChatResult(
                Message.assistant("answer", "think"), ChatResult.Usage.empty(), "stop"));

        mockMvc.perform(post("/api/v1/chat")
                        .header(HttpHeaders.AUTHORIZATION, bearerToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"messages":[{"role":"user","content":"hi"},
                                             {"role":"assistant","content":"hello"},
                                             {"role":"user","content":"again"}]}
                                """))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.content").value("answer"))
                .andExpect(jsonPath("$.reasoning").value("think"))
                .andExpect(jsonPath("$.finishReason").value("stop"));

        verify(llmClient).chat(any(ChatCommand.class));
    }

    @Test
    void requestWithoutTokenNeverReachesChatService() throws Exception {
        mockMvc.perform(post("/api/v1/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"messages":[{"role":"user","content":"hi"}]}
                                """))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_TOKEN_MISSING"));

        verifyNoInteractions(llmClient);
    }

    @Test
    void overLimitHistoryIsRejectedBeforeModelCall() throws Exception {
        StringBuilder messages = new StringBuilder("[");
        for (int i = 0; i < 41; i++) {
            if (i > 0) {
                messages.append(',');
            }
            messages.append("{\"role\":\"user\",\"content\":\"m").append(i).append("\"}");
        }
        messages.append(']');

        mockMvc.perform(post("/api/v1/chat")
                        .header(HttpHeaders.AUTHORIZATION, bearerToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"messages\":" + messages + "}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CHAT_CONTEXT_TOO_LARGE"));

        verifyNoInteractions(llmClient);
    }

    @Test
    void streamWithTokenEmitsSseFrames() throws Exception {
        doAnswer(invocation -> {
            Consumer<AgentEvent> sink = invocation.getArgument(1);
            sink.accept(new AgentEvent.Reasoning("think"));
            sink.accept(new AgentEvent.Content("answer"));
            sink.accept(new AgentEvent.Done("stop"));
            return null;
        }).when(llmClient).chatStream(any(ChatCommand.class), any());

        MvcResult result = mockMvc.perform(post("/api/v1/chat/stream")
                        .header(HttpHeaders.AUTHORIZATION, bearerToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"messages":[{"role":"user","content":"hi"}]}
                                """))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(result))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_EVENT_STREAM))
                .andExpect(content().string(containsString("event:reasoning")))
                .andExpect(content().string(containsString("event:content")))
                .andExpect(content().string(containsString("event:done")))
                .andExpect(content().string(containsString("\"finishReason\":\"stop\"")));

        ArgumentCaptor<ChatCommand> captor = ArgumentCaptor.forClass(ChatCommand.class);
        verify(llmClient).chatStream(captor.capture(), any());
        assertThat(captor.getValue().messages())
                .first()
                .extracting(Message::role)
                .isEqualTo(Message.Role.SYSTEM);
    }

    @Test
    void streamWithoutTokenNeverStartsAsync() throws Exception {
        mockMvc.perform(post("/api/v1/chat/stream")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"messages":[{"role":"user","content":"hi"}]}
                                """))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_TOKEN_MISSING"))
                .andExpect(request().asyncNotStarted());

        verifyNoInteractions(llmClient);
    }
}
