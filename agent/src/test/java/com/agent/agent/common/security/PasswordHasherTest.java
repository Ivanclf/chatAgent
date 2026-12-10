package com.agent.agent.common.security;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 守卫 {@link PasswordHasher}：出参必须是真 BCrypt（{@code User} 的构造器只认这个形状），
 * 且缺凭证一律判失败——宁可多拒一次，不能把空密码当通过。
 */
class PasswordHasherTest {

    private final PasswordHasher hasher = new PasswordHasher();

    @Test
    void hashProducesBcryptStringThatUserAccepts() {
        String hash = hasher.hash("correct-horse");

        // User 的不变量：60 字符、$2 开头。形状不符时 User.create 会直接拒绝
        assertThat(hash).hasSize(60).startsWith("$2");
        assertThat(hash).doesNotContain("correct-horse");
        assertThat(hasher.matches("correct-horse", hash)).isTrue();
    }

    @Test
    void samePasswordGetsDifferentHashEachTime() {
        // 盐随机：两次哈希不相等，库里才能看出「密码相同」之外的东西不泄漏
        assertThat(hasher.hash("same")).isNotEqualTo(hasher.hash("same"));
    }

    @Test
    void rejectsBlankPassword() {
        assertThatThrownBy(() -> hasher.hash(null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> hasher.hash("   ")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void matchesIsFalseWhenAnySideIsMissing() {
        String hash = hasher.hash("right");

        assertThat(hasher.matches("wrong", hash)).isFalse();
        assertThat(hasher.matches(null, hash)).isFalse();
        assertThat(hasher.matches("right", null)).isFalse();
        assertThat(hasher.matches("right", "  ")).isFalse();
    }

    @Test
    void matchesIsFalseForMalformedHash() {
        // 手工往 Redis 里写了明文：比对必须收敛成 false，而不是抛 IllegalArgumentException 冒到 500
        assertThat(hasher.matches("plaintext", "plaintext")).isFalse();
    }
}
