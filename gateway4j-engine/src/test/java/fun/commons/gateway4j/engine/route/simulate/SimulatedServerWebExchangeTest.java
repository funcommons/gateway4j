package fun.commons.gateway4j.engine.route.simulate;

import fun.commons.gateway4j.engine.route.filter.ScgRouteFilterSupport;
import fun.commons.gateway4j.engine.route.predicate.ScgRoutePredicateSupport;
import org.junit.jupiter.api.Test;
import reactor.test.StepVerifier;
import org.springframework.cloud.gateway.filter.GatewayFilter;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.handler.AsyncPredicate;
import org.springframework.http.HttpHeaders;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * S13-B4 模拟 exchange 单测：用引擎真实的 SCG 谓词/过滤器工厂（不 mock）钉住
 * 「模拟 exchange 的行为与真实请求同面」——谓词求值输入（Host/Method/Header/
 * Cookie/RemoteAddr/Query）、过滤器改写请求的可见性（mutate 链）、
 * SetStatus 不终止 / RedirectTo 终止。
 */
class SimulatedServerWebExchangeTest {

    private static final Duration BLOCK = Duration.ofSeconds(5);
    private final ScgRoutePredicateSupport predicates = new ScgRoutePredicateSupport();
    private final ScgRouteFilterSupport filters = new ScgRouteFilterSupport();

    private static boolean eval(AsyncPredicate<ServerWebExchange> predicate, ServerWebExchange exchange) {
        // SCG 4.3.1 AsyncPredicate.apply 返回 Publisher<Boolean> → Mono.from 包一层再阻塞
        Boolean hit = Mono.from(predicate.apply(exchange)).block(BLOCK);
        return hit != null && hit;
    }

    // ===== 请求面 =====

    @Test
    void requestCarriesMethodUriPathHeadersQueryCookiesRemoteAddress() {
        SimulatedServerHttpRequest request = SimulatedServerHttpRequest.of("/api/user/1", "post",
                Map.of("Host", "api.example.com:8443", "Cookie", "session=abc; theme=dark"),
                Map.of("channel", "app"), "10.0.0.5:5000");

        assertEquals("POST", request.getMethod().name());
        assertEquals("/api/user/1", request.getPath().value());
        assertEquals("/api/user/1", request.getPath().pathWithinApplication().value());
        assertEquals("api.example.com", request.getURI().getHost());
        assertEquals(8443, request.getURI().getPort());
        assertEquals("app", request.getQueryParams().getFirst("channel"));
        assertEquals("abc", request.getCookies().getFirst("session").getValue());
        assertEquals("dark", request.getCookies().getFirst("theme").getValue());
        assertEquals("10.0.0.5", request.getRemoteAddress().getAddress().getHostAddress());
        assertEquals(5000, request.getRemoteAddress().getPort());
        assertEquals("http://api.example.com:8443/api/user/1?channel=app", request.getURI().toString());
    }

    @Test
    void missingInputsFallBackToDefaults() {
        SimulatedServerHttpRequest request = SimulatedServerHttpRequest.of(null, null, Map.of(), Map.of(), null);

        assertEquals("GET", request.getMethod().name());
        assertEquals("/", request.getPath().value());
        assertEquals("localhost", request.getURI().getHost());
        assertEquals(-1, request.getURI().getPort());
        assertEquals("localhost", request.getHeaders().getFirst(HttpHeaders.HOST));
        assertNull(request.getRemoteAddress());
        assertTrue(request.getCookies().isEmpty());
    }

    @Test
    void ipv6HostHeaderKeepsUriValid() {
        SimulatedServerHttpRequest request = SimulatedServerHttpRequest.of("/x", "GET",
                Map.of("Host", "[::1]:9000"), Map.of(), null);
        // 本机 JDK 的 URI.getHost() 对 IPv6 字面量带方括号返回（如实钉住运行时行为）
        assertEquals("[::1]", request.getURI().getHost());
        assertEquals(9000, request.getURI().getPort());
    }

    @Test
    void hostnameRemoteAddressStaysUnresolved() {
        SimulatedServerHttpRequest request = SimulatedServerHttpRequest.of("/x", "GET",
                Map.of(), Map.of(), "some-host.invalid"); // RFC 2606：恒 NXDOMAIN，不随网络漂
        assertTrue(request.getRemoteAddress().isUnresolved());
        assertNull(request.getRemoteAddress().getAddress());
    }

    // ===== 谓词求值（真实 SCG 工厂）=====

