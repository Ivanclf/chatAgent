package com.agent.agent.adapter.data;

import com.agent.agent.common.exception.AgentException;
import com.agent.agent.common.exception.ErrorCode;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisURI;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.api.sync.RedisCommands;
import io.lettuce.core.codec.ByteArrayCodec;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * RAG 专用的原生 Lettuce 连接：只为了拿到 {@code FT.CREATE} / {@code FT.SEARCH} 这些命令。
 *
 * <p><b>为什么不复用 {@code StringRedisTemplate}</b>：Spring Data Redis 4 的
 * {@code RedisConnection} 没有暴露任意命令的入口（2.x 的 {@code execute(String, byte[]...)}
 * 已经没了），而 Redis 的向量检索<strong>只能</strong>通过 {@code FT.*} 命令调用。
 * 另外向量要按 FLOAT32 二进制写入 Hash，字符串模板（UTF-8 序列化）会把二进制写坏。
 *
 * <p>所以这里单独建一条 {@code byte[] -> byte[]} 的连接，地址、密码、库号仍然读
 * {@code spring.data.redis.*}，与认证/会话用的是同一个 Redis。代价是多一条连接，
 * 换来的是不用给 SDR 打补丁、也不用把整个应用的 Redis 访问改成原生 API。
 *
 * <p><b>连接是懒建的</b>：Bean 创建时不连网，第一次真正检索/入库时才连。
 * 这样 Redis 没起时应用照常启动（与 M2 起的既有行为一致），只是知识库相关接口会报不可用。
 */
@Component
public class RagRedisConnection implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(RagRedisConnection.class);

    /** 默认命令超时；与 {@code spring.data.redis.timeout} 同源。 */
    private static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(3);

    private final RedisURI uri;

    private RedisClient client;
    private StatefulRedisConnection<byte[], byte[]> connection;

    public RagRedisConnection(Environment environment) {
        this.uri = buildUri(environment);
    }

    /**
     * 同步命令入口。
     *
     * <p>失败统一翻成 {@code STORAGE_UNAVAILABLE}：连接不上 Redis 是基础设施问题，
     * 客户端不需要知道是 DNS、端口还是密码。
     */
    public RedisCommands<byte[], byte[]> commands() {
        StatefulRedisConnection<byte[], byte[]> current = connection;
        if (current != null) {
            return current.sync();
        }
        synchronized (this) {
            if (connection == null) {
                connect();
            }
            return connection.sync();
        }
    }

    private void connect() {
        try {
            client = RedisClient.create(uri);
            connection = client.connect(ByteArrayCodec.INSTANCE);
            log.info("RAG 向量连接已建立：{}:{}", uri.getHost(), uri.getPort());
        } catch (RuntimeException e) {
            closeQuietly();
            log.warn("RAG 向量连接建立失败：{}:{}", uri.getHost(), uri.getPort(), e);
            throw new AgentException(ErrorCode.STORAGE_UNAVAILABLE, null, e);
        }
    }

    @PreDestroy
    @Override
    public void close() {
        closeQuietly();
    }

    /** 关连接与客户端；任何一步失败都不该影响另一步。 */
    private void closeQuietly() {
        if (connection != null) {
            try {
                connection.close();
            } catch (RuntimeException e) {
                log.debug("关闭 RAG 向量连接失败", e);
            }
            connection = null;
        }
        if (client != null) {
            try {
                client.shutdown();
            } catch (RuntimeException e) {
                log.debug("关闭 RAG 向量客户端失败", e);
            }
            client = null;
        }
    }

    /**
     * 从 {@code spring.data.redis.*} 拼 {@link RedisURI}。
     *
     * <p>优先用 {@code url}（一行串包含全部信息）；否则用 host / port / database / username /
     * password / ssl。哨兵与集群不在支持范围：本项目部署形态是单机 Redis Stack。
     */
    private static RedisURI buildUri(Environment environment) {
        Duration timeout = parseTimeout(environment.getProperty("spring.data.redis.timeout"));

        String url = environment.getProperty("spring.data.redis.url");
        if (url != null && !url.isBlank()) {
            RedisURI fromUrl = RedisURI.create(url.trim());
            fromUrl.setTimeout(timeout);
            return fromUrl;
        }

        RedisURI.Builder builder = RedisURI.builder()
                .withHost(environment.getProperty("spring.data.redis.host", "localhost"))
                .withPort(environment.getProperty("spring.data.redis.port", Integer.class, 6379))
                .withDatabase(environment.getProperty("spring.data.redis.database", Integer.class, 0))
                .withTimeout(timeout);

        if (Boolean.TRUE.equals(environment.getProperty("spring.data.redis.ssl.enabled", Boolean.class, false))) {
            builder.withSsl(true);
        }

        String username = environment.getProperty("spring.data.redis.username");
        String password = environment.getProperty("spring.data.redis.password");
        if (password != null && !password.isBlank()) {
            if (username != null && !username.isBlank()) {
                builder.withAuthentication(username, password);
            } else {
                builder.withPassword(password);
            }
        }
        return builder.build();
    }

    /**
     * {@code spring.data.redis.timeout} 是 Spring 的 Duration 写法（{@code 3s} / {@code PT3S}）。
     *
     * <p>不走 {@code Environment#getProperty(..., Duration.class)}：普通转换器对 {@code 3s}
     * 这种后缀写法支持不稳定，{@link DurationStyle} 才是 Boot 自己解析配置用的那套。
     */
    private static Duration parseTimeout(String raw) {
        if (raw == null || raw.isBlank()) {
            return DEFAULT_TIMEOUT;
        }
        try {
            return DurationStyle.detectAndParse(raw.trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("spring.data.redis.timeout 不是合法的时长：" + raw, e);
        }
    }
}
