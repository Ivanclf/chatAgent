package com.agent.agent.adapter.controller;

import com.agent.agent.adapter.controller.dto.ChatRequest;
import com.agent.agent.adapter.controller.dto.ChatResponse;
import com.agent.agent.application.chat.ChatCommand;
import com.agent.agent.application.chat.ChatService;
import com.agent.agent.application.chat.StreamAbortedException;
import com.agent.agent.common.exception.AgentException;
import com.agent.agent.common.exception.ErrorCode;
import com.agent.agent.common.security.UserContext;
import com.agent.agent.config.StreamConfig;
import com.agent.agent.config.properties.SseProperties;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.Executor;

/**
 * 对话接口：同步 {@code POST /api/v1/chat} 与流式 {@code POST /api/v1/chat/stream}。
 *
 * <p>鉴权由 {@code AuthInterceptor} 统一负责（两条路径都不在白名单里）。
 * 对话本身无状态（不落库），但 <b>RAG 召回按用户隔离</b>：两条路径都要从鉴权上下文取
 * {@code userId}，知识库只查这个人名下的文档。流式路径还要把它带进推流线程（见 {@link #pump}）。
 *
 * <p><b>流式的两条边界</b>：
 * <ul>
 *   <li>建连<b>前</b>的错误（消息校验失败）走普通 400 ProblemDetail：SSE 一旦开始写，
 *       状态码就改不了了，所以校验必须在 {@link SseEmitter} 创建之前完成；</li>
 *   <li>建连<b>后</b>的错误（上游 5xx / 超时 / 流中断）走 {@code error} 事件 + 关连接，
 *       与 {@code done} 互斥（见 {@code AgentEvent}）。</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/v1/chat")
public class ChatController {

    private static final Logger log = LoggerFactory.getLogger(ChatController.class);

    /**
     * {@code SseEmitter} 的超时。
     *
     * <p>不显式设置的话用的是容器的异步默认值（Tomcat 30s），长回答会被拦腰砍断。
     * 设为 0 = 不设容器超时：上游停滞由 {@code llm.stream-read-timeout}（默认 300s，
     * 按单次读取计时）兜住，客户端断开由写失败发现。
     */
    private static final long NO_ASYNC_TIMEOUT = 0L;

    /** 反向代理（nginx）默认会缓冲响应，SSE 需要逐片下发。 */
    private static final String HEADER_ACCEL_BUFFERING = "X-Accel-Buffering";

    private final ChatService chatService;
    private final Executor executor;
    private final SseProperties sseProperties;

    public ChatController(ChatService chatService,
                          @Qualifier(StreamConfig.CHAT_STREAM_EXECUTOR) Executor executor,
                          SseProperties sseProperties) {
        this.chatService = Objects.requireNonNull(chatService, "ChatService 不能为空");
        this.executor = Objects.requireNonNull(executor, "流式执行器不能为空");
        this.sseProperties = Objects.requireNonNull(sseProperties, "SseProperties 不能为空");
    }

    /** 同步对话：一次返回完整答案（含引用）。 */
    @PostMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    public ChatResponse chat(@Valid @RequestBody ChatRequest request, HttpServletResponse response) {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        // RAG 召回按用户隔离：userId 只能来自鉴权上下文，不能来自请求体
        String userId = UserContext.requireUserId();
        return ChatResponse.of(chatService.chat(request.toMessages(), userId));
    }

    /**
     * 流式对话：先校验（并召回资料），再把整条流交给一条虚拟线程，立即返回 emitter。
     *
     * <p>返回的 {@link SseEmitter} 由 Spring MVC 的异步机制收尾，控制器线程不参与推流。
     */
    @PostMapping(path = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(@Valid @RequestBody ChatRequest request, HttpServletResponse response) {
        // 推流在另一条虚拟线程上跑，ThreadLocal 不会跟过去：在这里取好，既给 prepare 用，
        // 也交给 pump 线程绑定（工具审计日志要从 UserContext 读 userId，不修就是空的）。
        String userId = UserContext.requireUserId();
        // 校验放在创建 emitter 之前：失败仍是 400，而不是 200 + error 事件
        ChatCommand command = chatService.prepare(request.toMessages(), userId);

        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        response.setHeader(HEADER_ACCEL_BUFFERING, "no");

        SseEmitter emitter = new SseEmitter(NO_ASYNC_TIMEOUT);
        SseStreamBridge bridge = new SseStreamBridge(emitter);
        startHeartbeat(bridge, sseProperties);
        executor.execute(() -> pump(userId, command, bridge));
        return emitter;
    }

    /**
     * 起一条虚拟线程发心跳，直到这条流结束。
     *
     * <p>为什么需要：nginx / 云负载均衡常在 60s 没有数据时掐连接，而模型「思考」阶段
     * 可能长时间没有增量。注释帧（{@code :ping}）按 SSE 规范会被客户端忽略，不污染事件流。
     *
     * <p>间隔为 0 或负数时不启动（测试与本地调试）。
     */
    private void startHeartbeat(SseStreamBridge bridge, SseProperties properties) {
        Duration interval = properties.heartbeat();
        if (interval == null || interval.isZero() || interval.isNegative()) {
            return;
        }
        long millis = interval.toMillis();
        Thread.ofVirtual().name("chat-sse-heartbeat").start(() -> {
            while (!bridge.isClosed()) {
                try {
                    Thread.sleep(millis);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
                bridge.heartbeat();
            }
        });
    }

    /**
     * 推流任务：把上游事件搬进 emitter，并把所有异常收敛成一条 {@code error} 事件。
     *
     * <p>任务里<b>绝不能</b>让异常逃出去：容器此时已经在写响应，抛出去只会让 Spring
     * 尝试再写一次 500。
     *
     * <p>{@code userId} 由建连线程传进来，在这里绑定到推流线程：{@code ThreadLocal} 不跨线程，
     * 不绑定的话工具审计日志里的用户就是空的。结束时无论成败都清掉。
     */
    private void pump(String userId, ChatCommand command, SseStreamBridge bridge) {
        UserContext.set(userId);
        try {
            chatService.stream(command, bridge::emit);
        } catch (StreamAbortedException e) {
            log.debug("客户端已断开，停止读上游：{}", e.getMessage());
        } catch (AgentException e) {
            bridge.fail(e.errorCode(), e.getMessage());
        } catch (RuntimeException e) {
            log.error("流式对话异常", e);
            bridge.fail(ErrorCode.INTERNAL_ERROR, ErrorCode.INTERNAL_ERROR.message());
        } finally {
            bridge.complete();
            UserContext.clear();
        }
    }
}
