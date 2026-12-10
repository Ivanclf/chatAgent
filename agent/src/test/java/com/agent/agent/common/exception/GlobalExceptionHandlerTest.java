package com.agent.agent.common.exception;

import org.junit.jupiter.api.Test;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/** 守卫 {@link GlobalExceptionHandler} 的映射：状态码、{@code code} 属性、以及「不泄漏」这条线。 */
class GlobalExceptionHandlerTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @Test
    void agentExceptionMapsToItsStatusAndCode() {
        ResponseEntity<ProblemDetail> response =
                handler.handleAgent(new AgentException(ErrorCode.AUTH_INVALID_CREDENTIALS));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getStatus()).isEqualTo(401);
        assertThat(response.getBody().getProperties())
                .containsEntry("code", "AUTH_INVALID_CREDENTIALS");
        assertThat(response.getBody().getDetail()).isEqualTo("用户名或密码错误");
    }

    @Test
    void serverSideAgentExceptionKeepsItsStatus() {
        ResponseEntity<ProblemDetail> response =
                handler.handleAgent(new AgentException(ErrorCode.LLM_UPSTREAM_ERROR));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
        assertThat(response.getBody().getProperties()).containsEntry("code", "LLM_UPSTREAM_ERROR");
    }

    @Test
    void notImplementedMapsTo501WithItsOwnCode() {
        // 占位接口用 501 而不是 404：客户端要能区分「路径写错」和「功能还没开」
        ResponseEntity<ProblemDetail> response = handler.handleAgent(new AgentException(
                ErrorCode.NOT_IMPLEMENTED, "上传文档入库尚未实现：知识库需要 embedding 模型，接入后开放"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_IMPLEMENTED);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getStatus()).isEqualTo(501);
        assertThat(response.getBody().getProperties()).containsEntry("code", "NOT_IMPLEMENTED");
        assertThat(response.getBody().getDetail()).contains("embedding");
    }

    @Test
    void unauthenticatedResponseCarriesBearerChallenge() {
        // RFC 6750：401 要告诉客户端该用哪种方案补凭证
        ResponseEntity<ProblemDetail> response =
                handler.handleAgent(new AgentException(ErrorCode.AUTH_TOKEN_EXPIRED));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(response.getHeaders().getFirst(HttpHeaders.WWW_AUTHENTICATE)).isEqualTo("Bearer");
    }

    @Test
    void nonAuthenticationErrorsDoNotAdvertiseBearer() {
        ResponseEntity<ProblemDetail> response =
                handler.handleAgent(new AgentException(ErrorCode.CHAT_MESSAGES_INVALID));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getHeaders().getFirst(HttpHeaders.WWW_AUTHENTICATE)).isNull();
    }

    @Test
    void lockedAccountCarriesRetryAfter() {
        ResponseEntity<ProblemDetail> response = handler.handleAgent(
                new AgentException(ErrorCode.AUTH_ACCOUNT_LOCKED, Duration.ofMinutes(15)));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(response.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("900");
        assertThat(response.getBody().getProperties()).containsEntry("code", "AUTH_ACCOUNT_LOCKED");
    }

    @Test
    void rateLimitedWithoutDurationHasNoRetryAfter() {
        // 没给退避时长时不凭空编一个：客户端看到头就会照着它退避
        ResponseEntity<ProblemDetail> response =
                handler.handleAgent(new AgentException(ErrorCode.AUTH_ACCOUNT_LOCKED));

        assertThat(response.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isNull();
    }

    @Test
    void unexpectedExceptionHidesEverythingButTheCode() {
        ResponseEntity<ProblemDetail> response = handler.handleUnexpected(
                new IllegalStateException("redis://user:pass@10.0.0.1:6379 连接被拒绝"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getDetail())
                .isEqualTo(ErrorCode.INTERNAL_ERROR.message())
                .doesNotContain("redis", "10.0.0.1", "pass");
        assertThat(response.getBody().getProperties()).containsEntry("code", "INTERNAL_ERROR");
    }

    @Test
    void bodyValidationPutsFieldErrorsIntoArray() throws Exception {
        BeanPropertyBindingResult binding = new BeanPropertyBindingResult(new Object(), "chatRequest");
        binding.addError(new FieldError("chatRequest", "messages", "不能为空"));

        MethodParameter parameter = new MethodParameter(String.class.getMethod("substring", int.class), 0);
        ResponseEntity<ProblemDetail> response =
                handler.handleBodyValidation(new MethodArgumentNotValidException(parameter, binding));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getProperties()).containsEntry("code", "VALIDATION_FAILED");
        assertThat(response.getBody().getProperties().get("errors"))
                .isInstanceOf(List.class)
                .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.LIST)
                .containsExactly("messages：不能为空");
    }

    @Test
    void missingParameterIsBadRequest() {
        ResponseEntity<ProblemDetail> response = handler.handleBadParameter(
                new org.springframework.web.bind.MissingServletRequestParameterException("id", "String"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody().getProperties()).containsEntry("code", "INVALID_REQUEST");
    }

    @Test
    void clientDisconnectDuringStreamingIsHandledSilently() {
        // 响应已提交且 Content-Type 是 text/event-stream，这里不能再写 ProblemDetail
        assertThatCode(() -> handler.handleAsyncRequestNotUsable(
                new AsyncRequestNotUsableException("Servlet container error notification for disconnected client")))
                .doesNotThrowAnyException();
    }
}
