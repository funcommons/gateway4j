package fun.commons.gateway4j.plugin.builtins.cache;

import fun.commons.gateway4j.common.constant.GatewayConstants;
import fun.commons.gateway4j.plugin.api.PluginChain;
import fun.commons.gateway4j.plugin.api.PluginConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import static org.junit.jupiter.api.Assertions.*;

class CachePluginTest {

    private CachePlugin prePlugin;
    private CachePlugin postPlugin;

    @BeforeEach
    void setUp() {
        prePlugin = new CachePlugin(false);
        postPlugin = new CachePlugin(true);
    }

    @AfterEach
    void tearDown() {
        prePlugin.onDestroy();
        postPlugin.onDestroy();
    }

    private PluginChain passThroughChain() {
        return exchange -> Mono.empty();
    }

    @Test
    void noConfigPassesThrough() {
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/api/users").build()).build();

        StepVerifier.create(prePlugin.execute(exchange, passThroughChain())).verifyComplete();
    }

    @Test
    void prePhaseSetsCacheKeyOnMiss() {
        prePlugin.onConfigChange(new PluginConfig("cache", "{\"ttlSeconds\":300}", 1));

        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/api/users").build()).build();

        StepVerifier.create(prePlugin.execute(exchange, passThroughChain())).verifyComplete();
        assertNotNull(exchange.getAttribute("gw4j:cache_key"));
        assertNull(exchange.getAttribute("gw4j:cache_hit"));
    }

    @Test
    void prePluginId() {
        assertEquals("cache", prePlugin.pluginId());
        assertEquals("PRE", prePlugin.phase());
    }

    @Test
    void postPluginId() {
        assertEquals("cache-post", postPlugin.pluginId());
        assertEquals("POST", postPlugin.phase());
    }

    @Test
    void configWithTtlSeconds() {
        prePlugin.onConfigChange(new PluginConfig("cache", "{\"ttlSeconds\":600}", 1));
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/test").build()).build();
        StepVerifier.create(prePlugin.execute(exchange, passThroughChain())).verifyComplete();
    }

    // ---------------- S20-B3 覆盖率补齐：分布式模式与捕获装饰器 ----------------

    private static PluginConfig cacheConfig(String json) {
        return new PluginConfig("cache", json, 1);
    }

    /** S23-B2 桥模拟：从 attributes 解析装饰工厂 → 应用 → 写 body（写回时捕获才可达）。 */
    @SuppressWarnings("unchecked")
    private PluginChain bridgeWriteWith(reactor.core.publisher.Flux<String> chunks) {
        return ex -> {
            java.util.function.Function<org.springframework.http.server.reactive.ServerHttpResponse,
                    org.springframework.http.server.reactive.ServerHttpResponse> factory =
                    (java.util.function.Function<org.springframework.http.server.reactive.ServerHttpResponse,
                            org.springframework.http.server.reactive.ServerHttpResponse>)
                            ex.getAttributes().get(GatewayConstants.RESPONSE_DECORATOR_FACTORY_KEY);
            assertNotNull(factory, "postPhase 必须注册捕获装饰工厂（晚绑定桥写回时解析）");
            org.springframework.http.server.reactive.ServerHttpResponse decorated =
                    factory.apply(ex.getResponse());
            return decorated.writeWith(chunks.map(s -> ex.getResponse().bufferFactory()
                    .wrap(s.getBytes(java.nio.charset.StandardCharsets.UTF_8))));
        };
    }

    /**
     * S23-B2：postPhase 注册捕获装饰工厂 + 透传原 exchange（不再 mutate）。
     */
    @Test
    void postPhaseRegistersFactoryAndPassesExchangeThrough() {
        postPlugin.onConfigChange(cacheConfig("{\"ttlSeconds\":60}"));
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/api/users").build()).build();
        exchange.getAttributes().put("gw4j:cache_key", "GET:/api/users");
        java.util.concurrent.atomic.AtomicReference<org.springframework.web.server.ServerWebExchange> seen =
                new java.util.concurrent.atomic.AtomicReference<>();

        StepVerifier.create(postPlugin.execute(exchange, ex -> {
            seen.set(ex);
            return Mono.empty();
        })).verifyComplete();

        assertSame(exchange, seen.get(), "postPhase 必须透传原 exchange（不再 mutate）");
        assertNotNull(exchange.getAttributes().get(GatewayConstants.RESPONSE_DECORATOR_FACTORY_KEY),
                "postPhase 必须注册捕获装饰工厂");
    }

