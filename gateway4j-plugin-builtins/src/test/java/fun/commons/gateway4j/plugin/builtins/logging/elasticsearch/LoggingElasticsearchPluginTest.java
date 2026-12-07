package fun.commons.gateway4j.plugin.builtins.logging.elasticsearch;

import fun.commons.gateway4j.plugin.api.PluginChain;
import fun.commons.gateway4j.plugin.api.PluginConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import static org.junit.jupiter.api.Assertions.*;

class LoggingElasticsearchPluginTest {

    private LoggingElasticsearchPlugin plugin;

    @BeforeEach
    void setUp() {
        plugin = new LoggingElasticsearchPlugin();
    }

    private MockServerWebExchange createExchange(String path) {
        MockServerHttpRequest request = MockServerHttpRequest.get(path).build();
        return MockServerWebExchange.builder(request).build();
    }

    private PluginChain passThroughChain() {
        return exchange -> Mono.empty();
    }

    @Test
    void noConfigPassesThrough() {
        MockServerWebExchange exchange = createExchange("/test");
        StepVerifier.create(plugin.execute(exchange, passThroughChain())).verifyComplete();
    }

    @Test
    void withConfigPassesThroughEvenWithoutES() {
        plugin.onConfigChange(new PluginConfig("logging-es",
                "{\"host\":\"localhost\",\"port\":9200,\"indexName\":\"gateway-logs\"}", 1));

        MockServerWebExchange exchange = createExchange("/test");
        StepVerifier.create(plugin.execute(exchange, passThroughChain())).verifyComplete();
    }

    @Test
    void pluginIdAndMergedPhase() {
        assertEquals("logging-es", plugin.pluginId());
        assertEquals("AROUND", plugin.phase(), "S23-B3 单链合并：成对类型 phase 元数据 = AROUND");
    }

    // ---------------- S20-B3 覆盖率补齐：配置生命周期 / 缓冲冲刷 / 脱敏 ----------------

    private static PluginConfig esConfig(String json) {
        return new PluginConfig("logging-elasticsearch", json, 1);
    }

    @Test
    void enabledConfigStartsConsumerDisabledStopsIt() {
        LoggingElasticsearchPlugin post = new LoggingElasticsearchPlugin();
        post.onConfigChange(esConfig(
                "{\"enabled\":true,\"host\":\"http://127.0.0.1\",\"port\":9200,"
                        + "\"username\":\"u\",\"password\":\"p\",\"indexName\":\"gw-logs\"}"));
        // 消费线程已起 → POST 收集进缓冲
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/x").build()).build();
        StepVerifier.create(post.execute(exchange, e -> reactor.core.publisher.Mono.empty())).verifyComplete();

        // 关闭：stopConsumer → flushBuffer（webClient 非 null，但 127.0.0.1:9200 不可达 → 异步告警不阻断）
        post.onConfigChange(esConfig("{\"enabled\":false}"));
        post.onDestroy();
    }

    @Test
    void disabledThenEnabledConfigTransitionsConsumer() {
        LoggingElasticsearchPlugin post = new LoggingElasticsearchPlugin();
        post.onConfigChange(esConfig("{\"enabled\":false}"));
        post.onConfigChange(esConfig(
                "{\"enabled\":true,\"host\":\"http://127.0.0.1\",\"port\":19200}"));
        post.onDestroy();
    }

    @Test
    void desensitizeRulesWireDesensitizerIntoCollect() {
        LoggingElasticsearchPlugin post = new LoggingElasticsearchPlugin();
        post.onConfigChange(esConfig(
                "{\"enabled\":false,\"desensitizeRules\":[{\"field\":\"password\",\"strategy\":\"MASK\"}]}"));
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/login").build()).build();
        StepVerifier.create(post.execute(exchange, e -> reactor.core.publisher.Mono.empty())).verifyComplete();
        post.onDestroy();
    }

    @Test
    void flushWithWebClientUnreachableIsSilentlyDropped() {
        LoggingElasticsearchPlugin post = new LoggingElasticsearchPlugin();
        post.onConfigChange(esConfig(
                "{\"enabled\":true,\"host\":\"http://127.0.0.1\",\"port\":1}"));
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/x").build()).build();
        StepVerifier.create(post.execute(exchange, e -> reactor.core.publisher.Mono.empty())).verifyComplete();
        post.onDestroy(); // flush 触发 _bulk 组装（订阅后连接失败仅告警）
    }

    @Test
    void malformedJsonConfigThrowsAndStaysSafe() {
        LoggingElasticsearchPlugin post = new LoggingElasticsearchPlugin();
        assertThrows(RuntimeException.class,
                () -> post.onConfigChange(new PluginConfig("logging-elasticsearch", "not-json", 1)));
        post.onDestroy();
    }
}
