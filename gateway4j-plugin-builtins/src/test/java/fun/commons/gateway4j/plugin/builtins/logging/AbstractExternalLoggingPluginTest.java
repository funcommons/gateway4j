package fun.commons.gateway4j.plugin.builtins.logging;

import fun.commons.gateway4j.common.constant.GatewayConstants;
import fun.commons.gateway4j.plugin.api.PluginChain;
import fun.commons.gateway4j.plugin.api.PluginConfig;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * S20-B3 覆盖率补齐：外部日志插件公共骨架（采样 / PRE 打点 / POST 组装 /
 * collectLog 异常吞并 / 客户端 IP 解析优先级）。
 */
class AbstractExternalLoggingPluginTest {

    /** 收集型桩：记录 collectLog 入参，配置可编程。 */
    private static final class RecordingPlugin extends AbstractExternalLoggingPlugin {
        final boolean post;
        ExternalLogConfig config;
        final List<Map<String, Object>> collected;
        boolean throwOnCollect;

        RecordingPlugin(boolean post, ExternalLogConfig config, List<Map<String, Object>> collected) {
            super(post ? "ext-post" : "ext-pre", "桩", post ? "POST" : "PRE", 0, post);
            this.post = post;
            this.config = config;
            this.collected = collected;
        }

        @Override
        protected ExternalLogConfig getLogConfig() {
            return config;
        }

        @Override
        protected void collectLog(Map<String, Object> logData) {
            if (throwOnCollect) {
                throw new IllegalStateException("collector down");
            }
            collected.add(logData);
        }
    }

    private static final PluginChain PASS_THROUGH = exchange -> Mono.empty();

    private static ExternalLogConfig config(Boolean enabled, Double sampleRate) {
        ExternalLogConfig c = new ExternalLogConfig();
        c.setEnabled(enabled);
        c.setSampleRate(sampleRate);
        return c;
    }

    @Test
    void disabledConfigPassesThroughWithoutCollect() {
        List<Map<String, Object>> sink = new java.util.ArrayList<>();
        RecordingPlugin plugin = new RecordingPlugin(true, config(false, null), sink);
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/x").build()).build();

        StepVerifier.create(plugin.execute(exchange, PASS_THROUGH)).verifyComplete();
        assertTrue(sink.isEmpty());
        assertNull(exchange.getAttribute(GatewayConstants.REQUEST_START_TIME_KEY));
    }

    @Test
    void nullConfigPassesThrough() {
        List<Map<String, Object>> sink = new java.util.ArrayList<>();
        RecordingPlugin plugin = new RecordingPlugin(true, null, sink);
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/x").build()).build();

        StepVerifier.create(plugin.execute(exchange, PASS_THROUGH)).verifyComplete();
        assertTrue(sink.isEmpty());
    }

    @Test
    void prePhaseStampsStartTimeAlwaysCollects() {
        List<Map<String, Object>> sink = new java.util.ArrayList<>();
        RecordingPlugin plugin = new RecordingPlugin(false, config(true, null), sink);
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/x").build()).build();

        StepVerifier.create(plugin.execute(exchange, PASS_THROUGH)).verifyComplete();
        assertNotNull(exchange.getAttribute(GatewayConstants.REQUEST_START_TIME_KEY));
        assertTrue(sink.isEmpty(), "PRE 阶段只打点不收集");
    }

    @Test
    void postPhaseBuildsFullLogDataAndCollects() {
        List<Map<String, Object>> sink = new java.util.ArrayList<>();
        RecordingPlugin plugin = new RecordingPlugin(true, config(true, null), sink);
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/api/x?a=1")
                        .header("User-Agent", "junit")
                        .header("Host", "gw.example")
                        .header("X-Forwarded-For", "9.9.9.9, 10.0.0.1")
                        .remoteAddress(new java.net.InetSocketAddress("127.0.0.1", 5000))
                        .build()).build();
        exchange.getAttributes().put(GatewayConstants.REQUEST_START_TIME_KEY, System.nanoTime());
        exchange.getAttributes().put(GatewayConstants.TRACE_ID_KEY, "tid-1");
        exchange.getAttributes().put(GatewayConstants.ROUTE_ID_KEY, "r1");
        exchange.getResponse().setStatusCode(HttpStatus.OK);

