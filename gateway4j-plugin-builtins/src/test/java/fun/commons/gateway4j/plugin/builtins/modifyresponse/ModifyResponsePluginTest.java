package fun.commons.gateway4j.plugin.builtins.modifyresponse;

import fun.commons.gateway4j.plugin.api.PluginChain;
import fun.commons.gateway4j.plugin.api.PluginConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import static org.junit.jupiter.api.Assertions.*;

class ModifyResponsePluginTest {

    private ModifyResponsePlugin plugin;

    @BeforeEach
    void setUp() {
        plugin = new ModifyResponsePlugin();
    }

    private MockServerWebExchange createExchange() {
        return MockServerWebExchange.builder(MockServerHttpRequest.get("/test").build()).build();
    }

    private PluginChain passThroughChain() {
        return exchange -> Mono.empty();
    }

    @Test
    void noConfigPassesThrough() {
        MockServerWebExchange exchange = createExchange();
        StepVerifier.create(plugin.execute(exchange, passThroughChain())).verifyComplete();
    }

    @Test
    void addHeadersToResponse() {
        plugin.onConfigChange(new PluginConfig("modify-response",
                "{\"addHeaders\":{\"X-Custom\":\"value\"}}", 1));

        MockServerWebExchange exchange = createExchange();
        StepVerifier.create(plugin.execute(exchange, passThroughChain())).verifyComplete();
        assertEquals("value", exchange.getResponse().getHeaders().getFirst("X-Custom"));
    }

    /**
     * S23-B2 语义变更：replaceHeaders 改走 beforeCommit（提交前一刻才应用——上游头
     * 此时才在场）；提交后才断言效果。旧行为「execute 立即改头」不再成立。
     */
    @Test
    void replaceHeadersInResponse() {
        plugin.onConfigChange(new PluginConfig("modify-response",
                "{\"replaceHeaders\":{\"Content-Type\":\"text/plain\"}}", 1));

        MockServerWebExchange exchange = createExchange();
        StepVerifier.create(plugin.execute(exchange, passThroughChain())).verifyComplete();
        commit(exchange);
        assertEquals("text/plain", exchange.getResponse().getHeaders().getFirst("Content-Type"));
    }

    /** S23-B2 语义变更：removeHeaders 改走 beforeCommit，提交后才断言效果。 */
    @Test
    void removeHeadersFromResponse() {
        plugin.onConfigChange(new PluginConfig("modify-response",
                "{\"removeHeaders\":[\"X-Remove\"]}", 1));

        MockServerWebExchange exchange = createExchange();
        exchange.getResponse().getHeaders().add("X-Remove", "value");
        StepVerifier.create(plugin.execute(exchange, passThroughChain())).verifyComplete();
        commit(exchange);
        assertNull(exchange.getResponse().getHeaders().getFirst("X-Remove"));
    }

    /** S23-B2 语义变更：statusCode 改走 beforeCommit，提交后才断言效果。 */
    @Test
    void modifyStatusCode() {
        plugin.onConfigChange(new PluginConfig("modify-response",
                "{\"statusCode\":201}", 1));

        MockServerWebExchange exchange = createExchange();
        StepVerifier.create(plugin.execute(exchange, passThroughChain())).verifyComplete();
        commit(exchange);
        assertEquals(org.springframework.http.HttpStatus.CREATED, exchange.getResponse().getStatusCode());
    }

    /** 触发响应提交（beforeCommit 动作在提交前一刻运行）。 */
    private void commit(MockServerWebExchange exchange) {
        StepVerifier.create(exchange.getResponse().writeWith(Mono.just(
                exchange.getResponse().bufferFactory().wrap("x".getBytes())))).verifyComplete();
    }

    @Test
    void invalidStatusCodeIgnored() {
        plugin.onConfigChange(new PluginConfig("modify-response",
                "{\"statusCode\":999}", 1));

        MockServerWebExchange exchange = createExchange();
        StepVerifier.create(plugin.execute(exchange, passThroughChain())).verifyComplete();
    }

    @Test
    void emptyConfigPassesThrough() {
        plugin.onConfigChange(new PluginConfig("modify-response", "{}", 1));

        MockServerWebExchange exchange = createExchange();
        StepVerifier.create(plugin.execute(exchange, passThroughChain())).verifyComplete();
    }

    @Test
    void pluginIdAndPhase() {
        assertEquals("modify-response", plugin.pluginId());
        assertEquals("POST", plugin.phase());
    }

    // ==================================================================
    // S23-B2 单链洋葱：头/状态/体改写走晚绑定桥 + beforeCommit
    // ==================================================================

    private static final String DECO_KEY =
            fun.commons.gateway4j.common.constant.GatewayConstants.RESPONSE_DECORATOR_FACTORY_KEY;

