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
}