    @Test
    void hostAndMethodPredicatesEvaluateAgainstSimulatedExchange() {
        SimulatedServerWebExchange hit = SimulatedServerWebExchange.create("/api/x", "POST",
                Map.of("Host", "api.example.com"), Map.of(), null);

        assertTrue(eval(predicates.buildPredicate("Host=**.example.com"), hit));
        assertTrue(eval(predicates.buildPredicate("Method=GET,POST"), hit));
        assertFalse(eval(predicates.buildPredicate("Method=PUT"), hit));
        assertFalse(eval(predicates.buildPredicate("Host=other.example.com"), hit));
        // SCG 4.3.1 Host 谓词按原始 Host 头 + AntPathMatcher('.') 大小写敏感匹配
        //（引擎 matchHost 的 lowercase 是分发条件口径，不适用于路由级谓词）
        SimulatedServerWebExchange upper = SimulatedServerWebExchange.create("/api/x", "POST",
                Map.of("Host", "API.Example.COM"), Map.of(), null);
        assertFalse(eval(predicates.buildPredicate("Host=**.example.com"), upper));
    }

    @Test
    void headerQueryCookiePredicatesEvaluateAgainstSimulatedExchange() {
        SimulatedServerWebExchange exchange = SimulatedServerWebExchange.create("/api/x", "GET",
                Map.of("X-Role", "admin", "Cookie", "session=abc"), Map.of("channel", "app"), null);

        assertTrue(eval(predicates.buildPredicate("Header=X-Role, admin"), exchange));
        assertFalse(eval(predicates.buildPredicate("Header=X-Role, guest"), exchange));
        assertTrue(eval(predicates.buildPredicate("Cookie=session, abc"), exchange));
        assertFalse(eval(predicates.buildPredicate("Cookie=session, xyz"), exchange));
        // S13-B5 修正（B4 侦察发现的引擎缺陷已修）：SCG 4.3.1 Query 的
        // shortcutFieldOrder = [param, regexp, predicate]，第三位 Predicate<String> 定义串
        // 表达不了、SCG 自己留 null——regexp 缺省 = param 存在性匹配（test() containsKey），
        // 不再按「缺参」恒不匹配。
        assertTrue(eval(predicates.buildPredicate("Query=channel, app"), exchange));
        assertFalse(eval(predicates.buildPredicate("Query=channel, other"), exchange));
        assertTrue(eval(predicates.buildPredicate("Query=channel"), exchange), "param 存在性匹配");
        assertFalse(eval(predicates.buildPredicate("Query=absent"), exchange));
    }

    @Test
    void remoteAddrPredicateNeedsResolvedAddress() {
        ScgRoutePredicateSupport support = new ScgRoutePredicateSupport(null, false);
        SimulatedServerWebExchange hit = SimulatedServerWebExchange.create("/ra/x", "GET",
                Map.of(), Map.of(), "10.0.0.5");
        SimulatedServerWebExchange miss = SimulatedServerWebExchange.create("/ra/x", "GET",
                Map.of(), Map.of(), "192.168.1.1");
        SimulatedServerWebExchange none = SimulatedServerWebExchange.create("/ra/x", "GET",
                Map.of(), Map.of(), null);

        assertTrue(eval(support.buildPredicate("RemoteAddr=10.0.0.0/8"), hit));
        assertFalse(eval(support.buildPredicate("RemoteAddr=10.0.0.0/8"), miss));
        assertFalse(eval(support.buildPredicate("RemoteAddr=10.0.0.0/8"), none));
    }

    // ===== 过滤器链（真实 SCG 工厂）=====

    /** StripPrefix 的改写在链尾可见（exchange.mutate().request(...) 传播）。 */
    @Test
    void stripPrefixMutationIsVisibleAtChainTail() {
        SimulatedServerWebExchange exchange = SimulatedServerWebExchange.create(
                "/api/user/1/detail", "GET", Map.of("Host", "h"), Map.of("a", "b"), null);
        GatewayFilter stripPrefix = filters.buildFilter("StripPrefix=2", "9");

        AtomicBoolean tailReached = new AtomicBoolean(false);
        Mono<Void> result = stripPrefix.filter(exchange, new GatewayFilterChain() {
            @Override
            public Mono<Void> filter(ServerWebExchange current) {
                tailReached.set(true);
                assertEquals("/1/detail", current.getRequest().getPath().value());
                assertEquals("http://h/1/detail?a=b", current.getRequest().getURI().toString(),
                        "改写保住 query 与 Host（StripPrefix 用 replacePath 重建 URI）");
                return Mono.empty();
            }
        });
        result.block(BLOCK);
        assertTrue(tailReached.get());
    }

