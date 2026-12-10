package com.agent.agent.config;

import com.agent.agent.config.properties.LlmProperties;
import com.agent.agent.domain.user.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.client.RestClient;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 守住 LlmConfig 的装配契约：两个客户端按名字可取到，超时来自 {@code llm.*}。
 * 以后 Bean 改名或漏装配时，这里先红。
 */
@SpringBootTest
class LlmConfigTest {

    /** 与 {@code AgentApplicationTests} 同样的理由：不让启动期 Seeder 写真实 Redis。 */
    @MockitoBean
    private UserRepository userRepository;

    @Autowired
    @Qualifier(LlmConfig.REST_CLIENT)
    private RestClient llmRestClient;

    @Autowired
    @Qualifier(LlmConfig.STREAM_REST_CLIENT)
    private RestClient llmStreamRestClient;

    @Autowired
    private LlmProperties llmProperties;

    @Test
    void bothClientsAreWired() {
        assertThat(llmRestClient).isNotNull();
        assertThat(llmStreamRestClient).isNotNull();
        assertThat(llmRestClient).isNotSameAs(llmStreamRestClient);
    }

    @Test
    void timeoutsComeFromProperties() {
        assertThat(llmProperties.timeout()).isEqualTo(Duration.ofSeconds(60));
        assertThat(llmProperties.streamReadTimeout()).isEqualTo(Duration.ofSeconds(300));
    }

    @Test
    void providerConfigIsBoundFromYaml() {
        // 守住 llm.providers.<vendor> 的绑定：Map 绑定坏掉时这里先红，
        // 而不是等 DeepseekApiImpl 构造期才发现 provider 为 null
        assertThat(llmProperties.providers()).containsKey("deepseek");
        assertThat(llmProperties.activeProvider()).isNotNull();
        assertThat(llmProperties.activeProvider().apiKey()).isNotBlank();
    }
}
