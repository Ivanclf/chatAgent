package com.agent.agent.common.exception;

import java.util.Objects;

public class AgentException extends RuntimeException {

    private final ErrorCode errorCode;

    /** 用错误码的默认文案。 */
    public AgentException(ErrorCode errorCode) {
        super(Objects.requireNonNull(errorCode, "errorCode 不能为空").message());
        this.errorCode = errorCode;
    }

    /**
     * 覆盖默认文案。
     *
     * @param detail 面向用户的具体原因，**不要**把上游原文塞进来
     */
    public AgentException(ErrorCode errorCode, String detail) {
        super((detail == null || detail.isBlank())
                ? Objects.requireNonNull(errorCode, "errorCode 不能为空").message()
                : detail);
        this.errorCode = Objects.requireNonNull(errorCode, "errorCode 不能为空");
    }

    /**
     * 包装底层异常。{@code cause} 只进日志，不会出现在响应体里。
     *
     * @param detail 面向用户的具体原因；传 null 用默认文案
     */
    public AgentException(ErrorCode errorCode, String detail, Throwable cause) {
        super((detail == null || detail.isBlank())
                ? Objects.requireNonNull(errorCode, "errorCode 不能为空").message()
                : detail, cause);
        this.errorCode = Objects.requireNonNull(errorCode, "errorCode 不能为空");
    }

    public ErrorCode errorCode() {
        return errorCode;
    }
}
