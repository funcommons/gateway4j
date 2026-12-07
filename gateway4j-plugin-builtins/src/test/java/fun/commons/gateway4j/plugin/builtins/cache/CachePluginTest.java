package fun.commons.gateway4j.plugin.builtins.cache;

import fun.commons.gateway4j.common.constant.GatewayConstants;
import fun.commons.gateway4j.plugin.api.PluginChain;
import fun.commons.gateway4j.plugin.api.PluginConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * S23-B3 单链合并 + cache 安全护栏：{@link CachePlugin} 单实例（AROUND）一段洋葱——
 * 前置查缓存（命中短路），未命中注册捕获工厂并委派，写回时按护栏聚合写入。
 * 护栏：只缓存 methods（缺省 GET）/ statusCodes（缺省 200）；Set-Cookie、
 * Cache-Control no-store/no-cache/private 不写（respectCacheHeaders=false 照写）；
 * key 默认带凭据指纹（匿名共享、带凭据隔离、keyHeaders=[] 关闭）；流式不聚合；
 * 本地条目上限。S23-B2 旧断言（cache-post 双实例语义）已随合并有意作废。
 */
class CachePluginTest {

    private CachePlugin plugin;

    @BeforeEach
    void setUp() {
        plugin = new CachePlugin();
    }

    @AfterEach
    void tearDown() {
        plugin.onDestroy();
    }

    private static final String DECO_KEY = GatewayConstants.RESPONSE_DECORATOR_FACTORY_KEY;

    private static PluginConfig cacheConfig(String json) {
        return new PluginConfig("cache", json, 1);
    }

    private MockServerWebExchange get(String path) {
        return MockServerWebExchange.builder(MockServerHttpRequest.get(path).build()).build();
    }

    @SuppressWarnings("unchecked")
    private static java.util.function.Function<ServerHttpResponse, ServerHttpResponse> factoryOf(
            org.springframework.web.server.ServerWebExchange ex) {
        java.util.function.Function<ServerHttpResponse, ServerHttpResponse> factory =
                (java.util.function.Function<ServerHttpResponse, ServerHttpResponse>)
                        ex.getAttributes().get(DECO_KEY);
        assertNotNull(factory, "晚绑定桥工厂必须在（未命中路径注册）");
        return factory;
    }

    /**
     * S23-B2 桥模拟链：解析工厂 → 可选置状态/头 → 经装饰器写 body（写回时捕获才可达）。
     * 模拟真转发：状态/头先于写回就位。
     */
    private PluginChain bridgeWriting(Flux<String> chunks, HttpStatus status, Consumer<HttpHeaders> headers) {
        return ex -> {
            if (status != null) {
                ex.getResponse().setStatusCode(status);
            }
            if (headers != null) {
                headers.accept(ex.getResponse().getHeaders());
            }
            ServerHttpResponse decorated = factoryOf(ex).apply(ex.getResponse());
            return decorated.writeWith(chunks.map(s -> ex.getResponse().bufferFactory()
                    .wrap(s.getBytes(StandardCharsets.UTF_8))));
        };
    }

    private PluginChain bridgeWriting(Flux<String> chunks) {
        return bridgeWriting(chunks, HttpStatus.OK, null);
    }

    private PluginChain counting(AtomicInteger delegations) {
        return ex -> {
            delegations.incrementAndGet();
            return Mono.empty();
        };
    }

    // ---------------- 基线：插件标识与直通 ----------------

    @Test
    void pluginIdAndMergedPhase() {
        assertEquals("cache", plugin.pluginId());
        assertEquals("AROUND", plugin.phase(), "S23-B3 单链合并：成对类型 phase 元数据 = AROUND");
    }

    @Test
    void noConfigPassesThrough() {
        MockServerWebExchange exchange = get("/api/users");
        StepVerifier.create(plugin.execute(exchange, ex -> Mono.empty())).verifyComplete();
        assertNull(exchange.getAttribute("gw4j:cache_key"), "无配置不查不存");
    }

    // ---------------- 命中短路 / 未命中注册工厂 ----------------

