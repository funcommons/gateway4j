package fun.commons.gateway4j.engine.filter;

import fun.commons.gateway4j.common.security.OutboundAddressGuard;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;

import java.net.InetAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * S18-B2 数据面出站守卫（docs/archive/ui-v2/实施契约.md §16.1 S18-B2 数据面部分）：
 * {@link OutboundGuardFilter}（order 10030，在分发解析/插件链之后、Netty 转发之前）
 * 对 {@code GATEWAY_REQUEST_URL_ATTR}（=最终上游 URL，含分发解析目标与 RewritePlugin
 * 改写后形态）做出站 CIDR 黑名单检查——命中在真实外连前自答 502 + 统一信封
 * （code=50203、route_id、trace_id）；判定按 URL 字符串 Caffeine 缓存（避免每请求 DNS）。
 */
class OutboundGuardFilterTest {

    private static OutboundAddressGuard guardWithCounter(AtomicInteger resolutions) {
        return new OutboundAddressGuard(null, host -> {
            resolutions.incrementAndGet();
            return InetAddress.getAllByName(host);
        });
    }

    private static MockServerWebExchange exchangeWithTarget(String target, String scgRouteId) {
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/e2e/any").build()).build();
        exchange.getAttributes().put(ServerWebExchangeUtils.GATEWAY_REQUEST_URL_ATTR,
                URI.create(target));
        if (scgRouteId != null) {
            exchange.getAttributes().put(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR,
                    Route.async().id(scgRouteId).uri(URI.create("http://127.0.0.1:9"))
                            .asyncPredicate(e -> Mono.just(true)).build());
        }
        return exchange;
    }

    private static GatewayFilterChain chain(boolean[] chained) {
        return ex -> {
            chained[0] = true;
            return Mono.empty();
        };
    }

    @Test
    void blockedUpstreamAnswers502EnvelopeWithRouteAndTrace() {
        OutboundGuardFilter filter = new OutboundGuardFilter(new OutboundAddressGuard());
        MockServerWebExchange exchange = exchangeWithTarget(
                "http://169.254.169.254/latest/meta-data/", "13");
        boolean[] chained = {false};

        filter.filter(exchange, chain(chained)).block();

        assertFalse(chained[0], "命中黑名单不得放行到转发链");
        assertEquals(502, exchange.getResponse().getStatusCode().value());
        String raw = exchange.getResponse().getBodyAsString().block();
        @SuppressWarnings("unchecked")
        java.util.Map<String, Object> json = fun.commons.gateway4j.common.util.JsonUtils
                .parseObject(raw, java.util.Map.class);
        assertEquals(50203, json.get("code"));
        assertEquals("目标地址被安全策略禁止", json.get("message"));
        assertEquals("13", json.get("route_id"));
        assertNotNull(json.get("trace_id"));
        assertEquals(exchange.getResponse().getHeaders().getFirst("X-Trace-Id"),
                json.get("trace_id"), "X-Trace-Id 头与 body trace_id 同值");
        assertTrue(Boolean.TRUE.equals(json.get("fail")));
    }

    @Test
    void loopbackUpstreamPassesThroughChain() {
        OutboundGuardFilter filter = new OutboundGuardFilter(new OutboundAddressGuard());
        MockServerWebExchange exchange = exchangeWithTarget("http://127.0.0.1:19001/health", "7");
        boolean[] chained = {false};

        filter.filter(exchange, chain(chained)).block();

        assertTrue(chained[0], "回环上游（内部网关常态）必须放行");
        assertNull(exchange.getResponse().getStatusCode(), "放行时不得写响应");
    }

    @Test
    void privateUpstreamPassesThroughChain() {
        OutboundGuardFilter filter = new OutboundGuardFilter(new OutboundAddressGuard());
        MockServerWebExchange exchange = exchangeWithTarget("http://10.1.2.3:8080/api", "9");
        boolean[] chained = {false};

        filter.filter(exchange, chain(chained)).block();

        assertTrue(chained[0], "私网上游必须放行");
    }