    /** 记录链收到的 exchange 引用 + 可选地写一段 body（模拟转发后的写回）。 */
    private PluginChain chainCapturing(java.util.concurrent.atomic.AtomicReference<org.springframework.web.server.ServerWebExchange> seen) {
        return ex -> {
            seen.set(ex);
            return Mono.empty();
        };
    }

    /**
     * addHeaders → 立即生效（转发前加到 response 头上，上游头复制时会保留）；
     * 链收到的还是原 exchange（透传）。
     */
    @Test
    void addHeadersApplyImmediatelyAndExchangeIsPassedThrough() {
        plugin.onConfigChange(new PluginConfig("modify-response",
                "{\"addHeaders\":{\"X-Custom\":\"value\"}}", 1));
        MockServerWebExchange exchange = createExchange();
        java.util.concurrent.atomic.AtomicReference<org.springframework.web.server.ServerWebExchange> seen =
                new java.util.concurrent.atomic.AtomicReference<>();

        StepVerifier.create(plugin.execute(exchange, chainCapturing(seen))).verifyComplete();

        assertEquals("value", exchange.getResponse().getHeaders().getFirst("X-Custom"),
                "addHeaders 必须在转发前立即生效");
        assertSame(exchange, seen.get(), "无 body 操作时透传原 exchange");
        assertNull(exchange.getAttributes().get(DECO_KEY), "无 body 操作时不注册装饰工厂");
    }

    /**
     * replaceHeaders / removeHeaders / statusCode → 注册到 beforeCommit：execute 之后
     * （提交前）响应上还没有效果（上游头此刻才复制进来），提交那一刻才应用。
     */
    @Test
    void replaceRemoveAndStatusAreAppliedOnlyAtCommitTime() {
        plugin.onConfigChange(new PluginConfig("modify-response",
                "{\"replaceHeaders\":{\"X-Upstream\":\"replaced\"},"
                        + "\"removeHeaders\":[\"X-Drop-Me\"],\"statusCode\":201}", 1));
        MockServerWebExchange exchange = createExchange();
        java.util.concurrent.atomic.AtomicReference<org.springframework.web.server.ServerWebExchange> seen =
                new java.util.concurrent.atomic.AtomicReference<>();

        StepVerifier.create(plugin.execute(exchange, ex -> {
            seen.set(ex);
            // 模拟转发：上游头/状态此刻才在 response 上（洋葱模型里这发生在插件前置段之后）
            ex.getResponse().getHeaders().add("X-Upstream", "from-upstream");
            ex.getResponse().getHeaders().add("X-Drop-Me", "drop");
            return Mono.empty();
        })).verifyComplete();

        assertSame(exchange, seen.get(), "透传原 exchange");
        assertEquals("from-upstream", exchange.getResponse().getHeaders().getFirst("X-Upstream"),
                "提交前 replace 不生效（上游头此刻才在场）");
        assertEquals("drop", exchange.getResponse().getHeaders().getFirst("X-Drop-Me"),
                "提交前 remove 不生效");
        assertNull(exchange.getResponse().getStatusCode(), "提交前 statusCode 不生效");

        // 提交（写回触发 beforeCommit）→ 动作此刻才应用
        StepVerifier.create(exchange.getResponse().writeWith(Mono.just(
                exchange.getResponse().bufferFactory().wrap("x".getBytes())))).verifyComplete();

        assertEquals("replaced", exchange.getResponse().getHeaders().getFirst("X-Upstream"),
                "beforeCommit 时 replaceHeaders 才应用");
        assertNull(exchange.getResponse().getHeaders().getFirst("X-Drop-Me"),
                "beforeCommit 时 removeHeaders 才应用");
        assertEquals(org.springframework.http.HttpStatus.CREATED,
                exchange.getResponse().getStatusCode(), "beforeCommit 时 statusCode 才应用");
    }

    /** body 操作 → 注册装饰工厂（晚绑定桥写回时应用），不再 mutate exchange。 */
    @Test
    void bodyOperationsRegisterDecoratorFactoryInsteadOfMutating() {
        plugin.onConfigChange(new PluginConfig("modify-response",
                "{\"addBodyKeys\":{\"added\":\"yes\"}}", 1));
        MockServerWebExchange exchange = createExchange();
        java.util.concurrent.atomic.AtomicReference<org.springframework.web.server.ServerWebExchange> seen =
                new java.util.concurrent.atomic.AtomicReference<>();

        StepVerifier.create(plugin.execute(exchange, chainCapturing(seen))).verifyComplete();

        assertSame(exchange, seen.get(), "body 操作也必须透传原 exchange（不再 mutate）");
        assertNotNull(exchange.getAttributes().get(DECO_KEY), "body 操作必须注册装饰工厂");
    }

