package fun.commons.gateway4j.plugin.builtins.tracing;

import fun.commons.gateway4j.common.constant.GatewayConstants;
import fun.commons.gateway4j.plugin.api.PluginChain;
import org.junit.jupiter.api.Test;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import static org.junit.jupiter.api.Assertions.*;

/**
 * S23-B3 单链合并：{@link TracingPlugin} 单实例，只剩前置段（生成 / 继承 traceId）；
 * 旧 POST 实例（tracing-post，同链前置时机空转）已删除。
 */
class TracingPluginTest {

    private PluginChain passThroughChain() {
        return exchange -> Mono.empty();
    }

    @Test
    void pluginIdAndMergedPhase() {
        TracingPlugin plugin = new TracingPlugin();
        assertEquals("tracing", plugin.pluginId());
        assertEquals("PRE", plugin.phase(),
                "只剩前置段：phase 元数据必须如实（F 步裁决，AROUND 误导 stages 与统计标签）");
    }

    @Test
    void generatesTraceId() {
        TracingPlugin plugin = new TracingPlugin();
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/test").build()).build();

        StepVerifier.create(plugin.execute(exchange, passThroughChain())).verifyComplete();
        String traceId = exchange.getAttribute(GatewayConstants.TRACE_ID_KEY);
        assertNotNull(traceId);
        assertEquals(32, traceId.length());
    }

    @Test
    void extractsExistingTraceIdFromTraceparent() {
        TracingPlugin plugin = new TracingPlugin();
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/test")
                        .header("traceparent", "00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01")
                        .build()).build();

        StepVerifier.create(plugin.execute(exchange, passThroughChain())).verifyComplete();
        String traceId = exchange.getAttribute(GatewayConstants.TRACE_ID_KEY);
        assertNotNull(traceId);
        assertEquals("0af7651916cd43dd8448eb211c80319c", traceId);
    }

    @Test
    void delegatesTheOriginalExchange() {
        TracingPlugin plugin = new TracingPlugin();
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/test").build()).build();

        StepVerifier.create(plugin.execute(exchange, ex -> {
            assertNotNull(ex.getAttribute(GatewayConstants.TRACE_ID_KEY),
                    "下游（含转发）必须能看到 traceId");
            return Mono.empty();
        })).verifyComplete();
    }
}
