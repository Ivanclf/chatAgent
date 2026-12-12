# chatAgent

> 自建的聊天 Agent 后端：把订阅的 API Key 变成你自己的 AI 服务，本地网页和手机 App 直接调用。

## 为什么做这个

DeepSeek 网页端有使用限额，用久了会被限流，且只能在自己的浏览器里用。

这个项目把同样的大模型能力搬到**你自己的服务器**上：

- 用**订阅的 API Key**（按量计费）替代网页端的免费额度，不再受网页限额约束；
- 后端跑在服务器上，**本地网页、手机 App、命令行**都能调同一个地址，多端共享一份 Key；
- 带**账号登录**，家人或小团队成员各用各的知识库，互不干扰（聊天历史留在各自设备上）；
- 顺手把网页端没有的能力做上去——思维链流式输出、MCP 外部工具、私有知识库检索（RAG）。

## 进度

- spring boot 后端服务 - 已完成
- web 网页 - 未完成
- flutter app - 未完成
- Windows 本地客户端 - 未完成
- CLI 客户端 - 未完成

## 环境变量

```bash
export LLM_API_KEY=sk-xxxxxxxxxxxx
export LLM_BASE_URL=https://api.deepseek.com
export LLM_MODEL=deepseek-chat
export JWT_SECRET=$(openssl rand -base64 32)   # 至少 32 字节，且要固定保存
export CORS_ALLOWED_ORIGINS=https://chat.example.com   # 仅前后端不同域时需要；默认只放行本机端口
```

## 技术栈

Java 21 · Spring Boot 4.2.0 · Spring MVC · 手写 RestClient · SSE（`SseEmitter` + 虚拟线程）· JWT（java-jwt）· BCrypt · Redis（认证与文档元数据走 Spring Data Redis；向量检索走 Lettuce 7.8 的 `FT.*`，需 Redis Stack / Redis ≥ 8）· OpenAI 兼容 `/embeddings` · MCP Java SDK 0.14.1（M6：stdio / Streamable HTTP）· Apache POI 5.4.1（doc / docx / xls / xlsx）· PDFBox 3.0.3（PDF 文本层）

---

## 说明

仅供个人自用与学习。使用第三方模型 API 时请遵守对应厂商的服务条款。
