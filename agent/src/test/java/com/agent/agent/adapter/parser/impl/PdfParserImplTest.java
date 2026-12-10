package com.agent.agent.adapter.parser.impl;

import com.agent.agent.common.exception.AgentException;
import com.agent.agent.common.exception.ErrorCode;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link PdfParserImpl}：文本层抽取、加密拒绝、扫描件（无文本）拒绝。
 *
 * <p>用 PDFBox 现造 PDF：中文需要内嵌字体，测试里用英文断言——这里验证的是「抽取流程」，
 * 不是字体渲染。
 */
class PdfParserImplTest {

    private final PdfParserImpl parser = new PdfParserImpl();

    @Test
    void parsesTextLayer() throws IOException {
        MockMultipartFile file = file("contract.pdf", pdf("Invoice total is 120", "Second line of the contract"));

        assertThat(parser.canParse("CONTRACT.PDF")).isTrue();
        assertThat(parser.canParse(file)).isTrue();

        String text = parser.parse(file);
        assertThat(text).contains("Invoice total is 120");
        assertThat(text).contains("Second line of the contract");
    }

    @Test
    void claimsOnlyPdfExtensionWithPdfContent() {
        assertThat(parser.canParse("a.pdf")).isTrue();
        assertThat(parser.canParse("a.txt")).isFalse();
        assertThat(parser.canParse((String) null)).isFalse();
        assertThat(parser.canParse(file("fake.pdf", "just text".getBytes(StandardCharsets.UTF_8)))).isFalse();

        // %PDF- 允许落在一段前缀之后（有的导出工具会塞注释 / BOM）
        byte[] withPrefix = AbstractParserImplTest.concat(
                new byte[]{0x00, 0x01}, "%PDF-1.7".getBytes(StandardCharsets.US_ASCII));
        assertThat(parser.canParse(file("offset.pdf", withPrefix))).isTrue();
    }

    @Test
    void rejectsContentMismatchAtParseTime() {
        MockMultipartFile fake = file("fake.pdf", "not a pdf at all".getBytes(StandardCharsets.UTF_8));

        assertThatThrownBy(() -> parser.parse(fake))
                .isInstanceOfSatisfying(AgentException.class, ex -> {
                    assertThat(ex.errorCode()).isEqualTo(ErrorCode.DOC_PARSE_FAILED);
                    assertThat(ex.getMessage()).contains("不是有效的");
                });
    }

    @Test
    void rejectsEncryptedPdf() throws IOException {
        assertThatThrownBy(() -> parser.parse(file("locked.pdf", encryptedPdf())))
                .isInstanceOfSatisfying(AgentException.class, ex -> {
                    assertThat(ex.errorCode()).isEqualTo(ErrorCode.DOC_PARSE_FAILED);
                    assertThat(ex.getMessage()).contains("加密");
                });
    }

    @Test
    void rejectsPdfWithoutTextLayer() throws IOException {
        assertThatThrownBy(() -> parser.parse(file("scan.pdf", blankPdf())))
                .isInstanceOfSatisfying(AgentException.class, ex -> {
                    assertThat(ex.errorCode()).isEqualTo(ErrorCode.DOC_PARSE_FAILED);
                    // 扫描件是最常见的「有文件没文字」，说明要能指导用户
                    assertThat(ex.getMessage()).contains("扫描件");
                });
    }

    private static byte[] pdf(String... lines) throws IOException {
        try (PDDocument document = new PDDocument();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDPage page = new PDPage(PDRectangle.A4);
            document.addPage(page);
            try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                content.beginText();
                content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                content.newLineAtOffset(72, 720);
                for (String line : lines) {
                    content.showText(line);
                    content.newLineAtOffset(0, -18);
                }
                content.endText();
            }
            document.save(out);
            return out.toByteArray();
        }
    }

    private static byte[] blankPdf() throws IOException {
        try (PDDocument document = new PDDocument();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            document.addPage(new PDPage(PDRectangle.A4));
            document.save(out);
            return out.toByteArray();
        }
    }

    private static byte[] encryptedPdf() throws IOException {
        try (PDDocument document = new PDDocument();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            document.addPage(new PDPage(PDRectangle.A4));

            StandardProtectionPolicy policy =
                    new StandardProtectionPolicy("owner-password", "user-password", new AccessPermission());
            policy.setEncryptionKeyLength(128);
            document.protect(policy);

            document.save(out);
            return out.toByteArray();
        }
    }

    private static MockMultipartFile file(String fileName, byte[] content) {
        return new MockMultipartFile("file", fileName, "application/pdf", content);
    }
}
