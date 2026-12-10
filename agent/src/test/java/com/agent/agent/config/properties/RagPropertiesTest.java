package com.agent.agent.config.properties;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 守卫 {@code rag.*} 的缺省值与启动期校验：窗口不前进、索引名带空格这类配置错误不能拖到运行时。 */
class RagPropertiesTest {

    @Test
    void defaultsAreSafeForAnUnconfiguredProfile() {
        RagProperties properties = new RagProperties(null, null, null, null, null, null, null, null);

        // 默认关闭：没配向量模型的部署不该因为知识库起不来
        assertThat(properties.enabled()).isFalse();
        assertThat(properties.topK()).isEqualTo(5);
        assertThat(properties.chunkSize()).isEqualTo(500);
        assertThat(properties.chunkOverlap()).isEqualTo(80);
        assertThat(properties.indexName()).isEqualTo("idx:chunk");
        assertThat(properties.maxChunks()).isEqualTo(400);
        assertThat(properties.embeddingBatchSize()).isEqualTo(16);
        assertThat(properties.embeddingProvider()).isEmpty();
    }

    @Test
    void explicitValuesOverrideDefaults() {
        RagProperties properties = new RagProperties(true, 3, 400, 100, null, 50, 4, null);

        assertThat(properties.enabled()).isTrue();
        assertThat(properties.topK()).isEqualTo(3);
        assertThat(properties.chunkSize()).isEqualTo(400);
        assertThat(properties.chunkOverlap()).isEqualTo(100);
        assertThat(properties.maxChunks()).isEqualTo(50);
        assertThat(properties.embeddingBatchSize()).isEqualTo(4);
    }

    @Test
    void blankIndexNameFallsBackToDefault() {
        RagProperties properties = new RagProperties(null, null, null, null, "  ", null, null, null);

        assertThat(properties.indexName()).isEqualTo("idx:chunk");
    }

    @Test
    void embeddingProviderIsNormalized() {
        RagProperties properties = new RagProperties(true, null, null, null, null, null, null, " SiliconFlow ");

        assertThat(properties.embeddingProvider()).isEqualTo("siliconflow");
    }

    @Test
    void rejectsOverlapNotSmallerThanChunkSize() {
        assertThatThrownBy(() -> new RagProperties(true, null, 500, 500, null, null, null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("rag.chunk-overlap");
        assertThatThrownBy(() -> new RagProperties(true, null, 500, 600, null, null, null, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsOutOfRangeWindowAndTopK() {
        assertThatThrownBy(() -> new RagProperties(true, 0, null, null, null, null, null, null))
                .hasMessageContaining("rag.top-k");
        assertThatThrownBy(() -> new RagProperties(true, 51, null, null, null, null, null, null))
                .hasMessageContaining("rag.top-k");
        assertThatThrownBy(() -> new RagProperties(true, null, 10, 0, null, null, null, null))
                .hasMessageContaining("rag.chunk-size");
        assertThatThrownBy(() -> new RagProperties(true, null, 5000, 0, null, null, null, null))
                .hasMessageContaining("rag.chunk-size");
        assertThatThrownBy(() -> new RagProperties(true, null, null, null, null, 0, null, null))
                .hasMessageContaining("rag.max-chunks");
        assertThatThrownBy(() -> new RagProperties(true, null, null, null, null, null, 0, null))
                .hasMessageContaining("rag.embedding-batch-size");
        assertThatThrownBy(() -> new RagProperties(true, null, null, null, null, null, 129, null))
                .hasMessageContaining("rag.embedding-batch-size");
    }

    @Test
    void rejectsIndexNamesThatWouldNeedEscapingInQueries() {
        assertThatThrownBy(() -> new RagProperties(true, null, null, null, "idx chunk", null, null, null))
                .hasMessageContaining("rag.index-name");
        assertThatThrownBy(() -> new RagProperties(true, null, null, null, "idx{chunk}", null, null, null))
                .hasMessageContaining("rag.index-name");
        assertThatThrownBy(() -> new RagProperties(true, null, null, null, "a".repeat(65), null, null, null))
                .hasMessageContaining("rag.index-name");
    }

    @Test
    void rejectsProviderNamesThatAreNotProviderKeys() {
        assertThatThrownBy(() -> new RagProperties(true, null, null, null, null, null, null, "硅基流动"))
                .hasMessageContaining("rag.embedding-provider");
    }
}