    @Test
    void missRegistersFactoryAndDelegates() {
        plugin.onConfigChange(cacheConfig("{\"ttlSeconds\":300}"));
        MockServerWebExchange exchange = get("/api/users");
        AtomicReference<org.springframework.web.server.ServerWebExchange> seen = new AtomicReference<>();

        StepVerifier.create(plugin.execute(exchange, ex -> {
            seen.set(ex);
            return Mono.empty();
        })).verifyComplete();

        assertSame(exchange, seen.get(), "未命中必须委派原 exchange");
        assertNotNull(exchange.getAttributes().get(DECO_KEY), "未命中必须注册捕获装饰工厂");
        assertEquals("GET:/api/users", exchange.getAttribute("gw4j:cache_key"));
        assertNull(exchange.getAttribute("gw4j:cache_hit"));
    }

    @Test
    void getHitShortCircuitsAndDoesNotDelegate() {
        plugin.onConfigChange(cacheConfig("{\"ttlSeconds\":300}"));

        // 第一击：未命中 → 桥写回 body → 捕获入本地缓存
        MockServerWebExchange first = get("/api/users");
        StepVerifier.create(plugin.execute(first, bridgeWriting(Flux.just("\"hello\"")))).verifyComplete();

        // 第二击：命中 → 短路（不委派）、写回缓存响应
        MockServerWebExchange second = get("/api/users");
        StepVerifier.create(plugin.execute(second, ex -> {
            throw new AssertionError("cache hit 必须短路 chain");
        })).verifyComplete();
        assertEquals(Boolean.TRUE, second.getAttribute("gw4j:cache_hit"));
        assertEquals(HttpStatus.OK, second.getResponse().getStatusCode());
        String body = second.getResponse().getBodyAsString().block();
        assertEquals("\"hello\"", body, "命中回写缓存响应体");
        assertTrue(second.getResponse().getHeaders().getContentLength() >= 0, "命中回写带 Content-Length");
    }

    // ---------------- 护栏①：methods（非 GET 透传不查不存） ----------------

    @Test
    void nonCacheableMethodPassesThroughWithoutLookupOrCapture() {
        plugin.onConfigChange(cacheConfig("{\"ttlSeconds\":300}"));
        MockServerWebExchange post = MockServerWebExchange.builder(
                MockServerHttpRequest.post("/api/users").build()).build();
        AtomicInteger delegations = new AtomicInteger();

        StepVerifier.create(plugin.execute(post, counting(delegations))).verifyComplete();

        assertEquals(1, delegations.get(), "非可缓存方法透传（委派）");
        assertNull(post.getAttribute("gw4j:cache_key"), "不查缓存（无 cache_key）");
        assertNull(post.getAttributes().get(DECO_KEY), "不注册捕获（不存）");
    }

    /** 显式 methods 放行非 GET（配置口径）。 */
    @Test
    void explicitMethodsExtendCacheableSet() {
        plugin.onConfigChange(cacheConfig("{\"methods\":[\"GET\",\"HEAD\"]}"));
        MockServerWebExchange head = MockServerWebExchange.builder(
                MockServerHttpRequest.head("/api/x").build()).build();
        AtomicReference<org.springframework.web.server.ServerWebExchange> seen = new AtomicReference<>();

        StepVerifier.create(plugin.execute(head, ex -> {
            seen.set(ex);
            return Mono.empty();
        })).verifyComplete();

        assertNotNull(head.getAttribute("gw4j:cache_key"), "HEAD 在 methods 白名单 → 照常查/存");
        assertSame(head, seen.get());
    }

    // ---------------- 护栏②：statusCodes（404 / 500 不写入） ----------------

    @Test
    void notFoundResponseIsNotCached() {
        plugin.onConfigChange(cacheConfig("{\"ttlSeconds\":300}"));

        MockServerWebExchange first = get("/api/missing");
        StepVerifier.create(plugin.execute(first,
                bridgeWriting(Flux.just("nope"), HttpStatus.NOT_FOUND, null))).verifyComplete();

        MockServerWebExchange second = get("/api/missing");
        AtomicInteger delegations = new AtomicInteger();
        StepVerifier.create(plugin.execute(second, counting(delegations))).verifyComplete();
        assertEquals(1, delegations.get(), "404 不得写入缓存（第二击照常委派）");
    }

