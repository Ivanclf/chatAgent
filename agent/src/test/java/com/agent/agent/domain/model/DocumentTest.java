package com.agent.agent.domain.model;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 守卫 {@link Document} 的归属与字段校验：文档不允许没有 userId。 */
class DocumentTest {

    @Test
    void createGeneratesIdAndCreatedAtForOwner() {
        Instant before = Instant.now();
        Document document = Document.create("user-1", "笔记.md", 1024);

        assertThat(document.id()).isNotBlank();
        assertThat(document.userId()).isEqualTo("user-1");
        assertThat(document.fileName()).isEqualTo("笔记.md");
        assertThat(document.size()).isEqualTo(1024);
        assertThat(document.createdAt()).isBetween(before, Instant.now());
    }

    @Test
    void eachDocumentGetsDistinctId() {
        assertThat(Document.create("user-1", "a.md", 1).id())
                .isNotEqualTo(Document.create("user-1", "a.md", 1).id());
    }

    @Test
    void trimsFileName() {
        assertThat(Document.create("user-1", "  笔记.md  ", 1).fileName()).isEqualTo("笔记.md");
    }

    @Test
    void rejectsMissingOwner() {
        assertThatThrownBy(() -> Document.create("  ", "笔记.md", 1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("userId");
    }

    @Test
    void rejectsBlankFileName() {
        assertThatThrownBy(() -> Document.create("user-1", "", 1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("fileName");
    }

    @Test
    void rejectsNegativeSizeButAllowsEmptyFile() {
        assertThatThrownBy(() -> Document.create("user-1", "笔记.md", -1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("size");
        assertThat(Document.create("user-1", "空.md", 0).size()).isZero();
    }
}
