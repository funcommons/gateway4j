package fun.commons.gateway4j.gateway;

import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.cloud.gateway.config.HttpClientProperties;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.ContainerState;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * S14-B8 数据面默认上游超时的<b>默认值</b>钉子：application.yml 里
 * {@code spring.cloud.gateway.server.webflux.httpclient.connect-timeout=5000}（毫秒，
 * Integer）与 {@code response-timeout: 30s}（Duration）被 SCG 4.3.1 的
 * {@link HttpClientProperties} 真实读到。本类<b>不</b>加任何 httpclient 覆盖属性
 * （DB/Redis 连接串与 schema 迁移除外）——若有人删配置或改错命名空间（如回退到
 * 旧前缀 {@code spring.cloud.gateway.httpclient.*}，4.3.1 已弃用仅作迁移映射），
 * {@code connectTimeout} 回 {@code null}（Netty 渠道默认 30s）、{@code responseTimeout}
 * 回 {@code null}（<b>无限等待</b>，正是 B8 要堵的挂死上游漏洞），本用例立即红灯。
 *
 * <p>被试值生效语义（源码核实，SCG 4.3.1）：
 * {@code HttpClientFactory#createInstance} 把 {@code connectTimeout} 设为共享
 * {@code HttpClient} 的 {@code ChannelOption.CONNECT_TIMEOUT_MILLIS}；
 * {@code responseTimeout} 由 {@code NettyRoutingFilter#getResponseTimeout(route)} 在
 * 每请求读取（路由 metadata {@code response-timeout} 缺省时回退全局）。</p>
 *
 * <p>容器/迁移与 {@link GatewayBootApplicationSmokeTest} 同构。运行方式（需要本机
 * Docker）：
 * <pre>mvn -pl gateway4j-gateway-boot -am test -Dtest=DefaultUpstreamTimeoutDefaultsTest</pre>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
class DefaultUpstreamTimeoutDefaultsTest {

    static final int POSTGRES_HOST_PORT_RANGE_START = 15432;
    static final int POSTGRES_HOST_PORT_RANGE_END = 15531;
    static final int REDIS_HOST_PORT_RANGE_START = 16379;
    static final int REDIS_HOST_PORT_RANGE_END = 16478;

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17")
            .withDatabaseName("gateway4j")
            .withUsername("admin")
            .withPassword("test@2026")
            .withCreateContainerCmdModifier(cmd -> cmd.withPortBindings(new PortBinding(
                    Ports.Binding.bindPortRange(POSTGRES_HOST_PORT_RANGE_START, POSTGRES_HOST_PORT_RANGE_END),
                    new ExposedPort(5432))));

    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7")
            .withExposedPorts(6379)
            .withCreateContainerCmdModifier(cmd -> cmd.withPortBindings(new PortBinding(
                    Ports.Binding.bindPortRange(REDIS_HOST_PORT_RANGE_START, REDIS_HOST_PORT_RANGE_END),
                    new ExposedPort(6379))));

    private static final AtomicBoolean SCHEMA_MIGRATED = new AtomicBoolean(false);

    private static void assertMappedPortWithinSafeRange(ContainerState container, int containerPort,
                                                        int rangeStart, int rangeEnd, String name) {
        Integer mapped = container.getMappedPort(containerPort);
        if (mapped == null || mapped < rangeStart || mapped > rangeEnd) {
            throw new IllegalStateException(String.format(
                    "%s 容器宿主映射端口越界：期望 %d-%d（安全段），实际 %s", name, rangeStart, rangeEnd, mapped));
        }
    }

    @DynamicPropertySource
    static void overrideFramework4jConnections(DynamicPropertyRegistry registry) {
        assertMappedPortWithinSafeRange(POSTGRES, 5432,
                POSTGRES_HOST_PORT_RANGE_START, POSTGRES_HOST_PORT_RANGE_END, "postgres");
        assertMappedPortWithinSafeRange(REDIS, 6379,
                REDIS_HOST_PORT_RANGE_START, REDIS_HOST_PORT_RANGE_END, "redis");

        registry.add("spring.flyway.enabled", () -> false);
        registry.add("framework4j.datasource.datasources.default.url", POSTGRES::getJdbcUrl);
        registry.add("framework4j.datasource.datasources.default.username", POSTGRES::getUsername);
        registry.add("framework4j.datasource.datasources.default.password", POSTGRES::getPassword);
        registry.add("framework4j.redis.datasources.default.host", REDIS::getHost);
        registry.add("framework4j.redis.datasources.default.port", () -> REDIS.getMappedPort(6379));

        if (SCHEMA_MIGRATED.compareAndSet(false, true)) {
            Flyway.configure()
                    .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                    .locations("filesystem:" + resolveAdminMigrationsDir().toAbsolutePath())
                    .load()
                    .migrate();
        }
        // 故意不覆盖任何 spring.cloud.gateway.* —— application.yml 的默认值原样生效。
    }

    private static Path resolveAdminMigrationsDir() {
        List<Path> candidates = List.of(
                Path.of("../gateway4j-admin-boot/src/main/resources/db/migration"),
                Path.of("gateway4j-admin-boot/src/main/resources/db/migration"));
        return candidates.stream()
                .filter(Files::isDirectory)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException(
                        "找不到 admin-boot 迁移目录，gateway 冒烟测试依赖它建 schema；工作目录="
                                + Path.of("").toAbsolutePath()));
    }

    @LocalServerPort
    private int serverPort;

    @Autowired
    private HttpClientProperties httpClientProperties;

    @Test
    void applicationYmlDefaultsAreBound() {
        assertThat(httpClientProperties.getConnectTimeout())
                .as("connect-timeout 默认 5000ms（Integer，毫秒）")
                .isEqualTo(5000);
        assertThat(httpClientProperties.getResponseTimeout())
                .as("response-timeout 默认 30s（Duration）")
                .isEqualTo(Duration.ofSeconds(30));
    }
}
