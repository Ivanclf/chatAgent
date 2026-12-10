package com.agent.agent.adapter.tool.shell;

import java.util.ArrayList;
import java.util.List;

/**
 * 把模型给的一行命令切成 argv，并拒绝一切依赖 shell 的语法。
 *
 * <p><b>为什么不交给 shell</b>：一旦经过 {@code /bin/sh -c} 或 {@code cmd /c}，
 * {@code | & ; $ ` > <} 就都活了，白名单只能挡住第一个词，后面随便接。
 * 这里自己切参数，命令直接交给 {@code ProcessBuilder}，没有解释器，也就没有注入面。
 *
 * <p>支持的语法只有两样：
 * <ul>
 *   <li>空白分参数（连续空白算一个）；</li>
 *   <li>单引号 / 双引号包住含空格的内容（引号不参与 argv，也不做转义）。</li>
 * </ul>
 * 其余一律拒绝，包括通配符（{@code * ?}）、变量（{@code $}）、重定向、管道、命令连接符、
 * 子命令（反引号与括号）、家目录展开（{@code ~}）——这些在无 shell 环境下本来也不会生效，
 * 与其让模型以为「写了就能用」，不如直接告诉它不支持。
 *
 * @param raw  原始命令（已去掉首尾空白），用于审计日志
 * @param argv 切好的参数，第一个是命令名（白名单比的就是它）
 */
public record CommandLine(String raw, List<String> argv) {

    /**
     * 依赖 shell 才有意义的字符。命中即拒绝，不做「自动转义」——那是在猜模型想干什么。
     */
    private static final String SHELL_METACHARACTERS = "|&;<>$`(){}*?~";

    public CommandLine {
        argv = List.copyOf(argv);
        if (argv.isEmpty()) {
            throw new IllegalArgumentException("argv 不能为空");
        }
    }

    /** 命令名，也就是白名单要比的那一项。 */
    public String executable() {
        return argv.get(0);
    }

    /**
     * 解析命令串。
     *
     * @param command  模型给的一行命令
     * @param maxChars 长度上限
     * @return 解析结果
     * @throws InvalidCommandException 命令为空、超长、引号不闭合或含 shell 元字符
     */
    public static CommandLine parse(String command, int maxChars) {
        if (command == null) {
            throw new InvalidCommandException("缺少命令");
        }
        String trimmed = command.strip();
        if (trimmed.isEmpty()) {
            throw new InvalidCommandException("命令不能为空");
        }
        if (trimmed.length() > maxChars) {
            throw new InvalidCommandException("命令过长（最多 " + maxChars + " 字符，实际 "
                    + trimmed.length() + "）");
        }

        List<String> argv = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        // 用来区分「空参数」（""）与「还没开始一个参数」：两者在 StringBuilder 里都是空
        boolean inToken = false;
        char quote = 0;

        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c == '\n' || c == '\r') {
                throw new InvalidCommandException("命令不能包含换行");
            }
            if (c < 0x20 && c != '\t') {
                throw new InvalidCommandException("命令包含不可见控制字符");
            }
            if (SHELL_METACHARACTERS.indexOf(c) >= 0) {
                throw new InvalidCommandException("命令包含 shell 元字符 '" + c
                        + "'，不支持管道、重定向、变量展开与通配符");
            }

            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                } else {
                    current.append(c);
                }
                continue;
            }
            if (c == '"' || c == '\'') {
                quote = c;
                inToken = true;
                continue;
            }
            if (Character.isWhitespace(c)) {
                if (inToken) {
                    argv.add(current.toString());
                    current.setLength(0);
                    inToken = false;
                }
                continue;
            }
            current.append(c);
            inToken = true;
        }

        if (quote != 0) {
            throw new InvalidCommandException("引号没有闭合：" + trimmed);
        }
        if (inToken) {
            argv.add(current.toString());
        }
        if (argv.isEmpty()) {
            throw new InvalidCommandException("命令不能为空");
        }
        if (argv.get(0).isBlank()) {
            throw new InvalidCommandException("命令名不能为空");
        }
        return new CommandLine(trimmed, argv);
    }
}
