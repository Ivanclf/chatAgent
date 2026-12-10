package com.agent.agent.adapter.parser.impl;

import org.apache.poi.EncryptedDocumentException;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.FormulaEvaluator;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 表格解析：{@code .xls}（HSSF，OLE2 容器）与 {@code .xlsx}（XSSF，zip 容器）。
 *
 * <p>输出是「一张表一段、一行一行」的文本，不是 CSV 文件：
 * <ul>
 *   <li>一行对应原表一行，单元格之间用制表符——保留「哪几个值在同一行」这个信息，
 *       切分时窗口跨行也不会把两个不相干的单元格粘成一个词；</li>
 *   <li>多张工作表时每张前面加一行 {@code ## 工作表：名称}，让模型知道数字属于哪张表；</li>
 *   <li>整行为空的行、行尾的空单元格都丢掉：Excel 的 used range 常比真实数据宽，
 *       留着只是白白占切分额度。</li>
 * </ul>
 *
 * <p>单元格取 {@link DataFormatter} 的<b>显示值</b>而不是原始类型：日期显示成
 * {@code 2026-12-10} 而不是序列号 {@code 46365}，百分比显示成 {@code 12.5%}，
 * 这正是人看表格时看到的东西。公式用 {@link FormulaEvaluator} 现算，
 * 拿不到就退回缓存值（不支持某些函数时求值会抛，此时用文件里存的旧值比整份失败好）。
 */
@Service
public class XlsParserImpl extends AbstractParserImpl {

    private static final Set<String> EXTENSIONS = Set.of("xls", "xlsx");

    /** 单元格分隔符：看到制表符就知道「上一格结束了」。 */
    private static final String CELL_SEPARATOR = "\t";

    @Override
    public boolean canParse(MultipartFile file) {
        if (file == null) {
            return false;
        }
        byte[] header = readHeader(file);
        return switch (extensionOf(fileNameOf(file))) {
            case "xls" -> isOle2(header);
            case "xlsx" -> isZip(header);
            default -> false;
        };
    }

    @Override
    public boolean canParse(String fileName) {
        return hasExtension(fileName, EXTENSIONS);
    }

    @Override
    public String parse(MultipartFile file) {
        byte[] bytes = readBytes(file);
        String extension = extensionOf(fileNameOf(file));
        if ("xls".equals(extension) && !isOle2(bytes)) {
            throw contentMismatch("Excel 97-2003 工作簿（.xls）");
        }
        if ("xlsx".equals(extension) && !isZip(bytes)) {
            throw contentMismatch("Excel 工作簿（.xlsx）");
        }
        return normalizeAndRequire(extract(bytes), "工作簿里没有可提取的文本");
    }

    private static String extract(byte[] bytes) {
        try (InputStream in = new ByteArrayInputStream(bytes);
             Workbook workbook = WorkbookFactory.create(in)) {
            // 工作簿格式由 POI 自己按魔数分辨，不按扩展名：.xls 改名成 .xlsx 也能读
            DataFormatter formatter = new DataFormatter(Locale.ROOT);
            FormulaEvaluator evaluator = workbook.getCreationHelper().createFormulaEvaluator();
            boolean severalSheets = workbook.getNumberOfSheets() > 1;

            StringBuilder text = new StringBuilder();
            for (int index = 0; index < workbook.getNumberOfSheets(); index++) {
                Sheet sheet = workbook.getSheetAt(index);
                String sheetText = sheetText(sheet, formatter, evaluator);
                if (sheetText.isEmpty()) {
                    continue;
                }
                if (severalSheets) {
                    text.append("## 工作表：").append(sheet.getSheetName()).append('\n');
                }
                text.append(sheetText).append('\n');
            }
            return text.toString();
        } catch (EncryptedDocumentException e) {
            throw parseFailed("工作簿已加密，无法解析", e);
        } catch (IOException | RuntimeException e) {
            throw parseFailed("工作簿解析失败（文件可能已损坏）", e);
        }
    }

    private static String sheetText(Sheet sheet, DataFormatter formatter, FormulaEvaluator evaluator) {
        StringBuilder text = new StringBuilder();
        for (Row row : sheet) {
            String line = rowText(row, formatter, evaluator);
            if (!line.isEmpty()) {
                text.append(line).append('\n');
            }
        }
        return text.toString();
    }

    private static String rowText(Row row, DataFormatter formatter, FormulaEvaluator evaluator) {
        short lastCell = row.getLastCellNum();
        if (lastCell <= 0) {
            return "";
        }
        List<String> cells = new ArrayList<>(lastCell);
        for (int index = 0; index < lastCell; index++) {
            Cell cell = row.getCell(index, Row.MissingCellPolicy.RETURN_BLANK_AS_NULL);
            cells.add(cell == null ? "" : cellText(cell, formatter, evaluator));
        }
        int end = cells.size();
        while (end > 0 && cells.get(end - 1).isEmpty()) {
            end--;
        }
        if (end == 0) {
            return "";
        }
        return String.join(CELL_SEPARATOR, cells.subList(0, end));
    }

    private static String cellText(Cell cell, DataFormatter formatter, FormulaEvaluator evaluator) {
        String value;
        try {
            // 传 evaluator 才是「公式现在算出来的值」；不传拿到的是文件里缓存的旧值
            value = formatter.formatCellValue(cell, evaluator);
        } catch (RuntimeException e) {
            // 遇到 POI 还没实现的函数（如部分新函数）时求值会抛：退回缓存值，别让整份表格失败
            value = formatter.formatCellValue(cell);
        }
        // 单元格里的换行 / 制表符会破坏「一行一条记录」的结构，压成空格
        return value.replace(CELL_SEPARATOR, " ")
                .replace('\n', ' ')
                .replace('\r', ' ')
                .strip();
    }
}
