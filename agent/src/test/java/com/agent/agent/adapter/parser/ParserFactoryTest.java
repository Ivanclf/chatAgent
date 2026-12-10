package com.agent.agent.adapter.parser;

import com.agent.agent.adapter.parser.impl.DocParserImpl;
import com.agent.agent.adapter.parser.impl.PdfParserImpl;
import com.agent.agent.adapter.parser.impl.TextParserImpl;
import com.agent.agent.adapter.parser.impl.XlsParserImpl;
import com.agent.agent.common.exception.AgentException;
import com.agent.agent.common.exception.ErrorCode;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link ParserFactory}：注册顺序与查找语义。
 *
 * <p>工厂只有两件事可测：<b>按扩展名 / 内容分派到正确的解析器</b>，以及
 * <b>找不到时抛 {@code DOC_FORMAT_UNSUPPORTED} 而不是返回 null</b>。
 * 这里用真实解析器而不是 mock：装配出来的就是运行时那一组。
 */
class ParserFactoryTest {

    @Test
    void dispatchesToTheParserThatClaimsTheFile() {
        ParserFactory factory = factory();

        assertThat(factory.get(file("notes.md", "# 标题".getBytes(StandardCharsets.UTF_8))))
                .isInstanceOf(TextParserImpl.class);
        assertThat(factory.get(file("report.docx", zip())))
                .isInstanceOf(DocParserImpl.class);
        assertThat(factory.get(file("data.xlsx", zip())))
                .isInstanceOf(XlsParserImpl.class);
        assertThat(factory.get(file("contract.pdf", "%PDF-1.7".getBytes(StandardCharsets.US_ASCII))))
                .isInstanceOf(PdfParserImpl.class);
    }

    @Test
    void worksEndToEndThroughTheFactory() {
        MockMultipartFile markdown = file("notes.md", "# 标题\n\n正文".getBytes(StandardCharsets.UTF_8));

        assertThat(factory().get(markdown).parse(markdown)).isEqualTo("# 标题\n\n正文");
    }

    @Test
    void unsupportedExtensionFailsWithDocFormatUnsupported() {
        MockMultipartFile exe = file("setup.exe", new byte[]{'M', 'Z', 0, 0});

        assertThatThrownBy(() -> factory().get(exe))
                .isInstanceOfSatisfying(AgentException.class, exception -> {
                    assertThat(exception.errorCode()).isEqualTo(ErrorCode.DOC_FORMAT_UNSUPPORTED);
                    assertThat(exception.getMessage()).contains(".exe");
                });
    }

    @Test
    void mislabeledContentIsNotClaimedByExtensionAlone() {
        // 扩展名 .txt、内容是 zip：文本解析器的内容嗅探必须拒收
        byte[] zip = new byte[]{'P', 'K', 3, 4, 0, 0, 0, 0};

        assertThatThrownBy(() -> factory().get(file("fake.txt", zip)))
                .isInstanceOfSatisfying(AgentException.class,
                        exception -> assertThat(exception.errorCode()).isEqualTo(ErrorCode.DOC_FORMAT_UNSUPPORTED));
    }

    @Test
    void fileNameWithoutExtensionIsReportedClearly() {
        assertThatThrownBy(() -> factory().get(file("README", "x".getBytes(StandardCharsets.UTF_8))))
                .isInstanceOfSatisfying(AgentException.class, exception -> {
                    assertThat(exception.errorCode()).isEqualTo(ErrorCode.DOC_FORMAT_UNSUPPORTED);
                    assertThat(exception.getMessage()).contains("没有扩展名");
                });
    }

    @Test
    void nullFileIsAProgrammingError() {
        assertThatThrownBy(() -> factory().get(null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void lookupOrderDoesNotDependOnMapIterationOrder() {
        // 故意倒着放：注册顺序由 bean 名决定，不能随注入的 Map 顺序漂移
        Map<String, Parser> reversed = new LinkedHashMap<>();
        reversed.put("xlsParserImpl", new XlsParserImpl());
        reversed.put("textParserImpl", new TextParserImpl());
        reversed.put("pdfParserImpl", new PdfParserImpl());
        reversed.put("docParserImpl", new DocParserImpl());

        assertThat(new ParserFactory(reversed).parsers())
                .hasExactlyElementsOfTypes(DocParserImpl.class, PdfParserImpl.class,
                        TextParserImpl.class, XlsParserImpl.class);
    }

    @Test
    void emptyRegistryIsAStartupFailure() {
        // 没有解析器 = 知识库上传必然全部失败，属于装配错误，不能等到第一次上传才暴露
        assertThatThrownBy(() -> new ParserFactory(Map.of()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Parser");
    }

    private static ParserFactory factory() {
        Map<String, Parser> parsers = new LinkedHashMap<>();
        parsers.put("docParserImpl", new DocParserImpl());
        parsers.put("pdfParserImpl", new PdfParserImpl());
        parsers.put("textParserImpl", new TextParserImpl());
        parsers.put("xlsParserImpl", new XlsParserImpl());
        return new ParserFactory(parsers);
    }

    private static MockMultipartFile file(String fileName, byte[] content) {
        return new MockMultipartFile("file", fileName, "application/octet-stream", content);
    }

    /** 最小 ZIP 头：docx / xlsx 的容器魔数，够让这两个解析器认领（内容正确性由各自的用例覆盖）。 */
    private static byte[] zip() {
        return new byte[]{'P', 'K', 3, 4, 0, 0, 0, 0};
    }
}