    /** 无任何操作 → 透传且不注册工厂（零影响锚）。 */
    @Test
    void emptyOperationsRegisterNoFactoryAndPassThrough() {
        plugin.onConfigChange(new PluginConfig("modify-response", "{}", 1));
        MockServerWebExchange exchange = createExchange();
        java.util.concurrent.atomic.AtomicReference<org.springframework.web.server.ServerWebExchange> seen =
                new java.util.concurrent.atomic.AtomicReference<>();

        StepVerifier.create(plugin.execute(exchange, chainCapturing(seen))).verifyComplete();

        assertSame(exchange, seen.get());
        assertNull(exchange.getAttributes().get(DECO_KEY));
    }

    /**
     * 端到端（桥模拟写回）：addBodyKeys 在 JSON 响应上生效——工厂应用后写 body，
     * 响应体多出键且 Content-Length 跟上。
     */
    @Test
    void addBodyKeysRewritesTheWrittenJsonBodyThroughTheFactory() {
        plugin.onConfigChange(new PluginConfig("modify-response",
                "{\"addBodyKeys\":{\"gw-added\":true}}", 1));
        MockServerWebExchange exchange = createExchange();
        exchange.getResponse().getHeaders().setContentType(
                org.springframework.http.MediaType.APPLICATION_JSON);

        StepVerifier.create(plugin.execute(exchange, ex -> {
            java.util.function.Function<org.springframework.http.server.reactive.ServerHttpResponse,
                    org.springframework.http.server.reactive.ServerHttpResponse> factory =
                    (java.util.function.Function<org.springframework.http.server.reactive.ServerHttpResponse,
                            org.springframework.http.server.reactive.ServerHttpResponse>)
                            ex.getAttributes().get(DECO_KEY);
            assertNotNull(factory, "写回时工厂必须在");
            org.springframework.http.server.reactive.ServerHttpResponse decorated =
                    factory.apply(ex.getResponse());
            byte[] body = "{\"upstream\":1}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            // 写回体是 Flux（真转发链 Netty 写回即 Flux 流；transformedBodyOrSame 只聚合 Flux）
            return decorated.writeWith(reactor.core.publisher.Flux.just(
                    decorated.bufferFactory().wrap(body)));
        })).verifyComplete();

        String body = exchange.getResponse().getBodyAsString().block();
        assertNotNull(body);
        assertTrue(body.contains("\"gw-added\":true"), "响应体必须多出配置键：" + body);
        assertTrue(body.contains("\"upstream\":1"), "上游 body 不被破坏：" + body);
        assertEquals(body.length(), (long) exchange.getResponse().getHeaders().getContentLength(),
                "Content-Length 必须重算（E2E 的 Content-Length 正确性钉）");
    }

    /** 重试重订阅（同一 exchange 二次 execute）：动作只注册一次、头不重复添加。 */
    @Test
    void retryResubscriptionDoesNotDoubleApply() {
        plugin.onConfigChange(new PluginConfig("modify-response",
                "{\"addHeaders\":{\"X-Once\":\"v\"},\"statusCode\":201}", 1));
        MockServerWebExchange exchange = createExchange();
        java.util.concurrent.atomic.AtomicInteger executions = new java.util.concurrent.atomic.AtomicInteger();

        PluginChain counting = ex -> {
            executions.incrementAndGet();
            return plugin.execute(ex, e -> Mono.empty());
        };
        StepVerifier.create(counting.execute(exchange)).verifyComplete();
        StepVerifier.create(counting.execute(exchange)).verifyComplete();

        assertEquals(1L, exchange.getResponse().getHeaders().getValuesAsList("X-Once").size(),
                "重订阅后 addHeaders 不重复添加");
        exchange.getResponse().writeWith(Mono.just(
                exchange.getResponse().bufferFactory().wrap("x".getBytes()))).block();
        assertEquals(org.springframework.http.HttpStatus.CREATED, exchange.getResponse().getStatusCode());
    }

    /** 重订阅不叠加第二层体工厂（引用不变）。 */
    @Test
    void retryResubscriptionDoesNotStackASecondBodyFactory() {
        plugin.onConfigChange(new PluginConfig("modify-response",
                "{\"addBodyKeys\":{\"k\":\"v\"}}", 1));
        MockServerWebExchange exchange = createExchange();
        exchange.getResponse().getHeaders().setContentType(org.springframework.http.MediaType.APPLICATION_JSON);

        PluginChain counting = ex -> plugin.execute(ex, e -> Mono.empty());
        StepVerifier.create(counting.execute(exchange)).verifyComplete();
        Object factoryAfterFirst = exchange.getAttributes().get(DECO_KEY);
        StepVerifier.create(counting.execute(exchange)).verifyComplete();

        assertSame(factoryAfterFirst, exchange.getAttributes().get(DECO_KEY),
                "重订阅不得再组合第二层体装饰工厂");
    }