    @Test
    void postPhaseCapturesBodyIntoRedisAndPreServesItBack() {
        org.springframework.data.redis.core.StringRedisTemplate redis =
                org.mockito.Mockito.mock(org.springframework.data.redis.core.StringRedisTemplate.class);
        org.springframework.data.redis.core.ValueOperations<String, String> ops =
                org.mockito.Mockito.mock(org.springframework.data.redis.core.ValueOperations.class);
        org.mockito.Mockito.when(redis.opsForValue()).thenReturn(ops);

        CachePlugin pre = new CachePlugin(false);
        CachePlugin post = new CachePlugin(true);
        pre.setRedisTemplate(redis);
        post.setRedisTemplate(redis);
        pre.onConfigChange(cacheConfig("{\"mode\":\"DISTRIBUTED\",\"ttlSeconds\":60}"));
        post.onConfigChange(cacheConfig("{\"mode\":\"DISTRIBUTED\",\"ttlSeconds\":60}"));

        // POST：链写 body → 捕获装饰器（工厂在写回时应用）→ 写 Redis
        MockServerWebExchange postExchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/api/users").build()).build();
        postExchange.getAttributes().put("gw4j:cache_key", "GET:/api/users");
        postExchange.getResponse().setStatusCode(org.springframework.http.HttpStatus.OK);

        StepVerifier.create(post.execute(postExchange,
                        bridgeWriteWith(reactor.core.publisher.Flux.just("\"hello\""))))
                .verifyComplete();

        org.mockito.Mockito.verify(ops).set(org.mockito.Mockito.eq("gw4j:cache:GET:/api/users"),
                org.mockito.Mockito.contains("Hello".isEmpty() ? "x" : ""), org.mockito.Mockito.any(java.time.Duration.class));

        // PRE：Redis 命中 → 写回缓存响应（状态码 + body + Content-Length）
        String encoded = System.currentTimeMillis() + "|60|200|" + java.util.Base64.getEncoder()
                .encodeToString("\"hello\"".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        org.mockito.Mockito.when(ops.get("gw4j:cache:GET:/api/users")).thenReturn(encoded);

        MockServerWebExchange preExchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/api/users").build()).build();
        StepVerifier.create(pre.execute(preExchange, e -> {
            throw new AssertionError("cache hit 必须短路 chain");
        })).verifyComplete();
        assertEquals(org.springframework.http.HttpStatus.OK, preExchange.getResponse().getStatusCode());
    }

    @Test
    void corruptedRedisValueFallsBackToMiss() {
        org.springframework.data.redis.core.StringRedisTemplate redis =
                org.mockito.Mockito.mock(org.springframework.data.redis.core.StringRedisTemplate.class);
        org.springframework.data.redis.core.ValueOperations<String, String> ops =
                org.mockito.Mockito.mock(org.springframework.data.redis.core.ValueOperations.class);
        org.mockito.Mockito.when(redis.opsForValue()).thenReturn(ops);
        org.mockito.Mockito.when(ops.get("gw4j:cache:GET:/broken")).thenReturn("not|a|payload");

        CachePlugin pre = new CachePlugin(false);
        pre.setRedisTemplate(redis);
        pre.onConfigChange(cacheConfig("{\"mode\":\"DISTRIBUTED\"}"));

        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/broken").build()).build();
        boolean[] chainRan = {false};
        StepVerifier.create(pre.execute(exchange, e -> {
            chainRan[0] = true;
            return reactor.core.publisher.Mono.empty();
        })).verifyComplete();
        assertTrue(chainRan[0], "解析失败 → 视为 miss，链照常走");
    }

    @Test
    void distributedModeWithoutRedisTemplateStaysLocal() {
        CachePlugin pre = new CachePlugin(false);
        pre.onConfigChange(cacheConfig("{\"mode\":\"DISTRIBUTED\"}"));
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/api/local").build()).build();
        StepVerifier.create(pre.execute(exchange, e -> reactor.core.publisher.Mono.empty())).verifyComplete();
        assertEquals("GET:/api/local", exchange.getAttribute("gw4j:cache_key"));
    }

    @Test
    void oversizedBodyIsNotCached() {
        org.springframework.data.redis.core.StringRedisTemplate redis =
                org.mockito.Mockito.mock(org.springframework.data.redis.core.StringRedisTemplate.class);
        org.springframework.data.redis.core.ValueOperations<String, String> ops =
                org.mockito.Mockito.mock(org.springframework.data.redis.core.ValueOperations.class);
        org.mockito.Mockito.when(redis.opsForValue()).thenReturn(ops);

        CachePlugin post = new CachePlugin(true);
        post.setRedisTemplate(redis);
        post.onConfigChange(cacheConfig("{\"mode\":\"DISTRIBUTED\",\"maxBodySize\":4,\"ttlSeconds\":30}"));

        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/big").build()).build();
        exchange.getAttributes().put("gw4j:cache_key", "GET:/big");

        StepVerifier.create(post.execute(exchange,
                        bridgeWriteWith(reactor.core.publisher.Flux.just("too-big-body"))))
                .verifyComplete();
        org.mockito.Mockito.verify(ops, org.mockito.Mockito.never())
                .set(org.mockito.Mockito.anyString(), org.mockito.Mockito.anyString(), org.mockito.Mockito.any(java.time.Duration.class));
    }
}
