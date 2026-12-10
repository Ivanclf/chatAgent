package com.agent.agent.adapter.parser;

import com.agent.agent.adapter.parser.impl.AbstractParserImpl;
import com.agent.agent.common.exception.AgentException;
import com.agent.agent.common.exception.ErrorCode;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 解析器注册表 + 查找。
 *
 * <p>工厂只做两件事（AGENT.md §3「工厂规则」）：
 * <ol>
 *   <li><b>注册</b>：构造期收下容器里全部 {@link Parser} 实现，按 bean 名排序——
 *       {@code Map} 的迭代顺序不保证，不排序的话同一份文件在不同次启动里可能落到不同解析器；</li>
 *   <li><b>查找</b>：返回第一个 {@code canParse(file) == true} 的实现；一个都没命中就抛
 *       {@link ErrorCode#DOC_FORMAT_UNSUPPORTED}，<b>不返回 {@code null}、不返回空实现</b>。</li>
 * </ol>
 *
 * <p>查找顺序即 bean 名字典序：{@code docParserImpl} → {@code pdfParserImpl} →
 * {@code textParserImpl} → {@code xlsParserImpl}。文本解析器排在最后是有意的：它按扩展名 +
 * 内容嗅探认领文件，放在前面会把「能按 UTF-8 读出来」的二进制抢走。各解析器的扩展名集合互不重叠，
 * 正常情况下顺序不影响结果。
 */
@Component
public class ParserFactory {

    private final List<Parser> parsers;

    public ParserFactory(Map<String, Parser> parserMap) {
        Objects.requireNonNull(parserMap, "parserMap 不能为空");
        this.parsers = parserMap.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .map(Map.Entry::getValue)
                .toList();
        if (parsers.isEmpty()) {
            // 没有解析器 = 知识库上传必然全部失败，属于装配错误，启动期就暴露
            throw new IllegalStateException("没有任何 Parser 实现被注册，知识库上传将无法工作");
        }
    }

    /**
     * 找能解析这个文件的解析器。
     *
     * @throws AgentException {@link ErrorCode#DOC_FORMAT_UNSUPPORTED} 没有解析器认领
     */
    public Parser get(MultipartFile file) {
        // 传 null 是调用方的编程错误，不是「文件格式不支持」，所以不用 AgentException
        Objects.requireNonNull(file, "file 不能为空");

        for (Parser parser : parsers) {
            if (parser.canParse(file)) {
                return parser;
            }
        }
        throw new AgentException(ErrorCode.DOC_FORMAT_UNSUPPORTED, unsupportedDetail(file));
    }

    /** 已注册的解析器（只读，按查找顺序）。用于诊断与测试。 */
    public List<Parser> parsers() {
        return parsers;
    }

    private static String unsupportedDetail(MultipartFile file) {
        String extension = AbstractParserImpl.extensionOf(AbstractParserImpl.fileNameOf(file));
        return extension.isEmpty()
                ? "不支持的文件格式（文件名没有扩展名）"
                : "不支持的文件格式：." + extension;
    }
}
