package com.agent.agent.adapter.tool.shell;

/**
 * 命令串不合法：空命令、引号没闭合、含 shell 元字符、超长。
 *
 * <p>单独一个异常类型，是为了让 {@code ShellTool} 能<b>只</b>把「模型写错了命令」
 * 翻成 {@code ToolResult.error}，而不会顺手把 {@code ProcessBuilder} 的编程错误也吞掉。
 */
public class InvalidCommandException extends RuntimeException {

    public InvalidCommandException(String message) {
        super(message);
    }
}
