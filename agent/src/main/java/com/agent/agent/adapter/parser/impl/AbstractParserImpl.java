package com.agent.agent.adapter.parser.impl;

import com.agent.agent.adapter.parser.Parser;
import com.agent.agent.common.exception.AgentException;
import com.agent.agent.common.exception.ErrorCode;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 解析器骨架：只装所有格式都用得上的东西——扩展名判定、内容嗅探、BOM / 换行归一、
 * 错误码转译。具体格式怎么读，一律留给子类。
 *
 * <p><b>接口方法默认抛 {@link UnsupportedOperationException}</b>：本族不允许「假装实现了」。
 * 早期版本让 {@code canParse} 返回 {@code false}、{@code parse} 返回 {@code ""}，
 * 结果是调用方静默拿到空文本，看起来像「这份文件没有内容」，实际是没有解析器接住它。
 *
 * <p><b>失败必须带错误码</b>（AGENT.md §3「上游错误必须转译」）：
 * 认不出格式 → {@code DOC_FORMAT_UNSUPPORTED}；认得出但读不出来（加密、损坏、扫描件）→
 * {@code DOC_PARSE_FAILED}。上层（M7 的 {@code IngestionService}）只认这两种码，
 * 不必知道 POI / PDFBox 抛的是什么异常。
 *
 * <p><b>边界</b>：只做「文件 → 纯文本」。切分、向量化、落库都不在这里。
 */
public abstract class AbstractParserImpl implements Parser {

    /** 内容嗅探只读文件头：20MB 的文件不该为了 8 个字节的魔数整份读两遍。 */
    protected static final int HEADER_BYTES = 8 * 1024;

    /** PDF 规范只要求 {@code %PDF-} 出现在前 1024 字节内（有些工具会在前面塞注释）。 */
    private static final int PDF_HEADER_WINDOW = 1024;

    /** 解码后可能残留的 BOM 字符；PDF / POI 的抽取结果里也可能带。 */
    private static final char BOM = '\uFEFF';

    /**
     * Word 的单元格 / 段落结束标记（U+0007）。{@code .doc} 的表格里每个单元格都以它结尾，
     * 直接删会把相邻单元格的文字粘在一起，换成制表符至少保住「这是两格」。
     */
    private static final char WORD_CELL_MARK = '\u0007';

    /** GB18030 是 GBK / GB2312 的超集：Windows 记事本存的中文文本大多落在这里。 */
    private static final Charset GB18030 = Charset.forName("GB18030");

    /**
     * 剩余的控制字符（C0 里除换行、制表符，外加 DEL）。{@code \f} / {@code \u000B} 已在上一步
     * 换成换行，这里再清一遍，免得二进制噪声跟着正文进提示词。
     */
    private static final Pattern CONTROL_CHARS = Pattern.compile("[\\x00-\\x08\\x0E-\\x1F\\x7F]");

    private static final byte[] MAGIC_OLE2 =
            bytes(0xD0, 0xCF, 0x11, 0xE0, 0xA1, 0xB1, 0x1A, 0xE1);

    private static final byte[] MAGIC_ZIP = bytes(0x50, 0x4B, 0x03, 0x04);

    private static final byte[] MAGIC_PDF = bytes('%', 'P', 'D', 'F', '-');

    private static final byte[] MAGIC_UTF8_BOM = bytes(0xEF, 0xBB, 0xBF);

    private static final byte[] MAGIC_UTF16_LE_BOM = bytes(0xFF, 0xFE);

    private static final byte[] MAGIC_UTF16_BE_BOM = bytes(0xFE, 0xFF);

    /**
     * 常见二进制格式的魔数，只用于「扩展名说是文本、其实是二进制」这一种误判。
     *
     * <p>不是完整清单：真正的兜底是 0x00 检查与严格解码，这里只是把改名成 {@code .txt}
     * 的 zip / Office 文档挡在门外（那是用户上传时最常见的手滑）。
     */
    private static final byte[][] OTHER_BINARY_MAGICS = {
            bytes(0x89, 0x50, 0x4E, 0x47),              // PNG
            bytes(0xFF, 0xD8, 0xFF),                    // JPEG
            bytes('G', 'I', 'F', '8'),                  // GIF
            bytes(0x1F, 0x8B),                          // gzip
            bytes('R', 'a', 'r', '!'),                  // RAR
            bytes('7', 'z', 0xBC, 0xAF, 0x27, 0x1C),    // 7z
            bytes('M', 'Z'),                            // Windows PE（.exe / .dll）
            bytes('R', 'I', 'F', 'F'),                  // WAV / AVI / WebP
            bytes('B', 'M'),                            // BMP
            bytes('O', 'g', 'g', 'S'),                  // Ogg
            bytes('f', 'L', 'a', 'C'),                  // FLAC
            bytes('I', 'D', '3')                        // 带标签的 MP3
    };