    /** AddRequestHeader 落在改后请求上（前一个过滤器的 mutate 不丢头）。 */
    @Test
    void addRequestHeaderSeesUpstreamMutation() {
        SimulatedServerWebExchange exchange = SimulatedServerWebExchange.create("/a/b", "GET",
                Map.of(), Map.of(), null);
        GatewayFilter strip = filters.buildFilter("StripPrefix=1", "9");
        GatewayFilter addHeader = filters.buildFilter("AddRequestHeader=X-Trace,sim", "9");

        AtomicBoolean tailReached = new AtomicBoolean(false);
        GatewayFilterChain tail = new GatewayFilterChain() {
            @Override
            public Mono<Void> filter(ServerWebExchange current) {
                tailReached.set(true);
                assertEquals("/b", current.getRequest().getPath().value());
                assertEquals("sim", current.getRequest().getHeaders().getFirst("X-Trace"));
                return Mono.empty();
            }
        };
        AtomicBoolean firstInvoked = new AtomicBoolean(false);
        strip.filter(exchange, new GatewayFilterChain() {
            @Override
            public Mono<Void> filter(ServerWebExchange mutated) {
                firstInvoked.set(true);
                return addHeader.filter(mutated, tail);
            }
        }).block(BLOCK);
        assertTrue(firstInvoked.get());
        assertTrue(tailReached.get());
    }

    /** SetStatus（SCG 4.3.1 真实形态 chain.filter().then(set status)）不终止链，链尾可达、状态后置写入。 */
    @Test
    void setStatusDoesNotTerminateChain() {
        SimulatedServerWebExchange exchange = SimulatedServerWebExchange.create("/x", "GET",
                Map.of(), Map.of(), null);
        GatewayFilter setStatus = filters.buildFilter("SetStatus=201", "9");

        AtomicBoolean tailReached = new AtomicBoolean(false);
        setStatus.filter(exchange, current -> {
            tailReached.set(true);
            return Mono.empty();
        }).block(BLOCK);

        assertTrue(tailReached.get(), "SetStatus 调 chain.filter → 不终止");
        assertFalse(exchange.simulatedResponse().isCompleted(), "SetStatus 不调 setComplete（与 RedirectTo 相区别）");
        assertEquals(201, exchange.getResponse().getStatusCode().value());
    }

    /** RedirectTo 置 3xx + Location + setComplete，不调 chain → 终止。 */
    @Test
    void redirectToTerminatesWithLocation() {
        SimulatedServerWebExchange exchange = SimulatedServerWebExchange.create("/x?a=b", "GET",
                Map.of(), Map.of("a", "b"), null);
        GatewayFilter redirectTo = filters.buildFilter("RedirectTo=302, https://example.org", "9");

        AtomicBoolean tailReached = new AtomicBoolean(false);
        redirectTo.filter(exchange, current -> {
            tailReached.set(true);
            return Mono.empty();
        }).block(BLOCK);

        assertFalse(tailReached.get(), "RedirectTo 不调 chain.filter → 终止");
        assertEquals(302, exchange.getResponse().getStatusCode().value());
        assertEquals("https://example.org",
                exchange.getResponse().getHeaders().getFirst(HttpHeaders.LOCATION));
        assertTrue(exchange.simulatedResponse().isCompleted());
    }

    /** 非法参数的已知名 filter（恒不放行 DENY）置 503 并终止。 */
    @Test
    void denyFilterTerminatesWith503() {
        SimulatedServerWebExchange exchange = SimulatedServerWebExchange.create("/x", "GET",
                Map.of(), Map.of(), null);
        GatewayFilter deny = filters.buildFilter("AddRequestHeader=X-Name", "9");

        AtomicBoolean tailReached = new AtomicBoolean(false);
        deny.filter(exchange, current -> {
            tailReached.set(true);
            return Mono.empty();
        }).block(BLOCK);

        assertFalse(tailReached.get());
        assertEquals(503, exchange.getResponse().getStatusCode().value());
    }

    /** RouteToRequestUrlFilter 转发地址镜像：request URI 换 scheme/host/port（path/query 保留）。 */
    @Test
    void forwardAddressMirrorKeepsMutatedPathAndQuery() {
        SimulatedServerWebExchange exchange = SimulatedServerWebExchange.create(
                "/api/x", "GET", Map.of(), Map.of("q", "1"), null);
        java.util.concurrent.atomic.AtomicReference<java.net.URI> chainTailUri =
                new java.util.concurrent.atomic.AtomicReference<>();
        filters.buildFilter("StripPrefix=1", "9").filter(exchange, current -> {
            chainTailUri.set(current.getRequest().getURI());
            return Mono.empty();
        }).block(BLOCK);

        assertEquals("http://localhost/x?q=1", String.valueOf(chainTailUri.get()),
                "StripPrefix 改后 request URI（scheme/host 沿模拟请求）");

        // 镜像段（RouteToRequestUrlFilter 读链尾 request URI）：换 scheme/host/port，path/query 保留
        java.net.URI merged = org.springframework.web.util.UriComponentsBuilder
                .fromUri(chainTailUri.get())
                .scheme("http").host("user-svc").port(8080)
                .build(false).toUri();
        assertEquals("http://user-svc:8080/x?q=1", merged.toString());
    }

