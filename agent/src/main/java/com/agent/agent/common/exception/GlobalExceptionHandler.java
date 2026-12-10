package com.agent.agent.common.exception;

import jakarta.validation.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.List;

/**
 * 全局异常出口：把所有异常转成 RFC 9457 {@link ProblemDetail}（AGENT.md §8）。
 *
 * <p>响应体形状（所有错误统一）：
 * <pre>{@code
 * {
 *   "status": 401,
 *   "detail": "用户名或密码错误",
 *   "code": "AUTH_INVALID_CREDENTIALS"
 * }
 * }
 *
 * <p>流式接口例外：{@code /chat/stream} 的响应头一旦发出就无法改状态码，
 * 中途出错要由控制器推 SSE 的 {@code error} 事件（{@code {"code","message"}}），
 * 不走这里。这里只负责「还没开始写响应」的那些错误。
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    /** 业务异常：错误码决定状态与文案，{@code cause} 只进日志。 */
    @ExceptionHandler(AgentException.class)
    public ResponseEntity<ProblemDetail> handleAgent(AgentException ex) {
        ErrorCode code = ex.errorCode();
        if (code.isServerSide()) {
            log.error("业务异常 {}：{}", code, ex.getMessage(), ex.getCause() == null ? ex : ex.getCause());
        } else {
            log.warn("业务异常 {}：{}", code, ex.getMessage());
        }
        return problem(code, ex.getMessage());
    }

    /** 请求体 {@code @Valid} 校验失败：把字段级原因放进 {@code errors}。 */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ProblemDetail> handleBodyValidation(MethodArgumentNotValidException ex) {
        List<String> errors = ex.getBindingResult().getFieldErrors().stream()
                .map(GlobalExceptionHandler::describe)
                .toList();
        log.warn("请求体校验失败：{}", errors);
        return validationProblem(ErrorCode.VALIDATION_FAILED, errors);
    }

    /** 方法参数上的校验失败（{@code @Validated} + {@code @RequestParam} 等）。 */
    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ProblemDetail> handleConstraintViolation(ConstraintViolationException ex) {
        List<String> errors = ex.getConstraintViolations().stream()
                .map(violation -> violation.getPropertyPath() + "：" + violation.getMessage())
                .toList();
        log.warn("参数校验失败：{}", errors);
        return validationProblem(ErrorCode.VALIDATION_FAILED, errors);
    }

    /** JSON 解析不了：语法错、类型错、字段缺失。 */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ProblemDetail> handleUnreadableBody(HttpMessageNotReadableException ex) {
        log.warn("请求体无法解析：{}", ex.getMessage());
        return problem(ErrorCode.INVALID_REQUEST_BODY, null);
    }

    /** 查询参数缺失或类型不匹配。 */
    @ExceptionHandler({MissingServletRequestParameterException.class, MethodArgumentTypeMismatchException.class})
    public ResponseEntity<ProblemDetail> handleBadParameter(Exception ex) {
        log.warn("请求参数不合法：{}", ex.getMessage());
        return problem(ErrorCode.INVALID_REQUEST, null);
    }

    /** 上传超过大小限制（默认 20MB）。 */
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ProblemDetail> handleUploadTooLarge(MaxUploadSizeExceededException ex) {
        log.warn("上传文件过大：{}", ex.getMessage());
        return problem(ErrorCode.PAYLOAD_TOO_LARGE, null);
    }

    /** 路径不存在。不显式处理的话会被兜底吞成 500。 */
    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ProblemDetail> handleNoResource(NoResourceFoundException ex) {
        log.debug("路径不存在：{}", ex.getResourcePath());
        return problem(ErrorCode.RESOURCE_NOT_FOUND, null);
    }

    /** 方法不支持（如对 GET 接口发 POST）。 */
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ProblemDetail> handleMethodNotSupported(HttpRequestMethodNotSupportedException ex) {
        log.warn("请求方法不支持：{}", ex.getMethod());
        return problem(ErrorCode.METHOD_NOT_ALLOWED, null);
    }

    /** Content-Type 不支持（如该发 JSON 却发了表单）。 */
    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ProblemDetail> handleMediaTypeNotSupported(HttpMediaTypeNotSupportedException ex) {
        log.warn("Content-Type 不支持：{}", ex.getContentType());
        return problem(ErrorCode.UNSUPPORTED_MEDIA_TYPE, null);
    }

    /**
     * 兜底。只回固定文案 {@code "服务内部错误"}，异常信息与堆栈仅进日志。
     *
     * <p>注意这里 catch 的是 {@link Exception} 而不是 {@code Throwable}：
     * {@code OutOfMemoryError} 这类错误不该被「处理成 500」，让容器自己崩。
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ProblemDetail> handleUnexpected(Exception ex) {
        // 无堆栈的 4xx 已经在上面各自处理了，走到这里的一定是没预料到的
        log.error("未预期异常", ex);
        return problem(ErrorCode.INTERNAL_ERROR, null);
    }

    /** 组装错误响应；{@code detail} 为空时用错误码默认文案。 */
    private static ResponseEntity<ProblemDetail> problem(ErrorCode code, String detail) {
        ProblemDetail body = ProblemDetail.forStatusAndDetail(code.status(),
                (detail == null || detail.isBlank()) ? code.message() : detail);
        body.setProperty("code", code.name());
        return ResponseEntity.status(code.status()).body(body);
    }

    /** 带 {@code errors} 数组的校验错误。 */
    private static ResponseEntity<ProblemDetail> validationProblem(ErrorCode code, List<String> errors) {
        ProblemDetail body = ProblemDetail.forStatusAndDetail(code.status(), code.message());
        body.setProperty("code", code.name());
        body.setProperty("errors", errors);
        return ResponseEntity.status(code.status()).body(body);
    }

    private static String describe(FieldError fieldError) {
        String reason = fieldError.getDefaultMessage();
        return fieldError.getField() + "：" + (reason == null || reason.isBlank() ? "不合法" : reason);
    }
}
