package com.agent.agent.adapter.parser.impl;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.apache.pdfbox.text.PDFTextStripper;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.Set;

/**
 * PDF 解析：只抽文本层，不做 OCR。
 *
 * <p>扫描件（整页是图片）抽出来是空白，按「没有可提取的文本」报 {@code DOC_PARSE_FAILED}——
 * 含混地返回空串会让知识库以为上传成功，实际一条都检索不到。
 *
 * <p>{@link PDFTextStripper#setSortByPosition(boolean)} 打开：默认按内容流顺序输出，
 * 双栏排版 / 表格常被读成左右交错；按坐标排序更接近人眼的阅读顺序。
 *
 * <p>加密 PDF 需要密码，本项目没有「上传时附带密码」的入口，直接报解析失败。
 */
@Service
public class PdfParserImpl extends AbstractParserImpl {

    private static final Set<String> EXTENSIONS = Set.of("pdf");

    @Override
    public boolean canParse(MultipartFile file) {
        if (file == null) {
            return false;
        }
        return hasExtension(fileNameOf(file), EXTENSIONS) && isPdf(readHeader(file));
    }

    @Override
    public boolean canParse(String fileName) {
        return hasExtension(fileName, EXTENSIONS);
    }

    @Override
    public String parse(MultipartFile file) {
        byte[] bytes = readBytes(file);
        if (!isPdf(bytes)) {
            throw contentMismatch("PDF 文件");
        }
        return normalizeAndRequire(extract(bytes),
                "PDF 里没有可提取的文本（可能是扫描件或图片型 PDF）");
    }

    private static String extract(byte[] bytes) {
        try (PDDocument document = Loader.loadPDF(bytes)) {
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setSortByPosition(true);
            return stripper.getText(document);
        } catch (InvalidPasswordException e) {
            throw parseFailed("PDF 已加密，无法解析", e);
        } catch (IOException | RuntimeException e) {
            throw parseFailed("PDF 解析失败（文件可能已损坏）", e);
        }
    }
}