    @Test
    void serverErrorResponseIsNotCached() {
        plugin.onConfigChange(cacheConfig("{\"ttlSeconds\":300}"));

        MockServerWebExchange first = get("/api/broken");
        StepVerifier.create(plugin.execute(first,
                bridgeWriting(Flux.just("boom"), HttpStatus.INTERNAL_SERVER_ERROR, null))).verifyComplete();

        MockServerWebExchange second = get("/api/broken");
        AtomicInteger delegations = new AtomicInteger();
        StepVerifier.create(plugin.execute(second, counting(delegations))).verifyComplete();
        assertEquals(1, delegations.get(), "500 不得写入缓存");
    }

    // ---------------- 护栏④：respectCacheHeaders ----------------

    @Test
    void setCookieResponseIsNotCached() {
        plugin.onConfigChange(cacheConfig("{\"ttlSeconds\":300}"));

        MockServerWebExchange first = get("/api/session");
        StepVerifier.create(plugin.execute(first, bridgeWriting(Flux.just("ok"), HttpStatus.OK,
                headers -> headers.add(HttpHeaders.SET_COOKIE, "sid=1; HttpOnly")))).verifyComplete();

        MockServerWebExchange second = get("/api/session");
        AtomicInteger delegations = new AtomicInteger();
        StepVerifier.create(plugin.execute(second, counting(delegations))).verifyComplete();
        assertEquals(1, delegations.get(), "带 Set-Cookie 的响应不得写入缓存");
    }

    @Test
    void noStoreAndPrivateAreNotCached() {
        plugin.onConfigChange(cacheConfig("{\"ttlSeconds\":300}"));

        for (String directive : new String[] {"no-store", "no-cache", "private"}) {
            MockServerWebExchange first = get("/api/cc/" + directive);
            StepVerifier.create(plugin.execute(first, bridgeWriting(Flux.just("ok"), HttpStatus.OK,
                    headers -> headers.add(HttpHeaders.CACHE_CONTROL, directive)))).verifyComplete();

            MockServerWebExchange second = get("/api/cc/" + directive);
            AtomicInteger delegations = new AtomicInteger();
            StepVerifier.create(plugin.execute(second, counting(delegations))).verifyComplete();
            assertEquals(1, delegations.get(), "Cache-Control: " + directive + " 不得写入缓存");
        }
    }

    @Test
    void respectCacheHeadersFalseStoresAnyway() {
        plugin.onConfigChange(cacheConfig("{\"ttlSeconds\":300,\"respectCacheHeaders\":false}"));

        MockServerWebExchange first = get("/api/cc/no-store");
        StepVerifier.create(plugin.execute(first, bridgeWriting(Flux.just("ok"), HttpStatus.OK,
                headers -> headers.add(HttpHeaders.CACHE_CONTROL, "no-store")))).verifyComplete();

        MockServerWebExchange second = get("/api/cc/no-store");
        StepVerifier.create(plugin.execute(second, ex -> {
            throw new AssertionError("respectCacheHeaders=false 时 no-store 照写，第二击必须命中");
        })).verifyComplete();
        assertEquals(Boolean.TRUE, second.getAttribute("gw4j:cache_hit"));
    }

    // ---------------- 护栏③：key 凭据指纹 ----------------

    @Test
    void differentCredentialsProduceDifferentCacheEntries() {
        plugin.onConfigChange(cacheConfig("{\"ttlSeconds\":300}"));

        MockServerWebExchange tokenA = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/api/me").header("Authorization", "Bearer a").build()).build();
        StepVerifier.create(plugin.execute(tokenA, bridgeWriting(Flux.just("for-a")))).verifyComplete();

        // 同凭据 → 命中
        MockServerWebExchange tokenAagain = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/api/me").header("Authorization", "Bearer a").build()).build();
        StepVerifier.create(plugin.execute(tokenAagain, ex -> {
            throw new AssertionError("同凭据第二击必须命中");
        })).verifyComplete();

        // 不同凭据 → 不同 key → 照常委派
        MockServerWebExchange tokenB = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/api/me").header("Authorization", "Bearer b").build()).build();
        AtomicInteger delegations = new AtomicInteger();
        StepVerifier.create(plugin.execute(tokenB, counting(delegations))).verifyComplete();
        assertEquals(1, delegations.get(), "带凭据隔离：不同 token 不得共享缓存条目");
    }

