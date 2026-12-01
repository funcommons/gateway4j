package fun.commons.gateway4j.gateway;

import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.cloud.gateway.config.HttpClientProperties;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.testcontainers.containers.ContainerState;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * S14-B8 数据面默认上游超时（全局配置版 E2E）：与 {@code UpstreamErrorHttpSemanticsE2ETest}
 * （S14-B7）同一套 Testcontainers 真 Netty 转发套路，但 <b>不</b>给任何路由 metadata
 * 超时——被试的是 {@code spring.cloud.gateway.server.webflux.httpclient.*} 全局默认：
 * <ol>
 *   <li>静默上游（只 accept 不回话）→ 全局 response-timeout 窗口内 <b>504</b> +
 *       统一信封（code=50400、message=上游响应超时、route_id）——证明「未配 metadata
 *       的路由吃全局响应超时」；</li>
 *   <li>连不上的上游 → <b>502</b> + code=50200——连接路径在全局 connect-timeout 下
 *       分类不变（B7 语义 × B8 全局默认）；</li>
 *   <li>{@link HttpClientProperties} 注入断言：测试覆盖的 300ms/500ms 真的绑定到了
 *       SCG 绑定前缀 {@code spring.cloud.gateway.server.webflux.httpclient} 下的
 *       {@code connectTimeout} / {@code responseTimeout}——属性名若写错（如旧命名
 *       {@code spring.cloud.gateway.httpclient.*}）覆盖不会生效，本类会等满
 *       application.yml 的全局 30s（或 WebTestClient 10s 超时）必红。</li>
 * </ol>
 *
 * <p>全局默认值本身（application.yml 的 5000ms / 30s）由
 * {@link DefaultUpstreamTimeoutDefaultsTest} 单独钉住（该类不加任何 httpclient 覆盖）。</p>
 *
 * <p>方法顺序故意「dead 在前 slow 在后」（{@code @TestMethodOrder}）：全局
 * connect-timeout=300ms 挂在两条路由上，首转发的 Netty 暖机若 >300ms 会让 slow 路由
 * 误判连接超时（502）；先跑 dead 用例暖热事件循环与连接池（dead 路由本身拒连即刻
 * 返回，connect-timeout 只会把 ConnectTimeoutException 也归为 502，免疫该竞态），
 * slow 用例跑在暖机后的池上。</p>
 *
 * <p>容器/迁移/安全端口段与 {@link GatewayBootApplicationSmokeTest} 同构。运行方式
 * （需要本机 Docker）：
 * <pre>mvn -pl gateway4j-gateway-boot -am test -Dtest=DefaultUpstreamTimeoutE2ETest</pre>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class DefaultUpstreamTimeoutE2ETest {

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

    /** 与 B7 测试同款「活着但不回话」静默上游（接受的 socket 持引用防 GC 断连）。 */
    private static final ServerSocket SILENT_UPSTREAM = openSilentUpstream();
    private static final Set<Socket> HELD_SOCKETS = Collections.synchronizedSet(new java.util.HashSet<>());

    /** 临时开即关拿到的确定空闲端口（拒连上游）。 */
    private static final int DEAD_PORT = pickFreePortThenClose();

    private static int pickFreePortThenClose() {
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            return socket.getLocalPort();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static ServerSocket openSilentUpstream() {
        try {
            ServerSocket server = new ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"));
            Thread acceptor = new Thread(() -> {
                while (!server.isClosed()) {
                    try {
                        HELD_SOCKETS.add(server.accept());
                    } catch (IOException closed) {
                        return;
                    }
                }
            }, "silent-upstream-acceptor");
            acceptor.setDaemon(true);
            acceptor.start();
            return server;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @AfterAll
    static void closeSilentUpstream() throws IOException {
        SILENT_UPSTREAM.close();
    }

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

        // S14-B8 被试路由：非数字 route id（DispatchRoutingFilter 透传）+ 真转发，
        // 【不带任何 metadata 超时】——超时全部来自测试覆盖的全局默认（本类第 3 例
        // 用 HttpClientProperties 注入钉住绑定生效）。路由属性沿用 B7 的
        // spring.cloud.gateway.routes[N] 旧前缀（4.3.1 靠 deprecated metadata 映射到
        // spring.cloud.gateway.server.webflux.routes，UpstreamErrorHttpSemanticsE2ETest
        // 已实证）；httpclient 超时则用核实过的新前缀。
        registry.add("spring.cloud.gateway.routes[0].id", () -> "default-timeout-dead");
        registry.add("spring.cloud.gateway.routes[0].uri", () -> "http://127.0.0.1:" + DEAD_PORT);
        registry.add("spring.cloud.gateway.routes[0].predicates[0]", () -> "Path=/e2e/dead/**");
        registry.add("spring.cloud.gateway.routes[1].id", () -> "default-timeout-slow");
        registry.add("spring.cloud.gateway.routes[1].uri",
                () -> "http://127.0.0.1:" + SILENT_UPSTREAM.getLocalPort());
        registry.add("spring.cloud.gateway.routes[1].predicates[0]", () -> "Path=/e2e/slow/**");

        // S14-B8 全局默认的测试级收紧（否则要等 30s）：不收紧反而能证明「属性名错 =
        // 覆盖不生效 = 等满 application.yml 的 30s → WebTestClient 10s 先红」。
        registry.add("spring.cloud.gateway.server.webflux.httpclient.response-timeout", () -> "500ms");
        registry.add("spring.cloud.gateway.server.webflux.httpclient.connect-timeout", () -> "300");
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

    private WebTestClient client;

    @BeforeEach
    void buildClient() {
        client = WebTestClient.bindToServer()
                .baseUrl("http://127.0.0.1:" + serverPort)
                .responseTimeout(Duration.ofSeconds(10))
                .build();
    }

    @Test
    @Order(1)
    void deadUpstreamAnswers502UnderGlobalConnectTimeout() {
        byte[] raw = client.get().uri("/e2e/dead/order/1").exchange()
                .expectStatus().isEqualTo(502)
                .expectHeader().contentType(MediaType.APPLICATION_JSON)
                .expectHeader().exists("X-Trace-Id")
                .expectBody().returnResult().getResponseBody();
        assertThat(raw).isNotNull();

        @SuppressWarnings("unchecked")
        Map<String, Object> json = fun.commons.gateway4j.common.util.JsonUtils
                .parseObject(new String(raw, StandardCharsets.UTF_8), Map.class);
        assertThat(json.get("code")).isEqualTo(50200);
        assertThat(json.get("message")).isEqualTo("上游不可达");
        assertThat(json.get("route_id")).isEqualTo("default-timeout-dead");
        assertThat((String) json.get("trace_id")).isNotBlank();
    }

    @Test
    @Order(2)
    void silentUpstreamAnswers504WithinGlobalResponseTimeoutWindow() {
        long start = System.nanoTime();
        byte[] raw = client.get().uri("/e2e/slow/order/1").exchange()
                .expectStatus().isEqualTo(504)
                .expectHeader().contentType(MediaType.APPLICATION_JSON)
                .expectHeader().exists("X-Trace-Id")
                .expectBody().returnResult().getResponseBody();
        long elapsedMs = (System.nanoTime() - start) / 1_000_000;
        assertThat(raw).isNotNull();

        // 「在 ~500ms 窗口内」的上界：宽松到 5s 容忍 CI 抖动，但远小于兜底 30s——若
        // 覆盖属性名写错（吃满 application.yml 的 30s），WebTestClient 的 10s 会先炸。
        assertThat(elapsedMs).as("全局 response-timeout=500ms 应在数秒内触发 504，实际 %dms", elapsedMs)
                .isLessThan(5000);

        @SuppressWarnings("unchecked")
        Map<String, Object> json = fun.commons.gateway4j.common.util.JsonUtils
                .parseObject(new String(raw, StandardCharsets.UTF_8), Map.class);
        assertThat(json.get("code")).isEqualTo(50400);
        assertThat(json.get("message")).isEqualTo("上游响应超时");
        assertThat(json.get("route_id")).isEqualTo("default-timeout-slow");
    }

    /**
     * 测试覆盖真的绑定到了 SCG 4.3.1 的绑定前缀
     * {@code spring.cloud.gateway.server.webflux.httpclient}（javap
     * {@code HttpClientProperties} 的 {@code @ConfigurationProperties} 实证）。
     */
    @Test
    @Order(3)
    void globalOverridesAreBoundOnHttpClientProperties() {
        assertThat(httpClientProperties.getConnectTimeout()).isEqualTo(300);
        assertThat(httpClientProperties.getResponseTimeout()).isEqualTo(Duration.ofMillis(500));
    }
}
