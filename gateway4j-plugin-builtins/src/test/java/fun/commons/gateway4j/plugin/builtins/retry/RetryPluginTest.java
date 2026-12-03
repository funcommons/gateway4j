package fun.commons.gateway4j.plugin.builtins.retry;

import fun.commons.gateway4j.plugin.api.PluginChain;
import fun.commons.gateway4j.plugin.api.PluginConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class RetryPluginTest {

    private RetryPlugin plugin;

    @BeforeEach
    void setUp() {
        plugin = new RetryPlugin();
    }

    private MockServerWebExchange createExchange(String path) {
        return MockServerWebExchange.builder(MockServerHttpRequest.get(path).build()).build();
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
    void zeroRetryCountPassesThrough() {
        plugin.onConfigChange(new PluginConfig("retry",
                "{\"retryCount\":0}", 1));

        MockServerWebExchange exchange = createExchange("/test");
        StepVerifier.create(plugin.execute(exchange, passThroughChain())).verifyComplete();
    }

    @Test
    void fixedRetrySucceedsOnFirstAttempt() {
        plugin.onConfigChange(new PluginConfig("retry",
                "{\"retryCount\":3,\"strategy\":\"FIXED\",\"waitDurationMs\":10}", 1));

        AtomicInteger attempts = new AtomicInteger(0);
        PluginChain chain = exchange -> {
            attempts.incrementAndGet();
            return Mono.empty();
        };

        MockServerWebExchange exchange = createExchange("/test");
        StepVerifier.create(plugin.execute(exchange, chain)).verifyComplete();
        assertEquals(1, attempts.get());
    }

    @Test
    void exponentialRetryConfig() {
        plugin.onConfigChange(new PluginConfig("retry",
                "{\"retryCount\":2,\"strategy\":\"EXPONENTIAL\",\"waitDurationMs\":10,\"multiplier\":2.0}", 1));

        MockServerWebExchange exchange = createExchange("/test");
        StepVerifier.create(plugin.execute(exchange, passThroughChain())).verifyComplete();
    }

    @Test
    void failoverConfig() {
        plugin.onConfigChange(new PluginConfig("retry",
                "{\"retryCount\":2,\"strategy\":\"FAILOVER\",\"failoverUpstream\":\"http://backup:8080\"}", 1));

        MockServerWebExchange exchange = createExchange("/test");
        StepVerifier.create(plugin.execute(exchange, passThroughChain())).verifyComplete();
    }

    @Test
    void failoverWithoutUpstreamFallsBackToFixed() {
        plugin.onConfigChange(new PluginConfig("retry",
                "{\"retryCount\":2,\"strategy\":\"FAILOVER\"}", 1));

        MockServerWebExchange exchange = createExchange("/test");
        StepVerifier.create(plugin.execute(exchange, passThroughChain())).verifyComplete();
    }

    @Test
    void pluginIdAndPhase() {
        assertEquals("retry", plugin.pluginId());
        assertEquals("PRE", plugin.phase());
    }

    // ---------------- S20-B3 覆盖率补齐：重试触发 / 耗尽 / failover 切换 ----------------

    private static PluginConfig retryConfig(String json) {
        return new PluginConfig("retry", json, 1);
    }

    @Test
    void fixedRetryRetriesThenExhausts() {
        RetryPlugin plugin = new RetryPlugin();
        plugin.onConfigChange(retryConfig("{\"retryCount\":2,\"strategy\":\"FIXED\",\"waitDurationMs\":10}"));

        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/flaky").build()).build();
        java.util.concurrent.atomic.AtomicInteger attempts = new java.util.concurrent.atomic.AtomicInteger();

        StepVerifier.create(plugin.execute(exchange, e -> reactor.core.publisher.Mono.defer(() -> {
                    attempts.incrementAndGet();
                    return reactor.core.publisher.Mono.error(new java.net.ConnectException("down"));
                })))
                .verifyError(java.net.ConnectException.class);
        assertEquals(3, attempts.get(), "首次 + 2 次重试（重订阅必须重进 chain）");
    }

    @Test
    void nonRetryableErrorIsNotRetried() {
        RetryPlugin plugin = new RetryPlugin();
        plugin.onConfigChange(retryConfig("{\"retryCount\":3,\"strategy\":\"FIXED\",\"waitDurationMs\":10}"));

        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/boom").build()).build();
        java.util.concurrent.atomic.AtomicInteger attempts = new java.util.concurrent.atomic.AtomicInteger();

        StepVerifier.create(plugin.execute(exchange, e -> reactor.core.publisher.Mono.defer(() -> {
                    attempts.incrementAndGet();
                    return reactor.core.publisher.Mono.error(new IllegalStateException("no-retry"));
                })))
                .verifyError(IllegalStateException.class);
        assertEquals(1, attempts.get(), "非重试类异常不重试");
    }

    @Test
    void retryStatusCodeInMessageTriggersRetry() {
        RetryPlugin plugin = new RetryPlugin();
        plugin.onConfigChange(retryConfig(
                "{\"retryCount\":1,\"strategy\":\"FIXED\",\"waitDurationMs\":10,\"retryStatusCodes\":[502]}"));

        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/up").build()).build();
        java.util.concurrent.atomic.AtomicInteger attempts = new java.util.concurrent.atomic.AtomicInteger();

        StepVerifier.create(plugin.execute(exchange, e -> reactor.core.publisher.Mono.defer(() -> {
                    attempts.incrementAndGet();
                    if (attempts.get() == 1) {
                        return reactor.core.publisher.Mono.error(new RuntimeException("upstream 502 bad"));
                    }
                    return reactor.core.publisher.Mono.empty();
                })))
                .verifyComplete();
        assertEquals(2, attempts.get(), "消息含 502 → 重试一次后成功");
    }

    @Test
    void exponentialStrategyRecoversAndFailoverSetsUpstreamAttribute() {
        RetryPlugin exp = new RetryPlugin();
        exp.onConfigChange(retryConfig(
                "{\"retryCount\":1,\"strategy\":\"EXPONENTIAL\",\"waitDurationMs\":10}"));
        MockServerWebExchange e1 = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/e").build()).build();
        java.util.concurrent.atomic.AtomicInteger a1 = new java.util.concurrent.atomic.AtomicInteger();
        StepVerifier.create(exp.execute(e1, e -> reactor.core.publisher.Mono.defer(() -> {
                    if (a1.incrementAndGet() == 1) {
                        return reactor.core.publisher.Mono.error(new java.io.IOException("io"));
                    }
                    return reactor.core.publisher.Mono.empty();
                }))).verifyComplete();
        assertEquals(2, a1.get());

        RetryPlugin failover = new RetryPlugin();
        // retryCount=2：doBeforeRetry 在第 2 个重试信号（totalRetries()>=1）才置 failover 属性
        failover.onConfigChange(retryConfig(
                "{\"retryCount\":2,\"strategy\":\"FAILOVER\",\"waitDurationMs\":10,"
                        + "\"failoverUpstream\":\"http://backup\"}"));
        MockServerWebExchange e2 = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/f").build()).build();
        java.util.concurrent.atomic.AtomicInteger a2 = new java.util.concurrent.atomic.AtomicInteger();
        StepVerifier.create(failover.execute(e2, e -> reactor.core.publisher.Mono.defer(() -> {
                    // 前两次都失败（第 2 次失败触发 totalRetries()=1 的重试信号 → 置 failover 属性），第 3 次成功
                    if (a2.incrementAndGet() <= 2) {
                        return reactor.core.publisher.Mono.error(new java.net.ConnectException("primary down"));
                    }
                    return reactor.core.publisher.Mono.empty();
                }))).verifyComplete();
        assertEquals(3, a2.get(), "首次 + 2 次重试");
        assertEquals("http://backup", e2.getAttribute("gw4j:failover_upstream"), "failover 切上游属性已置");
    }
}
