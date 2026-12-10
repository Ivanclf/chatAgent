package com.agent.agent.config.properties;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * {@code mcp.*} 配置载体：MCP 外部工具的接入开关、启动超时与 server 清单。
 *
 * <p>M6 只接 {@code tools}：启动时连 server、{@code tools/list}、把工具注册进
 * {@code ToolRegistry}。{@code resources} / {@code prompts} / {@code sampling} 不在本期范围。
 *
 * <p>缺省值写在紧凑构造器里：{@code mcp.enabled} / {@code fail-fast} 缺省为 true，
 * {@code init-timeout} 缺省 30s。校验只针对启用中的 server（{@code enabled=false} 的条目
 * 允许留着残缺配置，方便临时停用一个 server 而不删整段）。
 *
 * <p>{@code env} / {@code headers} 的 value 在 {@code toString()} 里打码：Spring 绑定失败时
 * 会把对象拼进异常信息，token 不能靠「没人会打印它」的约定兜底（与 {@code LlmProperties} 同一套）。
 */
@ConfigurationProperties(prefix = "mcp")
public record McpProperties(Boolean enabled, Boolean failFast, Duration initTimeout,
                            List<String> allowedTools, List<Server> servers) {

    /** 启动握手的默认超时：覆盖 npx 首次下载包，但不要把启动拖得太久。 */
    public static final Duration DEFAULT_INIT_TIMEOUT = Duration.ofSeconds(30);

    /** server 名只用于日志与 {@code source}，不参与 function name，长度可以比工具名宽松一点。 */
    private static final Pattern SERVER_NAME_PATTERN = Pattern.compile("[A-Za-z0-9_-]{1,32}");

    public McpProperties {
        enabled = !Boolean.FALSE.equals(enabled);
        failFast = !Boolean.FALSE.equals(failFast);
        initTimeout = (initTimeout == null || initTimeout.isZero() || initTimeout.isNegative())
                ? DEFAULT_INIT_TIMEOUT
                : initTimeout;
        allowedTools = normalizeNames(allowedTools);
        servers = normalizeServers(servers);
        validateServers(servers);
    }

    /**
     * MCP 工具是否在注册白名单内。
     *
     * <p>空清单表示「不额外限制」：能注册什么由 server 的 {@code tools/list} 决定。
     * 这与 {@code tool.allowed-tools} 的语义一致，避免两处规则不同。
     */
    public boolean isToolAllowed(String toolName) {
        return allowedTools.isEmpty() || allowedTools.contains(toolName);
    }

    @Override
    public String toString() {
        return "McpProperties[enabled=" + enabled
                + ", failFast=" + failFast
                + ", initTimeout=" + initTimeout
                + ", allowedTools=" + allowedTools
                + ", servers=" + servers + "]";
    }

    /**
     * 一个 MCP server 的连接配置。
     *
     * @param name     诊断名；日志与 {@code /tools} 的 {@code source} 用，不参与 function name
     * @param enabled  是否连接；缺省 true
     * @param transport {@code stdio} / {@code http}
     * @param command  stdio 的启动命令（Windows 上 npx 要写 {@code npx.cmd}）
     * @param args     启动参数
     * @param env      stdio 子进程额外环境变量；不写则只继承运行必需的系统变量
     * @param url      http 的地址
     * @param headers  http 请求头，值里可以放 {@code ${TOKEN}} 占位
     */
    public record Server(String name, Boolean enabled, McpServerTransport transport,
                         String command, List<String> args, Map<String, String> env,
                         String url, Map<String, String> headers) {

        public Server {
            name = (name == null || name.isBlank()) ? null : name.strip();
            enabled = !Boolean.FALSE.equals(enabled);
            command = (command == null || command.isBlank()) ? null : command.strip();
            args = normalizeArgs(args);
            env = normalizeMap(env, "env");
            url = (url == null || url.isBlank()) ? null : url.strip();
            headers = normalizeMap(headers, "headers");
        }

        @Override
        public String toString() {
            return "Server[name=" + name
                    + ", enabled=" + enabled
                    + ", transport=" + transport
                    + ", command=" + command
                    + ", args=" + args
                    + ", env=" + mask(env)
                    + ", url=" + url
                    + ", headers=" + mask(headers) + "]";
        }
    }

    private static void validateServers(List<Server> servers) {
        Set<String> names = new HashSet<>();
        for (Server server : servers) {
            if (!server.enabled()) {
                continue;
            }
            String name = server.name();
            if (name == null || !SERVER_NAME_PATTERN.matcher(name).matches()) {
                throw new IllegalArgumentException(
                        "mcp.servers[].name 必须是 [A-Za-z0-9_-]{1,32}，实际为：" + name);
            }
            if (!names.add(name)) {
                throw new IllegalArgumentException("mcp.servers[].name 重复：" + name);
            }
            McpServerTransport transport = server.transport();
            if (transport == null) {
                throw new IllegalArgumentException("mcp.servers[" + name + "].transport 不能为空（stdio / http）");
            }
            switch (transport) {
                case STDIO -> {
                    if (server.command() == null) {
                        throw new IllegalArgumentException(
                                "mcp.servers[" + name + "].command 不能为空（transport=stdio）");
                    }
                }
                case HTTP -> {
                    String url = server.url();
                    String lower = (url == null) ? null : url.toLowerCase(Locale.ROOT);
                    if (lower == null || !(lower.startsWith("http://") || lower.startsWith("https://"))) {
                        throw new IllegalArgumentException(
                                "mcp.servers[" + name + "].url 必须是 http(s):// 地址（transport=http）");
                    }
                }
            }
        }
    }

    private static List<String> normalizeNames(List<String> names) {
        if (names == null || names.isEmpty()) {
            return List.of();
        }
        return names.stream()
                .filter(Objects::nonNull)
                .map(String::strip)
                .filter(name -> !name.isEmpty())
                .distinct()
                .toList();
    }

    private static List<Server> normalizeServers(List<Server> servers) {
        if (servers == null || servers.isEmpty()) {
            return List.of();
        }
        return List.copyOf(servers.stream().filter(Objects::nonNull).toList());
    }

    private static List<String> normalizeArgs(List<String> args) {
        if (args == null || args.isEmpty()) {
            return List.of();
        }
        // 参数里的空格可能是路径的一部分，只丢 null，不 strip
        return List.copyOf(args.stream().filter(Objects::nonNull).toList());
    }

    private static Map<String, String> normalizeMap(Map<String, String> source, String field) {
        if (source == null || source.isEmpty()) {
            return Map.of();
        }
        Map<String, String> normalized = new LinkedHashMap<>();
        source.forEach((key, value) -> {
            if (key == null || key.isBlank()) {
                throw new IllegalArgumentException("mcp.servers[]." + field + " 的 key 不能为空");
            }
            if (value == null) {
                throw new IllegalArgumentException("mcp.servers[]." + field + " 的值不能为空：" + key);
            }
            normalized.put(key.strip(), value);
        });
        return Collections.unmodifiableMap(normalized);
    }

    /** 只保留 key：值可能是 token / 密码，任何日志里都不该出现。 */
    private static Map<String, String> mask(Map<String, String> values) {
        if (values.isEmpty()) {
            return values;
        }
        Map<String, String> masked = new LinkedHashMap<>();
        values.forEach((key, value) -> masked.put(key, "***"));
        return masked;
    }
}
