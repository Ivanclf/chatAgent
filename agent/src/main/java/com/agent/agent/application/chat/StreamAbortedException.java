package com.agent.agent.application.chat;

/**
 * 下游（SSE 连接）已经断开，流式输出必须停止。
 *
 * <p>这是 {@code sink} 与 {@code LlmClient.chatStream} 之间的约定：适配器在逐片回调时
 * 如果拿到这个异常，说明客户端走了，应立即关闭上游连接并原样上抛——不能把它当成
 * 上游故障转译成 {@code LLM_UPSTREAM_ERROR}，否则日志里会一直误报「模型服务调用失败」，
 * 而真正的上游连接还在继续烧 token。
 *
 * <p>只由 adapter 层的 SSE 桥抛出，application 层不依赖它，只依赖「sink 可以抛运行时异常」。
 */
public class StreamAbortedException extends RuntimeException {

    public StreamAbortedException() {
        super("客户端已断开，流式输出中止");
    }

    public StreamAbortedException(Throwable cause) {
        super("客户端已断开，流式输出中止", cause);
    }
}
