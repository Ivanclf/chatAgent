package com.agent.agent.config.properties;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * {@code chat.stream.*}：SSE 连接的运行参数。
 *
 * @param heartbeat 心跳间隔：每隔这么久发一条 SSE 注释帧（{@code :ping}），
 *                  防止反向代理把「长时间没有数据」的连接判成空闲并掐断。
 *                  零/负值 = 关闭心跳（测试与本地调试用）。
 */
@ConfigurationProperties(prefix = "chat.stream")
public record SseProperties(Duration heartbeat) {

    /** 15s：低于常见代理的 60s 空闲阈值，又不会把日志刷满。 */
    private static final Duration DEFAULT_HEARTBEAT = Duration.ofSeconds(15);

    public SseProperties {
        heartbeat = (heartbeat == null) ? DEFAULT_HEARTBEAT : heartbeat;
    }
}
