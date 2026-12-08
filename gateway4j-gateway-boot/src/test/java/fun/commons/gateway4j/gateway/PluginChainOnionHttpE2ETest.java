package fun.commons.gateway4j.gateway;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import fun.commons.gateway4j.common.mapper.PluginMapper;
import fun.commons.gateway4j.common.model.Plugin;
import fun.commons.gateway4j.engine.config.ConfigService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * S23-B2 引擎单链洋葱模型 · 真转发链 E2E（契约 §16.6 F2–F5 的实播复核钉）。
 *
 * <p>走 <b>真</b> SCG 转发（NettyRoutingFilter）+ <b>真</b> 插件链（gw_plugin 行插入
 * 类专属测试库后 {@code ConfigService.loadAllConfig()} 装载），插件行为本库
 * Testcontainers 专属 PG/Redis，绝不连开发库。容器/迁移/连接串覆盖与
 * {@link UpstreamErrorHttpSemanticsE2ETest} 同构。</p>
 *
 * <p>旧模型（PRE 链终点 Mono.empty() + 转发挂 .then + POST 链转发后另跑）下的实播
 * 基线（主 agent 真实栈复核，契约 §16.6 F2–F5）：</p>
 * <ul>
 *   <li>{@code modify-response} 的 {@code addBodyKeys} 不生效（mutate().response()
 *       在任何相位都不可达）；</li>
 *   <li>{@code retry}（retryCount=2）对失败上游不重发（最终失败，上游至多被打了 1
 *       次——重试算子只包住 PRE 链余部，对上游故障结构上不可达）；</li>
 *   <li>{@code mock} 短路的请求不进 {@code gateway4j.request.latency}（POST 链不跑；
 *       {@code requests_total} 照常 +1）。</li>
 * </ul>
 *
 * <p>S23-B3 追加实播钉（成对合并 + cache 护栏）：cache 两连击上游只命中 1 次 / 带凭据
 * 隔离 / POST 不缓存；logging {@code logRequestBody=true} 时 POST 体原样到达上游。</p>
 *
 * <p>上游：本测试内起的 {@code com.sun.net.httpserver.HttpServer}（返回 JSON、计数
 * 命中数、可配置头）；重试用例用「先拒连后上线」端口（重试退避 1.5s × 2，服务线程
 * 2s 后才 bind——拒连是 RetryPlugin.shouldRetry 唯一可脚本化的重试able 转发失败，
 * 500 响应对转发 Mono 是正常完成、不触发重试）。</p>
 *
 * <p>运行方式（需要本机 Docker）：
 * <pre>mvn -pl gateway4j-gateway-boot -am test -Dtest=PluginChainOnionHttpE2ETest</pre>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class PluginChainOnionHttpE2ETest {

    // ==================== 上游（JSON 回显 + 命中计数） ====================

    /** 常驻 JSON 上游（用例 1/3/4）。 */
    private static final HttpServer JSON_UPSTREAM = startJsonUpstream();

    /**
     * 重试上游：常驻监听（绑定在类初始化，无端口竞态），前 2 次命中拖 1s 才应答
     * （必被路由 response-timeout=300ms 掐断成 504 形态的转发错误），第 3 次起即时应答。
     */
    private static final HttpServer RETRY_UPSTREAM = startRetryUpstream();

    private static final AtomicInteger JSON_HITS = new AtomicInteger();
    private static final AtomicInteger RETRY_HITS = new AtomicInteger();
    /** S23-B3 logging 实播：上游最近一次收到的请求体（空串 = 体没到上游）。 */
    private static final AtomicReference<String> LAST_JSON_REQUEST_BODY = new AtomicReference<>("");

    private static HttpServer startJsonUpstream() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 32);
            server.createContext("/", (HttpExchange exchange) -> {
                int hit = JSON_HITS.incrementAndGet();
                LAST_JSON_REQUEST_BODY.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                byte[] body = ("{\"upstream\":\"ok\",\"hit\":" + hit + "}").getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.getResponseHeaders().add("X-Upstream-Hit", String.valueOf(hit));
                exchange.getResponseHeaders().add("X-Drop-Me", "drop-me");
                exchange.sendResponseHeaders(200, body.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(body);
                }
            });
            server.setExecutor(java.util.concurrent.Executors.newCachedThreadPool());
            server.start();
            return server;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static HttpServer startRetryUpstream() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 32);
            server.createContext("/", (HttpExchange exchange) -> {
                int hit = RETRY_HITS.incrementAndGet();
                if (hit <= 2) {
                    // 前 2 次拖 1s：必被路由 response-timeout=300ms 掐断（重试able 的
                    // 504 形态转发错误——RetryStatusCodes=[504] 按异常消息匹配）
                    try {
                        Thread.sleep(1000);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                }
                byte[] body = ("{\"upstream\":\"retry-ok\",\"hit\":" + hit + "}").getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(body);
                }
            });
            server.setExecutor(java.util.concurrent.Executors.newCachedThreadPool());
            server.start();
            return server;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @AfterAll
    static void stopUpstreams() {
        JSON_UPSTREAM.stop(0);
        RETRY_UPSTREAM.stop(0);
    }

    // ==================== 容器 / 静态路由（与 UpstreamErrorHttpSemanticsE2ETest 同构） ====================

    @DynamicPropertySource
    static void overrideFramework4jConnections(DynamicPropertyRegistry registry) {
        registry.add("spring.flyway.enabled", () -> false);
        String dbUrl = SharedContainers.freshDatabaseUrl(PluginChainOnionHttpE2ETest.class);
        registry.add("framework4j.datasource.datasources.default.url", () -> dbUrl);
        registry.add("framework4j.datasource.datasources.default.username", SharedContainers::postgresUsername);
        registry.add("framework4j.datasource.datasources.default.password", SharedContainers::postgresPassword);
        registry.add("framework4j.redis.datasources.default.host", SharedContainers::redisHost);
        registry.add("framework4j.redis.datasources.default.port", SharedContainers::redisPort);
        registry.add("framework4j.redis.datasources.default.database",
                () -> SharedContainers.redisDatabase(PluginChainOnionHttpE2ETest.class));
        SharedContainers.migrateSchema(PluginChainOnionHttpE2ETest.class);

        // 非数字 route id（DispatchRoutingFilter 透传，BACKEND 转发语义与普通路由一致）
        registry.add("spring.cloud.gateway.server.webflux.routes[0].id", () -> "onion-mod");
        registry.add("spring.cloud.gateway.server.webflux.routes[0].uri",
                () -> "http://127.0.0.1:" + JSON_UPSTREAM.getAddress().getPort());
        registry.add("spring.cloud.gateway.server.webflux.routes[0].predicates[0]", () -> "Path=/onion/mod/**");

        registry.add("spring.cloud.gateway.server.webflux.routes[1].id", () -> "onion-mock");
        registry.add("spring.cloud.gateway.server.webflux.routes[1].uri",
                () -> "http://127.0.0.1:" + JSON_UPSTREAM.getAddress().getPort());
        registry.add("spring.cloud.gateway.server.webflux.routes[1].predicates[0]", () -> "Path=/onion/mock/**");

        registry.add("spring.cloud.gateway.server.webflux.routes[2].id", () -> "onion-stack");
        registry.add("spring.cloud.gateway.server.webflux.routes[2].uri",
                () -> "http://127.0.0.1:" + JSON_UPSTREAM.getAddress().getPort());
        registry.add("spring.cloud.gateway.server.webflux.routes[2].predicates[0]", () -> "Path=/onion/stack/**");

        registry.add("spring.cloud.gateway.server.webflux.routes[3].id", () -> "onion-retry");
        registry.add("spring.cloud.gateway.server.webflux.routes[3].uri",
                () -> "http://127.0.0.1:" + RETRY_UPSTREAM.getAddress().getPort());
        registry.add("spring.cloud.gateway.server.webflux.routes[3].predicates[0]", () -> "Path=/onion/retry/**");
        // 路由级 response-timeout：前两次上游命中拖 1s → 300ms 被掐 → 504 形态转发错误
        registry.add("spring.cloud.gateway.server.webflux.routes[3].metadata.response-timeout", () -> 300);

        // S23-B3：cache / logging 实播路由（同一 JSON 上游）
        registry.add("spring.cloud.gateway.server.webflux.routes[4].id", () -> "onion-cache");
        registry.add("spring.cloud.gateway.server.webflux.routes[4].uri",
                () -> "http://127.0.0.1:" + JSON_UPSTREAM.getAddress().getPort());
        registry.add("spring.cloud.gateway.server.webflux.routes[4].predicates[0]", () -> "Path=/onion/cache/**");

        registry.add("spring.cloud.gateway.server.webflux.routes[5].id", () -> "onion-log");
        registry.add("spring.cloud.gateway.server.webflux.routes[5].uri",
                () -> "http://127.0.0.1:" + JSON_UPSTREAM.getAddress().getPort());
        registry.add("spring.cloud.gateway.server.webflux.routes[5].predicates[0]", () -> "Path=/onion/log/**");
    }

    @LocalServerPort
    private int serverPort;

    @Autowired
    private PluginMapper pluginMapper;

    @Autowired
    private fun.commons.gateway4j.common.mapper.RoutePluginBindingMapper bindingMapper;

    @Autowired
    private ConfigService configService;

    @Autowired
    private io.micrometer.core.instrument.MeterRegistry meterRegistry;

    private WebTestClient client;

    @BeforeEach
    void reset() {
        client = WebTestClient.bindToServer()
                .baseUrl("http://127.0.0.1:" + serverPort)
                .responseTimeout(Duration.ofSeconds(20))
                .build();
        // 本票只插本类专属测试库：每用例重插全局插件行（先清旧行；恒真条件绕开
        // BlockAttackInnerInterceptor 的全表删除拦截，@TableLogic 逻辑删）
        pluginMapper.delete(new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<Plugin>()
                .isNotNull(Plugin::getId));
        configService.loadAllConfig();
    }

    /** 插一行 GLOBAL ENABLED 插件行 + 它的共享段位置并重载配置（S23-B4a 起无 plugin_phase 列）。 */
    private void seedGlobalPlugin(String pluginId, int sortOrder, String configJson) {
        // S24 位置模型：GLOBAL 行只在有共享段位置（route_id IS NULL 的绑定）时执行——
        // binding sort 沿用行 sort、binding_config '{}'（V1.9.0 迁移 ① 的测试内等价种子；
        // reset 只删插件行，旧位置指向已删行 → 定义行不存在不进链，无残留影响）
        Plugin row = Plugin.builder()
                .pluginId(pluginId).pluginName(pluginId).pluginType("BUILTIN")
                .scope("GLOBAL").status("ENABLED")
                .sortOrder(sortOrder).config(configJson).configVersion(1L).build();
        pluginMapper.insert(row);
        bindingMapper.insert(fun.commons.gateway4j.common.model.RoutePluginBinding.builder()
                .routeId(null).pluginId(row.getId())
                .sortOrder(sortOrder).bindingConfig("{}").build());
        configService.loadAllConfig();
    }

    // ==================== 用例 ① modify-response（真转发链上头/体都生效） ====================

    /**
     * addHeaders + removeHeaders + addBodyKeys：真响应头被增删、响应体多出键、上游 body
     * 不被破坏、Content-Length 正确。旧模型下 addBodyKeys 不生效（F3）。
     */
    @Test
    void modifyResponseRewritesHeadersBodyAndContentLengthOnRealForward() {
        seedGlobalPlugin("modify-response", 5,
                "{\"addHeaders\":{\"X-Gw-Added\":\"1\"},"
                        + "\"removeHeaders\":[\"X-Drop-Me\"],"
                        + "\"addBodyKeys\":{\"gw-added\":\"yes\"}}");

        org.springframework.test.web.reactive.server.EntityExchangeResult<byte[]> result =
                client.get().uri("/onion/mod/ping").exchange()
                        .expectStatus().isOk()
                        .expectHeader().valueEquals("X-Gw-Added", "1")
                        .expectHeader().doesNotExist("X-Drop-Me")
                        .expectBody().returnResult();

        byte[] raw = result.getResponseBody();
        assertThat(raw).isNotNull();
        String body = new String(raw, StandardCharsets.UTF_8);
        assertThat(body).contains("\"gw-added\":\"yes\"").contains("\"upstream\":\"ok\"")
                .contains("\"hit\":");
        assertThat(Integer.parseInt(result.getResponseHeaders().getFirst("Content-Length")))
                .as("Content-Length 必须与实际 body 字节数一致（装饰器重设）")
                .isEqualTo(raw.length);
    }

    // ==================== 用例 ② retry（重试算子包住转发本身） ====================

    /**
     * retry（retryCount=2、FIXED、retryStatusCodes=[504]）+ 上游前 2 次命中被路由
     * response-timeout=300ms 掐断 → 第 3 次即时应答 → 最终 200 且上游被打了 3 次。
     * <p>选 504 形态的转发错误（Reactor 超时 → ResponseStatusException，消息含 "504"，
     * {@code RetryStatusCodes} 按异常消息匹配）：拒连（ConnectException）也可重试但
     * 端口无人监听无法在测试里脚本化（先拒连后上线的端口会被 OS 复用，实测竞态），
     * 500 响应对转发 Mono 是正常完成、结构上不触发重试。旧模型下重试算子只包 PRE 链
     * 余部、对上游故障结构上不可达（F4）：第一次超时即以 504 告终、上游恒只被打 1 次。</p>
     */
    @Test
    void retryReplaysFailedForwardsAndFinallySucceeds() {
        seedGlobalPlugin("retry", 5,
                "{\"retryCount\":2,\"strategy\":\"FIXED\",\"waitDurationMs\":200,"
                        + "\"retryStatusCodes\":[504]}");

        int hitsBefore = RETRY_HITS.get();
        long start = System.currentTimeMillis();
        org.springframework.test.web.reactive.server.EntityExchangeResult<byte[]> result =
                client.get().uri("/onion/retry/ping").exchange()
                        .expectStatus().isOk()
                        .expectBody().returnResult();
        long elapsed = System.currentTimeMillis() - start;
        byte[] raw = result.getResponseBody();

        assertThat(raw).as("失败路径响应诊断（headers=%s，RETRY_HITS=%s，elapsed=%sms）",
                result.getResponseHeaders(), RETRY_HITS.get() - hitsBefore, elapsed).isNotNull();
        String body = new String(raw, StandardCharsets.UTF_8);
        assertThat(body).contains("retry-ok").contains("\"hit\":3");
        // 上游被打了恰好 3 次（前 2 次被 response-timeout 掐断、第 3 次成功）
        assertThat(RETRY_HITS.get() - hitsBefore)
                .as("三次尝试必须真实发生（旧模型恒 1 次）").isEqualTo(3);
        // 两次超时（300ms）+ 两次退避（200ms）：整条请求必须真的重试过
        assertThat(elapsed).as("重试节奏").isGreaterThanOrEqualTo(1000L);
    }

    // ==================== 用例 ③ mock 短路也进指标 ====================

    /**
     * mock（短路）+ metrics（S23-B3 单实例）：短路请求也进
     * {@code gateway4j_requests_total} 与 {@code gateway4j.request.latency}
     * （洋葱后置段照常执行）。旧模型下 mock 短路（PRE 链终点）后整条 POST 链不跑
     * → latency 不记（实播基线）。
     */
    /** 轮询等 meter 出现（mock 在链中段就 commit 响应，客户端可能先于后置段记量拿到响应）。 */
    private io.micrometer.core.instrument.Timer awaitLatencyTimer(String path) throws InterruptedException {
        for (int i = 0; i < 40; i++) {
            io.micrometer.core.instrument.Timer timer = meterRegistry.find("gateway4j.request.latency")
                    .tag("path", path).timer();
            if (timer != null) {
                return timer;
            }
            Thread.sleep(50);
        }
        return null;
    }

    @Test
    void mockShortCircuitStillFeedsRequestsTotalAndLatencyTimer() throws InterruptedException {
        // 观测类插件必须排在短路插件外层（洋葱：外层后置段才能看到短路的完成信号）——
        // metrics sort 0 最外、mock 1 最内（S23-B3 合并后 metrics 单实例单行）
        seedGlobalPlugin("metrics", 0, "{}");
        seedGlobalPlugin("mock", 1,
                "{\"statusCode\":200,\"contentType\":\"application/json\","
                        + "\"responseContent\":\"{\\\"mock\\\":true}\"}");

        int hitsBefore = JSON_HITS.get();
        client.get().uri("/onion/mock/ping").exchange()
                .expectStatus().isOk()
                .expectBody().json("{\"mock\":true}");

        // 上游必须没被碰（短路 = 不转发）
        assertThat(JSON_HITS.get()).isEqualTo(hitsBefore);

        assertThat(meterRegistry.get("gateway4j.requests.total")
                .tag("path", "/onion/mock/ping").counter().count())
                .as("短路请求必须进 requests_total（metrics 前置段在 mock 外层照常执行）")
                .isEqualTo(1.0);
        io.micrometer.core.instrument.Timer latency = awaitLatencyTimer("/onion/mock/ping");
        assertThat(latency).as("短路请求必须进 request.latency（metrics 洋葱后置段照常执行——"
                        + "旧模型整条 POST 链不跑，此计时器恒缺失）")
                .isNotNull();
        assertThat(latency.count()).isEqualTo(1L);
    }

    // ==================== 用例 ④ 两个响应改写插件叠加 ====================

    /**
     * modify-response（addBodyKeys）+ cryptor-response（encryptFields）都生效：
     * cryptor 在链上更靠外（先注册工厂）、modify-response 靠内（后注册）→ 写回链序 =
     * modify-response 先加键、cryptor 后加密刚加的键（叠加不是覆盖）。
     */
    @Test
    void twoResponseRewritePluginsStackTheirDecorators() {
        seedGlobalPlugin("cryptor-response", 6,
                "{\"secretKey\":\"1234567890123456\",\"encryptFields\":[\"$.secret\"]}");
        seedGlobalPlugin("modify-response", 7,
                "{\"addBodyKeys\":{\"secret\":\"hello\"}}");

        byte[] raw = client.get().uri("/onion/stack/ping").exchange()
                .expectStatus().isOk()
                .expectBody().returnResult().getResponseBody();

        assertThat(raw).isNotNull();
        String body = new String(raw, StandardCharsets.UTF_8);
        assertThat(body).as("两个插件都要生效：modify 加的键在、cryptor 加了密（明文不在）")
                .contains("secret")
                .doesNotContain("hello")
                .contains("upstream");
    }

    // ==================== 用例 ⑤（S23-B3）cache 两连击 + 凭据隔离 + POST 不缓存 ====================

    /**
     * cache 安全护栏实播（S23-B3 合并后缓存才真正会写入条目）：同一 GET 两连击上游只
     * 命中 1 次、第二次响应体一致（旧引擎实播基线：缓存从未写入，两连击体不同）；
     * 带不同 {@code Authorization} 的两次各 miss（key 凭据隔离）；POST 不缓存。
     */
    @Test
    void cacheServesSecondGetFromCacheIsolatesCredentialsAndSkipsPost() {
        seedGlobalPlugin("cache", 1, "{\"ttlSeconds\":300}");

        // ① 匿名两连击：第一次 miss（上游 +1），第二次命中缓存（上游不再 +1、体一致）
        int hitsBefore = JSON_HITS.get();
        byte[] firstBody = client.get().uri("/onion/cache/anon").exchange()
                .expectStatus().isOk()
                .expectBody().returnResult().getResponseBody();
        assertThat(JSON_HITS.get()).as("第一击必须打到上游").isEqualTo(hitsBefore + 1);

        byte[] secondBody = client.get().uri("/onion/cache/anon").exchange()
                .expectStatus().isOk()
                .expectBody().returnResult().getResponseBody();
        assertThat(JSON_HITS.get()).as("第二击必须命中缓存（上游命中数不变）").isEqualTo(hitsBefore + 1);
        assertThat(new String(secondBody, StandardCharsets.UTF_8))
                .as("两连击响应体必须一致（旧引擎实播：体不同——缓存从未写入）")
                .isEqualTo(new String(firstBody, StandardCharsets.UTF_8));

        // ② 凭据隔离：不同 Authorization 各自 miss
        byte[] authA = client.get().uri("/onion/cache/authz")
                .header("Authorization", "Bearer token-a")
                .exchange().expectStatus().isOk().expectBody().returnResult().getResponseBody();
        assertThat(JSON_HITS.get()).as("带凭据 A 的第一击 miss").isEqualTo(hitsBefore + 2);

        client.get().uri("/onion/cache/authz")
                .header("Authorization", "Bearer token-a")
                .exchange().expectStatus().isOk();
        assertThat(JSON_HITS.get()).as("同凭据第二击命中缓存").isEqualTo(hitsBefore + 2);

        byte[] authB = client.get().uri("/onion/cache/authz")
                .header("Authorization", "Bearer token-b")
                .exchange().expectStatus().isOk().expectBody().returnResult().getResponseBody();
        assertThat(JSON_HITS.get()).as("带凭据 B 必须各自 miss（凭据隔离）").isEqualTo(hitsBefore + 3);
        assertThat(new String(authB, StandardCharsets.UTF_8))
                .as("凭据 B 看到的是自己那次上游响应（体不同 = 未共享缓存）")
                .isNotEqualTo(new String(authA, StandardCharsets.UTF_8));

        // ③ POST 不缓存：两次 POST 都打到上游
        client.post().uri("/onion/cache/anon").exchange().expectStatus().isOk();
        assertThat(JSON_HITS.get()).as("POST 第一击打到上游").isEqualTo(hitsBefore + 4);
        client.post().uri("/onion/cache/anon").exchange().expectStatus().isOk();
        assertThat(JSON_HITS.get()).as("POST 不缓存（第二击照样打到上游）").isEqualTo(hitsBefore + 5);
    }

    // ==================== 用例 ⑥（S23-B3）logging 请求体不丢 ====================

    /**
     * logging 实播（S23-B3 合并 + 请求体修复）：{@code logRequestBody=true} 时带体的
     * POST 请求体<b>原样到达上游</b>（旧引擎实播基线：前置段把体读掉后仍委派原
     * exchange——上游收到的体是空的）。
     */
    @Test
    void loggingWithRequestBodyCaptureStillForwardsTheBodyIntact() {
        seedGlobalPlugin("logging", 1, "{\"logRequestBody\":true}");

        String sentBody = "{\"user\":\"u\",\"password\":\"s3cret\"}";
        client.post().uri("/onion/log/echo")
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .bodyValue(sentBody)
                .exchange()
                .expectStatus().isOk();

        assertThat(LAST_JSON_REQUEST_BODY.get())
                .as("请求体必须原样到达上游（旧引擎实播：前置段读掉体后体丢失）")
                .isEqualTo(sentBody);
    }
}
