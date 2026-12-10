package com.agent.agent.adapter.controller;

import com.agent.agent.common.exception.GlobalExceptionHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 守卫知识库接口的占位契约：三条路径存在、方法正确，且一律返回 501 {@code NOT_IMPLEMENTED}。
 *
 * <p>为什么值得测：路由占位的价值就是「路径与方法现在就能定死」。写错成 404 或 405，
 * 调用方会以为是自己拼错了；只有 501 才明确表达「接口在，功能还没开」。
 */
class KnowledgeControllerMvcTest {

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        LocalValidatorFactoryBean validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();
        mockMvc = MockMvcBuilders.standaloneSetup(new KnowledgeController())
                .setControllerAdvice(new GlobalExceptionHandler())
                .setValidator(validator)
                .build();
    }

    @Test
    void uploadReturnsNotImplemented() throws Exception {
        MockMultipartFile file = new MockMultipartFile("file", "guide.md", "text/markdown",
                "重启命令是 restart".getBytes());

        mockMvc.perform(multipart("/api/v1/knowledge/documents").file(file))
                .andExpect(status().isNotImplemented())
                .andExpect(jsonPath("$.code").value("NOT_IMPLEMENTED"))
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("上传文档入库")));
    }

    @Test
    void uploadWithoutAMultipartBodyStillReturnsNotImplemented() throws Exception {
        // 参数声明成非必填：任何请求都稳定落到 501，而不是先被绑成 400
        mockMvc.perform(post("/api/v1/knowledge/documents")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isNotImplemented())
                .andExpect(jsonPath("$.code").value("NOT_IMPLEMENTED"));
    }

    @Test
    void listReturnsNotImplemented() throws Exception {
        mockMvc.perform(get("/api/v1/knowledge/documents"))
                .andExpect(status().isNotImplemented())
                .andExpect(jsonPath("$.code").value("NOT_IMPLEMENTED"))
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("文档列表")));
    }

    @Test
    void deleteReturnsNotImplemented() throws Exception {
        mockMvc.perform(delete("/api/v1/knowledge/documents/doc-1"))
                .andExpect(status().isNotImplemented())
                .andExpect(jsonPath("$.code").value("NOT_IMPLEMENTED"))
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("删除文档")));
    }

    @Test
    void wrongMethodOnDocumentsIsStillMethodNotAllowed() throws Exception {
        // 占位不等于「什么都收」：方法不对仍是 405，别让客户端把 PUT 当成可用接口
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .put("/api/v1/knowledge/documents"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(jsonPath("$.code").value("METHOD_NOT_ALLOWED"));
    }
}