    // ==================================================================
    // S23-B2 F 步复核：网关错误信封上的 statusCode 不得掩盖统一错误出口（ADR-015）
    // ==================================================================

    private void commit(MockServerWebExchange exchange, String body) {
        StepVerifier.create(exchange.getResponse().writeWith(Mono.just(
                exchange.getResponse().bufferFactory().wrap(body.getBytes())))).verifyComplete();
    }

    /** 转发失败（engine 置 gw4j:forwardError）：statusCode 不应用，502/504 信封语义保持。 */
    @Test
    void statusCodeSkippedOnForwardFailureEnvelope() {
        plugin.onConfigChange(new PluginConfig("modify-response",
                "{\"statusCode\":201}", 1));
        MockServerWebExchange exchange = createExchange();
        exchange.getAttributes().put("gw4j:forwardError", "AnnotatedConnectException");
        exchange.getResponse().setStatusCode(org.springframework.http.HttpStatus.BAD_GATEWAY);

        StepVerifier.create(plugin.execute(exchange, passThroughChain())).verifyComplete();
        commit(exchange, "{\"code\":502}");

        assertEquals(org.springframework.http.HttpStatus.BAD_GATEWAY,
                exchange.getResponse().getStatusCode(),
                "转发失败信封必须保持引擎的 502（statusCode 改写会掩盖统一错误出口）");
    }

    /** on_error=close（runner 置 abort 属性）：statusCode 不应用，503 信封语义保持。 */
    @Test
    void statusCodeSkippedOnOnErrorCloseEnvelope() {
        plugin.onConfigChange(new PluginConfig("modify-response",
                "{\"statusCode\":201}", 1));
        MockServerWebExchange exchange = createExchange();
        exchange.getAttributes().put("gw4j:chainAbortedByPlugin", "some-waf");
        exchange.getResponse().setStatusCode(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE);

        StepVerifier.create(plugin.execute(exchange, passThroughChain())).verifyComplete();
        commit(exchange, "{\"code\":503}");

        assertEquals(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE,
                exchange.getResponse().getStatusCode(), "on_error=close 的 503 信封必须保持");
    }

    /** 上游 5xx（转发正常完成、无引擎标记）：statusCode 照常应用（本插件的核心用途）。 */
    @Test
    void statusCodeStillAppliesOnUpstreamErrorStatus() {
        plugin.onConfigChange(new PluginConfig("modify-response",
                "{\"statusCode\":201}", 1));
        MockServerWebExchange exchange = createExchange();
        exchange.getResponse().setStatusCode(org.springframework.http.HttpStatus.INTERNAL_SERVER_ERROR);

        StepVerifier.create(plugin.execute(exchange, passThroughChain())).verifyComplete();
        commit(exchange, "{\"ok\":1}");

        assertEquals(org.springframework.http.HttpStatus.CREATED,
                exchange.getResponse().getStatusCode(),
                "上游 5xx（非网关信封）上 statusCode 照常改写");
    }

    /**
     * S23-B3（票面追加①）：非标准三位状态码（209 属 2xx 但不是 HttpStatus 枚举项）也必须
     * 应用——{@code HttpStatus.valueOf(int)} 会把它当非法码 WARN 丢弃，改用
     * {@code HttpStatusCode.valueOf(int)}（任意合法三位码）。
     */
    @Test
    void nonStandardStatusCodeLike209IsApplied() {
        plugin.onConfigChange(new PluginConfig("modify-response",
                "{\"statusCode\":209}", 1));
        MockServerWebExchange exchange = createExchange();
        exchange.getResponse().setStatusCode(org.springframework.http.HttpStatus.OK);

        StepVerifier.create(plugin.execute(exchange, passThroughChain())).verifyComplete();
        commit(exchange, "{\"ok\":1}");

        assertEquals(209, exchange.getResponse().getStatusCode().value(),
                "非标准三位码必须能改写成功（HttpStatus.valueOf 会误判非法）");
    }

    /** 越界码（1000 > 999 上限）：保留 WARN 分支——不应用也不炸。 */
    @Test
    void outOfRangeStatusCodeIsStillDroppedWithWarning() {
        plugin.onConfigChange(new PluginConfig("modify-response",
                "{\"statusCode\":1000}", 1));
        MockServerWebExchange exchange = createExchange();

        StepVerifier.create(plugin.execute(exchange, passThroughChain())).verifyComplete();
        commit(exchange, "{\"ok\":1}");

        assertNull(exchange.getResponse().getStatusCode(),
                "1000 越出三位码范围，WARN 后不应用（既有口径）");
    }
}
