package com.agent.agent.adapter.mcp.fixture;

import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.transport.StdioServerTransportProvider;
import io.modelcontextprotocol.spec.McpSchema;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;

/**
 * M6-6 的 stdio fixture server：在独立 JVM 里跑，供 {@code McpStdioIntegrationTest} 连。
 *
 * <p><b>stdout 是协议通道</b>：Spring Boot 的日志默认写 stdout，会污染 JSON-RPC。
 * 这里先抓走真正的 stdin/stdout 交给 transport，再把 {@code System.out} 重定向到 stderr，
 * 让所有日志（包括 SDK 自己的）离开协议通道。
 *
 * <p>提供的工具：{@code echo}、{@code fail}（isError）、{@code big}（10000 字符）、
 * {@code image}（只应出占位符）、{@code env_probe}（验证环境白名单）、{@code bad.name}
 * （非法名，验证 provider 跳过）。
 */
public final class McpFixtureServer {

    private McpFixtureServer() {
    }

    public static void main(String[] args) throws Exception {
        InputStream protocolIn = System.in;
        OutputStream protocolOut = System.out;
        // 日志改走 stderr，协议通道保持干净
        System.setOut(System.err);
        writePidIfRequested();

        StdioServerTransportProvider transport = new StdioServerTransportProvider(
                McpJsonMapper.getDefault(), protocolIn, protocolOut);

        McpServer.sync(transport)
                .serverInfo("mcp-fixture", "1.0.0")
                .tool(tool("echo", "回显 text 参数", Map.of("text", Map.of("type", "string")), List.of("text")),
                        (exchange, arguments) -> new McpSchema.CallToolResult(
                                "echo:" + arguments.get("text"), false))
                .tool(tool("fail", "总是返回错误结果", Map.of(), List.of()),
                        (exchange, arguments) -> new McpSchema.CallToolResult("fixture failure", true))
                .tool(tool("big", "返回 10000 字符，验证执行器截断", Map.of(), List.of()),
                        (exchange, arguments) -> new McpSchema.CallToolResult("x".repeat(10_000), false))
                .tool(tool("image", "返回一张图片，验证只出占位符", Map.of(), List.of()),
                        (exchange, arguments) -> new McpSchema.CallToolResult(
                                List.of(new McpSchema.ImageContent(null, "QUJD", "image/png")), false))
                .tool(tool("env_probe", "检查环境变量是否泄漏", Map.of(), List.of()),
                        (exchange, arguments) -> new McpSchema.CallToolResult(
                                "LLM_API_KEY=" + present("LLM_API_KEY")
                                        + ", JWT_SECRET=" + present("JWT_SECRET")
                                        + ", MCP_FIXTURE_ENV=" + value("MCP_FIXTURE_ENV"), false))
                .tool(tool("bad.name", "非法工具名，应被 provider 跳过", Map.of(), List.of()),
                        (exchange, arguments) -> new McpSchema.CallToolResult("should not be called", false))
                .build();

        // 主线程不能退出：退出了子进程就没了。客户端关闭时会杀掉它。
        new CountDownLatch(1).await();
    }

    private static McpSchema.Tool tool(String name, String description,
                                       Map<String, Object> properties, List<String> required) {
        McpSchema.JsonSchema schema = new McpSchema.JsonSchema(
                "object", properties, required, false, null, null);
        return McpSchema.Tool.builder()
                .name(name)
                .description(description)
                .inputSchema(schema)
                .build();
    }

    private static String present(String name) {
        return System.getenv(name) == null ? "absent" : "present";
    }

    private static String value(String name) {
        String value = System.getenv(name);
        return (value == null) ? "absent" : value;
    }

    /**
     * 集成测试需要拿到子进程 PID 才能模拟「server 被杀」；环境变量没配就跳过。
     * 这个文件路径由测试通过 {@code mcp.servers[].env} 传入，顺便验证显式 env 透传。
     */
    private static void writePidIfRequested() throws IOException {
        String pidFile = System.getenv("MCP_FIXTURE_PID_FILE");
        if (pidFile == null || pidFile.isBlank()) {
            return;
        }
        Files.writeString(Path.of(pidFile), Long.toString(ProcessHandle.current().pid()));
    }
}
