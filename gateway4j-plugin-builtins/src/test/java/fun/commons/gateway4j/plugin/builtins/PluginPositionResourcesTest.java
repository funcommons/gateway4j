package fun.commons.gateway4j.plugin.builtins;

import com.alibaba.csp.sentinel.slots.block.degrade.DegradeRuleManager;
import com.alibaba.csp.sentinel.slots.block.flow.FlowRuleManager;
import fun.commons.gateway4j.common.constant.GatewayConstants;
import fun.commons.gateway4j.plugin.api.DefaultPluginContext;
import fun.commons.gateway4j.plugin.api.PluginChain;
import fun.commons.gateway4j.plugin.api.PluginConfig;
import fun.commons.gateway4j.plugin.api.PluginContext;
import fun.commons.gateway4j.plugin.builtins.cache.CachePlugin;
import fun.commons.gateway4j.plugin.builtins.circuitbreaker.CircuitBreakerPlugin;
import fun.commons.gateway4j.plugin.builtins.dingtalk.DingTalkPlugin;
import fun.commons.gateway4j.plugin.builtins.oauth2.OAuth2Plugin;
import fun.commons.gateway4j.plugin.builtins.ratelimit.RateLimitPlugin;
import fun.commons.gateway4j.plugin.builtins.retry.RetryPlugin;
import fun.commons.gateway4j.plugin.builtins.sentinel.SentinelPlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * S24-B5 位置模型契约（ADR-023 / 契约 §16.7 目标模型 6）：<b>资源类</b>内置插件改为
 * 执行期按位置取生效配置——资源按生效配置各建一份（键 = 配置串），不同配置的位置互不
 * 共享资源；旧签名退回定义配置（兜底语义）。本测试钉行为不变量：
 * <ul>
 *   <li>cache：两配置互不命中；Redis key 带生效配置串稳定哈希；maxEntries 按位置读；</li>
 *   <li>rate-limiter：两配置不互借令牌桶（本地桶键 / 分布式 Redis 键都带 limit/period）；</li>
 *   <li>circuit-breaker：两配置两实例（键 = routeId + 配置串哈希）；</li>
 *   <li>sentinel：resourceMode 跟随位置配置、规则只取定义配置（JVM 全局，覆盖不生效）；</li>
 *   <li>retry：无资源，只迁读点（retryCount 等跟随位置配置）；</li>
 *   <li>oauth2 / dingtalk：WebClient 按配置串缓存（反射观察池），行为跟随位置配置。</li>
 * </ul>
 */
class PluginPositionResourcesTest {

    private static final String ROUTE_ID_KEY = GatewayConstants.ROUTE_ID_KEY;
    private static final String CACHE_HIT_ATTR = GatewayConstants.PLUGIN_CONTEXT_PREFIX + "cache_hit";
    private static final String DECO_KEY = GatewayConstants.RESPONSE_DECORATOR_FACTORY_KEY;
    private static final PluginChain PASS_THROUGH = exchange -> Mono.empty();
    private static final String BROWSER_ACCEPT = "text/html";

    // ------------------------------------------------------------------
    // 公共手脚架
    // ------------------------------------------------------------------

    private static MockServerWebExchange get(String path, String... headers) {
        MockServerHttpRequest.BaseBuilder<?> builder = MockServerHttpRequest.get(path);
        for (int i = 0; i < headers.length; i += 2) {
            builder.header(headers[i], headers[i + 1]);
        }
        return MockServerWebExchange.builder(builder.build()).build();
    }

    /** 携带生效配置的链位置 ctx（引擎 ConfiguredPlugin 的 withConfig 视图等价形态）。 */
    private static PluginContext ctx(MockServerWebExchange exchange, String effectiveJson) {
        return new DefaultPluginContext(exchange, new PluginConfig("p", effectiveJson, 2));
    }

    private static PluginChain counting(AtomicInteger delegations) {
        return ex -> {
            delegations.incrementAndGet();
            return Mono.empty();
        };
    }

    private static PluginChain failAlways(AtomicInteger attempts) {
        return ex -> Mono.defer(() -> {
            attempts.incrementAndGet();
            return Mono.error(new java.net.ConnectException("down"));
        });
    }

    /** 模拟晚绑定桥：先置 200（可缓存闸），桥写回 body（捕获装饰器在写回时刻聚合入缓存）。 */
    private static PluginChain bridgeWriting(MockServerWebExchange exchange, Flux<String> chunks) {
        return ex -> {
            ex.getResponse().setStatusCode(HttpStatus.OK);
            ServerHttpResponse decorated = factoryOf(ex).apply(ex.getResponse());
            return decorated.writeWith(chunks.map(s -> ex.getResponse().bufferFactory()
                    .wrap(s.getBytes(StandardCharsets.UTF_8))));
        };
    }

