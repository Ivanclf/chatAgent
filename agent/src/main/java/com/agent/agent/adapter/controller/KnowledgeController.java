package com.agent.agent.adapter.controller;

import com.agent.agent.common.exception.AgentException;
import com.agent.agent.common.exception.ErrorCode;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 知识库接口的**路由骨架**：三条路径已经占位，但一律返回 501 {@code NOT_IMPLEMENTED}。
 *
 * <p>为什么先占位：前端和调用方需要知道「路径长什么样、用什么方法、上传字段叫什么」，
 * 而实现卡在 embedding 模型上（DeepSeek 不提供 {@code /embeddings}，需要另外接一家）。
 * 让路径返回 404 会让人以为地址写错，501 才是「接口存在、功能未开放」。
 *
 * <p>服务层其实已经就绪：{@link com.agent.agent.application.rag.IngestionService} 的
 * {@code ingest} / {@code delete} 与 {@code DocumentRepository.listByUser} 都有单测，
 * 接入 embedding 模型后这三条方法各留一行调用即可，不用动路由。
 *
 * <p>上传形状（预留）：{@code multipart/form-data}，字段名 {@code file}；
 * 列表与删除要等 {@code DocumentRepository} 的读接口接出来，响应形状届时再加 DTO。
 */
@RestController
@RequestMapping("/api/v1/knowledge")
public class KnowledgeController {

    /**
     * 上传文档入库（预留）。
     *
     * @param file multipart 文件；这里声明成非必填，是为了让任何请求都稳定落到 501，
     *             而不是先被参数绑定错误拦成 400——参数形状写在方法签名里当文档
     */
    @PostMapping("/documents")
    public void upload(@RequestParam(value = "file", required = false) MultipartFile file) {
        throw notImplemented("上传文档入库");
    }

    /** 文档列表（预留）：只返回调用者自己的文档。 */
    @GetMapping("/documents")
    public void list() {
        throw notImplemented("文档列表");
    }

    /** 删除文档及其向量（预留）。 */
    @DeleteMapping("/documents/{id}")
    public void delete(@PathVariable String id) {
        throw notImplemented("删除文档");
    }

    private static AgentException notImplemented(String action) {
        return new AgentException(ErrorCode.NOT_IMPLEMENTED,
                action + "尚未实现：知识库需要 embedding 模型，接入后开放");
    }
}
