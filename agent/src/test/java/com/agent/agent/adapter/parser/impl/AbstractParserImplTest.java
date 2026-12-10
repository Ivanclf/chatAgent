package com.agent.agent.adapter.parser.impl;

import com.agent.agent.adapter.parser.Parser;
import com.agent.agent.common.exception.AgentException;
import com.agent.agent.common.exception.ErrorCode;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 守卫 {@link AbstractParserImpl} 的公共工具：扩展名、编码、内容嗅探、文本归一。
 *
 * <p>这些函数是四个解析器共用的地基——扩展名切错，工厂就会把文件交给错的解析器；
 * 归一漏掉 {@code \f}，PDF 的分页符会跟着正文进提示词。
 */
class AbstractParserImplTest {

    private static final Charset GB18030 = Charset.forName("GB18030");

    @Test
    void unimplementedParserFailsLoudly() {
        Parser parser = new AbstractParserImpl() {
        };
        MockMultipartFile file = file("a.txt", "hello".getBytes(StandardCharsets.UTF_8));

        // 返回 false / "" 会让调用方静默拿到空结果，所以必须抛
        assertThatThrownBy(() -> parser.canParse("a.txt"))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> parser.canParse(file))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> parser.parse(file))
                .isInstanceOf(UnsupportedOperationException.class)
                .hasMessageContaining("AbstractParserImpl");
    }

    @Test
    void takesExtensionFromBaseNameOnly() {
        assertThat(AbstractParserImpl.extensionOf("report.v2.DOCX")).isEqualTo("docx");
        assertThat(AbstractParserImpl.extensionOf("C:\\fakepath\\报告.md")).isEqualTo("md");
        assertThat(AbstractParserImpl.extensionOf("/tmp/报告.PdF")).isEqualTo("pdf");

        // 目录名里的点不是扩展名
        assertThat(AbstractParserImpl.extensionOf("C:\\docs.v2\\file")).isEmpty();
        // 隐藏文件：点后面是文件名本身
        assertThat(AbstractParserImpl.extensionOf(".gitignore")).isEmpty();
        assertThat(AbstractParserImpl.extensionOf("trailing.")).isEmpty();
        assertThat(AbstractParserImpl.extensionOf("noextension")).isEmpty();
        assertThat(AbstractParserImpl.extensionOf(null)).isEmpty();
    }

    @Test
    void readsFileNameSafely() {
        assertThat(AbstractParserImpl.fileNameOf(null)).isEmpty();
        assertThat(AbstractParserImpl.fileNameOf(file(null, new byte[0]))).isEmpty();
        assertThat(AbstractParserImpl.fileNameOf(file("a.txt", new byte[0]))).isEqualTo("a.txt");
    }

    @Test
    void normalizesLineEndingsTrailingSpacesAndBlankRuns() {
        assertThat(AbstractParserImpl.normalizeText("a  \r\n\r\n\r\n\r\nb\r\n"))
                .isEqualTo("a\n\nb");
        assertThat(AbstractParserImpl.normalizeText("  首行\r次行  \r\n"))
                .isEqualTo("  首行\n次行");
        assertThat(AbstractParserImpl.normalizeText("keep\n  indented code")).isEqualTo("keep\n  indented code");
        assertThat(AbstractParserImpl.normalizeText(null)).isEmpty();
        assertThat(AbstractParserImpl.normalizeText("  \n\t\n ")).isEmpty();
    }

    @Test
    void turnsPageBreaksAndWordCellMarksIntoLayout() {
        // \f 是 PDF 常见的分页符，\u0007 是 Word 的单元格结束标记
        assertThat(AbstractParserImpl.normalizeText("page1\fpage2")).isEqualTo("page1\npage2");
        assertThat(AbstractParserImpl.normalizeText("任务\u0007负责人")).isEqualTo("任务\t负责人");
    }

    @Test
    void stripsInvisibleCharacters() {
        // NUL（二进制噪声）、不间断空格（PDF 常见）、零宽空格
        assertThat(AbstractParserImpl.normalizeText("a\u0000b\u00A0c\u200Bd")).isEqualTo("ab cd");
        assertThat(AbstractParserImpl.normalizeText("\uFEFF正文")).isEqualTo("正文");
    }

    @Test
    void decodesUtf8Gb18030AndUtf16() {
        assertThat(AbstractParserImpl.decodeText("中文".getBytes(StandardCharsets.UTF_8))).isEqualTo("中文");
        assertThat(AbstractParserImpl.decodeText("中文".getBytes(GB18030))).isEqualTo("中文");

        byte[] utf8Bom = concat(new byte[]{(byte) 0xEF, (byte) 0xBB, (byte) 0xBF},
                "中文".getBytes(StandardCharsets.UTF_8));
        assertThat(AbstractParserImpl.decodeText(utf8Bom)).isEqualTo("中文");

        byte[] utf16Le = "\uFEFF中文".getBytes(StandardCharsets.UTF_16LE);
        assertThat(AbstractParserImpl.decodeText(utf16Le)).isEqualTo("中文");

        byte[] utf16Be = "\uFEFF中文".getBytes(StandardCharsets.UTF_16BE);
        assertThat(AbstractParserImpl.decodeText(utf16Be)).isEqualTo("中文");
    }

    @Test
    void rejectsUndecodableBytes() {
        // 0xFF 在 UTF-8 与 GB18030 里都不是合法的起始字节
        assertThatThrownBy(() -> AbstractParserImpl.decodeText(new byte[]{(byte) 0xFF, (byte) 0xFF}))
                .isInstanceOfSatisfying(AgentException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.DOC_PARSE_FAILED));
    }

    @Test
    void textSniffingRejectsBinaries() {
        assertThat(AbstractParserImpl.looksLikeText("plain text".getBytes(StandardCharsets.UTF_8))).isTrue();
        assertThat(AbstractParserImpl.looksLikeText(new byte[0])).isTrue();

        // UTF-16 正文到处是 0x00，只能靠 BOM 认
        assertThat(AbstractParserImpl.looksLikeText("\uFEFF中文".getBytes(StandardCharsets.UTF_16LE))).isTrue();

        // 0x00 = 二进制
        assertThat(AbstractParserImpl.looksLikeText(new byte[]{'a', 0, 'b'})).isFalse();
        // 常见魔数
        assertThat(AbstractParserImpl.looksLikeText(concat(new byte[]{(byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0},
                new byte[8]))).isFalse();
        assertThat(AbstractParserImpl.looksLikeText(concat(new byte[]{'P', 'K', 3, 4}, new byte[8]))).isFalse();
        assertThat(AbstractParserImpl.looksLikeText("%PDF-1.7".getBytes(StandardCharsets.US_ASCII))).isFalse();
        assertThat(AbstractParserImpl.looksLikeText(new byte[]{(byte) 0x89, 'P', 'N', 'G'})).isFalse();
        assertThat(AbstractParserImpl.looksLikeText(new byte[]{'M', 'Z'})).isFalse();
    }

    @Test
    void findsPdfMagicWithinFirstKilobyte() {
        byte[] withJunk = concat(new byte[]{0x00, 0x01, 0x02}, "%PDF-1.7".getBytes(StandardCharsets.US_ASCII));

        assertThat(AbstractParserImpl.isPdf(withJunk)).isTrue();
        assertThat(AbstractParserImpl.isPdf("not a pdf".getBytes(StandardCharsets.UTF_8))).isFalse();
        assertThat(AbstractParserImpl.isPdf(new byte[0])).isFalse();
    }

    @Test
    void emptyFileIsAReadFailureNotAnEmptyString() {
        assertThatThrownBy(() -> AbstractParserImpl.readBytes(file("empty.txt", new byte[0])))
                .isInstanceOfSatisfying(AgentException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.DOC_PARSE_FAILED));
        assertThatThrownBy(() -> AbstractParserImpl.readBytes(null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static MockMultipartFile file(String fileName, byte[] content) {
        return new MockMultipartFile("file", fileName, "application/octet-stream", content);
    }

    static byte[] concat(byte[] first, byte[] second) {
        byte[] out = new byte[first.length + second.length];
        System.arraycopy(first, 0, out, 0, first.length);
        System.arraycopy(second, 0, out, first.length, second.length);
        return out;
    }
}
