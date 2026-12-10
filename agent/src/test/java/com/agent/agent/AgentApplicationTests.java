package com.agent.agent;

import com.agent.agent.domain.user.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@SpringBootTest
class AgentApplicationTests {

    /**
     * 上下文里跑着 {@code BootstrapUserSeeder}，它会写用户存储（dev 档有预置账号）。
     * 换成替身：一是免得跑一次单测就往开发机 Redis 里真建号，
     * 二是让这套测试在没有 Redis 的机器上也能过。
     */
    @MockitoBean
    private UserRepository userRepository;

    @Test
    void contextLoads() {
    }

}
