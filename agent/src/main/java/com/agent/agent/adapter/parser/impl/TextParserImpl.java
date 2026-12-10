package com.agent.agent.adapter.parser.impl;

import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.util.Set;

/**
 * 纯文本解析：{@code .txt} / {@code .md} 以及常见的文本类扩展名。
 *
 * <p>读原样文本，<b>不</b>去掉 markdown 语法：引用（{@code Citation}）要能对上原文，
 * 模型也看得懂标题和代码块——剥掉标记反而丢信息。
 *
 * <p>编码按「BOM → UTF-8 → GB18030」的顺序试，见 {@link #decodeText(byte[])}。
 * {@code canParse(MultipartFile)} 除了看扩展名还会看内容：把 zip / Office 文档改名成
 * {@code .txt} 是最常见的手滑，放行的话下游拿到的是一串乱码，还会被当成「文件里真写着这些」。
 *
 * <p>HTML 不在这一族：直接读原文件会把标签喂给模型，需要单独解析器（本期不做），
 * 上传 {@code .html} 会得到「不支持的文件格式」。
 */
@Service
public class TextParserImpl extends AbstractParserImpl {

    /** 视为纯文本的扩展名（小写，不含点）。 */
    private static final Set<String> EXTENSIONS = Set.of(
            "txt", "text", "md", "markdown", "csv", "tsv",
            "json", "jsonl", "ndjson", "yml", "yaml", "xml",
            "properties", "ini", "cfg", "conf", "log", "sql");

    @Override
    public boolean canParse(MultipartFile file) {
        if (file == null) {
            return false;
        }
        // 扩展名对了还要看内容；空文件没有内容可反驳，canParse 放行，由 parse 给出「文件是空的」
        return hasExtension(fileNameOf(file), EXTENSIONS) && looksLikeText(readHeader(file));
    }

    @Override
    public boolean canParse(String fileName) {
        return hasExtension(fileName, EXTENSIONS);
    }

    @Override
    public String parse(MultipartFile file) {
        byte[] bytes = readBytes(file);
        return normalizeAndRequire(decodeText(bytes), "文件里没有可提取的文本");
    }
}
