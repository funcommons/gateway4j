package fun.commons.gateway4j.adminboot;

import fun.commons.framework4j.redis.manager.MultiRedisManager;
import org.junit.jupiter.api.Test;
import org.redisson.api.RBucket;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.redisson.config.SingleServerConfig;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * S19-B1 补（Redisson 配置缺口冒烟）：compose 冒烟发现 framework4j-redis 传递引入的
 * {@code redisson-spring-boot-starter} 只读 {@code spring.data.redis.*}，两侧 yml 缺
 * 该段时容器内落回 {@code localhost:6379} 崩溃循环（宿主开发恰好 localhost 通，从未
 * 暴露；此前靠 compose 注入 SPRING_DATA_REDIS_HOST/PORT 绕过）。yml 补占位后，本冒烟
 * 在 SharedContainers（容器 Redis）上证明 Redisson 真正连的是 {@code spring.data.redis.*}
 * 解析出的容器实例：
 * <ol>
 *   <li>RedissonClient 的 SingleServerConfig 地址 = 容器 host:port（不是缺省
 *       localhost:6379——占位漂移时本断言先红）；</li>
 *   <li>Redisson 写入 → framework4j {@link MultiRedisManager} 的 StringRedisTemplate
 *       读到（同容器、同 db index 双链路一致）。</li>
 * </ol>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class RedissonSpringDataRedisBindingSmokeTest {

    @DynamicPropertySource
    static void overrideConnections(DynamicPropertyRegistry registry) {
        int redisDb = SharedContainers.redisDatabase(RedissonSpringDataRedisBindingSmokeTest.class);
        // framework4j 多 Redis（网关侧真实使用链路）
        registry.add("framework4j.datasource.datasources.default.url",
                () -> SharedContainers.freshDatabaseUrl(RedissonSpringDataRedisBindingSmokeTest.class));
        registry.add("framework4j.datasource.datasources.default.username", SharedContainers::postgresUsername);
        registry.add("framework4j.datasource.datasources.default.password", SharedContainers::postgresPassword);
        registry.add("framework4j.redis.datasources.default.host", SharedContainers::redisHost);
        registry.add("framework4j.redis.datasources.default.port", SharedContainers::redisPort);
        registry.add("framework4j.redis.datasources.default.database", () -> redisDb);
        // spring.data.redis.*（Redisson 读这段）——与生产 compose 的注入语义同源
        registry.add("spring.data.redis.host", SharedContainers::redisHost);
        registry.add("spring.data.redis.port", SharedContainers::redisPort);
        registry.add("spring.data.redis.database", () -> redisDb);
    }

    @Autowired
    RedissonClient redissonClient;

    @Autowired
    MultiRedisManager multiRedisManager;

    @Test
    void redissonBindsSpringDataRedisContainerNotLocalhostFallback() {
        // ① 地址钉：Redisson 解析到的必须是容器 host:port（yml 占位漂移 → 回落
        //    localhost:6379 → 本断言红）
        SingleServerConfig server = redissonClient.getConfig().useSingleServer();
        assertThat(server.getAddress())
                .as("Redisson 必须连 spring.data.redis.* 解析出的容器实例")
                .contains(SharedContainers.redisHost() + ":" + SharedContainers.redisPort());
        assertThat(server.getDatabase())
                .as("Redisson 的 db index 必须与 framework4j 多 Redis 同库")
                .isEqualTo(SharedContainers.redisDatabase(RedissonSpringDataRedisBindingSmokeTest.class));

        // ② 真实读写：Redisson 写 → framework4j StringRedisTemplate 读（同容器同 db）。
        //    用 StringCodec 写纯 UTF-8（Redisson 缺省 Kryo/序列化 codec 的字节流
        //    StringRedisTemplate 读出来不是原文，比较会假红）
        String key = "s19b1:redisson:pin:" + UUID.randomUUID();
        RBucket<String> bucket = redissonClient.getBucket(key, StringCodec.INSTANCE);
        bucket.set("pong");
        try {
            assertThat(multiRedisManager.getStringRedisTemplate().opsForValue().get(key))
                    .as("Redisson 与 framework4j 多 Redis 必须落在同一容器 Redis 同一 db")
                    .isEqualTo("pong");
        } finally {
            bucket.delete();
        }
    }
}
