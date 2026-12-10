package com.agent.agent.common.exception;

import jakarta.validation.constraints.NotBlank;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 守卫「框架已经判定的状态码不能被兜底抹成 500」这条线。
 *
 * <p>这几条都是 M3 之后很容易踩到的路径：参数级约束、Accept 协商、{@code ResponseStatusException}、
 * multipart 缺 part。共同点是它们都实现 {@code ErrorResponse}，自带正确状态；
 * 兜底 handler 若一律回 500，前端只能看到「服务内部错误」，也查不出是哪一类错。
 *
 * <p>用 {@code @SpringBootTest} 而不是 standalone MockMvc：方法参数校验（{@code @NotBlank} on
 * {@code @RequestParam}）依赖 MVC 的 {@code Validator} 与约束校验链，standalone 里搭不起来。
 */
@SpringBootTest
@AutoConfigureMockMvc
class GlobalExceptionHandlerFrameworkMvcTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    void methodValidationOnQueryParamIs400Not500() throws Exception {
        mockMvc.perform(get("/test/param").param("id", ""))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.errors[0]", containsString("id")));
    }

    @Test
    void acceptNegotiationFailureIs406Not500() throws Exception {
        mockMvc.perform(get("/test/xml").accept(MediaType.APPLICATION_XML))
                .andExpect(status().isNotAcceptable())
                .andExpect(jsonPath("$.code").value("NOT_ACCEPTABLE"));
    }

    @Test
    void responseStatusExceptionKeepsItsStatus() throws Exception {
        mockMvc.perform(get("/test/conflict"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.detail").value("冲突了"));
    }

    @Test
    void missingMultipartPartIs400Not500() throws Exception {
        mockMvc.perform(multipart("/test/upload"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }

    @Test
    void unexpectedExceptionStillFailsClosed() throws Exception {
        mockMvc.perform(get("/test/boom"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
                .andExpect(jsonPath("$.detail").value("服务内部错误"));
    }

    @Test
    void serverSideFrameworkReasonIsNotExposed() throws Exception {
        // 5xx 的框架异常即使带了 reason，也只回固定文案，不能把内部地址送出去
        mockMvc.perform(get("/test/boom-with-reason"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
                .andExpect(jsonPath("$.detail").value("服务内部错误"));
    }

    @TestConfiguration
    static class Config {
        @Bean
        TestController testController() {
            return new TestController();
        }
    }

    @RestController
    static class TestController {

        @GetMapping("/test/param")
        String param(@RequestParam @NotBlank String id) {
            return id;
        }

        @GetMapping("/test/xml")
        Map<String, String> xml() {
            return Map.of("a", "b");
        }

        @GetMapping("/test/conflict")
        String conflict() {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "冲突了");
        }

        @GetMapping("/test/boom")
        String boom() {
            throw new IllegalStateException("redis://user:pass@10.0.0.1:6379 连接被拒绝");
        }

        @GetMapping("/test/boom-with-reason")
        String boomWithReason() {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                    "redis://user:pass@10.0.0.1:6379 连接被拒绝");
        }

        @PostMapping("/test/upload")
        String upload(@RequestPart("file") MultipartFile file) {
            return file.getOriginalFilename();
        }
    }
}
