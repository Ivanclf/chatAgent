package com.agent.agent.adapter.api;

import com.agent.agent.application.chat.ChatCommand;
import com.agent.agent.application.chat.ChatResult;
import com.agent.agent.application.chat.LlmClient;
import com.agent.agent.common.exception.AgentException;
import com.agent.agent.common.exception.ErrorCode;
import com.agent.agent.config.properties.LlmProperties;
import com.agent.agent.domain.model.AgentEvent;
import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * 厂商实现的注册表 + 当前厂商的路由。
 *
 * <p>三件事，别混进业务逻辑：
 * <ol>
 *   <li>按 {@link Api#provider()} 建索引（不是 bean 名，见 AGENT §3）；</li>
 *   <li>启动期校验 {@code llm.provider} 指向的实现确实已加载，否则直接失败；</li>
 *   <li>实现 {@link LlmClient}，把 {@code chat} 转给当前厂商。</li>
 * </ol>
 *
 * <p>用 {@code List<Api>} 注入而不是 {@code Map<String, Api>}：后者的键是 bean 名
 * （{@code deepseekApiImpl}），会把"厂商名"和"类名"绑死。
 */
@Component
public class ApiFactory implements LlmClient {

    private final Map<String, Api> byProvider;
    private final String activeProvider;

    public ApiFactory(List<Api> apis, LlmProperties properties) {
        Objects.requireNonNull(apis, "apis 不能为空");
        Objects.requireNonNull(properties, "LlmProperties 不能为空");

        Map<String, Api> index = new LinkedHashMap<>();
        for (Api api : apis) {
            Api previous = index.putIfAbsent(api.provider(), api);
            if (previous != null) {
                throw new IllegalStateException("LLM 厂商实现重复：" + api.provider());
            }
        }
        if (index.isEmpty()) {
            throw new IllegalStateException(
                    "没有可用的 LLM 厂商实现：检查 llm.providers.<vendor>.enabled 与 api-key");
        }
        this.byProvider = Collections.unmodifiableMap(index);
        this.activeProvider = properties.provider();
        if (!byProvider.containsKey(activeProvider)) {
            throw new IllegalStateException("llm.provider=" + activeProvider + " 没有可用实现；已加载="
                    + byProvider.keySet() + "（检查 llm.providers." + activeProvider + ".enabled 与 api-key）");
        }
    }

    @Override
    public ChatResult chat(ChatCommand command) {
        return byProvider.get(activeProvider).chat(command);
    }

    @Override
    public void chatStream(ChatCommand command, Consumer<AgentEvent> sink) {
        byProvider.get(activeProvider).chatStream(command, sink);
    }

    /**
     * 按厂商名取实现。
     *
     * @throws AgentException {@link ErrorCode#LLM_PROVIDER_UNSUPPORTED} 未加载该厂商
     */
    public Api get(String provider) {
        Api api = byProvider.get(provider);
        if (api == null) {
            throw new AgentException(ErrorCode.LLM_PROVIDER_UNSUPPORTED);
        }
        return api;
    }

    /** 当前调用哪一家，仅用于日志与排障。 */
    public String activeProvider() {
        return activeProvider;
    }
}
