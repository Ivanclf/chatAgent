package com.agent.agent.common.exception;

import jakarta.validation.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.List;

/**
 * 全局异常分发。
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    /** 业务异常：错误码决定状态与文案，{@code cause} 只进日志。 */
    @ExceptionHandler(AgentException.class)
    public ResponseEntity<ProblemDetail> handleAgent(AgentException ex) {
        ErrorCode code = ex.errorCode();
        if (code == ErrorCode.NOT_IMPLEMENTED) {
            // 501 是「预留接口还没实现」，不是故障：客户端探路、文档滞后都可能踩到，
            // 按 5xx 记 error + 堆栈会把日志刷满，也掩盖真正需要修的服务端错误。
            log.warn("接口未实现 {}：{}", code, ex.getMessage());
        } else if (code.isServerSide()) {
            log.error("业务异常 {}：{}", code, ex.getMessage(), ex.getCause() == null ? ex : ex.getCause());
        } else {
            log.warn("业务异常 {}：{}", code, ex.getMessage());
        }
        return ErrorResponses.of(code, ex.getMessage(), ex.retryAfterSeconds());
    }

    /** {@code @Valid @RequestBody} 校验失败。 */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ProblemDetail> handleBodyValidation(MethodArgumentNotValidException ex) {
        List<String> errors = ValidationErrors.of(ex);
        log.warn("请求体校验失败：{}", errors);
        return ErrorResponses.validation(ErrorCode.VALIDATION_FAILED, errors);
    }

    /**
     * 方法参数级约束校验失败（{@code @RequestParam} / {@code @PathVariable} 上的 {@code @NotBlank} 等）。
     *
     * <p>Spring 6.1 起这类失败抛的是 {@link HandlerMethodValidationException}，
     * <b>不是</b> {@link MethodArgumentNotValidException}——后者只覆盖 {@code @Valid @RequestBody}。
     */
    @ExceptionHandler(HandlerMethodValidationException.class)
    public ResponseEntity<ProblemDetail> handleMethodValidation(HandlerMethodValidationException ex) {
        List<String> errors = ValidationErrors.of(ex);
        log.warn("方法参数校验失败：{}", errors);
        return ErrorResponses.validation(ErrorCode.VALIDATION_FAILED, errors);
    }

    /** {@code @Validated} 代理抛出的约束违规。 */
    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ProblemDetail> handleConstraintViolation(ConstraintViolationException ex) {
        List<String> errors = ValidationErrors.of(ex);
        log.warn("参数校验失败：{}", errors);
        return ErrorResponses.validation(ErrorCode.VALIDATION_FAILED, errors);
    }

    /** JSON 解析不了：语法错、类型错、字段缺失。 */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ProblemDetail> handleUnreadableBody(HttpMessageNotReadableException ex) {
        log.warn("请求体无法解析：{}", ex.getMessage());
        return ErrorResponses.of(ErrorCode.INVALID_REQUEST_BODY);
    }

    /** 查询参数缺失或类型不匹配。 */
    @ExceptionHandler({MissingServletRequestParameterException.class, MethodArgumentTypeMismatchException.class})
    public ResponseEntity<ProblemDetail> handleBadParameter(Exception ex) {
        log.warn("请求参数不合法：{}", ex.getMessage());
        return ErrorResponses.of(ErrorCode.INVALID_REQUEST);
    }

    /** 上传超过大小限制（默认 20MB）。 */
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ProblemDetail> handleUploadTooLarge(MaxUploadSizeExceededException ex) {
        log.warn("上传文件过大：{}", ex.getMessage());
        return ErrorResponses.of(ErrorCode.PAYLOAD_TOO_LARGE);
    }

    /** 路径不存在。不显式处理的话会被兜底吞成 500。 */
    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ProblemDetail> handleNoResource(NoResourceFoundException ex) {
        log.debug("路径不存在：{}", ex.getResourcePath());
        return ErrorResponses.of(ErrorCode.RESOURCE_NOT_FOUND);
    }

    /** 方法不支持（如对 GET 接口发 POST）。 */
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ProblemDetail> handleMethodNotSupported(HttpRequestMethodNotSupportedException ex) {
        log.warn("请求方法不支持：{}", ex.getMethod());
        return ErrorResponses.of(ErrorCode.METHOD_NOT_ALLOWED);
    }

    /** Content-Type 不支持（如该发 JSON 却发了表单）。 */
    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ProblemDetail> handleMediaTypeNotSupported(HttpMediaTypeNotSupportedException ex) {
        log.warn("Content-Type 不支持：{}", ex.getContentType());
        return ErrorResponses.of(ErrorCode.UNSUPPORTED_MEDIA_TYPE);
    }

    /** Accept 协商失败：客户端只要 XML，服务端只能给 JSON（406）。 */
    @ExceptionHandler(HttpMediaTypeNotAcceptableException.class)
    public ResponseEntity<ProblemDetail> handleNotAcceptable(HttpMediaTypeNotAcceptableException ex) {
        log.warn("无法以客户端接受的格式返回：{}", ex.getSupportedMediaTypes());
        return ErrorResponses.of(ErrorCode.NOT_ACCEPTABLE);
    }

    /**
     * 客户端在流式推流中途断开：容器通知「异步响应已不可用」（Tomcat 表现为 broken pipe）。
     *
     * <p>此时响应已提交，Content-Type 还是 {@code text/event-stream}，再走兜底去写
     * ProblemDetail 只会抛二次异常（{@code No converter for ProblemDetail with preset
     * Content-Type 'text/event-stream'}），把日志刷满堆栈。业务侧（{@code SseStreamBridge}）
     * 已经按「客户端断开」停止读上游了，这里记一条 debug 收尾即可。
     */
    @ExceptionHandler(AsyncRequestNotUsableException.class)
    public void handleAsyncRequestNotUsable(AsyncRequestNotUsableException ex) {
        log.debug("客户端已断开，异步响应不可用：{}", ex.getMessage());
    }

    /**
     * 兜底。先看是不是框架已判定状态码的 {@link ErrorResponse}：是就沿用它的状态；
     * 否则才是真正未预期的异常，回固定文案，异常信息与堆栈仅进日志。
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ProblemDetail> handleUnexpected(Exception ex) {
        if (ex instanceof ErrorResponse errorResponse) {
            return ErrorResponses.ofFramework(ex, errorResponse);
        }
        log.error("未预期异常", ex);
        return ErrorResponses.of(ErrorCode.INTERNAL_ERROR);
    }
}
