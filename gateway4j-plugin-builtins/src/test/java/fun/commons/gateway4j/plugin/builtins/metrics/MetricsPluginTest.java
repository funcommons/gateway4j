package fun.commons.gateway4j.plugin.builtins.metrics;

import fun.commons.gateway4j.plugin.api.PluginChain;
import fun.commons.gateway4j.plugin.api.PluginConfig;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * S23-B3 单链合并：{@link MetricsPlugin} 单实例（AROUND）一段洋葱——前置段计
 * {@code requests.total}（委派<b>前</b>递增）并自己记开始时间，洋葱后置段在成功与
 * 失败两条路径都记录 {@code request.latency} / {@code requests.errors}。指标名、
 * 标签口径、转发失败标记读法与合并前一致；S23-B2 旧断言（metrics/metrics-post
 * 双实例语义、「PRE 实例不记时延」）已随合并有意作废——旧 POST 实例在同一条链里
 * 以前置时机执行，后置观测语义由洋葱后置段承担。
 */
class MetricsPluginTest {

    private MetricsPlugin plugin;
    private SimpleMeterRegistry meterRegistry;

    @BeforeEach
    void setUp() {
        plugin = new MetricsPlugin();
        meterRegistry = new SimpleMeterRegistry();
        plugin.setMeterRegistry(meterRegistry);
    }

    private PluginChain passThroughChain() {
        return exchange -> Mono.empty();
    }

    private void enable() {
        plugin.onConfigChange(new PluginConfig("metrics",
                "{\"enabled\":true,\"metricsPrefix\":\"gateway4j\"}", 1));
    }

    @Test
    void pluginIdAndMergedPhase() {
        assertEquals("metrics", plugin.pluginId());
        assertEquals("AROUND", plugin.phase(), "S23-B3 单链合并：成对类型 phase 元数据 = AROUND");
    }

    @Test
    void noConfigPassesThrough() {
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/test").build()).build();
        StepVerifier.create(plugin.execute(exchange, passThroughChain())).verifyComplete();
    }

    @Test
    void configDisabledPassesThrough() {
        plugin.onConfigChange(new PluginConfig("metrics", "{\"enabled\":false}", 1));

        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/test").build()).build();
        StepVerifier.create(plugin.execute(exchange, passThroughChain())).verifyComplete();
    }

    @Test
    void nullMeterRegistryPassesThrough() {
        MetricsPlugin noRegistryPlugin = new MetricsPlugin();
        noRegistryPlugin.onConfigChange(new PluginConfig("metrics", "{\"enabled\":true}", 1));

        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/test").build()).build();
        StepVerifier.create(noRegistryPlugin.execute(exchange, passThroughChain())).verifyComplete();
    }

    /** requests.total 在委派<b>前</b>递增（洋葱前置段）。 */
    @Test
    void requestTotalIncrementsBeforeDelegation() {
        enable();

        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/api/users").build()).build();
        AtomicReference<Double> countDuringDelegation = new AtomicReference<>();

        StepVerifier.create(plugin.execute(exchange, ex -> {
            countDuringDelegation.set(meterRegistry.counter("gateway4j.requests.total",
                    "method", "GET", "path", "/api/users").count());
            return Mono.empty();
        })).verifyComplete();

        assertEquals(1.0, countDuringDelegation.get(), 0.001,
                "委派进行中 requests.total 必须已 +1（前置段计数）");
    }

    /** 后置段：成功与失败两条路径都记录 request.latency（同一实例）。 */
    @Test
    void latencyRecordedOnBothSuccessAndFailurePaths() {
        enable();

        MockServerWebExchange success = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/api/ok").build()).build();
        success.getResponse().setStatusCode(org.springframework.http.HttpStatus.OK);
        StepVerifier.create(plugin.execute(success, passThroughChain())).verifyComplete();

        MockServerWebExchange failure = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/api/dead").build()).build();
        StepVerifier.create(plugin.execute(failure, ex -> Mono.error(new RuntimeException("boom"))))
                .expectError(RuntimeException.class)
                .verify();

        Timer successTimer = meterRegistry.find("gateway4j.request.latency")
                .tag("path", "/api/ok").tag("status", "200").timer();
        assertNotNull(successTimer, "成功路径必须记一次 latency");
        assertEquals(1, successTimer.count());

        Timer failureTimer = meterRegistry.find("gateway4j.request.latency")
                .tag("path", "/api/dead").tag("status", "unknown").timer();
        assertNotNull(failureTimer, "失败路径也必须记一次 latency（响应状态未渲染 → unknown 桶）");
        assertEquals(1, failureTimer.count());
    }

    @Test
    void routePathPatternTagWinsOverConcreteRequestPath() {
        enable();

        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/e2e/eng/mx/pinga").build()).build();
        exchange.getAttributes().put(MetricsPlugin.ROUTE_PATH_PATTERN_ATTR, "/e2e/eng/mx/**");

        StepVerifier.create(plugin.execute(exchange, passThroughChain())).verifyComplete();

        assertEquals(1.0, meterRegistry.counter("gateway4j.requests.total",
                "method", "GET", "path", "/e2e/eng/mx/**").count(), 0.001,
                "path tag must be the route pattern (monitor dashboard indexes by configured path)");
        assertEquals(0.0, meterRegistry.counter("gateway4j.requests.total",
                "method", "GET", "path", "/e2e/eng/mx/pinga").count(), 0.001);
    }