    private static java.util.function.Function<ServerHttpResponse, ServerHttpResponse> factoryOf(
            org.springframework.web.server.ServerWebExchange ex) {
        java.util.function.Function<ServerHttpResponse, ServerHttpResponse> factory =
                (java.util.function.Function<ServerHttpResponse, ServerHttpResponse>)
                        ex.getAttributes().get(DECO_KEY);
        assertNotNull(factory, "晚绑定桥工厂必须在（未命中路径注册）");
        return factory;
    }

    /** 反射读资源池条目数（私有字段经 BoundedResourcePool#size()；缺字段即测试红——资源池未建）。 */
    private static int poolSize(Object plugin, String name) {
        try {
            Field f = plugin.getClass().getDeclaredField(name);
            f.setAccessible(true);
            return ((fun.commons.gateway4j.plugin.builtins.common.BoundedResourcePool<?>) f.get(plugin)).size();
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("缺少按配置串的资源池字段 " + name + "（S24-B5 未实现？）", e);
        }
    }

    /** 生效配置串的稳定短哈希（sha256 前 16 位 hex）——与实现的资源键口径一致。 */
    private static String hash16(String configJson) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(configJson.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash).substring(0, 16);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    // ------------------------------------------------------------------
    // cache：条目隔离 / Redis 键哈希 / maxEntries 按位置读
    // ------------------------------------------------------------------

    private final CachePlugin cachePlugin = new CachePlugin();

    @AfterEach
    void tearDownCache() {
        cachePlugin.onDestroy();
    }

    @Test
    void cacheEntriesAreIsolatedPerEffectiveConfig() {
        cachePlugin.onConfigChange(new PluginConfig("cache", "{\"ttlSeconds\":300}", 1));
        String cfgA = "{\"ttlSeconds\":300,\"statusCodes\":[200]}";
        String cfgB = "{\"ttlSeconds\":300,\"statusCodes\":[200,404]}";

        // A 位置存入
        MockServerWebExchange a1 = get("/iso");
        StepVerifier.create(cachePlugin.execute(ctx(a1, cfgA), bridgeWriting(a1, Flux.just("A"))))
                .verifyComplete();

        // B 位置同路径：不同配置串 → 不得命中 A 的条目
        MockServerWebExchange b1 = get("/iso");
        AtomicInteger delegations = new AtomicInteger();
        StepVerifier.create(cachePlugin.execute(ctx(b1, cfgB), counting(delegations))).verifyComplete();
        assertEquals(1, delegations.get(), "不同生效配置的位置互不命中缓存条目");
        Object positionCacheKey = b1.getAttribute("gw4j:cache_key");
        assertTrue(String.valueOf(positionCacheKey).contains("@"),
                "位置路径的 cache key 必须带生效配置哈希后缀");

        // 同配置再次请求 → 命中
        MockServerWebExchange a2 = get("/iso");
        StepVerifier.create(cachePlugin.execute(ctx(a2, cfgA), ex -> {
            throw new AssertionError("同配置串必须命中已存条目");
        })).verifyComplete();
        assertEquals(Boolean.TRUE, a2.getAttribute(CACHE_HIT_ATTR));
    }

