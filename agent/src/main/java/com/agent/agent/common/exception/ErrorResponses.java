package com.agent.agent.common.exception;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.ErrorResponse;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

/**
 * 统一错误响应的组装：把 {@link ErrorCode}（以及框架已判定的状态码）变成 RFC 9457 {@link ProblemDetail}。
 *
 * <p>响应形状（所有接口统一）：
 * <pre>{@code
 * {"status": 401, "detail": "用户名或密码错误", "code": "AUTH_INVALID_CREDENTIALS"}
 * }</pre>
 * 校验失败额外带 {@code "errors": ["字段：原因"]}。
 */
final class ErrorResponses {

    private static final Logger log = LoggerFactory.getLogger(ErrorResponses.class);

    private ErrorResponses() {
    }

    /** 用错误码的状态与默认文案。 */
    static ResponseEntity<ProblemDetail> of(ErrorCode code) {
        return of(code, null);
    }

    /** 用错误码的状态，覆盖默认文案；{@code detail} 为空白时回落到默认文案。 */
    static ResponseEntity<ProblemDetail> of(ErrorCode code, String detail) {
        return of(code, detail, null);
    }

    /**
     * 同上，并附带 {@code Retry-After}。
     *
     * @param retryAfterSeconds 建议的重试秒数；{@code null} 表示不带该头
     */
    static ResponseEntity<ProblemDetail> of(ErrorCode code, String detail, Long retryAfterSeconds) {
        return build(code.status(), code, detail, retryAfterSeconds);
    }

    /** 校验失败：{@code errors} 是「字段：原因」列表。 */
    static ResponseEntity<ProblemDetail> validation(ErrorCode code, List<String> errors) {
        ProblemDetail body = ProblemDetail.forStatusAndDetail(code.status(), code.message());
        body.setProperty("code", code.name());
        body.setProperty("errors", errors);
        return ResponseEntity.status(code.status()).body(body);
    }

    /**
     * 框架已经判定过状态码的异常：状态以框架为准，只补一个项目错误码。
     */
    static ResponseEntity<ProblemDetail> ofFramework(Exception ex, ErrorResponse errorResponse) {
        HttpStatusCode status = errorResponse.getStatusCode();
        ErrorCode code = codeForStatus(status);
        if (code.isServerSide()) {
            log.error("框架错误 {}（HTTP {}）：{}", code, status.value(), ex.getMessage(), ex);
        } else {
            log.warn("框架错误 {}（HTTP {}）：{}", code, status.value(), ex.getMessage());
        }
        String reason = (ex instanceof ResponseStatusException rse && !code.isServerSide())
                ? rse.getReason()
                : null;
        return build(status, code, reason, null);
    }

    /** 组装响应；状态由调用方给，因为框架状态不一定等于错误码的默认状态。 */
    private static ResponseEntity<ProblemDetail> build(HttpStatusCode status, ErrorCode code,
                                                       String detail, Long retryAfterSeconds) {
        ProblemDetail body = ProblemDetail.forStatusAndDetail(status,
                (detail == null || detail.isBlank()) ? code.message() : detail);
        body.setProperty("code", code.name());

        ResponseEntity.BodyBuilder builder = ResponseEntity.status(status);
        // RFC 6750：401 必须告诉客户端用哪种认证方案，否则标准客户端不知道该怎么补凭证
        if (status.value() == 401) {
            builder.header(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
        }
        // RFC 6585：429 应当带 Retry-After，客户端才知道退避多久
        if (retryAfterSeconds != null && retryAfterSeconds > 0) {
            builder.header(HttpHeaders.RETRY_AFTER, Long.toString(retryAfterSeconds));
        }
        return builder.body(body);
    }

    /**
     * HTTP 状态 → 项目错误码。只映射项目里确实有独立语义的状态，
     * 其余 4xx 退到 {@code INVALID_REQUEST}（{@code status} 仍以响应为准），5xx 一律 {@code INTERNAL_ERROR}。
     */
    private static ErrorCode codeForStatus(HttpStatusCode status) {
        return switch (status.value()) {
            case 400 -> ErrorCode.INVALID_REQUEST;
            case 401 -> ErrorCode.AUTH_TOKEN_INVALID;
            case 404 -> ErrorCode.RESOURCE_NOT_FOUND;
            case 405 -> ErrorCode.METHOD_NOT_ALLOWED;
            case 406 -> ErrorCode.NOT_ACCEPTABLE;
            case 413 -> ErrorCode.PAYLOAD_TOO_LARGE;
            case 415 -> ErrorCode.UNSUPPORTED_MEDIA_TYPE;
            case 429 -> ErrorCode.RATE_LIMITED;
            default -> status.is4xxClientError() ? ErrorCode.INVALID_REQUEST : ErrorCode.INTERNAL_ERROR;
        };
    }
}
