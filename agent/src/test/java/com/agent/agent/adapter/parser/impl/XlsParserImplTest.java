package com.agent.agent.adapter.parser.impl;

import com.agent.agent.common.exception.AgentException;
import com.agent.agent.common.exception.ErrorCode;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link XlsParserImpl}：.xls / .xlsx 都要出「一行一条记录」的文本。
 *
 * <p>用 POI 现造工作簿，不依赖二进制样本：HSSF 与 XSSF 都能直接写。
 */
class XlsParserImplTest {

    private final XlsParserImpl parser = new XlsParserImpl();

    @Test
    void parsesXlsxRows() throws IOException {
        MockMultipartFile file = file("sales.xlsx", workbook(false));

        assertThat(parser.canParse("SALES.XLSX")).isTrue();
        assertThat(parser.canParse(file)).isTrue();
        assertThat(parser.parse(file)).isEqualTo("名称\t数量\n苹果\t3\n香蕉\t5");
    }

    @Test
    void parsesLegacyXls() throws IOException {
        MockMultipartFile file = file("sales.xls", workbook(true));

        assertThat(parser.canParse(file)).isTrue();
        assertThat(parser.parse(file)).isEqualTo("名称\t数量\n苹果\t3\n香蕉\t5");
    }

    @Test
    void evaluatesFormulasAndUsesDisplayedValues() throws IOException {
        MockMultipartFile file = file("calc.xlsx", workbookWithFormula());

        // 公式 A1*2 求值成 20；百分比单元格按显示值 12.50% 而不是 0.125
        assertThat(parser.parse(file)).isEqualTo("10\t20\t12.50%");
    }

    @Test
    void separatesSheetsWhenWorkbookHasSeveral() throws IOException {
        MockMultipartFile file = file("multi.xlsx", workbookWithTwoSheets());

        // 每张表前面标名字，表之间空一行；单表工作簿不加标题（正文直接就是数据）
        assertThat(parser.parse(file)).isEqualTo("""
                ## 工作表：一
                a\t1

                ## 工作表：二
                b\t2""");
    }

    @Test
    void keepsColumnAlignmentForBlankCells() throws IOException {
        MockMultipartFile file = file("sparse.xlsx", workbookWithBlankCell());

        // 第 1 格空、第 2 格有值：保留前面的制表符，列才不会错位
        assertThat(parser.parse(file)).isEqualTo("\tx\n\t右侧");
    }

    @Test
    void claimsOnlySpreadsheetContainers() {
        assertThat(parser.canParse("a.xlsx")).isTrue();
        assertThat(parser.canParse("a.xls")).isTrue();
        assertThat(parser.canParse("a.docx")).isFalse();
        assertThat(parser.canParse("a.pdf")).isFalse();
        assertThat(parser.canParse((String) null)).isFalse();

        byte[] zip = AbstractParserImplTest.concat(new byte[]{'P', 'K', 3, 4}, new byte[32]);
        byte[] ole2 = AbstractParserImplTest.concat(
                new byte[]{(byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0}, new byte[32]);

        // 扩展名与容器对不上就不认领
        assertThat(parser.canParse(file("fake.xls", zip))).isFalse();
        assertThat(parser.canParse(file("fake.xlsx", ole2))).isFalse();
        assertThat(parser.canParse(file("fake.xlsx", "text".getBytes(StandardCharsets.UTF_8)))).isFalse();
    }

    @Test
    void rejectsContentMismatchAtParseTime() {
        MockMultipartFile wrongContainer = file("report.xlsx",
                AbstractParserImplTest.concat(new byte[]{(byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0}, new byte[32]));

        assertThatThrownBy(() -> parser.parse(wrongContainer))
                .isInstanceOfSatisfying(AgentException.class, ex -> {
                    assertThat(ex.errorCode()).isEqualTo(ErrorCode.DOC_PARSE_FAILED);
                    assertThat(ex.getMessage()).contains("不是有效的");
                });
    }

    @Test
    void rejectsCorruptWorkbook() {
        byte[] corrupt = AbstractParserImplTest.concat(new byte[]{'P', 'K', 3, 4}, new byte[128]);

        assertThatThrownBy(() -> parser.parse(file("broken.xlsx", corrupt)))
                .isInstanceOfSatisfying(AgentException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.DOC_PARSE_FAILED));
    }

    @Test
    void rejectsWorkbookWithoutCells() throws IOException {
        MockMultipartFile file = file("empty.xlsx", emptyWorkbook());

        assertThatThrownBy(() -> parser.parse(file))
                .isInstanceOfSatisfying(AgentException.class, ex -> {
                    assertThat(ex.errorCode()).isEqualTo(ErrorCode.DOC_PARSE_FAILED);
                    assertThat(ex.getMessage()).contains("没有可提取的文本");
                });
    }

    /** 两张表：表头 + 两行数据。 */
    private static byte[] workbook(boolean legacy) throws IOException {
        try (Workbook workbook = legacy ? new HSSFWorkbook() : new XSSFWorkbook();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = workbook.createSheet("销售");
            Row header = sheet.createRow(0);
            header.createCell(0).setCellValue("名称");
            header.createCell(1).setCellValue("数量");
            Row first = sheet.createRow(1);
            first.createCell(0).setCellValue("苹果");
            first.createCell(1).setCellValue(3);
            Row second = sheet.createRow(2);
            second.createCell(0).setCellValue("香蕉");
            second.createCell(1).setCellValue(5);
            workbook.write(out);
            return out.toByteArray();
        }
    }

    private static byte[] workbookWithFormula() throws IOException {
        try (Workbook workbook = new XSSFWorkbook();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = workbook.createSheet("计算");
            Row row = sheet.createRow(0);
            row.createCell(0).setCellValue(10);
            row.createCell(1).setCellFormula("A1*2");

            CellStyle percent = workbook.createCellStyle();
            percent.setDataFormat(workbook.createDataFormat().getFormat("0.00%"));
            row.createCell(2).setCellValue(0.125);
            row.getCell(2).setCellStyle(percent);
            workbook.write(out);
            return out.toByteArray();
        }
    }

    private static byte[] workbookWithTwoSheets() throws IOException {
        try (Workbook workbook = new XSSFWorkbook();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet first = workbook.createSheet("一");
            Row firstRow = first.createRow(0);
            firstRow.createCell(0).setCellValue("a");
            firstRow.createCell(1).setCellValue(1);

            Sheet second = workbook.createSheet("二");
            Row secondRow = second.createRow(0);
            secondRow.createCell(0).setCellValue("b");
            secondRow.createCell(1).setCellValue(2);
            workbook.write(out);
            return out.toByteArray();
        }
    }

    private static byte[] workbookWithBlankCell() throws IOException {
        try (Workbook workbook = new XSSFWorkbook();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = workbook.createSheet("稀疏");
            Row first = sheet.createRow(0);
            first.createCell(1).setCellValue("x");
            Row second = sheet.createRow(1);
            second.createCell(1).setCellValue("右侧");
            workbook.write(out);
            return out.toByteArray();
        }
    }

    private static byte[] emptyWorkbook() throws IOException {
        try (Workbook workbook = new XSSFWorkbook();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            workbook.createSheet("空表");
            workbook.write(out);
            return out.toByteArray();
        }
    }

    private static MockMultipartFile file(String fileName, byte[] content) {
        return new MockMultipartFile("file", fileName, "application/octet-stream", content);
    }
}
