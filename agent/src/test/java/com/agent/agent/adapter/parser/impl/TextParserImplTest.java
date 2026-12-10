package com.agent.agent.adapter.parser.impl;

import com.agent.agent.common.exception.AgentException;
import com.agent.agent.common.exception.ErrorCode;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link TextParserImpl}：纯文本的认领条件与解码。
 *
 * <p>重点是「不能把二进制当文本放行」——放行一份改了扩展名的 zip，下游拿到的是一串乱码，
 * 还会被当成文档内容喂给模型。
 */
class TextParserImplTest {

    private static final Charset GB18030 = Charset.forName("GB18030");

    private final TextParserImpl parser = new TextParserImpl();

    @Test
    void parsesMarkdown() {
        MockMultipartFile file = file("notes.md",
                "# 标题\n\n段落一。\n\n- 列表项\n".getBytes(StandardCharsets.UTF_8));

        assertThat(parser.canParse("notes.md")).isTrue();
        assertThat(parser.canParse(file)).isTrue();
        assertThat(parser.parse(file)).isEqualTo("# 标题\n\n段落一。\n\n- 列表项");
    }

    @Test
    void parsesPlainTextAndKeepsIndentation() {
        MockMultipartFile file = file("readme.txt",
                "第一行\n  code block\n第二行".getBytes(StandardCharsets.UTF_8));

        assertThat(parser.parse(file)).isEqualTo("第一行\n  code block\n第二行");
    }

    @Test
    void stripsBomAndNormalizesLineEndings() {
        byte[] content = AbstractParserImplTest.concat(
                new byte[]{(byte) 0xEF, (byte) 0xBB, (byte) 0xBF},
                "a\r\n\r\n\r\nb  \r\n".getBytes(StandardCharsets.UTF_8));

        assertThat(parser.parse(file("crlf.txt", content))).isEqualTo("a\n\nb");
    }

    @Test
    void fallsBackToGb18030() {
        MockMultipartFile file = file("gbk.txt", "中文内容：知识库".getBytes(GB18030));

        assertThat(parser.parse(file)).isEqualTo("中文内容：知识库");
    }

    @Test
    void claimsEveryTextExtensionInLowerCase() {
        assertThat(parser.canParse("a.TXT")).isTrue();
        assertThat(parser.canParse("notes.markdown")).isTrue();
        assertThat(parser.canParse("data.csv")).isTrue();
        assertThat(parser.canParse("config.yml")).isTrue();
        assertThat(parser.canParse("dump.jsonl")).isTrue();
        assertThat(parser.canParse("C:\\fakepath\\报告.md")).isTrue();
    }

    @Test
    void doesNotClaimOtherFormats() {
        assertThat(parser.canParse("a.docx")).isFalse();
        assertThat(parser.canParse("a.xlsx")).isFalse();
        assertThat(parser.canParse("a.pdf")).isFalse();
        assertThat(parser.canParse("a.exe")).isFalse();
        assertThat(parser.canParse("noextension")).isFalse();
        assertThat(parser.canParse((String) null)).isFalse();
        assertThat(parser.canParse((MockMultipartFile) null)).isFalse();
        // HTML 不在这一族：直接读会把标签喂给模型（见类注释）
        assertThat(parser.canParse("page.html")).isFalse();
    }

    @Test
    void refusesBinariesRenamedToTxt() {
        byte[] zip = AbstractParserImplTest.concat(new byte[]{'P', 'K', 3, 4}, new byte[64]);
        byte[] ole2 = AbstractParserImplTest.concat(
                new byte[]{(byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0}, new byte[64]);
        byte[] pdf = "%PDF-1.7\n...".getBytes(StandardCharsets.US_ASCII);
        byte[] png = new byte[]{(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};

        assertThat(parser.canParse(file("fake.txt", zip))).isFalse();
        assertThat(parser.canParse(file("fake.txt", ole2))).isFalse();
        assertThat(parser.canParse(file("fake.txt", pdf))).isFalse();
        assertThat(parser.canParse(file("fake.txt", png))).isFalse();
    }

    @Test
    void emptyFileIsRejectedWithParseFailed() {
        MockMultipartFile empty = file("empty.txt", new byte[0]);

        // 扩展名对、内容没东西可反驳，canParse 放行；parse 给出明确原因
        assertThat(parser.canParse(empty)).isTrue();
        assertThatThrownBy(() -> parser.parse(empty))
                .isInstanceOfSatisfying(AgentException.class, ex -> {
                    assertThat(ex.errorCode()).isEqualTo(ErrorCode.DOC_PARSE_FAILED);
                    assertThat(ex.getMessage()).contains("空的");
                });
    }

    @Test
    void whitespaceOnlyFileHasNoText() {
        MockMultipartFile blank = file("blank.md", "  \n\t\n\n".getBytes(StandardCharsets.UTF_8));

        assertThatThrownBy(() -> parser.parse(blank))
                .isInstanceOfSatisfying(AgentException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.DOC_PARSE_FAILED));
    }

    private static MockMultipartFile file(String fileName, byte[] content) {
        return new MockMultipartFile("file", fileName, "text/plain", content);
    }
}
