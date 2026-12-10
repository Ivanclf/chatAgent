package com.agent.agent.common.exception;

import java.time.Duration;
import java.util.Objects;

public class AgentException extends RuntimeException {

    private final ErrorCode errorCode;

    /**
     * {@code Retry-After} 秒数。只有「等一会儿再试」类的错误才带
     * （账号锁定、限流），其余为 {@code null}。
     */
    private final Long retryAfterSeconds;

    /** 用错误码的默认文案。 */
    public AgentException(ErrorCode errorCode) {
        this(errorCode, null, null, null);
    }

    /**
     * 覆盖默认文案。
     *
     * @param detail 面向用户的具体原因，**不要**把上游原文塞进来
     */
    public AgentException(ErrorCode errorCode, String detail) {
        this(errorCode, detail, null, null);
    }

    /**
     * 包装底层异常。{@code cause} 只进日志，不会出现在响应体里。
     *
     * @param detail 面向用户的具体原因；传 null 用默认文案
     */
    public AgentException(ErrorCode errorCode, String detail, Throwable cause) {
        this(errorCode, detail, cause, null);
    }

    /**
     * 附带 {@code Retry-After} 的业务错误，状态码与文案都用错误码默认值。
     *
     * <p>用于「多久之后可以再试」有明确答案的场景：账号锁定、限流。
     * 客户端据此决定退避时长，而不是盲目重试把锁定越拖越长。
     *
     * @param retryAfter 建议的重试间隔；{@code null}、零或负数视为不带该头
     */
    public AgentException(ErrorCode errorCode, Duration retryAfter) {
        this(errorCode, null, null, retryAfter);
    }

    /**
     * @param detail     面向用户的具体原因；传 null 用默认文案
     * @param cause      只进日志
     * @param retryAfter 建议的重试间隔；{@code null}、零或负数视为不带该头
     */
    public AgentException(ErrorCode errorCode, String detail, Throwable cause, Duration retryAfter) {
        super((detail == null || detail.isBlank())
                ? Objects.requireNonNull(errorCode, "errorCode 不能为空").message()
                : detail, cause);
        this.errorCode = Objects.requireNonNull(errorCode, "errorCode 不能为空");
        long seconds = (retryAfter == null) ? 0 : retryAfter.toSeconds();
        // 亚秒级间隔对 HTTP 头没有意义（Retry-After 只认整秒），当作不带
        this.retryAfterSeconds = (seconds > 0) ? seconds : null;
    }

    public ErrorCode errorCode() {
        return errorCode;
    }

    /** {@code Retry-After} 秒数；不需要退避时为 {@code null}。 */
    public Long retryAfterSeconds() {
        return retryAfterSeconds;
    }
}
