package fun.commons.gateway4j.plugin.builtins.cryptor;

import fun.commons.gateway4j.plugin.api.PluginChain;
import fun.commons.gateway4j.plugin.api.PluginConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import static org.junit.jupiter.api.Assertions.*;

class CryptorResponsePluginTest {

    private CryptorResponsePlugin plugin;

    @BeforeEach
    void setUp() {
        plugin = new CryptorResponsePlugin();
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
    void noEncryptFieldsPassesThrough() {
        plugin.onConfigChange(new PluginConfig("cryptor-response",
                "{\"secretKey\":\"1234567890123456\"}", 1));

        MockServerWebExchange exchange = createExchange();
        StepVerifier.create(plugin.execute(exchange, passThroughChain())).verifyComplete();
    }

    @Test
    void pluginIdAndPhase() {
        assertEquals("cryptor-response", plugin.pluginId());
        assertEquals("POST", plugin.phase());
    }

    // ==================================================================
    // S23-B2：响应体加密统一走晚绑定桥（注册工厂 + 透传，不再 mutate）
    // ==================================================================

    private static final String DECO_KEY =
            fun.commons.gateway4j.common.constant.GatewayConstants.RESPONSE_DECORATOR_FACTORY_KEY;

    /** 配置后 execute：工厂注册、原 exchange 透传；写回时工厂应用 → 字段被加密。 */
    @Test
    void encryptFieldsRegistersFactoryAndPassesExchangeThrough() {
        plugin.onConfigChange(new PluginConfig("cryptor-response",
                "{\"secretKey\":\"1234567890123456\",\"encryptFields\":[\"$.token\"]}", 1));
        MockServerWebExchange exchange = createExchange();
        exchange.getResponse().getHeaders().setContentType(
                org.springframework.http.MediaType.APPLICATION_JSON);
        java.util.concurrent.atomic.AtomicReference<org.springframework.web.server.ServerWebExchange> seen =
                new java.util.concurrent.atomic.AtomicReference<>();

        StepVerifier.create(plugin.execute(exchange, ex -> {
            seen.set(ex);
            java.util.function.Function<org.springframework.http.server.reactive.ServerHttpResponse,
                    org.springframework.http.server.reactive.ServerHttpResponse> factory =
                    (java.util.function.Function<org.springframework.http.server.reactive.ServerHttpResponse,
                            org.springframework.http.server.reactive.ServerHttpResponse>)
                            ex.getAttributes().get(DECO_KEY);
            assertNotNull(factory, "有 encryptFields 必须注册装饰工厂（晚绑定桥写回时应用）");
            org.springframework.http.server.reactive.ServerHttpResponse decorated =
                    factory.apply(ex.getResponse());
            byte[] body = "{\"token\":\"hello\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            // 写回体是 Flux（真转发链 Netty 写回即 Flux 流；transformedBodyOrSame 只聚合 Flux）
            return decorated.writeWith(reactor.core.publisher.Flux.just(
                    decorated.bufferFactory().wrap(body)));
        })).verifyComplete();

        assertSame(exchange, seen.get(), "必须透传原 exchange（不再 mutate）");
        String body = exchange.getResponse().getBodyAsString().block();
        assertNotNull(body);
        assertFalse(body.contains("hello"), "明文字段必须被加密：" + body);
        assertTrue(body.contains("token"), "字段键保留：" + body);
    }

    /** 无 encryptFields → 不注册工厂、透传（零影响锚）。 */
    @Test
    void noEncryptFieldsRegistersNoFactory() {
        plugin.onConfigChange(new PluginConfig("cryptor-response",
                "{\"secretKey\":\"1234567890123456\"}", 1));
        MockServerWebExchange exchange = createExchange();
        java.util.concurrent.atomic.AtomicReference<org.springframework.web.server.ServerWebExchange> seen =
                new java.util.concurrent.atomic.AtomicReference<>();

        StepVerifier.create(plugin.execute(exchange, ex -> {
            seen.set(ex);
            return Mono.empty();
        })).verifyComplete();

        assertSame(exchange, seen.get());
        assertNull(exchange.getAttributes().get(DECO_KEY));
    }
    // ==================================================================
    // S23-B2 F 步复核：重试重订阅只注册一次工厂（双层加密装饰器 = 客户端解一层
    // 得到的是密文，数据正确性雷）
    // ==================================================================

    /** 重订阅（同一 exchange 二次 execute）：工厂引用不变（不得再组合一层）。 */
    @Test
    void retryResubscriptionDoesNotRegisterASecondFactory() {
        plugin.onConfigChange(new PluginConfig("cryptor-response",
                "{\"secretKey\":\"1234567890123456\",\"encryptFields\":[\"$.token\"]}", 1));
        MockServerWebExchange exchange = createExchange();
        exchange.getResponse().getHeaders().setContentType(
                org.springframework.http.MediaType.APPLICATION_JSON);

        PluginChain writing = ex -> {
            java.util.function.Function<org.springframework.http.server.reactive.ServerHttpResponse,
                    org.springframework.http.server.reactive.ServerHttpResponse> factory =
                    (java.util.function.Function<org.springframework.http.server.reactive.ServerHttpResponse,
                            org.springframework.http.server.reactive.ServerHttpResponse>)
                            ex.getAttributes().get(DECO_KEY);
            return factory.apply(ex.getResponse()).writeWith(reactor.core.publisher.Flux.just(
                    ex.getResponse().bufferFactory().wrap("{\"token\":\"hello\"}".getBytes())));
        };

        StepVerifier.create(plugin.execute(exchange, writing)).verifyComplete();
        Object factoryAfterFirst = exchange.getAttributes().get(DECO_KEY);
        String body = exchange.getResponse().getBodyAsString().block();
        assertFalse(body.contains("hello"), "第一次写回加密生效：" + body);

        // 重订阅：execute 被再次调用（不重复写回，只核对工厂引用不变）
        StepVerifier.create(plugin.execute(exchange, passThroughChain())).verifyComplete();

        assertSame(factoryAfterFirst, exchange.getAttributes().get(DECO_KEY),
                "重订阅不得再组合第二层加密工厂（双层加密 = 客户端解一层得到密文）");
    }
}
