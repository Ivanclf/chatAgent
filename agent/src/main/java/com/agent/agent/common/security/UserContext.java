package com.agent.agent.common.security;

import com.agent.agent.common.exception.AgentException;
import com.agent.agent.common.exception.ErrorCode;

import java.util.Optional;

/**
 * 当前请求的用户上下文（{@code ThreadLocal}）。
 *
 * <p>由 {@link AuthInterceptor} 在 {@code preHandle} 写入、请求结束时清理；
 * 业务代码只从 {@link #requireUserId()} 取，**禁止**从请求参数里读 userId（§7.1），
 * 否则改个参数就能操作别人的数据。
 *
 * <p>放在 {@code ThreadLocal} 而不是往 {@code HttpServletRequest} 里塞属性：
 * 下层（application / adapter 里的服务）不该为了拿 userId 而依赖 Servlet API。
 *
 * <p>注意线程复用：Tomcat 的工作线程会反复接活，所以拦截器在 {@code preHandle}
 * 开头就 {@link #clear()} 一次，请求结束再清一次——宁可多清，不可残留。
 */
public final class UserContext {

    private static final ThreadLocal<String> CURRENT_USER_ID = new ThreadLocal<>();

    private UserContext() {
    }

    /** 绑定当前请求的用户。仅允许 {@link AuthInterceptor} 调用。 */
    public static void set(String userId) {
        if (userId == null || userId.isBlank()) {
            throw new IllegalArgumentException("userId 不能为空");
        }
        CURRENT_USER_ID.set(userId);
    }

    /** 当前用户；未鉴权（如免鉴权端点）时为空。 */
    public static Optional<String> currentUserId() {
        return Optional.ofNullable(CURRENT_USER_ID.get());
    }

    /**
     * 取当前用户 id，缺失即抛错。
     *
     * <p>走到这里还没有 userId，说明路由漏配了拦截器——属于编程错误，
     * 但对外仍要回 401 而不是 500：客户端看不出「服务端配错了」的细节。
     *
     * @throws AgentException {@link ErrorCode#AUTH_TOKEN_MISSING}
     */
    public static String requireUserId() {
        String userId = CURRENT_USER_ID.get();
        if (userId == null || userId.isBlank()) {
            throw new AgentException(ErrorCode.AUTH_TOKEN_MISSING);
        }
        return userId;
    }

    /** 清理。拦截器在请求结束（含异常、异步）时调用。 */
    public static void clear() {
        CURRENT_USER_ID.remove();
    }
}