    // ---------- 接口方法：没实现就炸，不返回假值 ----------

    @Override
    public boolean canParse(MultipartFile file) {
        throw unimplemented("canParse(MultipartFile)");
    }

    @Override
    public boolean canParse(String fileName) {
        throw unimplemented("canParse(String)");
    }

    @Override
    public String parse(MultipartFile file) {
        throw unimplemented("parse(MultipartFile)");
    }

    private UnsupportedOperationException unimplemented(String method) {
        // 匿名子类没有简单名，退回基类名，别让消息变成「 没有实现 parse(...)」
        String type = getClass().getSimpleName();
        if (type.isBlank()) {
            type = AbstractParserImpl.class.getSimpleName();
        }
        return new UnsupportedOperationException(type + " 没有实现 " + method);
    }

    // ---------- 文件名与扩展名 ----------

    /** 上传文件的原名；没有就返回空串（多部分请求偶尔不带文件名）。 */
    public static String fileNameOf(MultipartFile file) {
        String name = (file == null) ? null : file.getOriginalFilename();
        return (name == null) ? "" : name;
    }

    /**
     * 小写扩展名，不含点；没有扩展名返回空串。
     *
     * <p>只看最后一段：{@code report.v2.docx} → {@code docx}。先按 {@code /}、{@code \} 取基名，
     * 免得把目录名里的点当成扩展名（{@code C:\docs.v2\file} 不是 {@code v2\file} 格式）。
     * 以点开头的隐藏文件（{@code .gitignore}）当作没有扩展名——点后面的是文件名本身，不是格式。
     */
    public static String extensionOf(String fileName) {
        if (fileName == null) {
            return "";
        }
        int slash = Math.max(fileName.lastIndexOf('/'), fileName.lastIndexOf('\\'));
        String baseName = fileName.substring(slash + 1);
        int dot = baseName.lastIndexOf('.');
        if (dot <= 0 || dot == baseName.length() - 1) {
            return "";
        }
        return baseName.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    /** 扩展名是否在允许列表里。 */
    protected static boolean hasExtension(String fileName, Collection<String> supported) {
        return supported.contains(extensionOf(fileName));
    }

    // ---------- 读内容 ----------

    /**
     * 整份文件读成字节数组。
     *
     * @throws AgentException {@link ErrorCode#DOC_PARSE_FAILED} 文件是空的、或读不出来
     */
    protected static byte[] readBytes(MultipartFile file) {
        if (file == null) {
            // 编程错误（调用方漏了判空），不是业务错误
            throw new IllegalArgumentException("file 不能为空");
        }
        if (file.isEmpty()) {
            throw parseFailed("上传的文件是空的，没有可解析的内容");
        }
        try {
            return file.getBytes();
        } catch (IOException e) {
            throw parseFailed("读取上传文件失败", e);
        }
    }

    /**
     * 只读文件头，用于内容嗅探。
     *
     * <p>{@code canParse} 会被工厂对每次上传调一遍；只读前 {@value #HEADER_BYTES} 字节，
     * 大文件不必为了一次嗅探整份进内存。
     */
    protected static byte[] readHeader(MultipartFile file) {
        if (file == null) {
            return new byte[0];
        }
        try (InputStream in = file.getInputStream()) {
            return in.readNBytes(HEADER_BYTES);
        } catch (IOException e) {
            throw parseFailed("读取上传文件失败", e);
        }
    }

    // ---------- 容器魔数 ----------

    /** OLE2 复合文档：{@code .doc} / {@code .xls} 的物理容器。 */
    protected static boolean isOle2(byte[] bytes) {
        return startsWith(bytes, MAGIC_OLE2);
    }

    /** ZIP / OPC 包：{@code .docx} / {@code .xlsx} 的物理容器。 */
    protected static boolean isZip(byte[] bytes) {
        return startsWith(bytes, MAGIC_ZIP);
    }

    /**
     * 文件头里是否有 PDF 魔数。
     *
     * <p>不要求出现在第 0 字节：PDF 规范允许 {@code %PDF-} 落在前 1024 字节内，
     * 有的导出工具会在前面塞 BOM 或厂商注释。
     */
    protected static boolean isPdf(byte[] bytes) {
        int limit = Math.min(bytes.length, PDF_HEADER_WINDOW) - MAGIC_PDF.length;
        for (int offset = 0; offset <= limit; offset++) {
            if (startsWith(bytes, MAGIC_PDF, offset)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 纯文本嗅探。
     *
     * <p>三条启发式，宁可错杀不放过——放行一个改了扩展名的二进制文件，下游拿到的是一串乱码，
     * 而且会被当成「文件里真写着这些」喂给模型：
     * <ul>
     *   <li>开头是 UTF-8 / UTF-16 BOM → 文本（UTF-16 正文里到处是 0x00，必须先认 BOM）；</li>
     *   <li>文件头里有 0x00 → 二进制（任何文本编码里 NUL 都没有意义）；</li>
     *   <li>开头撞上别的格式的魔数 → 不是文本。</li>
     * </ul>
     */
    protected static boolean looksLikeText(byte[] header) {
        if (startsWith(header, MAGIC_UTF16_LE_BOM)
                || startsWith(header, MAGIC_UTF16_BE_BOM)
                || startsWith(header, MAGIC_UTF8_BOM)) {
            return true;
        }
        for (byte b : header) {
            if (b == 0) {
                return false;
            }
        }
        return !hasBinaryMagic(header);
    }

    private static boolean hasBinaryMagic(byte[] header) {
        if (isOle2(header) || isZip(header) || isPdf(header)) {
            return true;
        }
        for (byte[] magic : OTHER_BINARY_MAGICS) {
            if (startsWith(header, magic)) {
                return true;
            }
        }
        return false;
    }

    // ---------- 文本解码与归一 ----------

    /**
     * 解码文本：BOM 说了算，否则 UTF-8，再不行 GB18030，都不行就抛。
     *
     * <p>不用 {@code new String(bytes, charset)}：它会把非法字节悄悄替换成 U+FFFD 后照常返回，
     * 一份二进制文件也会被「成功」读成乱码。这里用 {@link CodingErrorAction#REPORT} 让非法字节直接失败。
     *
     * @throws AgentException {@link ErrorCode#DOC_PARSE_FAILED} 两种编码都解不出来
     */
    protected static String decodeText(byte[] bytes) {
        if (startsWith(bytes, MAGIC_UTF8_BOM)) {
            return decodeStrict(bytes, MAGIC_UTF8_BOM.length, StandardCharsets.UTF_8);
        }
        if (startsWith(bytes, MAGIC_UTF16_LE_BOM)) {
            return decodeStrict(bytes, MAGIC_UTF16_LE_BOM.length, StandardCharsets.UTF_16LE);
        }
        if (startsWith(bytes, MAGIC_UTF16_BE_BOM)) {
            return decodeStrict(bytes, MAGIC_UTF16_BE_BOM.length, StandardCharsets.UTF_16BE);
        }
        try {
            return decodeStrict(bytes, 0, StandardCharsets.UTF_8);
        } catch (AgentException utf8Failure) {
            try {
                return decodeStrict(bytes, 0, GB18030);
            } catch (AgentException gbFailure) {
                throw parseFailed("文件不是可识别的文本编码（已尝试 UTF-8 / GB18030）", gbFailure);
            }
        }
    }

    private static String decodeStrict(byte[] bytes, int offset, Charset charset) {
        CharsetDecoder decoder = charset.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        try {
            return decoder.decode(ByteBuffer.wrap(bytes, offset, bytes.length - offset)).toString();
        } catch (CharacterCodingException e) {
            throw parseFailed("文件不是合法的 " + charset.name() + " 文本", e);
        }
    }

    /**
     * 统一换行、去行尾空白、把连续空行压成一行、去掉首尾空白。
     *
     * <p>为什么在解析层做：切分按固定窗口走，PDF 抽出来的 {@code \r\n}、一大串空行、不可见字符
     * 都会白占额度；同一份内容在不同格式下抽出来的文本越接近，召回结果越稳定。
     *
     * <p>不动行首缩进：markdown 的代码块、列表嵌套都靠缩进表达。因此这里只去掉行尾空白
     * 与首尾空行，<b>不能</b>用 {@link String#strip()}——那会把第一行的缩进也削掉。
     */
    protected static String normalizeText(String raw) {
        if (raw == null) {
            return "";
        }
        String text = stripLeadingBom(raw);
        if (text.isEmpty()) {
            return "";
        }

        text = text.replace("\r\n", "\n")
                .replace('\r', '\n')
                .replace('\f', '\n')            // 分页符 → 换行
                .replace('\u000B', '\n')        // 垂直制表符 → 换行
                .replace(WORD_CELL_MARK, '\t')  // Word 单元格标记 → 制表符
                .replace('\u00A0', ' ')         // PDF / Word 常见的不可见空格
                .replace("\u200B", "")          // 零宽空格
                .replace("\u200C", "")
                .replace("\u200D", "");
        text = CONTROL_CHARS.matcher(text).replaceAll("");

        StringBuilder out = new StringBuilder(text.length());
        boolean pendingBlankLine = false;
        for (String line : text.split("\n", -1)) {
            String trimmed = stripTrailing(line);
            if (trimmed.isEmpty()) {
                pendingBlankLine = out.length() > 0;
                continue;
            }
            if (pendingBlankLine) {
                out.append('\n');
            }
            out.append(trimmed).append('\n');
            pendingBlankLine = false;
        }
        if (out.isEmpty()) {
            return "";
        }
        // 去掉最后那个换行；行首缩进是有意的，不能再整体 strip
        out.setLength(out.length() - 1);
        return out.toString();
    }

    /**
     * 归一 + 空文本校验：子类 {@code parse} 的最后一步。
     *
     * @param emptyDetail 抽不出东西时给用户的说明（扫描件 / 空文档 / 空白表格各说各的）
     * @throws AgentException {@link ErrorCode#DOC_PARSE_FAILED} 归一后是空串
     */
    protected static String normalizeAndRequire(String raw, String emptyDetail) {
        String text = normalizeText(raw);
        if (text.isBlank()) {
            throw parseFailed(emptyDetail);
        }
        return text;
    }

    // ---------- 错误 ----------

    /** 认得出格式但读不出来：加密、损坏、扫描件没有文本层。 */
    protected static AgentException parseFailed(String detail) {
        return new AgentException(ErrorCode.DOC_PARSE_FAILED, detail);
    }

    /** 同上，并把底层异常挂到 {@code cause} 上——它只进日志，不进响应体。 */
    protected static AgentException parseFailed(String detail, Throwable cause) {
        return new AgentException(ErrorCode.DOC_PARSE_FAILED, detail, cause);
    }

    /** 扩展名说是这种格式、内容却不是：别让 POI / PDFBox 抛一堆调用方看不懂的异常。 */
    protected static AgentException contentMismatch(String expected) {
        return parseFailed("文件内容不是有效的 " + expected + " 文件");
    }

    // ---------- 私有工具 ----------

    private static String stripLeadingBom(String text) {
        int start = 0;
        while (start < text.length() && text.charAt(start) == BOM) {
            start++;
        }
        return text.substring(start);
    }

    private static String stripTrailing(String line) {
        int end = line.length();
        while (end > 0) {
            char c = line.charAt(end - 1);
            if (!Character.isWhitespace(c) && !Character.isSpaceChar(c)) {
                break;
            }
            end--;
        }
        return line.substring(0, end);
    }

    private static boolean startsWith(byte[] bytes, byte[] prefix) {
        return startsWith(bytes, prefix, 0);
    }

    private static boolean startsWith(byte[] bytes, byte[] prefix, int offset) {
        if (bytes.length - offset < prefix.length) {
            return false;
        }
        for (int i = 0; i < prefix.length; i++) {
            if (bytes[offset + i] != prefix[i]) {
                return false;
            }
        }
        return true;
    }

    private static byte[] bytes(int... values) {
        byte[] out = new byte[values.length];
        for (int i = 0; i < values.length; i++) {
            out[i] = (byte) values[i];
        }
        return out;
    }
}