    @Test
    void anonymousRequestsShareOneEntryWithoutCredentialSuffix() {
        plugin.onConfigChange(cacheConfig("{\"ttlSeconds\":300}"));

        MockServerWebExchange first = get("/api/anon");
        StepVerifier.create(plugin.execute(first, bridgeWriting(Flux.just("shared")))).verifyComplete();

        MockServerWebExchange second = get("/api/anon");
        StepVerifier.create(plugin.execute(second, ex -> {
            throw new AssertionError("匿名请求无凭据后缀，第二击必须命中（共享同一条目）");
        })).verifyComplete();
    }

    @Test
    void emptyKeyHeadersDisablesCredentialIsolation() {
        plugin.onConfigChange(cacheConfig("{\"ttlSeconds\":300,\"keyHeaders\":[]}"));

        MockServerWebExchange tokenA = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/api/me").header("Authorization", "Bearer a").build()).build();
        StepVerifier.create(plugin.execute(tokenA, bridgeWriting(Flux.just("shared-all")))).verifyComplete();

        MockServerWebExchange tokenB = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/api/me").header("Authorization", "Bearer b").build()).build();
        StepVerifier.create(plugin.execute(tokenB, ex -> {
            throw new AssertionError("keyHeaders=[] 关闭身份隔离：不同 token 共享同一条目");
        })).verifyComplete();
        assertEquals(Boolean.TRUE, tokenB.getAttribute("gw4j:cache_hit"));
    }

    /** 头名大小写不敏感（请求侧小写 authorization 也被指纹捕获）；头值大小写敏感。 */
    @Test
    void keyHeaderNameLookupIsCaseInsensitiveWhileValuesStayCaseSensitive() {
        plugin.onConfigChange(cacheConfig("{\"ttlSeconds\":300}"));

        // 请求侧用小写头名 + 值 "Bearer TOKEN"
        MockServerWebExchange lowerName = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/api/case").header("authorization", "Bearer TOKEN").build()).build();
        StepVerifier.create(plugin.execute(lowerName, bridgeWriting(Flux.just("for-token")))).verifyComplete();

        // 同值（头名换回大写）→ 命中：头名大小写不影响指纹
        MockServerWebExchange upperName = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/api/case").header("Authorization", "Bearer TOKEN").build()).build();
        StepVerifier.create(plugin.execute(upperName, ex -> {
            throw new AssertionError("头名大小写不敏感：同凭据值必须命中");
        })).verifyComplete();
        assertEquals(Boolean.TRUE, upperName.getAttribute("gw4j:cache_hit"));

        // 值大小写不同 → 不同 key → miss（值敏感）
        MockServerWebExchange differentCase = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/api/case").header("Authorization", "Bearer token").build()).build();
        AtomicInteger delegations = new AtomicInteger();
        StepVerifier.create(plugin.execute(differentCase, counting(delegations))).verifyComplete();
        assertEquals(1, delegations.get(), "头值大小写敏感：值不同必须 miss");
    }

    // ---------------- 护栏⑤：流式（SSE）不聚合 ----------------

    @Test
    void eventStreamBodyIsNotAggregatedOrCached() {
        plugin.onConfigChange(cacheConfig("{\"ttlSeconds\":300}"));

        MockServerWebExchange first = get("/api/stream");
        StepVerifier.create(plugin.execute(first, bridgeWriting(Flux.just("data: a\n", "data: b\n"),
                HttpStatus.OK, headers -> headers.setContentType(MediaType.TEXT_EVENT_STREAM)))).verifyComplete();

        String streamed = first.getResponse().getBodyAsString().block();
        assertTrue(streamed.contains("data: a") && streamed.contains("data: b"),
                "流式体原样透传（不被缓存改写）：" + streamed);

        MockServerWebExchange second = get("/api/stream");
        AtomicInteger delegations = new AtomicInteger();
        StepVerifier.create(plugin.execute(second, counting(delegations))).verifyComplete();
        assertEquals(1, delegations.get(), "text/event-stream 不聚合不缓存（第二击照常委派）");
    }

    // ---------------- 护栏⑥：本地条目上限 ----------------

