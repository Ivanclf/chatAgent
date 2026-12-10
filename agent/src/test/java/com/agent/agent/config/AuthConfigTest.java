package com.agent.agent.config;

import com.agent.agent.domain.user.RefreshTokenStore;
import com.agent.agent.domain.user.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 守卫 {@link AuthConfig} 的白名单：**免鉴权的真免**、**该拦的真拦**。
 *
 * <p>这是唯一能证明「拦截器确实放行了某条路径」的测试——只测 {@code AuthController}
 * 是看不出白名单的（standalone MockMvc 根本不装拦截器）。
 */
@SpringBootTest
@AutoConfigureMockMvc
class AuthConfigTest {

    /**
     * 启动期 {@code BootstrapUserSeeder} 会写用户存储；换成替身，避免测试改开发机 Redis。
     */
    @MockitoBean
    private UserRepository userRepository;

    /**
     * 登出会吊销 refresh token。换成替身：既不必连 Redis，也能直接断言「吊销确实发生了」。
     */
    @MockitoBean
    private RefreshTokenStore refreshTokenStore;

    @Autowired
    private MockMvc mockMvc;

    @Test
    void logoutIsReachableWithoutAccessToken() throws Exception {
        // access token 过期后客户端仍必须能登出：这个接口不能要求 Bearer
        mockMvc.perform(post("/api/v1/auth/logout")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"r-1\"}"))
                .andExpect(status().isNoContent());

        verify(refreshTokenStore).revoke("r-1");
    }

    @Test
    void protectedEndpointStillRequiresToken() throws Exception {
        mockMvc.perform(get("/api/v1/auth/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_TOKEN_MISSING"));
    }

    @Test
    void unknownPathUnderAuthIsStillIntercepted() throws Exception {
        // 失败闭合：白名单只放行点名的几条，其余一律先要凭证
        mockMvc.perform(get("/api/v1/auth/register"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void chatEndpointRequiresToken() throws Exception {
        mockMvc.perform(post("/api/v1/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_TOKEN_MISSING"));
    }

    @Test
    void knowledgeEndpointsRequireTokenEvenThoughTheyAreStubs() throws Exception {
        // 占位接口也要先鉴权：否则「还没实现」会变成任何人都能探的知识库入口
        mockMvc.perform(get("/api/v1/knowledge/documents"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_TOKEN_MISSING"));
    }
}
