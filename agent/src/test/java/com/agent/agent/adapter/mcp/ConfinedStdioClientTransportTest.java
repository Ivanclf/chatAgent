package com.agent.agent.adapter.mcp;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 守卫 stdio 子进程的环境白名单：MCP server 是外部进程，不能让它读到服务端的密钥。
 */
class ConfinedStdioClientTransportTest {

    @Test
    void keepsRuntimeVariablesAndDropsSecrets() {
        Map<String, String> source = new LinkedHashMap<>();
        source.put("Path", "C:\\Windows\\System32");
        source.put("SYSTEMROOT", "C:\\Windows");
        source.put("HTTPS_PROXY", "http://proxy:8080");
        source.put("LLM_API_KEY", "sk-must-not-leak");
        source.put("JWT_SECRET", "jwt-must-not-leak");
        source.put("ALICE_PASSWORD", "password-must-not-leak");
        source.put("npm_config_registry", "https://registry.example.com");

        Map<String, String> kept = ConfinedStdioClientTransport.filterEnvironment(source);

        assertThat(kept)
                .containsEntry("Path", "C:\\Windows\\System32")
                .containsEntry("SYSTEMROOT", "C:\\Windows")
                .containsEntry("HTTPS_PROXY", "http://proxy:8080")
                .doesNotContainKeys("LLM_API_KEY", "JWT_SECRET", "ALICE_PASSWORD", "npm_config_registry");
    }

    @Test
    void matchingIsCaseInsensitiveAndKeepsOriginalCase() {
        Map<String, String> source = new LinkedHashMap<>();
        source.put("path", "/usr/bin:/bin");
        source.put("lang", "zh_CN.UTF-8");
        source.put("unknown", "value");

        Map<String, String> kept = ConfinedStdioClientTransport.filterEnvironment(source);

        assertThat(kept)
                .containsEntry("path", "/usr/bin:/bin")
                .containsEntry("lang", "zh_CN.UTF-8")
                .doesNotContainKey("unknown");
    }

    @Test
    void emptyOrNullKeysAreHandled() {
        Map<String, String> source = new LinkedHashMap<>();
        source.put(null, "value");
        source.put("TEMP", "/tmp");

        assertThat(ConfinedStdioClientTransport.filterEnvironment(source))
                .containsOnlyKeys("TEMP");
        assertThat(ConfinedStdioClientTransport.filterEnvironment(Map.of())).isEmpty();
    }
}