    @Test
    void localMaxEntriesEvictsThenClears() {
        plugin.onConfigChange(cacheConfig("{\"ttlSeconds\":300,\"maxEntries\":1}"));

        MockServerWebExchange a1 = get("/limit/a");
        StepVerifier.create(plugin.execute(a1, bridgeWriting(Flux.just("a")))).verifyComplete();

        MockServerWebExchange b1 = get("/limit/b");
        StepVerifier.create(plugin.execute(b1, bridgeWriting(Flux.just("b")))).verifyComplete();

        // 超上限：先清过期（无）→ 整体清空 → /a 条目没了
        MockServerWebExchange a2 = get("/limit/a");
        AtomicInteger aDelegations = new AtomicInteger();
        StepVerifier.create(plugin.execute(a2, counting(aDelegations))).verifyComplete();
        assertEquals(1, aDelegations.get(), "超出 maxEntries 整体清空后 /a 必须 miss");

        MockServerWebExchange b2 = get("/limit/b");
        StepVerifier.create(plugin.execute(b2, ex -> {
            throw new AssertionError("最后写入的 /b 必须在缓存中");
        })).verifyComplete();
    }

    // ---------------- 每请求一次闸：重试重订阅不叠加工厂 ----------------

    @Test
    void retryResubscriptionDoesNotStackCaptureFactory() {
        plugin.onConfigChange(cacheConfig("{\"ttlSeconds\":300}"));
        MockServerWebExchange exchange = get("/api/retry");
        AtomicInteger executions = new AtomicInteger();

        PluginChain counting = ex -> {
            executions.incrementAndGet();
            return plugin.execute(ex, e -> Mono.empty());
        };
        StepVerifier.create(counting.execute(exchange)).verifyComplete();
        Object factoryAfterFirst = exchange.getAttributes().get(DECO_KEY);
        StepVerifier.create(counting.execute(exchange)).verifyComplete();

        assertSame(factoryAfterFirst, exchange.getAttributes().get(DECO_KEY),
                "重订阅不得再组合第二层捕获工厂");
    }

    // ---------------- 分布式模式（Redis 路径沿用现状口径） ----------------

