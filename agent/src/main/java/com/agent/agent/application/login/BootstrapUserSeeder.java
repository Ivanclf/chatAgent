package com.agent.agent.application.login;

import com.agent.agent.common.security.PasswordHasher;
import com.agent.agent.config.properties.AuthProperties;
import com.agent.agent.domain.user.User;
import com.agent.agent.domain.user.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 启动期按 {@code auth.bootstrap-users} 预置账号。
 *
 * <p>账号来源只有「配置预置」与「运维手写 Redis」两条，没有注册接口。
 */
@Component
public class BootstrapUserSeeder implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(BootstrapUserSeeder.class);

    private final AuthProperties properties;
    private final UserRepository userRepository;
    private final PasswordHasher passwordHasher;

    public BootstrapUserSeeder(AuthProperties properties,
                               UserRepository userRepository,
                               PasswordHasher passwordHasher) {
        this.properties = properties;
        this.userRepository = userRepository;
        this.passwordHasher = passwordHasher;
    }

    @Override
    public void run(ApplicationArguments args) {
        List<AuthProperties.BootstrapUser> candidates = properties.bootstrapUsers();
        if (candidates.isEmpty()) {
            log.info("未配置 auth.bootstrap-users，跳过预置账号");
            return;
        }

        // 先整体校验再动手写：配置里第 3 条写错了，不应该让前 2 条已经进了 Redis
        List<AuthProperties.BootstrapUser> ready = validate(candidates);

        int created = 0;
        int skipped = 0;
        for (AuthProperties.BootstrapUser candidate : ready) {
            String username = candidate.username().trim();
            User user = User.create(username, passwordHasher.hash(candidate.password()));
            if (userRepository.createIfAbsent(user)) {
                created++;
                log.info("预置账号已创建：username={}, id={}", username, user.id());
            } else {
                skipped++;
                log.info("预置账号已存在，跳过（不会重置密码）：username={}", username);
            }
        }
        log.info("预置账号处理完毕：新建 {} 个，跳过 {} 个", created, skipped);
    }

    /**
     * 校验整份配置并去掉重复用户名。
     *
     * @return 校验通过、可直接建号的条目（用户名已 trim）
     * @throws IllegalStateException 任一字段为空，或运维把 {@code ${VAR}} 写成了没注入的环境变量
     */
    private static List<AuthProperties.BootstrapUser> validate(List<AuthProperties.BootstrapUser> candidates) {
        List<AuthProperties.BootstrapUser> ready = new ArrayList<>(candidates.size());
        Set<String> seen = new HashSet<>();
        for (int index = 0; index < candidates.size(); index++) {
            String label = "auth.bootstrap-users[" + index + "]";
            AuthProperties.BootstrapUser candidate = candidates.get(index);
            if (candidate == null) {
                throw new IllegalStateException(label + " 不能为空");
            }
            String username = candidate.username();
            if (username == null || username.isBlank()) {
                throw new IllegalStateException(label + ".username 不能为空");
            }
            // 密码不 trim
            String password = candidate.password();
            if (password == null || password.isBlank()) {
                throw new IllegalStateException(
                        label + ".password 不能为空（生产档请确认对应的环境变量已注入，如 ALICE_PASSWORD）");
            }
            String normalized = username.trim();
            if (!seen.add(normalized)) {
                // 重复条目不去重也能「正常」跑完：第二条会被 SETNX 判为已存在而跳过，
                // 但写配置的人显然以为两行是不同的账号，留个 warn
                log.warn("{} 与前面的配置使用了同一个用户名 {}，只有第一条生效", label, normalized);
                continue;
            }
            ready.add(new AuthProperties.BootstrapUser(normalized, password));
        }
        return ready;
    }
}
