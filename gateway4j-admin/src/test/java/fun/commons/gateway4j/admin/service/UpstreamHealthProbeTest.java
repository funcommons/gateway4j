package fun.commons.gateway4j.admin.service;

import com.sun.net.httpserver.HttpServer;
import fun.commons.framework4j.redis.manager.MultiRedisManager;
import fun.commons.gateway4j.common.model.Route;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * P2-6 上游主动探测单测：JDK 内置 HttpServer 起本地真端口验证 HEAD/GET 兜底
 * 与可达口径；Redis 侧全 mock，验证 HASH 写入契约（field=route_id + TTL）。
 */
@ExtendWith(MockitoExtension.class)
class UpstreamHealthProbeTest {

    @Mock private RouteService routeService;
    @Mock private ObjectProvider<MultiRedisManager> redisManagerProvider;
    @Mock private MultiRedisManager multiRedisManager;
    @Mock private StringRedisTemplate stringRedisTemplate;
    @Mock private HashOperations<String, Object, Object> hashOperations;

    private UpstreamHealthProbe probe;
    private HttpServer server;
    private volatile int headStatus = 200;
    private volatile int getStatus = 200;
    /** HEAD 请求直接断连（不发响应）——模拟"服务不支持 HEAD/半死"，逼出 GET 兜底。 */
    private volatile boolean headAbort = false;
    /** 请求计数（S13-B5：断言「HEAD 200 不发 GET」「HEAD 405 兜底发了 GET」用）。 */
    private volatile int headCount = 0;
    private volatile int getCount = 0;

