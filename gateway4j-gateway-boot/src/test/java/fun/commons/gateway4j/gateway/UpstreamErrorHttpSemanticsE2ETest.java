package fun.commons.gateway4j.gateway;

import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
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
 * S14-B7 网关上游失败的 HTTP 语义（真实转发链 E2E）：静态属性路由把两条 SCG 路由
 * 指向两类病态上游，走 <b>真</b> NettyRoutingFilter 转发（不是 mock）：
 * <ol>
 *   <li>{@code upstream-dead} → {@code http://127.0.0.1:1}（连接拒绝，实测异常
 *       {@code AnnotatedConnectException}）→ 期望 <b>502 Bad Gateway</b> + 统一信封
 *       （code=50200、message=上游不可达、route_id、trace_id）；</li>
 *   <li>{@code upstream-slow} → 本测试内起的「只 accept 不回话」静默上游 +
 *       全局 {@code response-timeout=300ms} → 期望 <b>504 Gateway Timeout</b>
 *       （code=50400、message=上游响应超时）；</li>
 *   <li>未匹配路径 → 仍 404 + code=404（既有口径不变，S14-B7 明确不动）。</li>
 * </ol>
 *
 * <p>容器/迁移/连接串覆盖与 {@link GatewayBootApplicationSmokeTest} 同构（Postgres
 * 17 + Redis 7、安全端口段、filesystem 迁移）。路由用 {@code spring.cloud.gateway.routes[N]}
 * 静态属性注入（SCG PropertiesRouteDefinitionLocator 进 Composite，与 DB 的
 * DynamicRouteLocator 并存），route id 故意取非数字（{@code upstream-dead}），
 * DispatchRoutingFilter 对其直接透传——转发语义与普通 BACKEND 路由一致。</p>
 *
 * <p>运行方式（需要本机 Docker）：
 * <pre>mvn -pl gateway4j-gateway-boot -am test -Dtest=UpstreamErrorHttpSemanticsE2ETest</pre>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
class UpstreamErrorHttpSemanticsE2ETest {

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

    /**
     * 「活着但不回话」的静默上游：accept 后持有连接、永不读写，逼网关的
     * response-timeout 触发。static 块里就位（早于 @DynamicPropertySource 构造路由
     * URI 需要）。接受的 socket 存入静态集合防 GC 触发 finalize 断连。
     */
    private static final ServerSocket SILENT_UPSTREAM = openSilentUpstream();
    private static final Set<Socket> HELD_SOCKETS = Collections.synchronizedSet(new java.util.HashSet<>());

    /**
     * 确定空闲的死端口：临时绑定 0 端口拿到内核分配的空闲位后立即释放——比写死
     * 端口 1 更稳（本机端口 1 虽实测拒连，但依赖环境端口占用状态不如自挑自关可控）。
     */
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

        // S14-B7 被试路由：非数字 route id（DispatchRoutingFilter 透传）+ 真转发。
        // 死端口不用 1：用「临时开即关」拿到的确定空闲端口（本机实测 127.0.0.1:1 拒连为
        // 0ms，但 E2E 首次转发的 Netty 暖机可能 >300ms，会和路由级超时赛跑——故超时只挂
        // slow 路由的 metadata，dead 路由不配任何超时，纯拒连路径不被污染）。
        registry.add("spring.cloud.gateway.routes[0].id", () -> "upstream-dead");
        registry.add("spring.cloud.gateway.routes[0].uri", () -> "http://127.0.0.1:" + DEAD_PORT);
        registry.add("spring.cloud.gateway.routes[0].predicates[0]", () -> "Path=/e2e/dead/**");
        registry.add("spring.cloud.gateway.routes[1].id", () -> "upstream-slow");
        registry.add("spring.cloud.gateway.routes[1].uri",
                () -> "http://127.0.0.1:" + SILENT_UPSTREAM.getLocalPort());
        registry.add("spring.cloud.gateway.routes[1].predicates[0]", () -> "Path=/e2e/slow/**");
        // SCG 路由级读超时（NettyRoutingFilter.getResponseTimeout 读 metadata response-timeout）
        registry.add("spring.cloud.gateway.routes[1].metadata.response-timeout", () -> 300);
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

    private WebTestClient client;

    @BeforeEach
    void buildClient() {
        client = WebTestClient.bindToServer()
                .baseUrl("http://127.0.0.1:" + serverPort)
                .responseTimeout(Duration.ofSeconds(10))
                .build();
    }

    @Test
    void deadUpstreamAnswers502EnvelopeWithRouteAndTrace() {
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
        assertThat(json.get("route_id")).isEqualTo("upstream-dead");
        assertThat(json.get("success")).isEqualTo(Boolean.FALSE);
        assertThat(json.get("fail")).isEqualTo(Boolean.TRUE);
        assertThat(json).containsKey("data");
        assertThat((String) json.get("trace_id")).isNotBlank();
    }

    @Test
    void slowUpstreamAnswers504Envelope() {
        byte[] raw = client.get().uri("/e2e/slow/order/1").exchange()
                .expectStatus().isEqualTo(504)
                .expectHeader().contentType(MediaType.APPLICATION_JSON)
                .expectHeader().exists("X-Trace-Id")
                .expectBody().returnResult().getResponseBody();
        assertThat(raw).isNotNull();

        @SuppressWarnings("unchecked")
        Map<String, Object> json = fun.commons.gateway4j.common.util.JsonUtils
                .parseObject(new String(raw, StandardCharsets.UTF_8), Map.class);
        assertThat(json.get("code")).isEqualTo(50400);
        assertThat(json.get("message")).isEqualTo("上游响应超时");
        assertThat(json.get("route_id")).isEqualTo("upstream-slow");
    }

    @Test
    void unmatchedPathKeepsExisting404Envelope() {
        client.get().uri("/e2e/nothing/xyz").exchange()
                .expectStatus().isNotFound()
                .expectHeader().exists("X-Trace-Id")
                .expectBody()
                .jsonPath("$.code").isEqualTo(404)
                .jsonPath("$.success").isEqualTo(false);
    }
}
