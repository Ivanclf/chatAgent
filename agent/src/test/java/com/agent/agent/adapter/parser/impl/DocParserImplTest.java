package com.agent.agent.adapter.parser.impl;

import com.agent.agent.common.exception.AgentException;
import com.agent.agent.common.exception.ErrorCode;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link DocParserImpl}：{@code .docx} 用 POI 现造的文档验证，{@code .doc} 用仓库里的二进制样本验证。
 *
 * <p>{@code .doc} 是 Word 97 的二进制格式（OLE2 容器），<b>POI 只能读不能建</b>，
 * 所以正向用例依赖 {@code src/test/resources/parser/legacy-sample.doc}。这份样本必须由
 * Word / WPS 这类真正的编辑器另存为「Word 97-2003 文档」得到，不能手工构造；
 * 文件不在时用例跳过（而不是假装通过）——{@code canParse} / 内容校验这些不依赖样本的分支照常覆盖。
 */
class DocParserImplTest {

    private static final String LEGACY_DOC_FIXTURE = "/parser/legacy-sample.doc";

    private final DocParserImpl parser = new DocParserImpl();

    @Test
    void parsesDocxParagraphsAndTables() throws IOException {
        MockMultipartFile file = file("report.docx", docx());

        assertThat(parser.canParse("REPORT.DOCX")).isTrue();
        assertThat(parser.canParse(file)).isTrue();

        String text = parser.parse(file);
        assertThat(text).contains("项目周报");
        assertThat(text).contains("任务").contains("负责人");
        assertThat(text).contains("知识库").contains("张三");
    }

    @Test
    void parsesLegacyDocFixture() throws IOException {
        byte[] bytes = readFixture(LEGACY_DOC_FIXTURE);
        Assumptions.assumeTrue(bytes != null,
                "缺少 " + LEGACY_DOC_FIXTURE + "：需要一份 Word 97 二进制样本（Word / WPS 另存为 .doc）");

        MockMultipartFile file = file("legacy.doc", bytes);

        assertThat(parser.canParse(file)).isTrue();
        String text = parser.parse(file);
        assertThat(text).contains("年度报告");
        assertThat(text).contains("第一季度收入 120 万元");
    }

    @Test
    void claimsOnlyDocAndDocxByExtension() {
        assertThat(parser.canParse("a.doc")).isTrue();
        assertThat(parser.canParse("a.DOCX")).isTrue();
        assertThat(parser.canParse("a.xls")).isFalse();
        assertThat(parser.canParse("a.pdf")).isFalse();
        assertThat(parser.canParse((String) null)).isFalse();
    }

    @Test
    void doesNotClaimFileWhoseContentIsAnotherContainer() {
        byte[] pdf = "%PDF-1.7".getBytes(StandardCharsets.US_ASCII);
        byte[] zip = AbstractParserImplTest.concat(new byte[]{'P', 'K', 3, 4}, new byte[32]);
        byte[] ole2 = AbstractParserImplTest.concat(
                new byte[]{(byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0}, new byte[32]);

        // 扩展名说 docx、内容不是 zip
        assertThat(parser.canParse(file("fake.docx", pdf))).isFalse();
        // 扩展名说 doc、内容不是 OLE2（zip 是 docx 的容器，不是 doc 的）
        assertThat(parser.canParse(file("fake.doc", zip))).isFalse();
        assertThat(parser.canParse(file("fake.docx", ole2))).isFalse();
    }

    @Test
    void rejectsContentMismatchAtParseTime() {
        MockMultipartFile wrongContainer = file("report.doc",
                "%PDF-1.7".getBytes(StandardCharsets.US_ASCII));

        assertThatThrownBy(() -> parser.parse(wrongContainer))
                .isInstanceOfSatisfying(AgentException.class, ex -> {
                    assertThat(ex.errorCode()).isEqualTo(ErrorCode.DOC_PARSE_FAILED);
                    assertThat(ex.getMessage()).contains("不是有效的");
                });
    }

    @Test
    void rejectsCorruptDocx() {
        byte[] corrupt = AbstractParserImplTest.concat(new byte[]{'P', 'K', 3, 4}, new byte[128]);

        assertThatThrownBy(() -> parser.parse(file("broken.docx", corrupt)))
                .isInstanceOfSatisfying(AgentException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.DOC_PARSE_FAILED));
    }

    @Test
    void rejectsDocxWithoutText() throws IOException {
        byte[] emptyDocument;
        try (XWPFDocument document = new XWPFDocument();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            document.write(out);
            emptyDocument = out.toByteArray();
        }

        assertThatThrownBy(() -> parser.parse(file("empty.docx", emptyDocument)))
                .isInstanceOfSatisfying(AgentException.class, ex -> {
                    assertThat(ex.errorCode()).isEqualTo(ErrorCode.DOC_PARSE_FAILED);
                    assertThat(ex.getMessage()).contains("没有可提取的文本");
                });
    }

    @Test
    void emptyUploadIsRejected() {
        assertThatThrownBy(() -> parser.parse(file("empty.docx", new byte[0])))
                .isInstanceOfSatisfying(AgentException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.DOC_PARSE_FAILED));
    }

    /** 现造一份 .docx：一段正文 + 一张 2×2 表，用来验证表格文字也会进结果。 */
    private static byte[] docx() throws IOException {
        try (XWPFDocument document = new XWPFDocument();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            XWPFParagraph paragraph = document.createParagraph();
            paragraph.createRun().setText("项目周报");

            XWPFTable table = document.createTable(2, 2);
            table.getRow(0).getCell(0).setText("任务");
            table.getRow(0).getCell(1).setText("负责人");
            table.getRow(1).getCell(0).setText("知识库");
            table.getRow(1).getCell(1).setText("张三");

            document.write(out);
            return out.toByteArray();
        }
    }

    private static byte[] readFixture(String resource) throws IOException {
        try (InputStream in = DocParserImplTest.class.getResourceAsStream(resource)) {
            return (in == null) ? null : in.readAllBytes();
        }
    }

    private static MockMultipartFile file(String fileName, byte[] content) {
        return new MockMultipartFile("file", fileName, "application/octet-stream", content);
    }
}
