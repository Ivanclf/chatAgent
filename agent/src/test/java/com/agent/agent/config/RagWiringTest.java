package com.agent.agent.config;

import com.agent.agent.application.rag.EmbeddingClient;
import com.agent.agent.application.rag.TextChunker;
import com.agent.agent.config.properties.LlmProperties;
import com.agent.agent.config.properties.RagProperties;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * 守卫 {@link RagConfig} 的装配语义：默认不建向量客户端、打开却没配模型就起不来、
 * 配齐了才建，并且维度来自 {@code llm.embedding-dim}。
 *
 * <p>这几条必须在启动期确定：RAG 的费用在每条消息上，配错了不该等到第一次上传才发现。
 */
class RagWiringTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(PropertiesConfig.class, InfraConfig.class, RagConfig.class);

    @Test
    void disabledByDefaultStillProvidesTheChunkerButNoEmbeddingClient() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(TextChunker.class);
            assertThat(context).doesNotHaveBean(EmbeddingClient.class);
        });
    }

    @Test
    void enabledWithoutAnEmbeddingModelFailsAtStartup() {
        runner.withPropertyValues("rag.enabled=true")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .rootCause()
                            .isInstanceOf(IllegalStateException.class)
                            .hasMessageContaining("llm.embedding-model");
                });
    }

    @Test
    void enabledWithAConfiguredProviderCreatesTheClient() {
        runner.withPropertyValues(
                        "rag.enabled=true",
                        "llm.embedding-model=text-embedding-3-small",
                        "llm.embedding-dim=1024",
                        "llm.providers.deepseek.base-url=https://api.deepseek.test",
                        "llm.providers.deepseek.api-key=sk-test")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    EmbeddingClient client = context.getBean(EmbeddingClient.class);
                    assertThat(client.dimension()).isEqualTo(1024);
                });
    }

    @Test
    void embeddingProviderCanPointAtAnotherConfiguredVendor() {
        runner.withPropertyValues(
                        "rag.enabled=true",
                        "rag.embedding-provider=siliconflow",
                        "llm.embedding-model=bge-m3",
                        "llm.providers.siliconflow.base-url=https://api.siliconflow.test",
                        "llm.providers.siliconflow.api-key=sk-embed")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(EmbeddingClient.class);
                });
    }

    @Test
    void unknownEmbeddingProviderFailsAtStartup() {
        runner.withPropertyValues(
                        "rag.enabled=true",
                        "rag.embedding-provider=missing",
                        "llm.embedding-model=bge-m3",
                        "llm.providers.deepseek.base-url=https://api.deepseek.test",
                        "llm.providers.deepseek.api-key=sk-test")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .rootCause()
                            .isInstanceOf(IllegalStateException.class)
                            .hasMessageContaining("llm.providers.missing");
                });
    }

    @Test
    void missingApiKeyForTheEmbeddingProviderFailsAtStartup() {
        runner.withPropertyValues(
                        "rag.enabled=true",
                        "llm.embedding-model=bge-m3",
                        "llm.providers.deepseek.base-url=https://api.deepseek.test")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .rootCause()
                            .isInstanceOf(IllegalStateException.class)
                            .hasMessageContaining("api-key");
                });
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties({RagProperties.class, LlmProperties.class})
    static class PropertiesConfig {
    }

    @Configuration(proxyBeanMethods = false)
    static class InfraConfig {

        /** 向量客户端只需要一个 RestClient；这里给替身，避免测试真的发请求。 */
        @Bean(LlmConfig.REST_CLIENT)
        RestClient llmRestClient() {
            return mock(RestClient.class);
        }

        @Bean
        JsonMapper jsonMapper() {
            return JsonMapper.builder().build();
        }
    }
}
