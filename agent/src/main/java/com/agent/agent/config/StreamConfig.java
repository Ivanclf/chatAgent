package com.agent.agent.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 流式对话的执行器。
 *
 * <p>为什么单独开一个 Bean：SSE 任务会阻塞一整个流的时间（可能几十秒），
 * 不能占着容器线程，也不能借用 Boot 的 {@code applicationTaskExecutor}——
 * 那个 Bean 的类型与语义会随 {@code spring.task.execution.*} 变化，且被 MVC 异步共用。
 * 这里固定「一个流一条虚拟线程」，与 AGENT §2 的技术选型一致。
 *
 * <p>{@code destroyMethod = "close"}：应用关闭时等流任务收尾再退出，避免把连接写一半就关 JVM。
 */
@Configuration(proxyBeanMethods = false)
public class StreamConfig {

    /** 注入用的 Bean 名，避免和 Boot 的任务执行器撞类型。 */
    public static final String CHAT_STREAM_EXECUTOR = "chatStreamExecutor";

    @Bean(name = CHAT_STREAM_EXECUTOR, destroyMethod = "close")
    public ExecutorService chatStreamExecutor() {
        return Executors.newVirtualThreadPerTaskExecutor();
    }
}
