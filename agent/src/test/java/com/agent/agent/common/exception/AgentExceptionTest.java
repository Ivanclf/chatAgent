package com.agent.agent.common.exception;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 守卫 {@link AgentException} 的三件事：错误码不丢、文案可覆盖、cause 不污染 message。 */
class AgentExceptionTest {

    @Test
    void usesCodeDefaultMessage() {
        AgentException ex = new AgentException(ErrorCode.AUTH_TOKEN_EXPIRED);

        assertThat(ex.errorCode()).isEqualTo(ErrorCode.AUTH_TOKEN_EXPIRED);
        assertThat(ex.getMessage()).isEqualTo(ErrorCode.AUTH_TOKEN_EXPIRED.message());
    }

    @Test
    void detailOverridesDefaultMessage() {
        AgentException ex = new AgentException(ErrorCode.CHAT_CONTEXT_TOO_LARGE, "历史共 120000 字符，超过 100000");

        assertThat(ex.errorCode()).isEqualTo(ErrorCode.CHAT_CONTEXT_TOO_LARGE);
        assertThat(ex.getMessage()).contains("120000");
    }

    @Test
    void blankDetailFallsBackToDefault() {
        assertThat(new AgentException(ErrorCode.LLM_TIMEOUT, "   ").getMessage())
                .isEqualTo(ErrorCode.LLM_TIMEOUT.message());
        assertThat(new AgentException(ErrorCode.LLM_TIMEOUT, (String) null).getMessage())
                .isEqualTo(ErrorCode.LLM_TIMEOUT.message());
    }

    @Test
    void causeIsKeptButNotInMessage() {
        IllegalStateException upstream = new IllegalStateException("Connection refused: api.deepseek.com");
        AgentException ex = new AgentException(ErrorCode.LLM_UPSTREAM_ERROR, null, upstream);

        // 上游原文只能在 cause 里（进日志），不能出现在给用户的 message 里
        assertThat(ex.getCause()).isSameAs(upstream);
        assertThat(ex.getMessage()).doesNotContain("api.deepseek.com");
        assertThat(ex.getMessage()).isEqualTo(ErrorCode.LLM_UPSTREAM_ERROR.message());
    }

    @Test
    void retryAfterIsCarriedAsWholeSeconds() {
        AgentException ex = new AgentException(ErrorCode.AUTH_ACCOUNT_LOCKED, Duration.ofMinutes(15));

        assertThat(ex.errorCode()).isEqualTo(ErrorCode.AUTH_ACCOUNT_LOCKED);
        // 文案仍用默认值：带不带 Retry-After 不影响用户看到什么
        assertThat(ex.getMessage()).isEqualTo(ErrorCode.AUTH_ACCOUNT_LOCKED.message());
        assertThat(ex.retryAfterSeconds()).isEqualTo(900L);
    }

    @Test
    void missingOrSubSecondRetryAfterIsDropped() {
        // Retry-After 只认整秒；亚秒级间隔当头送出去没有意义（多数客户端会当成 0 立即重试）
        assertThat(new AgentException(ErrorCode.AUTH_ACCOUNT_LOCKED).retryAfterSeconds()).isNull();
        assertThat(new AgentException(ErrorCode.AUTH_ACCOUNT_LOCKED, (Duration) null).retryAfterSeconds()).isNull();
        assertThat(new AgentException(ErrorCode.AUTH_ACCOUNT_LOCKED, Duration.ofMillis(500)).retryAfterSeconds())
                .isNull();
        assertThat(new AgentException(ErrorCode.AUTH_ACCOUNT_LOCKED, Duration.ZERO).retryAfterSeconds()).isNull();
    }

    @Test
    void rejectsNullCode() {
        assertThatThrownBy(() -> new AgentException(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("errorCode");
    }
}
