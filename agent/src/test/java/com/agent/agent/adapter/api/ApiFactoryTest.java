package com.agent.agent.adapter.api;

import com.agent.agent.application.chat.ChatCommand;
import com.agent.agent.application.chat.ChatResult;
import com.agent.agent.common.exception.AgentException;
import com.agent.agent.common.exception.ErrorCode;
import com.agent.agent.config.properties.LlmProperties;
import com.agent.agent.domain.model.AgentEvent;
import com.agent.agent.domain.model.Message;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 守卫 {@link ApiFactory}：按 provider() 索引、启动期校验 active 厂商、
 * 未命中的查找必须是业务错误而不是 NPE。
 */
class ApiFactoryTest {

    private static LlmProperties properties(String activeProvider) {
        return new LlmProperties(activeProvider,
                Map.of("deepseek", new LlmProperties.Provider(
                        true, "https://api.deepseek.test", "sk-test", "deepseek-chat")),
                null, null, null, null, null);
    }

    private static Api api(String provider) {
        Api api = mock(Api.class);
        when(api.provider()).thenReturn(provider);
        return api;
    }

    @Test
    void routesToConfiguredProvider() {
        Api deepseek = api("deepseek");
        ChatCommand command = new ChatCommand(List.of(Message.user("hi")));
        ChatResult expected = new ChatResult(Message.assistant("hello", null), ChatResult.Usage.empty(), "stop");
        when(deepseek.chat(command)).thenReturn(expected);

        ApiFactory factory = new ApiFactory(List.of(deepseek), properties("deepseek"));

        assertThat(factory.activeProvider()).isEqualTo("deepseek");
        assertThat(factory.chat(command)).isSameAs(expected);
        assertThat(factory.get("deepseek")).isSameAs(deepseek);
    }

    @Test
    void routesStreamToConfiguredProvider() {
        Api deepseek = api("deepseek");
        ChatCommand command = new ChatCommand(List.of(Message.user("hi")));
        List<AgentEvent> events = new ArrayList<>();
        Consumer<AgentEvent> sink = events::add;

        new ApiFactory(List.of(deepseek), properties("deepseek")).chatStream(command, sink);

        verify(deepseek).chatStream(command, sink);
        assertThat(events).isEmpty();
    }

    @Test
    void unknownProviderLookupIsBusinessError() {
        ApiFactory factory = new ApiFactory(List.of(api("deepseek")), properties("deepseek"));

        assertThatThrownBy(() -> factory.get("openai"))
                .isInstanceOfSatisfying(AgentException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.LLM_PROVIDER_UNSUPPORTED));
    }

    @Test
    void activeProviderMustBeLoaded() {
        assertThatThrownBy(() -> new ApiFactory(List.of(api("deepseek")), properties("openai")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("openai")
                .hasMessageContaining("deepseek");
    }

    @Test
    void emptyImplementationListFailsAtStartup() {
        assertThatThrownBy(() -> new ApiFactory(List.of(), properties("deepseek")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("没有可用的 LLM 厂商实现");
    }

    @Test
    void duplicateProviderFailsAtStartup() {
        assertThatThrownBy(() -> new ApiFactory(List.of(api("deepseek"), api("deepseek")), properties("deepseek")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("重复");
    }
}
