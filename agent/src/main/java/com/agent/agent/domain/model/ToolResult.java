package com.agent.agent.domain.model;

import java.util.Objects;

/**
 * 一次工具调用的结果。
 *
 * @param content 工具输出，给模型看的那段文本；**无输出时传空字符串，不要传 {@code null}**
 * @param isError 是否为工具报告的错误结果
 */
public record ToolResult(String content, boolean isError) {

    public ToolResult {
        Objects.requireNonNull(content, "content 不能为空，无输出请传空字符串");
    }

    /** 成功结果。 */
    public static ToolResult ok(String content) {
        return new ToolResult(content, false);
    }

    /** 工具报告的错误结果（调用本身成功了，是工具说「这事办不成」）。 */
    public static ToolResult error(String message) {
        return new ToolResult(message, true);
    }
}
