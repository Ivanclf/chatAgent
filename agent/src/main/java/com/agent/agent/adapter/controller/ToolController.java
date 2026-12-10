package com.agent.agent.adapter.controller;

import com.agent.agent.adapter.controller.dto.ToolInfoResponse;
import com.agent.agent.domain.tool.Tool;
import com.agent.agent.domain.tool.ToolRegistry;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Objects;

/**
 * 工具清单：{@code GET /api/v1/tools}。
 *
 * <p>列的是<b>当前进程里真正注册成功</b>的工具——终端工具关闭时这里没有它，
 * 客户端据此判断「这个后端现在能不能动手」，不用猜配置。
 *
 * <p>鉴权由 {@code AuthInterceptor} 统一负责（不在白名单里）。
 */
@RestController
@RequestMapping("/api/v1/tools")
public class ToolController {

    private final ToolRegistry registry;
    private final JsonMapper jsonMapper;

    public ToolController(ToolRegistry registry, JsonMapper jsonMapper) {
        this.registry = Objects.requireNonNull(registry, "ToolRegistry 不能为空");
        this.jsonMapper = Objects.requireNonNull(jsonMapper, "JsonMapper 不能为空");
    }

    /** 全部已注册工具，按名字排序（{@link ToolRegistry#list()} 保证）。 */
    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    public List<ToolInfoResponse> list() {
        return registry.list().stream()
                .map(tool -> new ToolInfoResponse(tool.name(), tool.description(), schemaOf(tool), tool.source()))
                .toList();
    }

    /**
     * schema 原文 → JSON 对象。
     *
     * <p>注册表只保证 schema 非空、不保证是合法 JSON；写坏了属于编程错误，
     * 让它以 500 暴露出来，而不是返回一个空对象让客户端以为「这个工具没有参数」。
     */
    private JsonNode schemaOf(Tool tool) {
        try {
            return jsonMapper.readTree(tool.parametersSchema());
        } catch (JacksonException e) {
            throw new IllegalStateException("工具 " + tool.name() + " 的 parametersSchema 不是合法 JSON", e);
        }
    }
}