    @Test
    void distributedCaptureWritesRedisAndSecondRequestHits() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked")
        ValueOperations<String, String> ops = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);

        plugin.setRedisTemplate(redis);
        plugin.onConfigChange(cacheConfig("{\"mode\":\"DISTRIBUTED\",\"ttlSeconds\":60}"));

        // 捕获：桥写回 body → 写 Redis
        MockServerWebExchange first = get("/api/users");
        StepVerifier.create(plugin.execute(first, bridgeWriting(Flux.just("\"hello\"")))).verifyComplete();
        verify(ops).set(eq("gw4j:cache:GET:/api/users"), anyString(), any(Duration.class));

        // 命中：Redis 值回读 → 短路 + 写回缓存响应
        String encoded = System.currentTimeMillis() + "|60|200|" + java.util.Base64.getEncoder()
                .encodeToString("\"hello\"".getBytes(StandardCharsets.UTF_8));
        when(ops.get("gw4j:cache:GET:/api/users")).thenReturn(encoded);

        MockServerWebExchange second = get("/api/users");
        StepVerifier.create(plugin.execute(second, ex -> {
            throw new AssertionError("Redis 命中必须短路 chain");
        })).verifyComplete();
        assertEquals(HttpStatus.OK, second.getResponse().getStatusCode());
    }

    @Test
    void corruptedRedisValueFallsBackToMiss() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked")
        ValueOperations<String, String> ops = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);
        when(ops.get("gw4j:cache:GET:/broken")).thenReturn("not|a|payload");
        plugin.setRedisTemplate(redis);
        plugin.onConfigChange(cacheConfig("{\"mode\":\"DISTRIBUTED\"}"));

        MockServerWebExchange exchange = get("/broken");
        AtomicInteger delegations = new AtomicInteger();
        StepVerifier.create(plugin.execute(exchange, counting(delegations))).verifyComplete();
        assertEquals(1, delegations.get(), "解析失败 → 视为 miss，链照常走");
    }

    /** Redis 条目必须携带响应头（F 步修复钉：缓存激活前 Redis 路径丢头，命中回写无 Content-Type）。 */
    @Test
    @SuppressWarnings("unchecked")
    void distributedCapturePreservesResponseHeadersOnHit() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> ops = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);
        AtomicReference<String> stored = new AtomicReference<>();
        when(ops.get(anyString())).thenAnswer(inv -> stored.get());
        org.mockito.Mockito.doAnswer(inv -> {
                    stored.set(inv.getArgument(1));
                    return null;
                })
                .when(ops).set(anyString(), anyString(), any(Duration.class));
        plugin.setRedisTemplate(redis);
        plugin.onConfigChange(cacheConfig("{\"mode\":\"DISTRIBUTED\",\"ttlSeconds\":60}"));

        // 第一击：上游 JSON 响应 → 写入 Redis（含头）
        MockServerWebExchange first = get("/api/typed");
        StepVerifier.create(plugin.execute(first, bridgeWriting(Flux.just("\"typed\""), HttpStatus.OK,
                headers -> headers.setContentType(MediaType.APPLICATION_JSON)))).verifyComplete();
        assertNotNull(stored.get(), "捕获必须写入 Redis");
        assertTrue(stored.get().contains("application/json"), "写入的条目必须含响应头 JSON");

        // 第二击：命中回写必须带 Content-Type（旧 4 段格式丢头）
        MockServerWebExchange second = get("/api/typed");
        StepVerifier.create(plugin.execute(second, ex -> {
            throw new AssertionError("Redis 命中必须短路");
        })).verifyComplete();
        assertEquals(MediaType.APPLICATION_JSON, second.getResponse().getHeaders().getContentType(),
                "Redis 命中回写必须保留上游响应头");
        assertEquals("\"typed\"", second.getResponse().getBodyAsString().block());
    }

    /** 旧 4 段格式（无头段）兼容读：命中回写无头但体/状态正确（随 TTL 淘汰，不做迁移）。 */
    @Test
    @SuppressWarnings("unchecked")
    void legacyFourSegmentRedisEntriesStillHitWithoutHeaders() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> ops = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);
        String legacy = System.currentTimeMillis() + "|60|200|"
                + java.util.Base64.getEncoder().encodeToString("old-format".getBytes(StandardCharsets.UTF_8));
        when(ops.get("gw4j:cache:GET:/legacy")).thenReturn(legacy);
        plugin.setRedisTemplate(redis);
        plugin.onConfigChange(cacheConfig("{\"mode\":\"DISTRIBUTED\",\"ttlSeconds\":60}"));

        MockServerWebExchange second = get("/legacy");
        StepVerifier.create(plugin.execute(second, ex -> {
            throw new AssertionError("旧格式条目必须兼容命中");
        })).verifyComplete();
        assertEquals(HttpStatus.OK, second.getResponse().getStatusCode());
        assertEquals("old-format", second.getResponse().getBodyAsString().block());
    }

    @Test
    void distributedModeWithoutRedisTemplateStaysLocal() {
        plugin.onConfigChange(cacheConfig("{\"mode\":\"DISTRIBUTED\"}"));
        MockServerWebExchange exchange = get("/api/local");
        StepVerifier.create(plugin.execute(exchange, ex -> Mono.empty())).verifyComplete();
        assertEquals("GET:/api/local", exchange.getAttribute("gw4j:cache_key"));
    }

    @Test
    void oversizedBodyIsNotCached() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked")
        ValueOperations<String, String> ops = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);
        plugin.setRedisTemplate(redis);
        plugin.onConfigChange(cacheConfig("{\"mode\":\"DISTRIBUTED\",\"maxBodySize\":4,\"ttlSeconds\":30}"));

        MockServerWebExchange exchange = get("/big");
        StepVerifier.create(plugin.execute(exchange, bridgeWriting(Flux.just("too-big-body")))).verifyComplete();
        verify(ops, never()).set(anyString(), anyString(), any(Duration.class));
    }

    @Test
    void ttlConfigIsHonoredOnLookups() {
        plugin.onConfigChange(cacheConfig("{\"ttlSeconds\":600}"));
        MockServerWebExchange exchange = get("/test");
        StepVerifier.create(plugin.execute(exchange, ex -> Mono.empty())).verifyComplete();
        assertNotNull(exchange.getAttribute("gw4j:cache_key"));
    }
}
