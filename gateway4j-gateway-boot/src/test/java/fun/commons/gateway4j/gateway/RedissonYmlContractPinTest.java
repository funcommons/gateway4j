package fun.commons.gateway4j.gateway;

import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * S19-B1 补（Redisson 配置缺口钉）：framework4j-redis 传递引入的
 * {@code redisson-spring-boot-starter} 只读 {@code spring.data.redis.*}，不读
 * framework4j 多 Redis 的 {@code framework4j.redis.datasources.default.*}。两个 boot
 * 的 application.yml 必须带 {@code spring.data.redis.host/port} 且占位与多 Redis
 * 同源（{@code GATEWAY4J_REDIS_HOST}/{@code GATEWAY4J_REDIS_PORT}）——此前 compose
 * 冒烟靠注入 {@code SPRING_DATA_REDIS_HOST/PORT} 绕过，yml 落地占位后 workaround
 * 已删；占位被改名/漂移本钉变红（容器内会重新落回 localhost:6379 崩溃循环）。
 *
 * <p>解析用 SnakeYAML（spring-boot-starter 自带）真实读树，不靠文本正则；
 * 两个 yml 都在本测试 working dir 的相对路径上（与 engine 侧防漂移钉同法）。</p>
 */
class RedissonYmlContractPinTest {

    @Test
    @SuppressWarnings("unchecked")
    void springDataRedisPlaceholdersMustReferenceGateway4jRedisEnv() throws IOException {
        for (String bootModule : List.of("gateway4j-gateway-boot", "gateway4j-admin-boot")) {
            Map<String, Object> root = new Yaml().load(Files.readString(locateYml(bootModule)));
            Map<String, Object> spring = (Map<String, Object>) root.get("spring");
            Map<String, Object> data = (Map<String, Object>) spring.get("data");
            Map<String, Object> redis = (Map<String, Object>) data.get("redis");
            assertThat(redis).as(bootModule + " 必须配置 spring.data.redis（Redisson 读这段）").isNotNull();
            assertThat(String.valueOf(redis.get("host")))
                    .as(bootModule + " 的 spring.data.redis.host 必须引用 GATEWAY4J_REDIS_HOST")
                    .isEqualTo("${GATEWAY4J_REDIS_HOST:localhost}");
            assertThat(String.valueOf(redis.get("port")))
                    .as(bootModule + " 的 spring.data.redis.port 必须引用 GATEWAY4J_REDIS_PORT")
                    .isEqualTo("${GATEWAY4J_REDIS_PORT:6379}");
        }
    }

    private static Path locateYml(String bootModule) throws IOException {
        List<Path> candidates = List.of(
                Path.of("..", bootModule, "src", "main", "resources", "application.yml"),
                Path.of(bootModule, "src", "main", "resources", "application.yml"));
        return candidates.stream()
                .filter(Files::exists)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("找不到 " + bootModule + " 的 application.yml"));
    }
}
