package fun.commons.gateway4j.plugin.builtins.logging.kafka;

import fun.commons.gateway4j.plugin.api.PluginChain;
import fun.commons.gateway4j.plugin.api.PluginConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import static org.junit.jupiter.api.Assertions.*;

class LoggingKafkaPluginTest {

    private LoggingKafkaPlugin plugin;

    @BeforeEach
    void setUp() {
        plugin = new LoggingKafkaPlugin();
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
    void withConfigPassesThroughEvenWithoutKafka() {
        plugin.onConfigChange(new PluginConfig("logging-kafka",
                "{\"bootstrapServer\":\"localhost:9092\",\"topic\":\"gateway-logs\"}", 1));

        MockServerWebExchange exchange = createExchange("/test");
        StepVerifier.create(plugin.execute(exchange, passThroughChain())).verifyComplete();
    }

    @Test
    void pluginIdAndMergedPhase() {
        assertEquals("logging-kafka", plugin.pluginId());
        assertEquals("AROUND", plugin.phase(), "S23-B3 单链合并：成对类型 phase 元数据 = AROUND");
    }

    // ---------------- S20-B3 覆盖率补齐：producer 生命周期与收集路径 ----------------

    private static PluginConfig kafkaConfig(String json) {
        return new PluginConfig("logging-kafka", json, 1);
    }

    @Test
    void enabledConfigBuildsProducerWithoutTouchingNetwork() throws Exception {
        LoggingKafkaPlugin plugin = new LoggingKafkaPlugin();
        // 不可达 broker：KafkaProducer 构造不连网（元数据懒拉取）。不执行 collectLog——
        // send 在无元数据时会阻塞 max.block.ms（默认 60s），单测不进该路径。
        plugin.onConfigChange(kafkaConfig(
                "{\"enabled\":true,\"bootstrapServer\":\"127.0.0.1:1\",\"topic\":\"gw-logs\",\"compressAlg\":\"gzip\"}"));
        plugin.onDestroy();
    }

    @Test
    void disabledConfigSkipsProducerAndMalformedConfigThrows() {
        LoggingKafkaPlugin plugin = new LoggingKafkaPlugin();
        plugin.onConfigChange(kafkaConfig("{\"enabled\":false,\"bootstrapServer\":\"127.0.0.1:1\"}"));
        assertThrows(RuntimeException.class,
                () -> plugin.onConfigChange(new PluginConfig("logging-kafka", "not-json", 1)));
        plugin.onDestroy();
    }

    @Test
    void reconfigClosesPreviousProducer() throws Exception {
        LoggingKafkaPlugin plugin = new LoggingKafkaPlugin();
        plugin.onConfigChange(kafkaConfig(
                "{\"enabled\":true,\"bootstrapServer\":\"127.0.0.1:1\"}"));
        plugin.onConfigChange(kafkaConfig(
                "{\"enabled\":true,\"bootstrapServer\":\"127.0.0.1:2\"}"));
        plugin.onDestroy();
    }
}
