package com.agent.agent.adapter.controller;

import com.agent.agent.application.chat.ChatCommand;
import com.agent.agent.application.chat.ChatService;
import com.agent.agent.common.exception.AgentException;
import com.agent.agent.common.exception.ErrorCode;
import com.agent.agent.common.exception.GlobalExceptionHandler;
import com.agent.agent.common.security.UserContext;
import com.agent.agent.config.properties.SseProperties;
import com.agent.agent.domain.model.AgentEvent;
import com.agent.agent.domain.model.Message;
import com.agent.agent.domain.model.ToolCall;
import com.agent.agent.domain.model.ToolResult;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;
import org.springframework.web.servlet.HandlerInterceptor;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 守卫 {@code POST /api/v1/chat/stream} 的 HTTP 契约：SSE 帧名与载荷、建连前 400、
 * 建连后错误一律走 {@code error} 事件且不与 {@code done} 同时出现。
 *
 * <p>执行器换成同步的 {@code Runnable::run}：流在控制器返回前就结束，断言不用等。
 */
class ChatStreamControllerMvcTest {

    private static final String BODY = "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}";

    private ChatService chatService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        chatService = mock(ChatService.class);
        LocalValidatorFactoryBean validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();
        mockMvc = MockMvcBuilders.standaloneSetup(
                        new ChatController(chatService, Runnable::run, new SseProperties(Duration.ZERO)))
                .setControllerAdvice(new GlobalExceptionHandler())
                .setValidator(validator)
                // 控制器要从 UserContext 取 userId（工具审计用），这里补上拦截器，不引完整鉴权
                .addInterceptors(new HandlerInterceptor() {
                    @Override
                    public boolean preHandle(HttpServletRequest request, HttpServletResponse response,
                                             Object handler) {
                        UserContext.set("test-user");
                        return true;
                    }

                    @Override
                    public void afterCompletion(HttpServletRequest request, HttpServletResponse response,
                                                Object handler, Exception ex) {
                        UserContext.clear();
                    }
                })
                .build();
    }

    private static ChatCommand command() {
        return new ChatCommand(List.of(Message.user("hi")));
    }

    private MvcResult perform() throws Exception {
        return mockMvc.perform(post("/api/v1/chat/stream")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(BODY))
                .andExpect(request().asyncStarted())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andReturn();
    }

    @Test
    void emitsReasoningContentAndDone() throws Exception {
        when(chatService.prepare(anyList(), anyString())).thenReturn(command());
        doAnswer(invocation -> {
            Consumer<AgentEvent> sink = invocation.getArgument(1);
            sink.accept(new AgentEvent.Reasoning("想"));
            sink.accept(new AgentEvent.Content("答"));
            sink.accept(new AgentEvent.Done("stop"));
            return null;
        }).when(chatService).stream(any(ChatCommand.class), any());

        MvcResult result = perform();

        MvcResult dispatched = mockMvc.perform(asyncDispatch(result))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_EVENT_STREAM))
                .andReturn();

        // SSE 响应的 Content-Type 不带 charset，MockHttpServletResponse 的默认解码会按
        // ISO-8859-1 把中文读成乱码；按 SSE 规范这里就是 UTF-8。
        String body = dispatched.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(body)
                .contains("event:reasoning")
                .contains("\"delta\":\"想\"")
                .contains("event:content")
                .contains("\"delta\":\"答\"")
                .contains("event:done")
                .contains("\"finishReason\":\"stop\"")
                .doesNotContain("event:error");
    }

    @Test
    void emitsCitationFrameBeforeContent() throws Exception {
        when(chatService.prepare(anyList(), anyString())).thenReturn(command());
        doAnswer(invocation -> {
            Consumer<AgentEvent> sink = invocation.getArgument(1);
            sink.accept(new AgentEvent.Citation("doc-1", "重启命令是 restart", 0.83));
            sink.accept(new AgentEvent.Content("答"));
            sink.accept(new AgentEvent.Done("stop"));
            return null;
        }).when(chatService).stream(any(ChatCommand.class), any());

        MvcResult result = perform();
        MvcResult dispatched = mockMvc.perform(asyncDispatch(result)).andExpect(status().isOk()).andReturn();
        String body = dispatched.getResponse().getContentAsString(StandardCharsets.UTF_8);

        // 载荷按 AGENT §8 只有 docId / snippet / score；引用必须排在正文之前
        assertThat(body)
                .contains("event:citation")
                .contains("\"docId\":\"doc-1\"")
                .contains("\"snippet\":\"重启命令是 restart\"")
                .contains("\"score\":0.83");
        assertThat(body.indexOf("event:citation")).isLessThan(body.indexOf("event:content"));
    }

    @Test
    void emitsToolCallAndToolResultFrames() throws Exception {
        when(chatService.prepare(anyList(), anyString())).thenReturn(command());
        doAnswer(invocation -> {
            Consumer<AgentEvent> sink = invocation.getArgument(1);
            sink.accept(new AgentEvent.ToolCallRequested(
                    new ToolCall("call_1", "run_command", Map.of("command", "ls"))));
            sink.accept(new AgentEvent.ToolCallFinished("call_1", ToolResult.ok("exit=0\nok")));
            sink.accept(new AgentEvent.Done("stop"));
            return null;
        }).when(chatService).stream(any(ChatCommand.class), any());

        MvcResult result = perform();
        MvcResult dispatched = mockMvc.perform(asyncDispatch(result)).andExpect(status().isOk()).andReturn();
        String body = dispatched.getResponse().getContentAsString(StandardCharsets.UTF_8);

        assertThat(body)
                .contains("event:tool_call")
                .contains("\"name\":\"run_command\"")
                .contains("\"command\":\"ls\"")
                .contains("event:tool_result")
                .contains("\"isError\":false")
                .contains("\"result\":\"exit=0");
        // 事件顺序必须是 tool_call → tool_result → done，客户端才能按顺序渲染
        assertThat(body.indexOf("event:tool_call"))
                .isLessThan(body.indexOf("event:tool_result"));
        assertThat(body.indexOf("event:tool_result"))
                .isLessThan(body.indexOf("event:done"));
    }

    @Test
    void upstreamFailureBecomesErrorEvent() throws Exception {
        when(chatService.prepare(anyList(), anyString())).thenReturn(command());
        doThrow(new AgentException(ErrorCode.LLM_UPSTREAM_ERROR))
                .when(chatService).stream(any(ChatCommand.class), any());

        MvcResult result = perform();

        mockMvc.perform(asyncDispatch(result))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("event:error")))
                .andExpect(content().string(containsString("LLM_UPSTREAM_ERROR")))
                // error 与 done 互斥
                .andExpect(content().string(not(containsString("event:done"))));
    }

    @Test
    void unexpectedFailureBecomesInternalErrorEvent() throws Exception {
        when(chatService.prepare(anyList(), anyString())).thenReturn(command());
        doThrow(new IllegalStateException("boom"))
                .when(chatService).stream(any(ChatCommand.class), any());

        MvcResult result = perform();

        mockMvc.perform(asyncDispatch(result))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("event:error")))
                .andExpect(content().string(containsString("INTERNAL_ERROR")))
                // 异常细节不能外泄
                .andExpect(content().string(not(containsString("boom"))));
    }

    @Test
    void validationFailureStaysProblemDetail() throws Exception {
        when(chatService.prepare(anyList(), anyString()))
                .thenThrow(new AgentException(ErrorCode.CHAT_MESSAGES_INVALID, "messages 不能为空"));

        mockMvc.perform(post("/api/v1/chat/stream")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(BODY))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CHAT_MESSAGES_INVALID"))
                .andExpect(request().asyncNotStarted());

        verify(chatService, never()).stream(any(ChatCommand.class), any());
    }

    @Test
    void pumpThreadSeesTheRequestUserContext() throws Exception {
        when(chatService.prepare(anyList(), anyString())).thenReturn(command());
        AtomicReference<String> seenInPump = new AtomicReference<>();
        doAnswer(invocation -> {
            // ThreadLocal 不跨线程：控制器必须把 userId 显式带进来，否则工具审计日志里是空的
            seenInPump.set(UserContext.currentUserId().orElse(null));
            Consumer<AgentEvent> sink = invocation.getArgument(1);
            sink.accept(new AgentEvent.Done("stop"));
            return null;
        }).when(chatService).stream(any(ChatCommand.class), any());

        MvcResult result = perform();
        mockMvc.perform(asyncDispatch(result)).andExpect(status().isOk());

        assertThat(seenInPump.get()).isEqualTo("test-user");
    }
}
