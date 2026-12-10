package com.agent.agent.adapter.controller;

import com.agent.agent.adapter.controller.dto.ChatRequest;
import com.agent.agent.adapter.controller.dto.ChatResponse;
import com.agent.agent.application.chat.ChatService;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Objects;

/**
 * 同步对话接口。
 *
 * <p>鉴权由 {@code AuthInterceptor} 统一负责（`/api/v1/chat` 不在白名单里）；
 * 这里不读 {@code userId}——M3 的对话无状态，不落库、不拼 RAG。
 * 响应禁止被缓存：回答属于用户内容。
 */
@RestController
@RequestMapping(path = "/api/v1/chat", produces = MediaType.APPLICATION_JSON_VALUE)
public class ChatController {

    private final ChatService chatService;

    public ChatController(ChatService chatService) {
        this.chatService = Objects.requireNonNull(chatService, "ChatService 不能为空");
    }

    @PostMapping
    public ChatResponse chat(@Valid @RequestBody ChatRequest request, HttpServletResponse response) {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        return ChatResponse.of(chatService.chat(request.toMessages()));
    }
}