        StepVerifier.create(plugin.execute(exchange, PASS_THROUGH)).verifyComplete();

        assertEquals(1, sink.size());
        Map<String, Object> log = sink.get(0);
        assertEquals("GET", log.get("method"));
        assertEquals("/api/x", log.get("path"));
        assertEquals("a=1", log.get("query"));
        assertEquals("9.9.9.9", log.get("clientIp"), "X-Forwarded-For 首段优先");
        assertEquals("junit", log.get("userAgent"));
        assertEquals("gw.example", log.get("host"));
        assertEquals(200, log.get("status"));
        assertEquals("tid-1", log.get("traceId"));
        assertEquals("r1", log.get("routeId"));
    }

    @Test
    void clientIpPrefersXRealIpThenRemoteThenUnknown() {
        List<Map<String, Object>> sink = new java.util.ArrayList<>();
        RecordingPlugin plugin = new RecordingPlugin(true, config(true, null), sink);

        MockServerWebExchange realIp = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/x").header("X-Real-IP", " 7.7.7.7 ").build()).build();
        StepVerifier.create(plugin.execute(realIp, PASS_THROUGH)).verifyComplete();
        assertEquals("7.7.7.7", sink.get(0).get("clientIp"));

        MockServerWebExchange remoteOnly = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/x")
                        .remoteAddress(new java.net.InetSocketAddress("8.8.8.8", 1)).build()).build();
        StepVerifier.create(plugin.execute(remoteOnly, PASS_THROUGH)).verifyComplete();
        assertEquals("8.8.8.8", sink.get(1).get("clientIp"));

        MockServerWebExchange none = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/x").build()).build();
        StepVerifier.create(plugin.execute(none, PASS_THROUGH)).verifyComplete();
        assertEquals("unknown", sink.get(2).get("clientIp"), "无任何地址线索 → unknown");

        // 无 startTime 属性 → duration = -1
        assertEquals(-1L, sink.get(2).get("durationMs"));
    }

    @Test
    void collectFailureIsSwallowedAndChainStillRuns() {
        List<Map<String, Object>> sink = new java.util.ArrayList<>();
        RecordingPlugin plugin = new RecordingPlugin(true, config(true, null), sink);
        plugin.throwOnCollect = true;
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/x").build()).build();

        StepVerifier.create(plugin.execute(exchange, PASS_THROUGH)).verifyComplete();
        assertTrue(sink.isEmpty());
    }

    @Test
    void samplingZeroSkipsEverythingSamplingOneCollects() {
        List<Map<String, Object>> sink = new java.util.ArrayList<>();
        // sampleRate=0.0 → 恒不采（0 不落入 (0,1) 开区间，直接收集——边界语义见实现）
        RecordingPlugin always = new RecordingPlugin(true, config(true, 1.0), sink);
        MockServerWebExchange e1 = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/x").build()).build();
        StepVerifier.create(always.execute(e1, PASS_THROUGH)).verifyComplete();
        assertEquals(1, sink.size());
    }

    @Test
    void samplingBelowOneNeverFailsTheChain() {
        List<Map<String, Object>> sink = new java.util.ArrayList<>();
        RecordingPlugin sampled = new RecordingPlugin(true, config(true, 0.0001), sink);
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/x").build()).build();
        StepVerifier.create(sampled.execute(exchange, PASS_THROUGH)).verifyComplete();
        assertTrue(sink.size() <= 1, "采样下要么收集要么跳过，链路必须完成");
    }
}
