package com.agent.agent.common.exception;

import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.constraints.NotBlank;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 守卫 {@link ValidationErrors} 的归一化：三种校验异常最终都是「字段：原因」的字符串列表。
 *
 * <p>{@code ConstraintViolationException} 这条路径此前没有任何测试：它只在 {@code @Validated}
 * 代理生效时才会出现，MVC 集成测试里很难自然触发，所以单独在这一层验证。
 */
class ValidationErrorsTest {

    private static final Validator VALIDATOR = Validation.buildDefaultValidatorFactory().getValidator();

    @Test
    void constraintViolationBecomesFieldPrefixedMessage() {
        List<String> errors = ValidationErrors.of(
                new ConstraintViolationException(VALIDATOR.validate(new Form())));

        assertThat(errors).hasSize(1);
        assertThat(errors.getFirst()).startsWith("name：");
    }

    /** 只为触发一条约束违规。 */
    static class Form {
        @NotBlank
        String name;
    }
}
