package com.agent.agent.config;

import com.agent.agent.adapter.embedding.OpenAiCompatibleEmbeddingClient;
import com.agent.agent.application.rag.EmbeddingClient;
import com.agent.agent.application.rag.TextChunker;
import com.agent.agent.config.properties.LlmProperties;
import com.agent.agent.config.properties.RagProperties;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

/**
 * RAG 装配：切分器 + 向量客户端。
 *
 * <p>向量客户端<b>只在 {@code rag.enabled=true} 时创建</b>：它需要一个真实可用的
 * 向量模型，而默认配置里 {@code llm.embedding-model} 是空的。关着的时候
 * {@code IngestionService} / {@code RetrievalService} 仍然装配（{@code Optional} 注入），
 * 只是调用时报「未启用」——这样关闭 RAG 不会让应用起不来，也不会留下半套 Bean。
 *
 * <p>打开却没有配模型 / 厂商，<b>启动期直接失败</b>：与「没配 api-key 的服务不该起来」同一口径。
 * 否则第一次上传才会暴露问题，而那时候用户已经以为功能可用了。
 */
@Configuration(proxyBeanMethods = false)
public class RagConfig {

    /** 切分器无状态，单例即可；窗口大小来自配置，改配置要重启（与其它配置项一致）。 */
    @Bean
    public TextChunker textChunker(RagProperties properties) {
        return new TextChunker(properties.chunkSize(), properties.chunkOverlap());
    }

    /**
     * OpenAI 兼容的向量客户端。
     *
     * <p>复用 {@code llm.providers.<name>} 的 base-url 与 api-key：向量服务多半也是
     * OpenAI 兼容协议，没必要再发明一套 {@code rag.embedding.*} 密钥配置。
     * 聊天与向量不同厂商时，用 {@code rag.embedding-provider} 指向另一个厂商键。
     */
    @Bean
    @ConditionalOnProperty(prefix = "rag", name = "enabled", havingValue = "true")
    public EmbeddingClient embeddingClient(LlmProperties llmProperties,
                                           RagProperties ragProperties,
                                           @Qualifier(LlmConfig.REST_CLIENT) RestClient restClient,
                                           JsonMapper jsonMapper) {
        String model = llmProperties.embeddingModel();
        if (model == null || model.isBlank()) {
            throw new IllegalStateException(
                    "rag.enabled=true 但 llm.embedding-model 未配置：请填写向量模型名，或把 rag.enabled 改回 false");
        }

        String providerName = ragProperties.embeddingProvider().isBlank()
                ? llmProperties.provider()
                : ragProperties.embeddingProvider();
        LlmProperties.Provider provider = llmProperties.providers().get(providerName);
        if (provider == null) {
            throw new IllegalStateException(
                    "llm.providers." + providerName + " 未配置（由 rag.embedding-provider / llm.provider 指向）");
        }
        if (provider.baseUrl() == null || provider.baseUrl().isBlank()) {
            throw new IllegalStateException(
                    "llm.providers." + providerName + ".base-url 未配置：向量接口必须知道请求发到哪里");
        }
        if (provider.apiKey() == null || provider.apiKey().isBlank()) {
            throw new IllegalStateException(
                    "llm.providers." + providerName + ".api-key 未配置：没有 key 的服务不应启动");
        }

        return new OpenAiCompatibleEmbeddingClient(restClient, jsonMapper,
                provider.baseUrl(), model, llmProperties.embeddingDim());
    }
}