    // ===== exchange 面 =====

    @Test
    void formDataAndMultipartFailExplicitlyWhileSessionIsEmpty() {
        SimulatedServerWebExchange exchange = SimulatedServerWebExchange.create("/x", "GET",
                Map.of(), Map.of(), null);
        assertThrows(UnsupportedOperationException.class, () -> exchange.getFormData().block(BLOCK));
        assertThrows(UnsupportedOperationException.class, () -> exchange.getMultipartData().block(BLOCK));
        assertNull(exchange.getSession().block(BLOCK));
        assertNull(exchange.getPrincipal().block(BLOCK));
        exchange.getAttributes().put("k", "v");
        assertEquals("v", exchange.getAttribute("k"));
        assertTrue(exchange.getLogPrefix().contains("simulated"));
        assertNull(exchange.getApplicationContext());
        assertFalse(exchange.isNotModified());
    }

    /** mutate()（接口 default → DefaultServerWebExchangeBuilder）改 request 后原 exchange 不变。 */
    @Test
    void mutatePropagatesToSubsequentReaders() {
        SimulatedServerWebExchange exchange = SimulatedServerWebExchange.create("/old", "GET",
                Map.of(), Map.of(), null);
        exchange.getAttributes().put("shared", "yes");
        ServerWebExchange mutated = exchange.mutate()
                .request(builder -> builder.path("/new"))
                .build();
        assertEquals("/old", exchange.getRequest().getPath().value(), "原 exchange 不被改写");
        assertEquals("/new", mutated.getRequest().getPath().value());
        assertEquals("yes", mutated.getAttributes().get("shared"), "装饰器共享 attributes");
    }

    // ---------------- S20-B3 覆盖率补齐：stub 契约与 URL 变换 ----------------

    @Test
    void checkNotModifiedStubsAlwaysFalseAndLocaleContextIsSystemDefault() {
        SimulatedServerWebExchange exchange = SimulatedServerWebExchange.create("/p", "GET", Map.of(), Map.of(), null);

        assertFalse(exchange.checkNotModified(java.time.Instant.now()));
        assertFalse(exchange.checkNotModified("\"etag\""));
        assertFalse(exchange.checkNotModified("\"etag\"", java.time.Instant.now()));
        assertFalse(exchange.isNotModified());
        // LocaleContext 恒可用（不抛即为契约）
        assertNotNull(exchange.getLocaleContext());
    }

    @Test
    void urlTransformersApplyInOrderAndLogPrefixMarksSimulated() {
        SimulatedServerWebExchange exchange = SimulatedServerWebExchange.create("/p", "GET", Map.of(), Map.of(), null);

        assertEquals("plain", exchange.transformUrl("plain"), "无变换器时原样返回");
        exchange.addUrlTransformer(url -> url + "?a=1");
        exchange.addUrlTransformer(url -> url.toUpperCase(java.util.Locale.ROOT) + "!");
        assertEquals("/X?A=1!", exchange.transformUrl("/x"), "变换器按加入顺序串行");
        assertTrue(exchange.getLogPrefix().contains("simulated"));
        assertSame(exchange.getRequest(), exchange.simulatedRequest());
        assertSame(exchange.getResponse(), exchange.simulatedResponse());
    }

    @Test
    void s20b3SimulatedResponseLifecycle() {
        SimulatedServerWebExchange exchange = SimulatedServerWebExchange.create("/p", "GET", Map.of(), Map.of(), null);
        var response = exchange.getResponse();

        assertTrue(response.setStatusCode(org.springframework.http.HttpStatus.OK));
        assertEquals(org.springframework.http.HttpStatus.OK, response.getStatusCode());

        response.beforeCommit(() -> reactor.core.publisher.Mono.empty());
        assertFalse(response.isCommitted());

        org.springframework.http.ResponseCookie cookie = org.springframework.http.ResponseCookie.from("k", "v").build();
        response.addCookie(cookie);
        assertEquals("v", response.getCookies().getFirst("k").getValue());
        response.addCookie(null); // null cookie 容错

        // 未提交时 writeWith 置 committed；setComplete 置 completed
        StepVerifier.create(response.writeWith(reactor.core.publisher.Flux.empty())).verifyComplete();
        assertTrue(response.isCommitted());
        assertFalse(response.setStatusCode(org.springframework.http.HttpStatus.ACCEPTED), "已提交后改状态码被拒");
        StepVerifier.create(response.setComplete()).verifyComplete();
        assertTrue(response.isCompleted());
        StepVerifier.create(response.writeAndFlushWith(reactor.core.publisher.Flux.empty())).verifyComplete();
        assertNotNull(response.bufferFactory());
        assertTrue(response.getHeaders().isEmpty());
    }
}
