package com.agent.agent.domain.user;

import java.time.Duration;

/**
 * 登录失败计数端口（防爆破）。
 *
 * <p>计数按**用户名**而不是客户端 IP：本项目没有反向代理信任链，
 * 且真正的风险是有人拿一份密码字典轮着试某个账号。
 *
 * <p>为什么不按 {@code userId}：失败可能发生在「用户名根本不存在」的场景，
 * 那时还没有 id。不过 {@code LoginService} 只对**存在**的用户计数——
 * 否则攻击者随便编用户名就能把存储写满。
 */
public interface LoginAttemptStore {

    /** 当前累计失败次数；没有记录时为 0。 */
    int failureCount(String username);

    /**
     * 记一次失败。
     *
     * @param window 计数窗口：第一次失败时开始计时，窗口结束时清零
     * @return 累计失败次数（含本次）
     */
    int recordFailure(String username, Duration window);

    /** 登录成功后清零。 */
    void clear(String username);
}
