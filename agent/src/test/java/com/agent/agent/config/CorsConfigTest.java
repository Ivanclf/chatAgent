package com.agent.agent.config;

import com.agent.agent.domain.user.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.containsStringIgnoringCase;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 守卫 {@link CorsConfig}：浏览器预检放行、实际请求仍鉴权、
 * 未授权响应也带 CORS 头（否则前端读不到错误码），以及白名单外的来源被拒。
 *
 * <p>用 {@code @SpringBootTest} 而不是 standalone：CORS 是 {@code HandlerMapping}
 * 层的行为，只装一个 Controller 是测不出来的。
 */
@SpringBootTest(properties = "cors.allowed-origins=http://localhost:[*],https://chat.example.com")
@AutoConfigureMockMvc
class CorsConfigTest {

    private static final String LOCAL_ORIGIN = "http://localhost:5173";

    /**
     * 启动期 {@code BootstrapUserSeeder} 会写用户存储；换成替身，避免测试连开发机 Redis。
     */
    @MockitoBean
    private UserRepository userRepository;

    @Autowired
    private MockMvc mockMvc;

    @Test
    void preflightIsAnsweredWithoutToken() throws Exception {
        mockMvc.perform(options("/api/v1/auth/me")
                        .header(HttpHeaders.ORIGIN, LOCAL_ORIGIN)
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "authorization"))
                .andExpect(status().isOk())
                // 来源按配置回显，不能用 *（带凭证场景浏览器会直接拒绝）
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, LOCAL_ORIGIN))
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_METHODS, containsString("GET")))
                // Spring 会把预检里请求的头按原样回显（浏览器通常发小写），大小写不敏感地比对
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_HEADERS,
                        containsStringIgnoringCase("Authorization")))
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_MAX_AGE, "3600"));
    }

    @Test
    void unauthorizedResponseStillCarriesCorsHeaders() throws Exception {
        mockMvc.perform(get("/api/v1/auth/me").header(HttpHeaders.ORIGIN, LOCAL_ORIGIN))
                .andExpect(status().isUnauthorized())
                // 没有这个头，浏览器会把 401 当成不可读的网络错误，前端拿不到 code
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, LOCAL_ORIGIN))
                .andExpect(jsonPath("$.code").value("AUTH_TOKEN_MISSING"));
    }

    @Test
    void originOutsideWhitelistIsRejected() throws Exception {
        mockMvc.perform(get("/api/v1/auth/me").header(HttpHeaders.ORIGIN, "https://evil.example"))
                .andExpect(status().isForbidden())
                .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN));
    }

    @Test
    void plainOptionsDoesNotRequireToken() throws Exception {
        // 没有 Origin/Access-Control-Request-Method 的 OPTIONS 不是预检，但也不该被拦成 401：
        // 它只是能力探测，触达不到任何业务方法
        mockMvc.perform(options("/api/v1/auth/me"))
                .andExpect(status().isOk());
    }
}
