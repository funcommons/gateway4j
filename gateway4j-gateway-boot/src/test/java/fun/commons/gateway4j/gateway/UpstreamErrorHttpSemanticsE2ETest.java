package fun.commons.gateway4j.gateway;

import fun.commons.gateway4j.common.model.Plugin;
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
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;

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
 *   <li>未匹配路径 → 404 + 统一信封 code=40400「无匹配路由」（S17-B1 S-11：
 *      不再透出 Spring 原文）；拒连 502 的失败请求同时计入 request.latency
 *      计时器 status=502（S17-B1 D-1）。</li>
 *   <li>分发路由错误语义（S17-B2，种子库 api_gateway=-100 拓扑）：无分支命中 →
 *      404/40401「分发路由无匹配分支」；分支目标草稿未注册（/api/pay → payment_service）
 *      → 502/50202「分支目标未注册：payment_service」——不再落 Netty 兜底。</li>
 * </ol>
 *
 * <p>容器/迁移/连接串覆盖与 {@link GatewayBootApplicationSmokeTest} 同构（Postgres
 * 17 + Redis 7 共享单例 + filesystem 迁移，S16-B3-2）。路由用
 * {@code spring.cloud.gateway.server.webflux.routes[N]}（S20-B2 起新前缀，旧前缀只剩
 * SCG 4.3 临时迁移映射）静态属性注入（SCG PropertiesRouteDefinitionLocator 进 Composite，
 * 与 DB 的 DynamicRouteLocator 并存），route id 故意取非数字（{@code upstream-dead}），
 * DispatchRoutingFilter 对其直接透传——转发语义与普通 BACKEND 路由一致。</p>
 *
 * <p>运行方式（需要本机 Docker）：
 * <pre>mvn -pl gateway4j-gateway-boot -am test -Dtest=UpstreamErrorHttpSemanticsE2ETest</pre>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class UpstreamErrorHttpSemanticsE2ETest {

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

    @DynamicPropertySource
    static void overrideFramework4jConnections(DynamicPropertyRegistry registry) {
        // S16-B3-2 共享容器：本类专属全新库 + 独立 Redis db index（值每类不同 → 上下文互不复用）
        registry.add("spring.flyway.enabled", () -> false);
        String dbUrl = SharedContainers.freshDatabaseUrl(UpstreamErrorHttpSemanticsE2ETest.class);
        registry.add("framework4j.datasource.datasources.default.url", () -> dbUrl);
        registry.add("framework4j.datasource.datasources.default.username", SharedContainers::postgresUsername);
        registry.add("framework4j.datasource.datasources.default.password", SharedContainers::postgresPassword);
        registry.add("framework4j.redis.datasources.default.host", SharedContainers::redisHost);
        registry.add("framework4j.redis.datasources.default.port", SharedContainers::redisPort);
        registry.add("framework4j.redis.datasources.default.database",
                () -> SharedContainers.redisDatabase(UpstreamErrorHttpSemanticsE2ETest.class));

        // schema 必须先于任何 bean 初始化存在（configInitializer 启动即查库）——
        // 类专属空库由 holder 按类各跑一遍 admin-boot 迁移（每类一次；空库即全量）
        SharedContainers.migrateSchema(UpstreamErrorHttpSemanticsE2ETest.class);

        // S14-B7 被试路由：非数字 route id（DispatchRoutingFilter 透传）+ 真转发。
        // 死端口不用 1：用「临时开即关」拿到的确定空闲端口（本机实测 127.0.0.1:1 拒连为
        // 0ms，但 E2E 首次转发的 Netty 暖机可能 >300ms，会和路由级超时赛跑——故超时只挂
        // slow 路由的 metadata，dead 路由不配任何超时，纯拒连路径不被污染）。
        // S20-B2：路由属性一律新前缀（旧 spring.cloud.gateway.routes 只剩 SCG 4.3
        // 临时迁移映射 + 启动告警，勿再新增）。
        registry.add("spring.cloud.gateway.server.webflux.routes[0].id", () -> "upstream-dead");
        registry.add("spring.cloud.gateway.server.webflux.routes[0].uri", () -> "http://127.0.0.1:" + DEAD_PORT);
        registry.add("spring.cloud.gateway.server.webflux.routes[0].predicates[0]", () -> "Path=/e2e/dead/**");
        registry.add("spring.cloud.gateway.server.webflux.routes[1].id", () -> "upstream-slow");
        registry.add("spring.cloud.gateway.server.webflux.routes[1].uri",
                () -> "http://127.0.0.1:" + SILENT_UPSTREAM.getLocalPort());
        registry.add("spring.cloud.gateway.server.webflux.routes[1].predicates[0]", () -> "Path=/e2e/slow/**");
        // SCG 路由级读超时（NettyRoutingFilter.getResponseTimeout 读 metadata response-timeout）
        registry.add("spring.cloud.gateway.server.webflux.routes[1].metadata.response-timeout", () -> 300);
    }


    @LocalServerPort
    private int serverPort;

    @org.springframework.beans.factory.annotation.Autowired
    private io.micrometer.core.instrument.MeterRegistry meterRegistry;

    private WebTestClient client;

    @org.springframework.beans.factory.annotation.Autowired
    private fun.commons.gateway4j.common.mapper.PluginMapper pluginMapper;

    @org.springframework.beans.factory.annotation.Autowired
    private fun.commons.gateway4j.common.mapper.RoutePluginBindingMapper bindingMapper;

    @org.springframework.beans.factory.annotation.Autowired
    private fun.commons.gateway4j.engine.config.ConfigService configService;

    /**
     * S24 位置模型过渡种子（B1 测试跟随；B2a 的 V1.9.0 迁移后 GLOBAL 行自动获得共享段
     * 位置，本种子可随之退役）：迁移种子行 metrics（V1.3.3，GLOBAL ENABLED）必须持有
     * 共享段位置（route_id IS NULL 的绑定）才会执行——否则 request.latency 等插件计量
     * 不存在。幂等：已存在共享段位置则不重复插。
     */
    @BeforeEach
    void seedSharedPositionForMigrationSeededMetricsRow() {
        Plugin metrics = pluginMapper.selectOne(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<Plugin>()
                        .eq(Plugin::getPluginId, "metrics"));
        Long existing = bindingMapper.selectCount(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<fun.commons.gateway4j.common.model.RoutePluginBinding>()
                        .eq(fun.commons.gateway4j.common.model.RoutePluginBinding::getPluginId, metrics.getId())
                        .isNull(fun.commons.gateway4j.common.model.RoutePluginBinding::getRouteId));
        if (existing == null || existing == 0) {
            bindingMapper.insert(fun.commons.gateway4j.common.model.RoutePluginBinding.builder()
                    .routeId(null).pluginId(metrics.getId())
                    .sortOrder(metrics.getSortOrder() != null ? metrics.getSortOrder() : 0)
                    .bindingConfig("{}").build());
            configService.loadAllConfig();
        }
    }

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

    /**
     * S17-B1 S-11：无匹配路由的 404 必须是网关统一信封——code=40400「无匹配路由」、
     * body 带 trace_id（与 X-Trace-Id 头同值）、不含 Spring 原文（"No static resource …"）。
     */
    @Test
    void unmatchedPathAnswers40400RouteNotMatchedEnvelope() {
        org.springframework.test.web.reactive.server.EntityExchangeResult<byte[]> result =
                client.get().uri("/nothing-here").exchange()
                        .expectStatus().isNotFound()
                        .expectHeader().contentType(MediaType.APPLICATION_JSON)
                        .expectBody().returnResult();
        byte[] raw = result.getResponseBody();
        assertThat(raw).isNotNull();
        String text = new String(raw, StandardCharsets.UTF_8);

        @SuppressWarnings("unchecked")
        Map<String, Object> json = fun.commons.gateway4j.common.util.JsonUtils
                .parseObject(text, Map.class);
        assertThat(json.get("code")).isEqualTo(40400);
        assertThat(json.get("message")).isEqualTo("无匹配路由");
        assertThat((String) json.get("trace_id")).isNotBlank();
        assertThat(json.get("success")).isEqualTo(Boolean.FALSE);
        assertThat(json.get("fail")).isEqualTo(Boolean.TRUE);
        assertThat(text).doesNotContain("No static resource")
                .doesNotContain("Not Found: ");
        String headerTraceId = result.getResponseHeaders().getFirst("X-Trace-Id");
        assertThat(headerTraceId).isNotBlank();
        assertThat(headerTraceId)
                .as("X-Trace-Id 头与 body trace_id 必须同值（同一次 traceId() 解析）")
                .isEqualTo(json.get("trace_id"));
    }

    /**
     * S17-B1 D-1：拒连上游（502）的失败请求也必须计入 request.latency 计时器，
     * status 标签 = 502——此前失败流量对监控命中/状态码分布完全不可见。
     */
    @Test
    void deadUpstream502IsCountedInLatencyTimerWithStatus502() {
        client.get().uri("/e2e/dead/meter/ping").exchange()
                .expectStatus().isEqualTo(502);

        io.micrometer.core.instrument.Timer timer = meterRegistry.find("gateway4j.request.latency")
                .tag("path", "/e2e/dead/meter/ping")
                .tag("status", "502")
                .timer();
        assertThat(timer).as("拒连上游 502 必须计入 request.latency 计时器（D-1 失败流量可见）")
                .isNotNull();
        assertThat(timer.count()).isEqualTo(1L);
    }

    /**
     * S17-B2 出口①：分发路由（种子 api_gateway，-100）path 命中但无任何分支命中
     * → HTTP 404 + code=40401「分发路由无匹配分支」，body 带 route_id/trace_id，
     * 不落 Netty 兜底（种子库由 admin-boot 迁移装入，与线上巡检拓扑同构）。
     */
    @Test
    void dispatchNoBranchMatchedAnswers40401() {
        byte[] raw = client.get().uri("/api/other").exchange()
                .expectStatus().isNotFound()
                .expectHeader().contentType(MediaType.APPLICATION_JSON)
                .expectHeader().exists("X-Trace-Id")
                .expectBody().returnResult().getResponseBody();
        assertThat(raw).isNotNull();

        @SuppressWarnings("unchecked")
        Map<String, Object> json = fun.commons.gateway4j.common.util.JsonUtils
                .parseObject(new String(raw, StandardCharsets.UTF_8), Map.class);
        assertThat(json.get("code")).isEqualTo(40401);
        assertThat(json.get("message")).isEqualTo("分发路由无匹配分支");
        assertThat(json.get("route_id")).isEqualTo("-100");
        assertThat((String) json.get("trace_id")).isNotBlank();
        assertThat(json.get("success")).isEqualTo(Boolean.FALSE);
    }

    /**
     * S17-B2 出口②：条件命中（/api/pay）但目标 payment_service（-104）是草稿未注册
     * → HTTP 502 + code=50202「分支目标未注册：payment_service」，body 带
     * route_id/target_route/trace_id；不再静默吞成 404，也不落 Netty 兜底。
     */
    @Test
    void dispatchDraftTargetAnswers50202WithTargetName() {
        byte[] raw = client.get().uri("/api/pay/3").exchange()
                .expectStatus().isEqualTo(502)
                .expectHeader().contentType(MediaType.APPLICATION_JSON)
                .expectHeader().exists("X-Trace-Id")
                .expectBody().returnResult().getResponseBody();
        assertThat(raw).isNotNull();
        String text = new String(raw, StandardCharsets.UTF_8);

        @SuppressWarnings("unchecked")
        Map<String, Object> json = fun.commons.gateway4j.common.util.JsonUtils
                .parseObject(text, Map.class);
        assertThat(json.get("code")).isEqualTo(50202);
        assertThat((String) json.get("message")).contains("payment_service");
        assertThat(json.get("route_id")).isEqualTo("-100");
        assertThat(json.get("target_route")).isEqualTo("payment_service");
        assertThat((String) json.get("trace_id")).isNotBlank();
        assertThat(text).doesNotContain("上游连接提前关闭").doesNotContain("上游不可达");
    }
}
