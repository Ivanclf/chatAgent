package com.agent.agent.config.properties;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 守卫 {@link ToolProperties} 的缺省值、归一化与空清单语义，避免漏配一项就变成"无限制"。 */
class ToolPropertiesTest {

    @Test
    void defaultsWhenMissing() {
        ToolProperties properties = new ToolProperties(null, null, null, null, null, null);

        assertThat(properties.allowedTools()).isEmpty();
        assertThat(properties.maxRounds()).isEqualTo(5);
        assertThat(properties.maxCallsPerRound()).isEqualTo(4);
        assertThat(properties.callTimeout()).isEqualTo(Duration.ofSeconds(15));
        assertThat(properties.maxOutputChars()).isEqualTo(8_000);

        ToolProperties.Shell shell = properties.shell();
        assertThat(shell.enabled()).isFalse();
        assertThat(shell.allowedCommands()).isEmpty();
        assertThat(shell.workDir()).isEqualTo(System.getProperty("user.dir"));
        assertThat(shell.charset()).isEqualTo("UTF-8");
        assertThat(shell.maxCommandChars()).isEqualTo(2_000);
    }

    @Test
    void nonPositiveValuesFallBackToDefaults() {
        ToolProperties properties = new ToolProperties(null, 0, 0, Duration.ZERO, -1, null);

        assertThat(properties.maxRounds()).isEqualTo(5);
        assertThat(properties.maxCallsPerRound()).isEqualTo(4);
        assertThat(properties.callTimeout()).isEqualTo(Duration.ofSeconds(15));
        assertThat(properties.maxOutputChars()).isEqualTo(8_000);
    }

    @Test
    void maxCallsPerRoundCanBeConfigured() {
        ToolProperties properties = new ToolProperties(null, null, 2, null, null, null);

        assertThat(properties.maxCallsPerRound()).isEqualTo(2);
    }

    @Test
    void blankNamesAreDroppedAndDuplicatesRemoved() {
        ToolProperties properties = new ToolProperties(
                Arrays.asList(" run_command ", "", null, "run_command"), null, null, null, null,
                new ToolProperties.Shell(null, Arrays.asList(" ls ", "", null, "ls"), null, "utf8", null));

        assertThat(properties.allowedTools()).containsExactly("run_command");
        assertThat(properties.shell().allowedCommands()).containsExactly("ls");
        assertThat(properties.shell().charset()).isEqualTo("UTF-8");
        assertThat(properties.shell().enabled()).isFalse();
    }

    @Test
    void emptyAllowedToolsMeansNoExtraRestriction() {
        ToolProperties unrestricted = new ToolProperties(null, null, null, null, null, null);
        ToolProperties restricted = new ToolProperties(List.of("run_command"), null, null, null, null, null);

        assertThat(unrestricted.isToolAllowed("anything")).isTrue();
        assertThat(restricted.isToolAllowed("run_command")).isTrue();
        assertThat(restricted.isToolAllowed("other")).isFalse();
    }

    @Test
    void unknownCharsetFailsFast() {
        assertThatThrownBy(() -> new ToolProperties.Shell(true, List.of("ls"), null, "no-such-charset", null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("no-such-charset");
    }

    @Test
    void workDirPathIsAbsoluteAndNormalized() {
        ToolProperties.Shell shell = new ToolProperties.Shell(true, List.of("ls"), "relative/../dir", null, null);

        assertThat(shell.workDirPath().isAbsolute()).isTrue();
        assertThat(shell.workDirPath().toString()).doesNotContain("..");
    }
}
