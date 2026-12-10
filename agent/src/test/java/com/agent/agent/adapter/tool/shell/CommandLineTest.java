package com.agent.agent.adapter.tool.shell;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 守卫 {@link CommandLine}：切参必须可预期，元字符必须一个都不放过。
 *
 * <p>这些用例是终端工具的第一道闸门——放过去一个 {@code ;}，白名单就只剩装饰作用。
 */
class CommandLineTest {

    private static final int MAX_CHARS = 2_000;

    @Test
    void splitsOnWhitespace() {
        CommandLine line = CommandLine.parse("git status --short", MAX_CHARS);

        assertThat(line.executable()).isEqualTo("git");
        assertThat(line.argv()).containsExactly("git", "status", "--short");
    }

    @Test
    void collapsesRepeatedWhitespace() {
        CommandLine line = CommandLine.parse("  ls    -la  ", MAX_CHARS);

        assertThat(line.argv()).containsExactly("ls", "-la");
    }

    @Test
    void keepsQuotedArgumentsTogether() {
        CommandLine line = CommandLine.parse("git commit -m \"fix: a b\"", MAX_CHARS);

        assertThat(line.argv()).containsExactly("git", "commit", "-m", "fix: a b");
    }

    @Test
    void singleQuotesWorkToo() {
        CommandLine line = CommandLine.parse("echo 'hello world'", MAX_CHARS);

        assertThat(line.argv()).containsExactly("echo", "hello world");
    }

    @Test
    void quotedWindowsPathStaysOneArgument() {
        CommandLine line = CommandLine.parse("\"C:\\Program Files\\Java\\bin\\java.exe\" -version", MAX_CHARS);

        assertThat(line.argv()).containsExactly("C:\\Program Files\\Java\\bin\\java.exe", "-version");
    }

    @Test
    void emptyQuotesProduceEmptyArgument() {
        CommandLine line = CommandLine.parse("echo \"\" done", MAX_CHARS);

        assertThat(line.argv()).containsExactly("echo", "", "done");
    }

    @Test
    void rejectsShellMetacharacters() {
        List<String> commands = List.of(
                "ls | grep x",
                "ls; rm -rf /",
                "ls && rm -rf /",
                "echo $(whoami)",
                "echo `whoami`",
                "echo $HOME",
                "ls > out.txt",
                "cat < in.txt",
                "ls *.java",
                "ls ?.java",
                "ls ~",
                "ls &");

        for (String command : commands) {
            assertThatThrownBy(() -> CommandLine.parse(command, MAX_CHARS))
                    .as("命令应被拒绝：%s", command)
                    .isInstanceOf(InvalidCommandException.class)
                    .hasMessageContaining("shell 元字符");
        }
    }

    @Test
    void rejectsUnbalancedQuotes() {
        assertThatThrownBy(() -> CommandLine.parse("echo \"unterminated", MAX_CHARS))
                .isInstanceOf(InvalidCommandException.class)
                .hasMessageContaining("引号没有闭合");
    }

    @Test
    void rejectsBlankAndNull() {
        assertThatThrownBy(() -> CommandLine.parse(null, MAX_CHARS))
                .isInstanceOf(InvalidCommandException.class);
        assertThatThrownBy(() -> CommandLine.parse("   ", MAX_CHARS))
                .isInstanceOf(InvalidCommandException.class);
        assertThatThrownBy(() -> CommandLine.parse("\"\"", MAX_CHARS))
                .isInstanceOf(InvalidCommandException.class)
                .hasMessageContaining("命令名不能为空");
    }

    @Test
    void rejectsNewlinesAndControlCharacters() {
        assertThatThrownBy(() -> CommandLine.parse("ls\nrm -rf /", MAX_CHARS))
                .isInstanceOf(InvalidCommandException.class)
                .hasMessageContaining("换行");
        assertThatThrownBy(() -> CommandLine.parse("ls\u0000-la", MAX_CHARS))
                .isInstanceOf(InvalidCommandException.class)
                .hasMessageContaining("控制字符");
    }

    @Test
    void rejectsOverlongCommand() {
        String command = "ls " + "a".repeat(50);

        assertThatThrownBy(() -> CommandLine.parse(command, 20))
                .isInstanceOf(InvalidCommandException.class)
                .hasMessageContaining("命令过长");
    }
}
