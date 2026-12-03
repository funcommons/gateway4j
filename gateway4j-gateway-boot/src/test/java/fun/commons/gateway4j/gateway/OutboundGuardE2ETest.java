package fun.commons.gateway4j.gateway;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Duration;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * S18-B2 数据面出站守卫 E2E（真实转发链，Testcontainers）：守卫过滤器
 * （order 10030）必须在 Netty 真实外连<b>之前</b>把命中 CIDR 黑名单的最终上游
 * 拦成 502 + 统一信封（code=50203「目标地址被安全策略禁止」、route_id、trace_id）。
 *
 * <p>三个口径：</p>
 * <ol>
 *   <li><b>静态属性路由</b> upstream=169.254.169.254（AWS 元数据段）→ 502/50203，
 *       不是 50200（50200 = 真实外连后的拒连语义；50203 只能出自守卫）；</li>
 *   <li><b>JDBC 直插路由</b>（写路径守卫会拒绝 169.254 上游，故测试直接造行——
 *       模拟「存量被污染路由/直插库」）→ 同样 502/50203，route_id = 行 id；</li>
 *   <li><b>回环反证</b>：upstream=127.0.0.1 拒连端口 → 502/<b>50200 上游不可达</b>
 *       ——守卫放行回环（内部网关常态），请求真实走到 Netty 才拒连。</li>
 * </ol>
 *
 * <p>容器/迁移/连接串覆盖与 {@link UpstreamErrorHttpSemanticsE2ETest} 同构
 * （Postgres 17 + Redis 7 共享单例 + filesystem 迁移，S16-B3-2）。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class OutboundGuardE2ETest {

    /** 临时开即关拿到的确定空闲端口（回环拒连上游，用于守卫放行的反证）。 */
    private static final int DEAD_PORT = pickFreePortThenClose();

    private static int pickFreePortThenClose() {
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            return socket.getLocalPort();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @DynamicPropertySource
    static void overrideFramework4jConnections(DynamicPropertyRegistry registry) {
        registry.add("spring.flyway.enabled", () -> false);
        String dbUrl = SharedContainers.freshDatabaseUrl(OutboundGuardE2ETest.class);
        registry.add("framework4j.datasource.datasources.default.url", () -> dbUrl);
        registry.add("framework4j.datasource.datasources.default.username", SharedContainers::postgresUsername);
        registry.add("framework4j.datasource.datasources.default.password", SharedContainers::postgresPassword);
        registry.add("framework4j.redis.datasources.default.host", SharedContainers::redisHost);
        registry.add("framework4j.redis.datasources.default.port", SharedContainers::redisPort);
        registry.add("framework4j.redis.datasources.default.database",
                () -> SharedContainers.redisDatabase(OutboundGuardE2ETest.class));

        // schema 先于任何 bean 初始化存在；随后 JDBC 直插「存量被污染路由」
        // （写路径守卫在 admin 侧会拒绝 169.254 上游，E2E 只能造行模拟直插库）
        SharedContainers.migrateSchema(OutboundGuardE2ETest.class);
        insertBlockedRoute(dbUrl);

        // 静态属性路由（SCG PropertiesRouteDefinitionLocator，与 DB 动态路由并存）。
        // S20-B2：一律新前缀 spring.cloud.gateway.server.webflux.*（旧前缀只剩 SCG
        // 4.3 临时迁移映射 + 启动告警，冒烟侧有 migrategatewayflux 零遗留钉防回潮）。
        registry.add("spring.cloud.gateway.server.webflux.routes[0].id", () -> "outbound-blocked");
        registry.add("spring.cloud.gateway.server.webflux.routes[0].uri", () -> "http://169.254.169.254:9/");
        registry.add("spring.cloud.gateway.server.webflux.routes[0].predicates[0]", () -> "Path=/e2e/blocked/**");
        registry.add("spring.cloud.gateway.server.webflux.routes[1].id", () -> "loopback-dead");
        registry.add("spring.cloud.gateway.server.webflux.routes[1].uri", () -> "http://127.0.0.1:" + DEAD_PORT);
        registry.add("spring.cloud.gateway.server.webflux.routes[1].predicates[0]", () -> "Path=/e2e/loop/**");
    }

    private static void insertBlockedRoute(String dbUrl) {
        try (Connection connection = DriverManager.getConnection(dbUrl,
                SharedContainers.postgresUsername(), SharedContainers.postgresPassword());
             Statement statement = connection.createStatement()) {
            statement.execute("INSERT INTO gw_route (id, route_name, route_type, path, "
                    + "upstream_url, status) VALUES (772301, 'e2e_db_blocked', 'BACKEND', "
                    + "'/e2e/db-blocked/**', 'http://169.254.169.254:9/', 'PUBLISHED')");
        } catch (Exception e) {
            throw new IllegalStateException("插入被污染路由失败", e);
        }
    }

    @AfterAll
    static void cleanInsertedRoute() throws Exception {
        String dbUrl = SharedContainers.freshDatabaseUrl(OutboundGuardE2ETest.class);
        try (Connection connection = DriverManager.getConnection(dbUrl,
                SharedContainers.postgresUsername(), SharedContainers.postgresPassword());
             Statement statement = connection.createStatement()) {
            statement.execute("DELETE FROM gw_route WHERE id = 772301");
        }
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

    private Map<String, Object> bodyOf(byte[] raw) {
        assertThat(raw).isNotNull();
        @SuppressWarnings("unchecked")
        Map<String, Object> json = fun.commons.gateway4j.common.util.JsonUtils
                .parseObject(new String(raw, StandardCharsets.UTF_8), Map.class);
        return json;
    }

    @Test
    void staticRouteWithMetadataUpstreamAnswers502BlockedByPolicy() {
        byte[] raw = client.get().uri("/e2e/blocked/order/1").exchange()
                .expectStatus().isEqualTo(502)
                .expectHeader().contentType(MediaType.APPLICATION_JSON)
                .expectHeader().exists("X-Trace-Id")
                .expectBody().returnResult().getResponseBody();

        Map<String, Object> json = bodyOf(raw);
        assertThat(json.get("code")).isEqualTo(50203);
        assertThat(json.get("message")).isEqualTo("目标地址被安全策略禁止");
        assertThat(json.get("route_id")).isEqualTo("outbound-blocked");
        assertThat((String) json.get("trace_id")).isNotBlank();
        assertThat(json.get("success")).isEqualTo(Boolean.FALSE);
        assertThat(json.get("fail")).isEqualTo(Boolean.TRUE);
    }

    @Test
    void jdbcInsertedLegacyRouteWithMetadataUpstreamIsBlockedToo() {
        // 直插库的存量路由（写路径守卫会拒收的行）：数据面守卫兜底，route_id = 行 id
        byte[] raw = client.get().uri("/e2e/db-blocked/list").exchange()
                .expectStatus().isEqualTo(502)
                .expectHeader().contentType(MediaType.APPLICATION_JSON)
                .expectBody().returnResult().getResponseBody();

        Map<String, Object> json = bodyOf(raw);
        assertThat(json.get("code")).isEqualTo(50203);
        assertThat(json.get("route_id")).isEqualTo("772301");
        assertThat((String) json.get("trace_id")).isNotBlank();
    }

    @Test
    void loopbackUpstreamIsNotPolicyBlockedAndReachesNetty() {
        // 反证：回环上游守卫放行 → 请求真实走到 Netty → 拒连 → 502/50200（上游不可达）。
        // 若守卫误拦回环，这里会是 50203。
        byte[] raw = client.get().uri("/e2e/loop/ping").exchange()
                .expectStatus().isEqualTo(502)
                .expectHeader().contentType(MediaType.APPLICATION_JSON)
                .expectBody().returnResult().getResponseBody();

        Map<String, Object> json = bodyOf(raw);
        assertThat(json.get("code")).isEqualTo(50200);
        assertThat(json.get("message")).isEqualTo("上游不可达");
        assertThat(json.get("route_id")).isEqualTo("loopback-dead");
    }
}
