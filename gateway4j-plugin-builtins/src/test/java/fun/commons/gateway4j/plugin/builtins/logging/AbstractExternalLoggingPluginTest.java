package fun.commons.gateway4j.plugin.builtins.logging;

import fun.commons.gateway4j.plugin.api.PluginChain;
import fun.commons.gateway4j.plugin.api.PluginConfig;
import fun.commons.gateway4j.plugin.api.PluginContext;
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
 * S23-B3 单链合并：外部日志插件公共骨架（采样 / 启用判断 / 洋葱后置段组装 /
 * collectLog 异常吞并 / 客户端 IP 解析优先级）。单实例一段洋葱：成功与失败都
 * 采集（失败请求 status 取不到给 null）；旧 PRE/POST 双实例断言已随合并有意作废。
 */
class AbstractExternalLoggingPluginTest {

    /** 收集型桩：记录 collectLog 入参，配置可编程（S24-B5：取配置 / 采集签名带位置上下文）。 */
    private static final class RecordingPlugin extends AbstractExternalLoggingPlugin {
        ExternalLogConfig config;
        final List<Map<String, Object>> collected;
        boolean throwOnCollect;

        RecordingPlugin(ExternalLogConfig config, List<Map<String, Object>> collected) {
            super("ext", "桩", "AROUND", 0);
            this.config = config;
            this.collected = collected;
        }

        /** 无配置 ctx：直接给定义配置（桩不经 PluginConfigs，保持最简）。 */
        @Override
        protected ExternalLogConfig getLogConfig(PluginContext ctx) {
            return config;
        }

        @Override
        protected void collectLog(ExternalLogConfig cfg, Map<String, Object> logData) {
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
        RecordingPlugin plugin = new RecordingPlugin(config(false, null), sink);
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/x").build()).build();

        StepVerifier.create(plugin.execute(exchange, PASS_THROUGH)).verifyComplete();
        assertTrue(sink.isEmpty());
    }

    @Test
    void nullConfigPassesThrough() {
        List<Map<String, Object>> sink = new java.util.ArrayList<>();
        RecordingPlugin plugin = new RecordingPlugin(null, sink);
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/x").build()).build();

        StepVerifier.create(plugin.execute(exchange, PASS_THROUGH)).verifyComplete();
        assertTrue(sink.isEmpty());
    }

    /** 成功路径：完整日志数据（method/path/query/clientIp/UA/host/status/traceId/routeId）。 */
    @Test
    void successPathBuildsFullLogDataAndCollects() {
        List<Map<String, Object>> sink = new java.util.ArrayList<>();
        RecordingPlugin plugin = new RecordingPlugin(config(true, null), sink);
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/api/x?a=1")
                        .header("User-Agent", "junit")
                        .header("Host", "gw.example")
                        .header("X-Forwarded-For", "9.9.9.9, 10.0.0.1")
                        .remoteAddress(new java.net.InetSocketAddress("127.0.0.1", 5000))
                        .build()).build();
        exchange.getAttributes().put(fun.commons.gateway4j.common.constant.GatewayConstants.TRACE_ID_KEY, "tid-1");
        exchange.getAttributes().put(fun.commons.gateway4j.common.constant.GatewayConstants.ROUTE_ID_KEY, "r1");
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

    /** 失败路径也采集（洋葱 doOnError），且 status 取不到给 null、错误不吞。 */
    @Test
    void failurePathStillCollectsWithNullStatusAndPropagatesError() {
        List<Map<String, Object>> sink = new java.util.ArrayList<>();
        RecordingPlugin plugin = new RecordingPlugin(config(true, null), sink);
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/api/dead").build()).build();

        StepVerifier.create(plugin.execute(exchange, ex -> Mono.error(new RuntimeException("connect refused"))))
                .expectError(RuntimeException.class)
                .verify();

        assertEquals(1, sink.size(), "失败请求也要采集");
        assertNull(sink.get(0).get("status"), "失败请求响应状态未渲染 → null");
        assertEquals("GET", sink.get(0).get("method"));
    }

    @Test
    void clientIpPrefersXRealIpThenRemoteThenUnknown() {
        List<Map<String, Object>> sink = new java.util.ArrayList<>();
        RecordingPlugin plugin = new RecordingPlugin(config(true, null), sink);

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
    }

    @Test
    void collectFailureIsSwallowedAndChainStillRuns() {
        List<Map<String, Object>> sink = new java.util.ArrayList<>();
        RecordingPlugin plugin = new RecordingPlugin(config(true, null), sink);
        plugin.throwOnCollect = true;
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/x").build()).build();

        StepVerifier.create(plugin.execute(exchange, PASS_THROUGH)).verifyComplete();
        assertTrue(sink.isEmpty());
    }

    @Test
    void samplingOneCollectsSamplingBoundary() {
        List<Map<String, Object>> sink = new java.util.ArrayList<>();
        // sampleRate=1.0 → 恒采（1 不落入 (0,1) 开区间，直接收集——边界语义见实现）
        RecordingPlugin always = new RecordingPlugin(config(true, 1.0), sink);
        MockServerWebExchange e1 = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/x").build()).build();
        StepVerifier.create(always.execute(e1, PASS_THROUGH)).verifyComplete();
        assertEquals(1, sink.size());
    }

    @Test
    void samplingBelowOneNeverFailsTheChain() {
        List<Map<String, Object>> sink = new java.util.ArrayList<>();
        RecordingPlugin sampled = new RecordingPlugin(config(true, 0.0001), sink);
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/x").build()).build();
        StepVerifier.create(sampled.execute(exchange, PASS_THROUGH)).verifyComplete();
        assertTrue(sink.size() <= 1, "采样下要么收集要么跳过，链路必须完成");
    }

    /** PluginConfig 入参未被骨架使用（子类各自持有配置），锚一下默认路径不炸。 */
    @Test
    void onConfigChangeDefaultsToNoop() {
        List<Map<String, Object>> sink = new java.util.ArrayList<>();
        RecordingPlugin plugin = new RecordingPlugin(config(true, null), sink);
        assertDoesNotThrow(() -> plugin.onConfigChange(new PluginConfig("ext", "{}", 1)));
    }
}