    @Test
    void dispatchResolvedTargetBlockedUsesResolvedRouteId() {
        // 分发解析目标命中：route_id 取解析出的目标路由（ROUTE_ID_KEY），而非分发占位路由
        OutboundGuardFilter filter = new OutboundGuardFilter(new OutboundAddressGuard());
        MockServerWebExchange exchange = exchangeWithTarget(
                "http://169.254.169.254/latest/meta-data/", "-100");
        exchange.getAttributes().put(fun.commons.gateway4j.common.constant.GatewayConstants.ROUTE_ID_KEY, 2L);
        boolean[] chained = {false};

        filter.filter(exchange, chain(chained)).block();

        assertFalse(chained[0]);
        String raw = exchange.getResponse().getBodyAsString().block();
        @SuppressWarnings("unchecked")
        java.util.Map<String, Object> json = fun.commons.gateway4j.common.util.JsonUtils
                .parseObject(raw, java.util.Map.class);
        assertEquals("2", json.get("route_id"), "分发场景 route_id = 解析出的目标路由 id");
    }

    @Test
    void nonHttpSchemeTargetBlocked() {
        OutboundGuardFilter filter = new OutboundGuardFilter(new OutboundAddressGuard());
        MockServerWebExchange exchange = exchangeWithTarget("file:///etc/passwd", "5");
        boolean[] chained = {false};

        filter.filter(exchange, chain(chained)).block();

        assertFalse(chained[0], "非 http/https 目标必须拦截");
        assertEquals(502, exchange.getResponse().getStatusCode().value());
    }

    @Test
    void missingTargetAttributePassesThrough() {
        OutboundGuardFilter filter = new OutboundGuardFilter(new OutboundAddressGuard());
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/e2e/no-target").build()).build();
        boolean[] chained = {false};

        filter.filter(exchange, chain(chained)).block();

        assertTrue(chained[0], "无最终上游属性（未到转发语义）直接放行");
    }

    @Test
    void verdictIsCachedAcrossRequests() {
        // 同一 URL 两次请求只解析一次（Caffeine 缓存判定结果，避免每请求 DNS）
        AtomicInteger resolutions = new AtomicInteger();
        com.github.benmanes.caffeine.cache.Cache<String, Boolean> cache =
                com.github.benmanes.caffeine.cache.Caffeine.newBuilder().maximumSize(100).build();
        OutboundGuardFilter filter = new OutboundGuardFilter(
                guardWithCounter(resolutions), cache);
        boolean[] chained = {false};

        filter.filter(exchangeWithTarget("http://169.254.169.254/a", "1"), chain(chained)).block();
        int afterFirst = resolutions.get();
        filter.filter(exchangeWithTarget("http://169.254.169.254/a", "1"), chain(chained)).block();

        assertEquals(1, afterFirst, "第一次请求恰好解析一次");
        assertEquals(afterFirst, resolutions.get(), "第二次请求命中缓存，不再解析");
    }

    @Test
    void distinctTargetsAreCachedIndependently() {
        AtomicInteger resolutions = new AtomicInteger();
        com.github.benmanes.caffeine.cache.Cache<String, Boolean> cache =
                com.github.benmanes.caffeine.cache.Caffeine.newBuilder().maximumSize(100).build();
        OutboundGuardFilter filter = new OutboundGuardFilter(
                guardWithCounter(resolutions), cache);
        boolean[] chained = {false};

        filter.filter(exchangeWithTarget("http://169.254.169.254/a", "1"), chain(chained)).block();
        filter.filter(exchangeWithTarget("http://10.0.0.5/a", "1"), chain(chained)).block();

        assertEquals(2, resolutions.get(), "不同 URL 各自解析一次");
        assertTrue(chained[0], "第二个目标（私网）放行");
    }
}
