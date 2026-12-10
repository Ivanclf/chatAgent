package com.agent.agent.adapter.mcp;

import io.modelcontextprotocol.client.transport.ServerParameters;
import io.modelcontextprotocol.client.transport.StdioClientTransport;
import io.modelcontextprotocol.json.McpJsonMapper;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 收窄环境变量的 stdio transport。
 *
 * <p>SDK 的 {@link StdioClientTransport} 在 {@code connect} 时用
 * {@code new ProcessBuilder()} 起子进程，默认<b>继承父进程全部环境变量</b>——
 * 这意味着一个 MCP server 可以直接读到 {@code LLM_API_KEY}、{@code JWT_SECRET}
 * （与 AGENT §11 #21 的终端工具是同一类风险）。
 *
 * <p>SDK 留了 {@code protected ProcessBuilder getProcessBuilder()} 这个扩展点，
 * 这里覆写它：先清空继承来的环境，只留下运行必需的变量，再由 SDK 把
 * {@code mcp.servers[].env} 里显式配置的变量 {@code putAll} 进去。
 *
 * <p>白名单按<b>大写键名</b>匹配，Windows 的 {@code Path} 与 Linux 的 {@code PATH}
 * 都能保留；业务需要的其他变量请写进 {@code mcp.servers[].env}，不要扩大这里的清单。
 */
final class ConfinedStdioClientTransport extends StdioClientTransport {

    /**
     * 子进程运行所必需的最小环境。只放「没有它进程起不来」的项：
     * PATH / 系统目录 / 临时目录 / 用户目录 / 代理 / 语言与时区。
     */
    private static final Set<String> INHERITED = Set.of(
            "PATH", "PATHEXT", "COMSPEC",
            "SYSTEMROOT", "SYSTEMDRIVE", "WINDIR",
            "TEMP", "TMP",
            "HOME", "USERPROFILE", "HOMEDRIVE", "HOMEPATH",
            "APPDATA", "LOCALAPPDATA",
            "OS", "PROCESSOR_ARCHITECTURE", "NUMBER_OF_PROCESSORS",
            "LANG", "LC_ALL", "TZ", "SHELL", "TERM",
            "HTTP_PROXY", "HTTPS_PROXY", "NO_PROXY");

    ConfinedStdioClientTransport(ServerParameters parameters, McpJsonMapper jsonMapper) {
        super(parameters, jsonMapper);
    }

    @Override
    protected ProcessBuilder getProcessBuilder() {
        ProcessBuilder builder = new ProcessBuilder();
        Map<String, String> environment = builder.environment();
        Map<String, String> inherited = filterEnvironment(environment);
        environment.clear();
        environment.putAll(inherited);
        return builder;
    }

    /**
     * 从当前进程环境里挑出允许继承的变量；包级可见，方便单测直接验证。
     *
     * @param source 通常是 {@code ProcessBuilder.environment()}
     * @return 保留原键名的新 Map（Windows 的大小写不敏感由大写比较处理）
     */
    static Map<String, String> filterEnvironment(Map<String, String> source) {
        Map<String, String> kept = new LinkedHashMap<>();
        source.forEach((key, value) -> {
            if (key != null && INHERITED.contains(key.toUpperCase(Locale.ROOT))) {
                kept.put(key, value);
            }
        });
        return kept;
    }
}
