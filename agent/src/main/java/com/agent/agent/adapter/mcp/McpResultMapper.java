package com.agent.agent.adapter.mcp;

import com.agent.agent.domain.model.ToolResult;
import io.modelcontextprotocol.spec.McpSchema;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Objects;

/**
 * MCP {@code tools/call} 结果 → 本项目 {@link ToolResult}。
 *
 * <p>关键取舍：<b>图片 / 音频 / 二进制资源只放占位符</b>，不把 base64 回灌给模型。
 * 一张几百 KB 的图片转成 base64 就是几十万字符，既超出 {@code tool.max-output-chars}，
 * 又吃满上下文，而且模型对 base64 本身没有可用信息。
 *
 * <p>多个文本片段按换行拼接；{@code structuredContent} 有值时追加成 JSON，方便模型读结构化结果。
 */
public final class McpResultMapper {

    private static final Logger log = LoggerFactory.getLogger(McpResultMapper.class);

    private final JsonMapper jsonMapper;

    public McpResultMapper(JsonMapper jsonMapper) {
        this.jsonMapper = Objects.requireNonNull(jsonMapper, "JsonMapper 不能为空");
    }

    public ToolResult toToolResult(McpSchema.CallToolResult result) {
        Objects.requireNonNull(result, "CallToolResult 不能为空");

        boolean isError = Boolean.TRUE.equals(result.isError());
        StringBuilder text = new StringBuilder();

        List<McpSchema.Content> contents = result.content();
        if (contents != null) {
            for (McpSchema.Content content : contents) {
                appendContent(text, content);
            }
        }
        if (result.structuredContent() != null) {
            appendStructured(text, result.structuredContent());
        }

        // 空输出是合法的：ToolResult 约定无输出传空串，不要造一个「(empty)」符号
        return new ToolResult(text.toString(), isError);
    }

    private void appendContent(StringBuilder out, McpSchema.Content content) {
        if (content == null) {
            return;
        }
        if (content instanceof McpSchema.TextContent textContent) {
            appendBlock(out, textContent.text());
        } else if (content instanceof McpSchema.ImageContent image) {
            appendBlock(out, "[图片 mimeType=" + image.mimeType()
                    + "，base64 " + length(image.data()) + " 字符，已省略]");
        } else if (content instanceof McpSchema.AudioContent audio) {
            appendBlock(out, "[音频 mimeType=" + audio.mimeType()
                    + "，base64 " + length(audio.data()) + " 字符，已省略]");
        } else if (content instanceof McpSchema.EmbeddedResource embedded) {
            appendResource(out, embedded.resource());
        } else if (content instanceof McpSchema.ResourceLink link) {
            appendBlock(out, "[资源链接 " + link.name() + " (" + link.uri() + ")]");
        } else {
            appendBlock(out, "[不支持的 MCP 内容类型：" + content.type() + "]");
        }
    }

    private void appendResource(StringBuilder out, McpSchema.ResourceContents resource) {
        if (resource instanceof McpSchema.TextResourceContents textResource) {
            appendBlock(out, textResource.text());
        } else if (resource instanceof McpSchema.BlobResourceContents blob) {
            appendBlock(out, "[二进制资源 " + blob.uri() + "，mimeType=" + blob.mimeType()
                    + "，base64 " + length(blob.blob()) + " 字符，已省略]");
        } else if (resource != null) {
            appendBlock(out, "[资源 " + resource.uri() + "，mimeType=" + resource.mimeType() + "]");
        }
    }

    private void appendStructured(StringBuilder out, Object structuredContent) {
        try {
            appendBlock(out, "[structuredContent]\n" + jsonMapper.writeValueAsString(structuredContent));
        } catch (JacksonException e) {
            // 结构化内容是 server 给的附加信息，序列化失败不该让整次工具调用失败
            log.warn("MCP structuredContent 序列化失败，已忽略", e);
        }
    }

    private static void appendBlock(StringBuilder out, String block) {
        if (block == null || block.isEmpty()) {
            return;
        }
        if (!out.isEmpty() && out.charAt(out.length() - 1) != '\n') {
            out.append('\n');
        }
        out.append(block);
    }

    private static int length(String value) {
        return (value == null) ? 0 : value.length();
    }
}
