package com.agent.agent.adapter.controller.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * 登录请求体。
 *
 * <p>字段非空交给 Bean Validation：空用户名/空密码在到达 {@code LoginService} 之前
 * 就应该变成 400 {@code VALIDATION_FAILED}，而不是让业务层去猜「这是不是一次攻击」。
 *
 * @param username 登录名
 * @param password 明文密码
 */
public record LoginRequest(
        @NotBlank(message = "用户名不能为空") String username,
        @NotBlank(message = "密码不能为空") String password) {
}
