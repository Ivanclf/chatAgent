package com.agent.agent.common.exception;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/** 守卫 {@link ErrorCode} 的契约：码唯一、状态与文案齐全、4xx/5xx 划分正确。 */
class ErrorCodeTest {

    @Test
    void everyCodeHasStatusAndMessage() {
        for (ErrorCode code : ErrorCode.values()) {
            assertThat(code.status()).as(code.name()).isNotNull();
            assertThat(code.message()).as(code.name()).isNotBlank();
            // 文案是给用户看的，不该混进实现细节
            assertThat(code.message()).as(code.name()).doesNotContain("Exception", "null", "redis://");
        }
    }

    @Test
    void namesAreUnique() {
        List<String> names = Arrays.stream(ErrorCode.values()).map(ErrorCode::name).toList();

        assertThat(names).doesNotHaveDuplicates();
    }

    @Test
    void clientErrorsAreNotMarkedServerSide() {
        assertThat(ErrorCode.AUTH_INVALID_CREDENTIALS.isServerSide()).isFalse();
        assertThat(ErrorCode.VALIDATION_FAILED.isServerSide()).isFalse();
        assertThat(ErrorCode.CHAT_CONTEXT_TOO_LARGE.isServerSide()).isFalse();
        assertThat(ErrorCode.TOOL_NOT_ALLOWED.isServerSide()).isFalse();
        assertThat(ErrorCode.DOC_NOT_FOUND.isServerSide()).isFalse();
    }

    @Test
    void upstreamAndInfrastructureErrorsAreServerSide() {
        assertThat(ErrorCode.LLM_UPSTREAM_ERROR.isServerSide()).isTrue();
        assertThat(ErrorCode.LLM_TIMEOUT.isServerSide()).isTrue();
        assertThat(ErrorCode.STORAGE_UNAVAILABLE.isServerSide()).isTrue();
        assertThat(ErrorCode.INTERNAL_ERROR.isServerSide()).isTrue();
    }

    @Test
    void loginFailureDoesNotRevealWhetherAccountExists() {
        // 只有一种「登录失败」码：「用户不存在」与「密码错」不可区分，防账号枚举
        List<String> authCodes = Arrays.stream(ErrorCode.values())
                .map(ErrorCode::name)
                .filter(name -> name.startsWith("AUTH_"))
                .toList();

        assertThat(authCodes).noneMatch(name -> name.contains("USER_NOT_FOUND"));
        assertThat(authCodes).noneMatch(name -> name.contains("PASSWORD_MISMATCH"));
    }

    @Test
    void messagesAreDistinct() {
        // 同一条文案对应两个码，排查时就分不清走了哪条路径
        Map<String, Long> byMessage = Arrays.stream(ErrorCode.values())
                .collect(Collectors.groupingBy(ErrorCode::message, Collectors.counting()));

        assertThat(byMessage.entrySet()).filteredOn(entry -> entry.getValue() > 1).isEmpty();
    }
}
