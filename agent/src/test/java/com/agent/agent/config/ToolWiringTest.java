package com.agent.agent.config;

import com.agent.agent.adapter.tool.shell.ShellTool;
import com.agent.agent.config.properties.ToolProperties;
import com.agent.agent.domain.tool.Tool;
import com.agent.agent.domain.tool.ToolRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 守卫 {@link ToolConfig} + {@link ShellTool} 的装配语义。
 *
 * <p>这三条是终端工具的「闸门」，必须在启动期就确定，不能等到第一次对话：
 * 默认不注册、开了才注册、开了却没白名单直接起不来。
 */
class ToolWiringTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(PropertiesConfig.class, ToolConfig.class, ShellTool.class);

    @Test
    void disabledByDefaultMeansNoToolIsRegistered() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(ToolRegistry.class).list()).isEmpty();
        });
    }

    @Test
    void enabledRegistersRunCommand() {
        runner.withPropertyValues(
                        "tool.shell.enabled=true",
                        "tool.shell.allowed-commands=java")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(ToolRegistry.class).list())
                            .extracting(Tool::name)
                            .containsExactly(ShellTool.NAME);
                });
    }

    @Test
    void enabledWithoutAllowlistFailsAtStartup() {
        runner.withPropertyValues("tool.shell.enabled=true")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .rootCause()
                            .isInstanceOf(IllegalStateException.class)
                            .hasMessageContaining("allowed-commands");
                });
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(ToolProperties.class)
    static class PropertiesConfig {
    }
}