    @BeforeEach
    void setUp() throws Exception {
        probe = new UpstreamHealthProbe(routeService, redisManagerProvider);
        lenient().when(redisManagerProvider.getIfAvailable()).thenReturn(multiRedisManager);
        lenient().when(multiRedisManager.getStringRedisTemplate("default")).thenReturn(stringRedisTemplate);
        lenient().when(stringRedisTemplate.opsForHash()).thenReturn(hashOperations);

        server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/", exchange -> {
            if ("HEAD".equals(exchange.getRequestMethod())) {
                headCount++;
                if (headAbort) {
                    exchange.close();
                    return;
                }
                exchange.sendResponseHeaders(headStatus, -1);
                exchange.close();
                return;
            }
            getCount++;
            byte[] body = String.valueOf(getStatus).getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(getStatus, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });
        server.start();
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    private String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/health";
    }

    private Route route(Long id, String upstreamUrl) {
        return Route.builder().id(id).routeName("r" + id).routeType("BACKEND")
                .path("/p" + id).upstreamUrl(upstreamUrl).build();
    }

    /** 取写入 HASH 的 value JSON（field=route_id）。 */
    private String capturedValue(String field) {
        ArgumentCaptor<String> captor = ArgumentCaptor.forClass(String.class);
        verify(hashOperations, atLeastOnce())
                .put(eq(UpstreamHealthProbe.HEALTH_KEY), eq(field), captor.capture());
        return captor.getValue();
    }

    @Test
    void headSuccessWritesReachableTrueWithLatencyAndTs() {
        probe.probeOne(stringRedisTemplate, route(1L, url()));

        String json = capturedValue("1");
        assertTrue(json.contains("\"reachable\":true"));
        assertTrue(json.contains("\"latency_ms\":"));
        assertTrue(json.contains("\"checked_at\":"));
        verify(stringRedisTemplate).expire(eq(UpstreamHealthProbe.HEALTH_KEY), any());
    }

    @Test
    void head4xxIsReachableBut5xxIsNot() {
        headStatus = 404;
        probe.probeOne(stringRedisTemplate, route(1L, url()));
        assertTrue(capturedValue("1").contains("\"reachable\":true"),
                "HEAD 404 → GET 兜底 200 → 可达");

        headStatus = 503;
        getStatus = 500;
        probe.probeOne(stringRedisTemplate, route(2L, url()));
        assertTrue(capturedValue("2").contains("\"reachable\":false"),
                "HEAD 5xx → GET 兜底也 5xx → 不可达");
    }

    // ------------------------------------------------------------------
    // S13-B5：HEAD 非 2xx/3xx 一律 GET 兜底，以 GET 结果为准（实测上游 GET 200 被
    // HEAD 5xx 误标红）；HEAD 2xx/3xx 仍直接判可达、不发 GET。
    // ------------------------------------------------------------------

    @Test
    void head405FallsBackToGet200AndIsReachable() {
        headStatus = 405;
        getStatus = 200;
        probe.probeOne(stringRedisTemplate, route(11L, url()));

        assertTrue(capturedValue("11").contains("\"reachable\":true"),
                "HEAD 405（不支持 HEAD）→ GET 200 → 可达");
        assertEquals(1, getCount, "应恰好兜底一次 GET");
    }

    @Test
    void head500WithGet500StaysUnreachable() {
        headStatus = 500;
        getStatus = 500;
        probe.probeOne(stringRedisTemplate, route(12L, url()));

        assertTrue(capturedValue("12").contains("\"reachable\":false"),
                "HEAD 500 → GET 500 → 不可达");
    }

    @Test
    void head2xxSkipsGetFallback() {
        headStatus = 200;
        probe.probeOne(stringRedisTemplate, route(13L, url()));

        assertTrue(capturedValue("13").contains("\"reachable\":true"),
                "HEAD 2xx → 直接判可达");
        assertEquals(0, getCount, "HEAD 已可达，不得发 GET");
    }

    @Test
    void headAbortedFallsBackToGet() {
        headAbort = true;
        getStatus = 200;
        probe.probeOne(stringRedisTemplate, route(3L, url()));
        assertTrue(capturedValue("3").contains("\"reachable\":true"),
                "HEAD 断连 → GET 兜底 200 → 可达");
    }

    @Test
    void connectionRefusedWritesUnreachable() {
        server.stop(0);
        probe.probeOne(stringRedisTemplate, route(4L, url()));
        String json = capturedValue("4");
        assertTrue(json.contains("\"reachable\":false"));
    }

    @Test
    void blankUpstreamSkipped() {
        assertDoesNotThrow(() -> probe.probeOne(stringRedisTemplate, route(5L, " ")));
        verify(hashOperations, never()).put(anyString(), any(), any());
    }

    @Test
    void scheduledProbeIteratesPublishedBackendRoutesAndSwallowsError() {
        when(routeService.listRoutes("BACKEND", "PUBLISHED", null))
                .thenReturn(List.of(route(1L, url())));
        assertDoesNotThrow(probe::probeAll);
        verify(hashOperations).put(eq(UpstreamHealthProbe.HEALTH_KEY), eq("1"), anyString());
    }

    @Test
    void scheduledProbeSwallowsRouteListingFailure() {
        when(routeService.listRoutes("BACKEND", "PUBLISHED", null))
                .thenThrow(new RuntimeException("db down"));
        assertDoesNotThrow(probe::probeAll);
        verify(hashOperations, never()).put(anyString(), any(), any());
    }

    @Test
    void readAllParsesJsonAndSkipsBadRows() {
        when(hashOperations.entries(UpstreamHealthProbe.HEALTH_KEY)).thenReturn(Map.of(
                "1", "{\"reachable\":true,\"latency_ms\":9,\"checked_at\":123}",
                "2", "not-json"));
        Map<String, Map<String, Object>> all = probe.readAll();
        assertEquals(1, all.size());
        assertEquals(true, all.get("1").get("reachable"));
    }

    @Test
    void readAllDegradesSilentlyOnRedisFailure() {
        when(hashOperations.entries(UpstreamHealthProbe.HEALTH_KEY))
                .thenThrow(new RedisConnectionFailureException("down"));
        assertTrue(probe.readAll().isEmpty());
    }

    @Test
    void readAllEmptyWhenRedisManagerAbsent() {
        when(redisManagerProvider.getIfAvailable()).thenReturn(null);
        assertTrue(probe.readAll().isEmpty());
    }

    // ------------------------------------------------------------------
    // S15-B3：probe(String url) 单 URL 同步探测——按需探测端点与定时探测共用
    // 同一段 HEAD→GET 兜底逻辑；只探测、绝不写 Redis（快照仍由 probeOne 独占）。
    // ------------------------------------------------------------------

    @Test
    void probeHead200ReturnsReachableHeadResultAndSkipsRedis() {
        UpstreamHealthProbe.ProbeResult r = probe.probe(url());

        assertTrue(r.reachable(), "HEAD 200 → 可达");
        assertEquals("HEAD", r.method(), "HEAD 一锤定音，method=HEAD");
        assertEquals(200, r.statusCode());
        assertNull(r.error(), "可达时 error 为 null");
        assertTrue(r.latencyMs() > 0, "latency_ms 必须 > 0，实际: " + r.latencyMs());
        assertTrue(r.checkedAt() > 0, "checked_at 必须 > 0");
        verify(hashOperations, never()).put(anyString(), any(), any());
    }

    @Test
    void probeHead405FallsBackToGet200AndReportsGetMethod() {
        headStatus = 405;
        getStatus = 200;

        UpstreamHealthProbe.ProbeResult r = probe.probe(url());

        assertTrue(r.reachable(), "HEAD 405 → GET 200 → 可达");
        assertEquals("GET", r.method(), "结果由兜底 GET 决定 → method=GET");
        assertEquals(200, r.statusCode());
        assertNull(r.error());
        assertEquals(1, getCount, "应恰好兜底一次 GET");
    }

    @Test
    void probeConnectionRefusedReportsUnreachableWithError() {
        server.stop(0);

        UpstreamHealthProbe.ProbeResult r = probe.probe(url());

        assertFalse(r.reachable(), "连接拒绝 → 不可达");
        assertNull(r.statusCode(), "没有应答 → status_code 为 null");
        assertEquals("GET", r.method(), "HEAD 抛异常后由 GET 兜底决定 → method=GET");
        assertTrue(r.error() != null && r.error().contains("Connection refused"),
                "error 应含 Connection refused，实际: " + r.error());
        assertTrue(r.latencyMs() > 0);
    }

    @Test
    void probeHeadAbortedThenGet200IsReachable() {
        headAbort = true;
        getStatus = 200;

        UpstreamHealthProbe.ProbeResult r = probe.probe(url());

        assertTrue(r.reachable(), "HEAD 断连 → GET 200 → 可达");
        assertEquals("GET", r.method());
        assertEquals(200, r.statusCode());
    }

    @Test
    void probeGet5xxStaysUnreachableWithStatusCarried() {
        headStatus = 503;
        getStatus = 500;

        UpstreamHealthProbe.ProbeResult r = probe.probe(url());

        assertFalse(r.reachable(), "HEAD 5xx → GET 5xx → 不可达");
        assertEquals("GET", r.method());
        assertEquals(500, r.statusCode(), "不可达但拿到了应答 → status_code=500");
        assertTrue(r.error() != null && !r.error().isBlank(), "不可达应带 error 说明");
    }

    /** accept 后不响应的 stub：连接建得上但一直不回包（HEAD 5s + GET 兜底再 5s，共约 10s）。 */
    @Test
    void probeAgainstSilentStubReportsTimeout() throws Exception {
        List<java.net.Socket> held = new java.util.concurrent.CopyOnWriteArrayList<>();
        try (ServerSocket silent = new ServerSocket(0)) {
            Thread acceptor = new Thread(() -> {
                while (!silent.isClosed()) {
                    try {
                        held.add(silent.accept());
                    } catch (Exception e) {
                        return;
                    }
                }
            });
            acceptor.setDaemon(true);
            acceptor.start();

            UpstreamHealthProbe.ProbeResult r = probe.probe(
                    "http://127.0.0.1:" + silent.getLocalPort() + "/health");

            assertFalse(r.reachable(), "accept 后不响应 → 超时 → 不可达");
            assertTrue(r.error() != null && r.error().contains("timed out"),
                    "error 应含 timed out，实际: " + r.error());
            assertTrue(r.latencyMs() > 0);
        } finally {
            for (java.net.Socket socket : held) {
                try {
                    socket.close();
                } catch (Exception ignored) {
                    // stub 收尾，不干扰断言
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // S18-B2：出站地址守卫——link-local/元数据地址在发起任何网络请求前阻断
    // ------------------------------------------------------------------

    /** 计数 stub 证明「不发请求」：send 一次都不得发生（S18-B2 两个用例各自持有自己的 stub）。 */
    @Test
    void probeMetadataAddressIsBlockedByPolicyWithoutAnyRequest() throws Exception {
        java.net.http.HttpClient client = org.mockito.Mockito.mock(java.net.http.HttpClient.class);
        UpstreamHealthProbe guarded = new UpstreamHealthProbe(routeService, redisManagerProvider, client);

        UpstreamHealthProbe.ProbeResult r =
                guarded.probe("http://169.254.169.254/latest/meta-data/");

        assertFalse(r.reachable(), "元数据地址必须判不可达");
        assertTrue(r.error() != null && r.error().contains("安全策略"),
                "error 应含「安全策略」，实际: " + r.error());
        verify(client, never()).send(any(java.net.http.HttpRequest.class), any());
        verify(hashOperations, never()).put(anyString(), any(), any());
    }

    @Test
    void scheduledProbeOfMetadataUpstreamWritesUnreachableWithoutAnyRequest() throws Exception {
        java.net.http.HttpClient client = org.mockito.Mockito.mock(java.net.http.HttpClient.class);
        UpstreamHealthProbe guarded = new UpstreamHealthProbe(routeService, redisManagerProvider, client);
        when(routeService.listRoutes("BACKEND", "PUBLISHED", null))
                .thenReturn(List.of(route(21L, "http://169.254.169.254/latest/meta-data/")));

        guarded.probeAll();

        String json = capturedValue("21");
        assertTrue(json.contains("\"reachable\":false"), "定时探测命中黑名单 → HASH 写不可达");
        verify(client, never()).send(any(java.net.http.HttpRequest.class), any());
    }
}
