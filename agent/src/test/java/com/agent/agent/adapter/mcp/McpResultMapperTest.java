package com.agent.agent.adapter.mcp;

import com.agent.agent.domain.model.ToolResult;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** 守卫 MCP 工具结果的文本化：多段拼接、二进制占位、错误透传。 */
class McpResultMapperTest {

    private final McpResultMapper mapper = new McpResultMapper(JsonMapper.builder().build());

    @Test
    void concatenatesTextPartsWithNewlines() {
        ToolResult result = mapper.toToolResult(new McpSchema.CallToolResult(
                List.of(new McpSchema.TextContent("第一段"), new McpSchema.TextContent("第二段")), false));

        assertThat(result.content()).isEqualTo("第一段\n第二段");
        assertThat(result.isError()).isFalse();
    }

    @Test
    void skipsEmptyTextParts() {
        ToolResult result = mapper.toToolResult(new McpSchema.CallToolResult(
                List.of(new McpSchema.TextContent(""), new McpSchema.TextContent("正文")), false));

        assertThat(result.content()).isEqualTo("正文");
    }

    @Test
    void nullIsErrorMeansFalseAndTrueIsPreserved() {
        McpSchema.CallToolResult ok = new McpSchema.CallToolResult(List.of(new McpSchema.TextContent("x")), null);
        McpSchema.CallToolResult error = new McpSchema.CallToolResult("出错了", true);

        assertThat(mapper.toToolResult(ok).isError()).isFalse();
        assertThat(mapper.toToolResult(error).isError()).isTrue();
        assertThat(mapper.toToolResult(error).content()).isEqualTo("出错了");
    }

    @Test
    void imagesAndAudioBecomePlaceholdersNotBase64() {
        String base64 = "QUJDREVGRw==";
        McpSchema.CallToolResult result = new McpSchema.CallToolResult(List.of(
                new McpSchema.ImageContent(null, base64, "image/png"),
                new McpSchema.AudioContent(null, base64, "audio/mpeg")), false);

        String content = mapper.toToolResult(result).content();

        assertThat(content).contains("图片", "image/png", "base64 12 字符")
                .contains("音频", "audio/mpeg")
                .doesNotContain(base64);
    }

    @Test
    void embeddedTextResourceIsInlined() {
        McpSchema.CallToolResult result = new McpSchema.CallToolResult(List.of(
                new McpSchema.EmbeddedResource(null,
                        new McpSchema.TextResourceContents("file:///tmp/a.txt", "text/plain", "文件正文"))), false);

        assertThat(mapper.toToolResult(result).content()).isEqualTo("文件正文");
    }

    @Test
    void blobResourceIsPlaceholder() {
        String base64 = "QUJD";
        McpSchema.CallToolResult result = new McpSchema.CallToolResult(List.of(
                new McpSchema.EmbeddedResource(null,
                        new McpSchema.BlobResourceContents("file:///tmp/a.bin", "application/octet-stream", base64))),
                false);

        String content = mapper.toToolResult(result).content();

        assertThat(content).contains("二进制资源", "file:///tmp/a.bin", "application/octet-stream")
                .doesNotContain(base64);
    }

    @Test
    void resourceLinkIsPlaceholder() {
        McpSchema.CallToolResult result = new McpSchema.CallToolResult(List.of(
                McpSchema.ResourceLink.builder().name("报告").uri("file:///tmp/report.md").build()), false);

        assertThat(mapper.toToolResult(result).content())
                .contains("资源链接", "报告", "file:///tmp/report.md");
    }

    @Test
    void structuredContentIsAppendedAsJson() {
        McpSchema.CallToolResult result = new McpSchema.CallToolResult(
                List.of(new McpSchema.TextContent("done")), false, Map.of("count", 3), null);

        String content = mapper.toToolResult(result).content();

        assertThat(content).contains("done", "[structuredContent]", "\"count\":3");
    }

    @Test
    void emptyContentIsAnEmptyString() {
        assertThat(mapper.toToolResult(new McpSchema.CallToolResult(List.of(), false)).content()).isEmpty();
    }
}
