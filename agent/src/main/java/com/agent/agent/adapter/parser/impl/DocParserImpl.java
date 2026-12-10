package com.agent.agent.adapter.parser.impl;

import org.apache.poi.EncryptedDocumentException;
import org.apache.poi.hwpf.HWPFDocument;
import org.apache.poi.hwpf.extractor.WordExtractor;
import org.apache.poi.xwpf.extractor.XWPFWordExtractor;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Set;

/**
 * Word 文档解析：{@code .doc}（Word 97-2003，OLE2 容器）与 {@code .docx}（OOXML，zip 容器）。
 *
 * <p>两种格式各用各的读法：
 * <ul>
 *   <li>{@code .doc} → {@link HWPFDocument} + {@link WordExtractor}（{@code poi-scratchpad}）；</li>
 *   <li>{@code .docx} → {@link XWPFDocument} + {@link XWPFWordExtractor}（{@code poi-ooxml}）。</li>
 * </ul>
 * 都走后者的「全文抽取」而不是自己遍历段落：表格、页眉页脚、脚注才会一起进正文——
 * 知识库上传的是文档本身，不是「正文之外都不算」的节选。
 *
 * <p>按扩展名选读法，同时用容器魔数校验内容：{@code .doc} 必须是 OLE2、{@code .docx} 必须是 zip。
 * 扩展名与内容对不上就报「解析失败」，不把一份 zip 塞给 HWPF 让它抛底层异常。
 */
@Service
public class DocParserImpl extends AbstractParserImpl {

    private static final Set<String> EXTENSIONS = Set.of("doc", "docx");

    @Override
    public boolean canParse(MultipartFile file) {
        if (file == null) {
            return false;
        }
        byte[] header = readHeader(file);
        return switch (extensionOf(fileNameOf(file))) {
            case "doc" -> isOle2(header);
            case "docx" -> isZip(header);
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
        String text = switch (extension) {
            case "doc" -> {
                if (!isOle2(bytes)) {
                    throw contentMismatch("Word 97-2003 文档（.doc）");
                }
                yield extractBinary(bytes);
            }
            case "docx" -> {
                if (!isZip(bytes)) {
                    throw contentMismatch("Word 文档（.docx）");
                }
                yield extractOoxml(bytes);
            }
            default -> throw contentMismatch("Word 文档（.doc / .docx）");
        };
        return normalizeAndRequire(text, "Word 文档里没有可提取的文本");
    }

    /** {@code .doc}：HWPF 只认 OLE2 容器，读之前已经校验过魔数。 */
    private static String extractBinary(byte[] bytes) {
        try (HWPFDocument document = new HWPFDocument(new ByteArrayInputStream(bytes))) {
            // 不单独 close 抽取器：它 close 时会把 document 一起关掉，
            // document 已由 try-with-resources 负责，重复关闭没有意义
            return new WordExtractor(document).getText();
        } catch (EncryptedDocumentException e) {
            throw parseFailed("Word 文档已加密，无法解析", e);
        } catch (IOException | RuntimeException e) {
            throw parseFailed("Word 文档解析失败（文件可能已损坏）", e);
        }
    }

    /** {@code .docx}：OOXML 是 zip + XML，POI 读 XML 时不校验数字签名，只抽文本。 */
    private static String extractOoxml(byte[] bytes) {
        try (XWPFDocument document = new XWPFDocument(new ByteArrayInputStream(bytes))) {
            return new XWPFWordExtractor(document).getText();
        } catch (EncryptedDocumentException e) {
            throw parseFailed("Word 文档已加密，无法解析", e);
        } catch (IOException | RuntimeException e) {
            throw parseFailed("Word 文档解析失败（文件可能已损坏）", e);
        }
    }
}