    @Test
    void distributedRedisKeyCarriesConfigHashAndLegacyStaysUnsuffixed() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked")
        ValueOperations<String, String> ops = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);
        cachePlugin.setRedisTemplate(redis);
        cachePlugin.onConfigChange(new PluginConfig("cache",
                "{\"mode\":\"DISTRIBUTED\",\"ttlSeconds\":60}", 1));
        String cfgB = "{\"mode\":\"DISTRIBUTED\",\"ttlSeconds\":120}";

        MockServerWebExchange first = get("/hx");
        StepVerifier.create(cachePlugin.execute(ctx(first, cfgB),
                bridgeWriting(first, Flux.just("v")))).verifyComplete();
        org.mockito.ArgumentCaptor<String> key = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(ops).set(key.capture(), anyString(), any(Duration.class));
        assertEquals("gw4j:cache:GET:/hx@" + hash16(cfgB), key.getValue(),
                "Redis key 必须带生效配置串的稳定哈希（不同配置的位置互不共享条目）");

        // 旧签名：无哈希后缀（旧条目格式不变）
        MockServerWebExchange legacy = get("/lg");
        StepVerifier.create(cachePlugin.execute(legacy,
                bridgeWriting(legacy, Flux.just("v")))).verifyComplete();
        verify(ops).set(eq("gw4j:cache:GET:/lg"), anyString(), any(Duration.class));
    }

    @Test
    void cacheMaxEntriesFollowsPositionConfig() {
        cachePlugin.onConfigChange(new PluginConfig("cache",
                "{\"ttlSeconds\":300,\"maxEntries\":10000}", 1));
        String cfgB = "{\"ttlSeconds\":300,\"maxEntries\":1}";

        MockServerWebExchange m1 = get("/m1");
        StepVerifier.create(cachePlugin.execute(ctx(m1, cfgB),
                bridgeWriting(m1, Flux.just("1")))).verifyComplete();
        MockServerWebExchange m2 = get("/m2");
        StepVerifier.create(cachePlugin.execute(ctx(m2, cfgB),
                bridgeWriting(m2, Flux.just("2")))).verifyComplete();

        // 位置配置 maxEntries=1：第二条写入超限 → 整体清空 → /m1 必须 miss
        MockServerWebExchange m3 = get("/m1");
        AtomicInteger delegations = new AtomicInteger();
        StepVerifier.create(cachePlugin.execute(ctx(m3, cfgB), counting(delegations))).verifyComplete();
        assertEquals(1, delegations.get(), "maxEntries 必须按当前执行位置的生效配置读");
    }

    // ------------------------------------------------------------------
    // rate-limiter：两配置不互借令牌桶 / 分布式桶键带 limit/period
    // ------------------------------------------------------------------

    @Test
    void rateLimiterBucketsAreNotBorrowedAcrossConfigs() {
        RateLimitPlugin plugin = new RateLimitPlugin();
        String cfgA = "{\"limit\":1,\"periodMs\":60000,\"dimension\":\"GLOBAL\"}";
        String cfgB = "{\"limit\":5,\"periodMs\":60000,\"dimension\":\"GLOBAL\"}";

        MockServerWebExchange a1 = get("/rl");
        StepVerifier.create(plugin.execute(ctx(a1, cfgA), PASS_THROUGH)).verifyComplete();
        MockServerWebExchange a2 = get("/rl");
        StepVerifier.create(plugin.execute(ctx(a2, cfgA), PASS_THROUGH)).verifyComplete();
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, a2.getResponse().getStatusCode(),
                "A 配置第 2 个请求必须被限流");

        MockServerWebExchange b1 = get("/rl");
        StepVerifier.create(plugin.execute(ctx(b1, cfgB), PASS_THROUGH)).verifyComplete();
        assertNotEquals(HttpStatus.TOO_MANY_REQUESTS, b1.getResponse().getStatusCode(),
                "不同配置的位置不得互借令牌桶（桶键带 limit/periodMs）");
        plugin.onDestroy();
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void rateLimiterDistributedRedisKeyCarriesLimitAndPeriod() {
        RateLimitPlugin plugin = new RateLimitPlugin();
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.execute(any(DefaultRedisScript.class), anyList(), any(), any())).thenReturn(1L);
        plugin.setRedisTemplate(redis);
        String cfgB = "{\"limit\":5,\"periodMs\":1000,\"mode\":\"DISTRIBUTED\"}";

        MockServerWebExchange ex = get("/rd");
        StepVerifier.create(plugin.execute(ctx(ex, cfgB), PASS_THROUGH)).verifyComplete();

        org.mockito.ArgumentCaptor<List<String>> keys =
                org.mockito.ArgumentCaptor.forClass(List.class);
        verify(redis).execute(any(DefaultRedisScript.class), keys.capture(), eq("5"), eq("1000"));
        assertEquals("gateway4j:ratelimit:global@5:1000", keys.getValue().get(0),
                "分布式桶键必须带生效配置的 limit/periodMs");
        plugin.onDestroy();
    }

    // ------------------------------------------------------------------
    // circuit-breaker：两配置两实例
    // ------------------------------------------------------------------

    @Test
    void circuitBreakerInstancesAreIsolatedPerConfig() {
        CircuitBreakerPlugin plugin = new CircuitBreakerPlugin();
        String cfgA = "{\"circuitEnable\":true,\"failureRateThreshold\":10,\"waitDurationMs\":60000,"
                + "\"permittedCallsInHalfOpen\":2,\"slidingWindowSize\":10,\"minimumNumberOfCalls\":2}";
        String cfgB = "{\"circuitEnable\":true,\"failureRateThreshold\":50,\"waitDurationMs\":60000,"
                + "\"permittedCallsInHalfOpen\":2,\"slidingWindowSize\":10,\"minimumNumberOfCalls\":100}";

        // A 位置：两次失败 → 熔断打开；第三次 503
        for (int i = 0; i < 2; i++) {
            MockServerWebExchange fail = get("/cb");
            fail.getAttributes().put(ROUTE_ID_KEY, "r1");
            StepVerifier.create(plugin.execute(ctx(fail, cfgA),
                    ex -> Mono.error(new RuntimeException("down")))).verifyError();
        }
        MockServerWebExchange third = get("/cb");
        third.getAttributes().put(ROUTE_ID_KEY, "r1");
        StepVerifier.create(plugin.execute(ctx(third, cfgA), PASS_THROUGH)).verifyComplete();
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, third.getResponse().getStatusCode(),
                "A 配置的熔断器必须打开");

        // B 位置（不同配置串 → 独立实例）：不受 A 的熔断影响
        MockServerWebExchange byB = get("/cb");
        byB.getAttributes().put(ROUTE_ID_KEY, "r1");
        StepVerifier.create(plugin.execute(ctx(byB, cfgB), PASS_THROUGH)).verifyComplete();
        assertNotEquals(HttpStatus.SERVICE_UNAVAILABLE, byB.getResponse().getStatusCode(),
                "不同配置的位置必须有独立熔断器实例（键 = routeId + 配置串哈希）");
        plugin.onDestroy();
    }

    // ------------------------------------------------------------------
    // sentinel：resourceMode 跟随位置、规则只取定义配置
    // ------------------------------------------------------------------

    @Test
    void sentinelResourceModeFollowsPositionConfigWhileRulesStayDefinition() {
        SentinelPlugin plugin = new SentinelPlugin();
        plugin.onConfigChange(new PluginConfig("sentinel",
                "{\"resourceMode\":\"GLOBAL\",\"flowRules\":[{\"resource\":\"gateway4j\",\"count\":0,\"grade\":1}]}",
                1));

        // 旧签名：resource = gateway4j → 命中 count=0 规则 → 429
        MockServerWebExchange legacy = get("/sx");
        StepVerifier.create(plugin.execute(legacy, PASS_THROUGH)).verifyComplete();
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, legacy.getResponse().getStatusCode(),
                "定义配置（GLOBAL + count=0 规则）必须拦下请求");

        // 位置配置 ROUTE → 资源 = /sx → 无该资源规则 → 放行
        MockServerWebExchange byB = get("/sx");
        StepVerifier.create(plugin.execute(ctx(byB, "{\"resourceMode\":\"ROUTE\"}"), PASS_THROUGH))
                .verifyComplete();
        assertNotEquals(HttpStatus.TOO_MANY_REQUESTS, byB.getResponse().getStatusCode(),
                "resourceMode 必须跟随位置配置（资源名变了，不命中定义规则）");

        // 规则仍只取定义配置（JVM 全局注册表只有定义那条——位置覆盖对规则不生效）
        assertEquals(1, FlowRuleManager.getRules().size(), "规则只取定义配置");
        assertEquals("gateway4j", FlowRuleManager.getRules().get(0).getResource());

        FlowRuleManager.loadRules(new java.util.ArrayList<>());
        DegradeRuleManager.loadRules(new java.util.ArrayList<>());
        plugin.onDestroy();
    }

    // ------------------------------------------------------------------
    // retry：无资源，只迁读点
    // ------------------------------------------------------------------

    @Test
    void retryReadPointsFollowPositionConfig() {
        RetryPlugin plugin = new RetryPlugin();
        plugin.onConfigChange(new PluginConfig("retry", "{\"retryCount\":0}", 1));
        String cfgB = "{\"retryCount\":2,\"strategy\":\"FIXED\",\"waitDurationMs\":10}";

        AtomicInteger attempts = new AtomicInteger();
        MockServerWebExchange byB = get("/flaky");
        StepVerifier.create(plugin.execute(ctx(byB, cfgB), failAlways(attempts)))
                .verifyError(java.net.ConnectException.class);
        assertEquals(3, attempts.get(), "位置配置的 retryCount 必须生效（首次 + 2 次重试）");

        AtomicInteger legacy = new AtomicInteger();
        MockServerWebExchange legacyEx = get("/flaky2");
        StepVerifier.create(plugin.execute(legacyEx, failAlways(legacy)))
                .verifyError(java.net.ConnectException.class);
        assertEquals(1, legacy.get(), "旧签名退回定义配置 retryCount=0（单次委派）");
    }

    // ------------------------------------------------------------------
    // oauth2：redirect 跟随位置配置；WebClient 按配置串池化
    // ------------------------------------------------------------------

    @Test
    void oauth2RedirectFollowsPositionConfig() {
        OAuth2Plugin plugin = new OAuth2Plugin();
        plugin.onConfigChange(new PluginConfig("oauth2",
                "{\"clientId\":\"c\",\"authorizationUri\":\"https://a.example/authorize\"}", 1));
        String cfgB = "{\"clientId\":\"c\",\"authorizationUri\":\"https://b.example/authorize\"}";

        MockServerWebExchange byB = get("/oa");
        StepVerifier.create(plugin.execute(ctx(byB, cfgB), PASS_THROUGH)).verifyComplete();
        assertEquals(HttpStatus.FOUND, byB.getResponse().getStatusCode());
        assertTrue(byB.getResponse().getHeaders().getFirst("Location").contains("b.example"),
                "authorizationUri 必须跟随位置配置");
        plugin.onDestroy();
    }

    @Test
    void oauth2WebClientsArePooledPerEffectiveConfig() {
        OAuth2Plugin plugin = new OAuth2Plugin();
        plugin.onConfigChange(new PluginConfig("oauth2",
                "{\"clientId\":\"c\",\"tokenHeader\":\"X-T\"}", 1));
        String cfgB = "{\"clientId\":\"c\",\"tokenHeader\":\"X-T\",\"userInfoUri\":\"http://127.0.0.1:1/ui\"}";
        String cfgC = "{\"clientId\":\"c\",\"tokenHeader\":\"X-T\",\"userInfoUri\":\"http://127.0.0.1:2/ui\"}";

        // 带 token → fetchUserInfo → 连接不可达（127.0.0.1 死端口，同既有测试口径）→ 401
        for (String cfg : List.of(cfgB, cfgC)) {
            MockServerWebExchange ex = get("/oa", "X-T", "tok");
            StepVerifier.create(plugin.execute(ctx(ex, cfg), PASS_THROUGH)).verifyComplete();
            assertEquals(HttpStatus.UNAUTHORIZED, ex.getResponse().getStatusCode());
        }
        assertEquals(2, poolSize(plugin, "webClients"),
                "两份生效配置必须各建一份 WebClient");

        // 同配置串复用同一份
        MockServerWebExchange again = get("/oa", "X-T", "tok");
        StepVerifier.create(plugin.execute(ctx(again, cfgB), PASS_THROUGH)).verifyComplete();
        assertEquals(2, poolSize(plugin, "webClients"), "同一配置串必须复用同一 WebClient");
        plugin.onDestroy();
    }

    // ------------------------------------------------------------------
    // dingtalk：excludePaths 跟随位置配置
    // ------------------------------------------------------------------

    @Test
    void dingtalkExcludePathsFollowPositionConfig() {
        DingTalkPlugin plugin = new DingTalkPlugin();
        plugin.onConfigChange(new PluginConfig("dingtalk",
                "{\"enabled\":true,\"appKey\":\"ak\",\"appSecret\":\"as\"}", 1));
        String cfgB = "{\"enabled\":true,\"appKey\":\"ak\",\"appSecret\":\"as\","
                + "\"excludePaths\":[\"/pub\"]}";

        MockServerWebExchange byB = get("/pub/index.html", "Accept", BROWSER_ACCEPT);
        AtomicBoolean chained = new AtomicBoolean(false);
        PluginChain chain = ex -> {
            chained.set(true);
            return Mono.empty();
        };
        StepVerifier.create(plugin.execute(ctx(byB, cfgB), chain)).verifyComplete();
        assertTrue(chained.get(), "位置配置 excludePaths 必须生效（放行）");
        assertNull(byB.getResponse().getStatusCode(), "放行不得 302");

        // 旧签名：定义配置无 excludes → 302 跳钉钉
        MockServerWebExchange legacy = get("/pub/index.html", "Accept", BROWSER_ACCEPT);
        StepVerifier.create(plugin.execute(legacy, PASS_THROUGH)).verifyComplete();
        assertEquals(HttpStatus.FOUND, legacy.getResponse().getStatusCode(),
                "旧签名退回定义配置（无 excludes → 302）");
    }
}
