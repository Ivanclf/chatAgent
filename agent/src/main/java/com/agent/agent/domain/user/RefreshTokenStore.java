package com.agent.agent.domain.user;

import java.time.Duration;
import java.util.Optional;

/**
 * 刷新令牌存储端口。
 *
 * <p>access token 是自包含的 JWT（无状态、到期自失效）；refresh token 反过来——
 * 不透明随机串、落存储、**可吊销**。没有它就无法实现「登出即失效」：
 * JWT 一旦签发，在有效期内不可能被撤回。
 *
 * <p>放成端口而不是让 {@code TokenService} 直接用 Redis：
 * application 层只依赖 domain 的抽象（AGENT.md §3），存储实现留在 {@code adapter/data}。
 */
public interface RefreshTokenStore {

    /**
     * 保存一枚刷新令牌。
     *
     * @param refreshToken 不透明随机串
     * @param userId       归属用户，换新 access token 时用它查人
     * @param ttl          存活时间，到期自动失效
     */
    void save(String refreshToken, String userId, Duration ttl);

    /**
     * 取走并**删除**一枚刷新令牌（旋转）。
     *
     * <p>「取走」而不是「读取」：一枚 refresh token 只能用一次，
     * 否则被窃取的令牌可以在 7 天里反复换新，吊销也就没有意义了。
     *
     * @return 归属用户；令牌不存在、已用过或已过期时为空
     */
    Optional<String> consume(String refreshToken);

    /**
     * 吊销一枚刷新令牌。登出用，**幂等**：令牌本来就不存在也算成功。
     */
    void revoke(String refreshToken);
}