    @Test
    void blankPatternFallsBackToNormalizedRequestPath() {
        enable();

        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/api/users/42").build()).build();
        exchange.getAttributes().put(MetricsPlugin.ROUTE_PATH_PATTERN_ATTR, "  ");

        StepVerifier.create(plugin.execute(exchange, passThroughChain())).verifyComplete();

        assertEquals(1.0, meterRegistry.counter("gateway4j.requests.total",
                "method", "GET", "path", "/api/users/{id}").count(), 0.001);
    }

    /** 转发失败标记 → status 标签 = 引擎映射的 502（沿用既有口径）。 */
    @Test
    void forwardFailureMarksErrorCounterAndTimerWith502() {
        enable();

        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/e2e/dead/order/1").build()).build();
        exchange.getAttributes().put(MetricsPlugin.ROUTE_PATH_PATTERN_ATTR, "/e2e/dead/**");
        exchange.getAttributes().put(MetricsPlugin.FORWARD_ERROR_ATTR, "AnnotatedConnectException");

        StepVerifier.create(plugin.execute(exchange, passThroughChain())).verifyComplete();

        assertEquals(1.0, meterRegistry.counter("gateway4j.requests.errors",
                "method", "GET", "path", "/e2e/dead/**", "status", "502").count(), 0.001,
                "forward failure marker must count as a request error");
        Timer timer = meterRegistry.find("gateway4j.request.latency")
                .tag("path", "/e2e/dead/**").tag("status", "502").timer();
        assertNotNull(timer, "转发失败也必须记一次计时器");
        assertEquals(1, timer.count());
    }

    /** 读超时（引擎分类 504）→ 计时器 status 标签 = 504。 */
    @Test
    void forwardTimeoutMarksStatus504() {
        enable();

        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/e2e/slow/order/1").build()).build();
        exchange.getAttributes().put(MetricsPlugin.ROUTE_PATH_PATTERN_ATTR, "/e2e/slow/**");
        exchange.getAttributes().put(MetricsPlugin.FORWARD_ERROR_ATTR, "ReadTimeoutException");
        exchange.getAttributes().put("gw4j:forwardStatus", 504);

        StepVerifier.create(plugin.execute(exchange, passThroughChain())).verifyComplete();

        Timer timer = meterRegistry.find("gateway4j.request.latency")
                .tag("path", "/e2e/slow/**").tag("status", "504").timer();
        assertNotNull(timer);
        assertEquals(1, timer.count(), "计时器 status 标签必须是引擎映射的 504");
        assertEquals(1.0, meterRegistry.counter("gateway4j.requests.errors",
                "method", "GET", "path", "/e2e/slow/**", "status", "504").count(), 0.001);
    }

    /** 缺 FORWARD_STATUS_ATTR（旧引擎）时兜底 502（沿用既有口径）。 */
    @Test
    void forwardFailureWithoutStatusAttrFallsBackTo502() {
        enable();

        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/api/broken").build()).build();
        exchange.getAttributes().put(MetricsPlugin.FORWARD_ERROR_ATTR, "AnnotatedConnectException");

        StepVerifier.create(plugin.execute(exchange, passThroughChain())).verifyComplete();

        Timer timer = meterRegistry.find("gateway4j.request.latency")
                .tag("path", "/api/broken").tag("status", "502").timer();
        assertNotNull(timer, "缺 FORWARD_STATUS_ATTR 必须兜底 502（不得落 unknown/200 桶）");
        assertEquals(1, timer.count());
    }

    /** 5xx 响应计入错误计数器（转发正常完成路径）。 */
    @Test
    void response5xxCountsAsError() {
        enable();

        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/api/broken").build()).build();
        exchange.getResponse().setStatusCode(org.springframework.http.HttpStatus.BAD_GATEWAY);
        StepVerifier.create(plugin.execute(exchange, passThroughChain())).verifyComplete();

        assertEquals(1.0, meterRegistry.counter("gateway4j.requests.errors",
                "method", "GET", "path", "/api/broken", "status", "502").count(), 0.001);
    }

    /** 成功请求不得计入错误计数器（既有口径）。 */
    @Test
    void successPathDoesNotCountErrors() {
        enable();

        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.post("/api/orders").build()).build();
        exchange.getResponse().setStatusCode(org.springframework.http.HttpStatus.OK);
        StepVerifier.create(plugin.execute(exchange, passThroughChain())).verifyComplete();

        assertEquals(1, meterRegistry.find("gateway4j.request.latency")
                .tag("path", "/api/orders").tag("status", "200").timers().size());
        assertEquals(0.0, meterRegistry.counter("gateway4j.requests.errors").count(), 0.001,
                "成功请求不得计入错误计数器");
    }
}
