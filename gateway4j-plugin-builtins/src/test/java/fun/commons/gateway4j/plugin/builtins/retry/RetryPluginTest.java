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
        // S23-B5 口径对齐：重试算子包住转发（前置段武装算子、后置段复位路由状态并记
        // 重试日志）→ AROUND，与管理端目录 stages=["PRE","POST"] 一致
        assertEquals("AROUND", plugin.phase());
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

    // ---------------- S23-B2 F 步复核：路由状态复位 / 带体请求不重试 ----------------
    //
    // 字面量与 RetryPlugin 私有常量逐字对齐（SCG 4.3.2 ServerWebExchangeUtils 的
    // qualify(类名.name + "." + 键) 结果；gateway-boot 的 RetryPluginAttrKeysPinTest
    // 另以反射把插件字面量与真 SCG 常量比对）。

    private static final String ALREADY_ROUTED =
            "org.springframework.cloud.gateway.support.ServerWebExchangeUtils.gatewayAlreadyRouted";
    private static final String CONN_ATTR =
            "org.springframework.cloud.gateway.support.ServerWebExchangeUtils.gatewayClientResponseConnection";
    private static final String CLIENT_RESPONSE =
            "org.springframework.cloud.gateway.support.ServerWebExchangeUtils.gatewayClientResponse";
    private static final String HEADER_NAMES =
            "org.springframework.cloud.gateway.support.ServerWebExchangeUtils.gatewayClientResponseHeaderNames";

    /** 记录 dispose 调用的假连接（SCG 放进来的是 reactor.netty.Connection，实现 Disposable）。 */
    private static final class FakeConnection implements reactor.core.Disposable {
        final java.util.concurrent.atomic.AtomicInteger disposed = new java.util.concurrent.atomic.AtomicInteger();
        @Override public void dispose() {
            disposed.incrementAndGet();
        }
    }

    private MockServerWebExchange seededExchange(MockServerHttpRequest.BaseBuilder<?> requestBuilder) {
        MockServerWebExchange exchange = MockServerWebExchange.builder(requestBuilder.build()).build();
        FakeConnection connection = new FakeConnection();
        exchange.getAttributes().put(ALREADY_ROUTED, Boolean.TRUE);
        exchange.getAttributes().put(CONN_ATTR, connection);
        exchange.getAttributes().put(CLIENT_RESPONSE, "stale-client-response");
        exchange.getAttributes().put(HEADER_NAMES, java.util.Set.of("Content-Type", "X-Upstream-Hit"));
        exchange.getResponse().getHeaders().add("Content-Type", "application/json");
        exchange.getResponse().getHeaders().add("X-Upstream-Hit", "1");
        exchange.getAttributes().put("fake-connection", connection);
        return exchange;
    }

    /**
     * 响应已收到（连接/头属性都在）后的重试：官方 reset 同款语义——dispose 连接、
     * 摘上一轮已 addAll 到下游 response 的上游头（addAll 是追加，不复位会双份）、
     * 摘全部路由状态属性；第二次尝试成功后请求正常完成。
     */
    @Test
    void retryDisposesConnectionStripsStaleHeadersAndResetsAttrs() {
        RetryPlugin plugin = new RetryPlugin();
        plugin.onConfigChange(retryConfig("{\"retryCount\":1,\"strategy\":\"FIXED\",\"waitDurationMs\":10}"));

        MockServerWebExchange exchange = seededExchange(MockServerHttpRequest.get("/flaky"));
        FakeConnection connection = (FakeConnection) exchange.getAttribute("fake-connection");
        java.util.concurrent.atomic.AtomicInteger attempts = new java.util.concurrent.atomic.AtomicInteger();

        StepVerifier.create(plugin.execute(exchange, e -> reactor.core.publisher.Mono.defer(() -> {
                    if (attempts.incrementAndGet() == 1) {
                        return reactor.core.publisher.Mono.error(new java.net.ConnectException("down"));
                    }
                    return reactor.core.publisher.Mono.empty();
                }))).verifyComplete();

        assertEquals(2, attempts.get(), "第一次失败 + 一次重试");
        assertEquals(1, connection.disposed.get(), "上一轮的 Netty 连接必须被 dispose（官方 reset 语义）");
        assertNull(exchange.getResponse().getHeaders().getFirst("Content-Type"),
                "上一轮已复制到下游 response 的上游头必须被摘掉（addAll 追加语义，不复位则重试后双份）");
        assertNull(exchange.getResponse().getHeaders().getFirst("X-Upstream-Hit"), "上游自定义头同样复位");
        assertNull(exchange.getAttribute(ALREADY_ROUTED), "gatewayAlreadyRouted 必须复位（否则第二次尝试被跳过路由）");
        assertNull(exchange.getAttribute(CONN_ATTR), "连接属性必须摘除");
        assertNull(exchange.getAttribute(CLIENT_RESPONSE), "ClientResponse 属性必须摘除");
        assertNull(exchange.getAttribute(HEADER_NAMES), "头名单属性必须摘除");
    }

    /** 连接属性缺失（转发在连上之前就失败）时的空安全：复位照常、重试照常。 */
    @Test
    void retryWithMissingConnectionAttrIsSafe() {
        RetryPlugin plugin = new RetryPlugin();
        plugin.onConfigChange(retryConfig("{\"retryCount\":1,\"strategy\":\"FIXED\",\"waitDurationMs\":10}"));

        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/flaky").build()).build();
        exchange.getAttributes().put(ALREADY_ROUTED, Boolean.TRUE);
        java.util.concurrent.atomic.AtomicInteger attempts = new java.util.concurrent.atomic.AtomicInteger();

        StepVerifier.create(plugin.execute(exchange, e -> reactor.core.publisher.Mono.defer(() -> {
                    if (attempts.incrementAndGet() == 1) {
                        return reactor.core.publisher.Mono.error(new java.net.ConnectException("down"));
                    }
                    return reactor.core.publisher.Mono.empty();
                }))).verifyComplete();

        assertEquals(2, attempts.get(), "无连接属性时复位与重试照常");
        assertNull(exchange.getAttribute(ALREADY_ROUTED));
    }

    /** 带体请求（POST + Content-Length）不武装重试：第二次尝试必然发出残缺 body（socket receive 不可重订阅）。 */
    @Test
    void bodyfulPostIsNeverRetried() {
        RetryPlugin plugin = new RetryPlugin();
        plugin.onConfigChange(retryConfig("{\"retryCount\":2,\"strategy\":\"FIXED\",\"waitDurationMs\":10}"));

        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.post("/orders").header("Content-Length", "42").build()).build();
        java.util.concurrent.atomic.AtomicInteger attempts = new java.util.concurrent.atomic.AtomicInteger();

        StepVerifier.create(plugin.execute(exchange, e -> reactor.core.publisher.Mono.defer(() -> {
                    attempts.incrementAndGet();
                    return reactor.core.publisher.Mono.error(new java.net.ConnectException("down"));
                }))).verifyError(java.net.ConnectException.class);

        assertEquals(1, attempts.get(), "带体请求必须单次委派（不做残缺的带体重试——"
                + "重试若被武装，恒错链会走到 3 次尝试）");
    }

    /** chunked 带体同样不重试。 */
    @Test
    void chunkedBodyIsNeverRetried() {
        RetryPlugin plugin = new RetryPlugin();
        plugin.onConfigChange(retryConfig("{\"retryCount\":2,\"strategy\":\"FIXED\",\"waitDurationMs\":10}"));

        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.post("/upload")
                        .header("Transfer-Encoding", "chunked").build()).build();
        java.util.concurrent.atomic.AtomicInteger attempts = new java.util.concurrent.atomic.AtomicInteger();

        StepVerifier.create(plugin.execute(exchange, e -> reactor.core.publisher.Mono.defer(() -> {
                    attempts.incrementAndGet();
                    return reactor.core.publisher.Mono.error(new java.net.ConnectException("down"));
                }))).verifyError(java.net.ConnectException.class);

        assertEquals(1, attempts.get(), "chunked 带体请求必须单次委派（重试若被武装会到 3 次）");
    }

    /** 非法 Content-Length 按有体保守处理（不重试）。 */
    @Test
    void invalidContentLengthIsConservative() {
        RetryPlugin plugin = new RetryPlugin();
        plugin.onConfigChange(retryConfig("{\"retryCount\":2,\"strategy\":\"FIXED\",\"waitDurationMs\":10}"));

        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.post("/x").header("Content-Length", "abc").build()).build();
        java.util.concurrent.atomic.AtomicInteger attempts = new java.util.concurrent.atomic.AtomicInteger();

        StepVerifier.create(plugin.execute(exchange, e -> reactor.core.publisher.Mono.defer(() -> {
                    attempts.incrementAndGet();
                    return reactor.core.publisher.Mono.error(new java.net.ConnectException("down"));
                }))).verifyError(java.net.ConnectException.class);

        assertEquals(1, attempts.get(), "非法 Content-Length 按有体保守处理（重试若被武装会到 3 次）");
    }

    /** Content-Length: 0 视为无体：重试照常武装。 */
    @Test
    void zeroContentLengthIsStillRetried() {
        RetryPlugin plugin = new RetryPlugin();
        plugin.onConfigChange(retryConfig("{\"retryCount\":1,\"strategy\":\"FIXED\",\"waitDurationMs\":10}"));

        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.post("/x").header("Content-Length", "0").build()).build();
        java.util.concurrent.atomic.AtomicInteger attempts = new java.util.concurrent.atomic.AtomicInteger();

        StepVerifier.create(plugin.execute(exchange, e -> reactor.core.publisher.Mono.defer(() -> {
                    if (attempts.incrementAndGet() == 1) {
                        return reactor.core.publisher.Mono.error(new java.net.ConnectException("down"));
                    }
                    return reactor.core.publisher.Mono.empty();
                }))).verifyComplete();

        assertEquals(2, attempts.get(), "Content-Length: 0 = 无体，重试照常");
    }
}
