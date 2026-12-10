package com.agent.agent.application.login;

import com.agent.agent.common.exception.AgentException;
import com.agent.agent.common.exception.ErrorCode;
import com.agent.agent.common.security.PasswordHasher;
import com.agent.agent.config.properties.AuthProperties;
import com.agent.agent.domain.user.User;
import com.agent.agent.domain.user.UserRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 守卫 {@link BootstrapUserSeeder}：配置错误在启动期炸、密码只以 BCrypt 进存储、
 * 已存在的用户名不被覆盖。
 */
@ExtendWith(MockitoExtension.class)
class BootstrapUserSeederTest {

    @Mock
    private UserRepository userRepository;

    @Captor
    private ArgumentCaptor<User> userCaptor;

    /** 用真的哈希器：断言「落库的是 BCrypt 而不是明文」这件事，替身证明不了。 */
    private final PasswordHasher passwordHasher = new PasswordHasher();

    private BootstrapUserSeeder seeder(AuthProperties.BootstrapUser... users) {
        return new BootstrapUserSeeder(
                new AuthProperties(null, null, List.of(users)), userRepository, passwordHasher);
    }

    @Test
    void emptyConfigTouchesNothing() {
        seeder().run(null);

        verifyNoInteractions(userRepository);
    }

    @Test
    void createsEveryConfiguredUserWithBcryptPassword() {
        when(userRepository.createIfAbsent(any())).thenReturn(true);

        seeder(new AuthProperties.BootstrapUser("alice", "pw-alice"),
                new AuthProperties.BootstrapUser("  bob  ", "pw-bob")).run(null);

        verify(userRepository, times(2)).createIfAbsent(userCaptor.capture());
        List<User> created = userCaptor.getAllValues();

        assertThat(created).extracting(User::username).containsExactly("alice", "bob");
        assertThat(created.get(0).passwordHash())
                .hasSize(60)
                .startsWith("$2")
                .doesNotContain("pw-alice");
        assertThat(passwordHasher.matches("pw-alice", created.get(0).passwordHash())).isTrue();
        assertThat(created.get(0).createdAt()).isNotNull();
        assertThat(created.get(0).id()).isNotBlank();
    }

    @Test
    void existingUserIsSkippedWithoutFailing() {
        when(userRepository.createIfAbsent(any())).thenReturn(false);

        seeder(new AuthProperties.BootstrapUser("alice", "pw-alice")).run(null);

        verify(userRepository).createIfAbsent(any());
    }

    @Test
    void blankUsernameFailsBeforeAnyWrite() {
        // 第 2 条写错时，第 1 条不应该已经进了 Redis：先整体校验，再落库
        BootstrapUserSeeder seeder = seeder(
                new AuthProperties.BootstrapUser("alice", "pw-alice"),
                new AuthProperties.BootstrapUser("   ", "pw-bob"));

        assertThatThrownBy(() -> seeder.run(null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("auth.bootstrap-users[1].username");
        verifyNoInteractions(userRepository);
    }

    @Test
    void blankPasswordMentionsEnvironmentVariable() {
        // prod 档密码走 ${ALICE_PASSWORD}；没注入时占位符解析失败，但这里也要挡住空白
        BootstrapUserSeeder seeder = seeder(new AuthProperties.BootstrapUser("alice", ""));

        assertThatThrownBy(() -> seeder.run(null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("auth.bootstrap-users[0].password")
                .hasMessageContaining("环境变量");
        verifyNoInteractions(userRepository);
    }

    @Test
    void duplicateUsernameInConfigWritesOnlyOnce() {
        BootstrapUserSeeder seeder = seeder(
                new AuthProperties.BootstrapUser("alice", "pw-1"),
                new AuthProperties.BootstrapUser("alice", "pw-2"));

        seeder.run(null);

        verify(userRepository, times(1)).createIfAbsent(any());
    }

    @Test
    void storageFailureAbortsStartup() {
        AgentException failure = new AgentException(ErrorCode.STORAGE_UNAVAILABLE);
        when(userRepository.createIfAbsent(any())).thenThrow(failure);

        BootstrapUserSeeder seeder = seeder(
                new AuthProperties.BootstrapUser("alice", "pw-alice"),
                new AuthProperties.BootstrapUser("bob", "pw-bob"));

        assertThatThrownBy(() -> seeder.run(null)).isSameAs(failure);
        // 预置失败要立刻停：半个账号集比一个都没有更难解释
        verify(userRepository, times(1)).createIfAbsent(any());
    }
}
