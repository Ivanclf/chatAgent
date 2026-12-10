package com.agent.agent.common.exception;

import jakarta.validation.ConstraintViolationException;
import org.springframework.validation.method.ParameterValidationResult;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.method.annotation.HandlerMethodValidationException;

import java.util.ArrayList;
import java.util.List;

/**
 * 把三种校验失败统一成 {@code ["字段：原因"]} 的文案列表。
 *
 * <p>三条路径由 Spring 分别抛出，形状各不相同：
 * <ul>
 *   <li>{@link MethodArgumentNotValidException}——{@code @Valid @RequestBody}</li>
 *   <li>{@link HandlerMethodValidationException}——{@code @RequestParam} / {@code @PathVariable} 上的约束</li>
 *   <li>{@link ConstraintViolationException}——{@code @Validated} 代理</li>
 * </ul>
 * 归一化只做一次，{@link GlobalExceptionHandler} 里三段 handler 就都只是「取 errors → 记日志 → 回 400」。
 */
final class ValidationErrors {

    private ValidationErrors() {
    }

    /** {@code @Valid @RequestBody}：字段级错误。 */
    static List<String> of(MethodArgumentNotValidException ex) {
        return ex.getBindingResult().getFieldErrors().stream()
                .map(error -> format(error.getField(), error.getDefaultMessage()))
                .toList();
    }

    /** 方法参数级约束：{@code @RequestParam @NotBlank} 这类。 */
    static List<String> of(HandlerMethodValidationException ex) {
        List<String> errors = new ArrayList<>();
        for (ParameterValidationResult result : ex.getParameterValidationResults()) {
            String parameter = result.getMethodParameter().getParameterName();
            result.getResolvableErrors()
                    .forEach(error -> errors.add(format(parameter, error.getDefaultMessage())));
        }
        ex.getCrossParameterValidationResults()
                .forEach(error -> errors.add(format(null, error.getDefaultMessage())));
        return errors;
    }

    /** {@code @Validated} 代理抛出的约束违规。 */
    static List<String> of(ConstraintViolationException ex) {
        return ex.getConstraintViolations().stream()
                .map(violation -> format(violation.getPropertyPath().toString(), violation.getMessage()))
                .toList();
    }

    /** 统一成「字段：原因」；{@code field} 为空表示跨参数约束，省掉前缀。 */
    private static String format(String field, String reason) {
        String text = (reason == null || reason.isBlank()) ? "不合法" : reason;
        return (field == null || field.isBlank()) ? text : field + "：" + text;
    }
}
