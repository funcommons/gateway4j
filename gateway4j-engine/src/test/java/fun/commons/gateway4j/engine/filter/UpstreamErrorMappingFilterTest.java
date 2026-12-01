package fun.commons.gateway4j.engine.filter;

import fun.commons.gateway4j.common.constant.GatewayConstants;
import io.netty.handler.timeout.ReadTimeoutException;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.core.Ordered;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;

import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpConnectTimeoutException;
import java.util.Map;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * S14-B7 网关上游不可达的 HTTP 语义（单测，MockServerWebExchange 直驱过滤器）。
 *
 * <p>上游连接类失败（连接拒绝 / 连接超时）→ 502 Bad Gateway；上游读超时类
 * → 504 Gateway Timeout；未分类异常 → 原样传播（默认 500 口径不变）；
 * 响应已 committed → 不二次写；已设非 5xx 状态码 → 不覆盖。</p>
 */
class UpstreamErrorMappingFilterTest {

    private final UpstreamErrorMappingFilter filter = new UpstreamErrorMappingFilter();

    private MockServerWebExchange exchange(String path) {
        return MockServerWebExchange.builder(MockServerHttpRequest.get(path).build()).build();
    }

    private MockServerWebExchange exchangeWithRoute(String path, String routeId) {
        MockServerWebExchange exchange = exchange(path);
        exchange.getAttributes().put(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR,
                Route.async().id(routeId).uri(URI.create("http://127.0.0.1:8082"))
                        .asyncPredicate(e -> Mono.just(true)).build());
        return exchange;
    }

    private GatewayFilterChain chain(Mono<Void> result) {
        return ex -> result;
    }

    /** 订阅过滤器并捕获最终传播出来的错误（无错误则保持 null）。 */
    private Throwable subscribe(UpstreamErrorMappingFilter f, MockServerWebExchange exchange,
                                GatewayFilterChain chain) {
        AtomicReference<Throwable> caught = new AtomicReference<>();
        f.filter(exchange, chain)
                .onErrorResume(e -> {
                    caught.set(e);
                    return Mono.empty();
                })
                .block();
        return caught.get();
    }

    private Map<?, ?> body(MockServerWebExchange exchange) {
        String json = exchange.getResponse().getBodyAsString().block();
        assertNotNull(json, "response body must have been written");
        return fun.commons.gateway4j.common.util.JsonUtils.parseObject(json, Map.class);
    }

    @Test
    void orderIsJustOutsideRemoveCachedBodyFilter() {
        assertEquals(Ordered.HIGHEST_PRECEDENCE + 1, filter.getOrder());
    }

    @Test
    void connectRefusedMapsTo502Envelope() {
        MockServerWebExchange exchange = exchangeWithRoute("/api/order/1", "42");
        Throwable propagated = subscribe(filter, exchange,
                chain(Mono.error(new ConnectException("Connection refused: localhost/[::1]:8082"))));

        assertNull(propagated, "classified failures are rendered, not re-propagated");
        assertEquals(HttpStatus.BAD_GATEWAY, exchange.getResponse().getStatusCode());
        Map<?, ?> json = body(exchange);
        assertEquals(50200, ((Number) json.get("code")).intValue());
        assertEquals("上游不可达", json.get("message"));
        assertEquals(Boolean.FALSE, json.get("success"));
        assertEquals(Boolean.TRUE, json.get("fail"));
        assertNull(json.get("data"));
        assertEquals("42", json.get("route_id"));
        String headerTrace = exchange.getResponse().getHeaders().getFirst("X-Trace-Id");
        assertNotNull(headerTrace);
        assertEquals(headerTrace, json.get("trace_id"), "trace_id must echo the X-Trace-Id header");
        assertEquals("application/json",
                String.valueOf(exchange.getResponse().getHeaders().getContentType()));
        // envelope field order: existing contract prefix + S14-B7 extras
        assertIterableEquals(java.util.List.of("code", "message", "data", "success", "fail", "route_id", "trace_id"),
                ((java.util.LinkedHashMap<?, ?>) json).keySet());
    }

    @Test
    void contentLengthMatchesBodyBytes() {
        MockServerWebExchange exchange = exchangeWithRoute("/api/order/1", "42");
        subscribe(filter, exchange, chain(Mono.error(new ConnectException("Connection refused"))));

        String json = exchange.getResponse().getBodyAsString().block();
        assertNotNull(json);
        Long contentLength = exchange.getResponse().getHeaders().getContentLength();
        assertNotNull(contentLength);
        assertEquals(json.getBytes(java.nio.charset.StandardCharsets.UTF_8).length,
                contentLength.longValue());
    }

    @Test
    void nettyConnectTimeoutMapsTo502Not504() {
        // io.netty.channel.ConnectTimeoutException extends java.net.ConnectException：
        // 连接建立超时属于「连不上」→ 502（不是读超时的 504）
        MockServerWebExchange exchange = exchange("/x");
        subscribe(filter, exchange,
                chain(Mono.error(new io.netty.channel.ConnectTimeoutException(
                        "connection timed out after 10000 ms: localhost/127.0.0.1:8082"))));
        assertEquals(HttpStatus.BAD_GATEWAY, exchange.getResponse().getStatusCode());
        assertEquals(50200, ((Number) body(exchange).get("code")).intValue());
    }

    @Test
    void httpConnectTimeoutMapsTo502() {
        MockServerWebExchange exchange = exchange("/x");
        subscribe(filter, exchange,
                chain(Mono.error(new HttpConnectTimeoutException("request timed out while connecting"))));
        assertEquals(HttpStatus.BAD_GATEWAY, exchange.getResponse().getStatusCode());
        assertEquals(50200, ((Number) body(exchange).get("code")).intValue());
    }

    @Test
    void wrappedCauseChainIsClassified() {
        RuntimeException wrapper = new RuntimeException("reactor wrapper",
                new RuntimeException("reactor inner", new ConnectException("Connection refused")));
        MockServerWebExchange exchange = exchange("/x");
        subscribe(filter, exchange, chain(Mono.error(wrapper)));
        assertEquals(HttpStatus.BAD_GATEWAY, exchange.getResponse().getStatusCode());
    }

    @Test
    void readTimeoutMapsTo504() {
        MockServerWebExchange exchange = exchangeWithRoute("/api/order/1", "7");
        Throwable propagated = subscribe(filter, exchange,
                chain(Mono.error(ReadTimeoutException.INSTANCE)));

        assertNull(propagated);
        assertEquals(HttpStatus.GATEWAY_TIMEOUT, exchange.getResponse().getStatusCode());
        Map<?, ?> json = body(exchange);
        assertEquals(50400, ((Number) json.get("code")).intValue());
        assertEquals("上游响应超时", json.get("message"));
        assertEquals("7", json.get("route_id"));
    }

    /**
     * S15-B4-2：{@code PrematureCloseException} 从 504「上游响应超时」改归 502
     * 「上游连接提前关闭」（nginx {@code upstream_prematurely_closed} = 502；上游
     * 接受了连接却提前关闭不是「超时」），code 沿用 {@code UPSTREAM_UNREACHABLE}(50200)。
     */
    @Test
    void prematureCloseMapsTo502WithClosedConnectionMessage() {
        MockServerWebExchange exchange = exchangeWithRoute("/api/order/1", "8");
        Throwable propagated = subscribe(filter, exchange,
                chain(Mono.error(reactor.netty.http.client.PrematureCloseException.TEST_EXCEPTION)));

        assertNull(propagated);
        assertEquals(HttpStatus.BAD_GATEWAY, exchange.getResponse().getStatusCode());
        Map<?, ?> json = body(exchange);
        assertEquals(50200, ((Number) json.get("code")).intValue());
        assertEquals("上游连接提前关闭", json.get("message"));
        assertEquals("8", json.get("route_id"));
    }

    @Test
    void genericTimeoutMapsTo504() {
        MockServerWebExchange exchange = exchange("/x");
        subscribe(filter, exchange,
                chain(Mono.error(new TimeoutException("Did not observe any item within 1000ms"))));
        assertEquals(HttpStatus.GATEWAY_TIMEOUT, exchange.getResponse().getStatusCode());
    }

    /**
     * SCG 路由级 response-timeout 的实测口径（{@code NettyRoutingFilter} 源码 4.3.1：
     * Reactor {@code .timeout()} → SCG 自有 {@code TimeoutException}（继承
     * {@code java.lang.Exception}）→ onErrorMap 成 {@code ResponseStatusException(504)}
     * ——状态已对但 body 是 Boot 默认错误页；其 cause 即 SCG TimeoutException，
     * 本过滤器据此接管渲染统一信封（504 是 5xx，允许覆盖）。
     */
    @Test
    void scgRouteResponseTimeoutWrappedInResponseStatusExceptionMapsTo504Envelope() {
        MockServerWebExchange exchange = exchangeWithRoute("/api/order/1", "7");
        org.springframework.cloud.gateway.support.TimeoutException scgTimeout =
                new org.springframework.cloud.gateway.support.TimeoutException(
                        "Response took longer than timeout: PT0.3S");
        org.springframework.web.server.ResponseStatusException rse =
                new org.springframework.web.server.ResponseStatusException(
                        HttpStatus.GATEWAY_TIMEOUT, scgTimeout.getMessage(), scgTimeout);
        exchange.getResponse().setStatusCode(HttpStatus.GATEWAY_TIMEOUT); // SCG 已设 504（5xx 可覆盖）

        Throwable propagated = subscribe(filter, exchange, chain(Mono.error(rse)));

        assertNull(propagated);
        assertEquals(HttpStatus.GATEWAY_TIMEOUT, exchange.getResponse().getStatusCode());
        Map<?, ?> json = body(exchange);
        assertEquals(50400, ((Number) json.get("code")).intValue());
        assertEquals("上游响应超时", json.get("message"));
        assertEquals("7", json.get("route_id"));
        assertNotNull(exchange.getResponse().getHeaders().getFirst("X-Trace-Id"));
    }

    @Test
    void unclassifiedErrorPropagatesUntouched() {
        MockServerWebExchange exchange = exchange("/x");
        IllegalStateException boom = new IllegalStateException("plugin exploded");
        Throwable propagated = subscribe(filter, exchange, chain(Mono.error(boom)));

        assertSame(boom, propagated, "unclassified errors must propagate verbatim");
        assertNull(exchange.getResponse().getStatusCode(), "no status must be set");
        // 错误原样传播本身即证明过滤器未渲染信封（渲染路径不会再抛出错误）；
        // MockServerHttpResponse 对「未写体」的读取会抛 IllegalStateException，故不读体。
    }

    @Test
    void committedResponseIsNotWrittenTwice() {
        MockServerWebExchange exchange = exchangeWithRoute("/stream", "9");
        // 终端过滤器先写了部分响应（committed）再失败
        GatewayFilterChain terminal = ex -> ex.getResponse()
                .writeWith(Mono.just(ex.getResponse().bufferFactory().wrap("partial".getBytes())))
                .then(Mono.error(new ConnectException("Connection refused: localhost/[::1]:8082")));

        Throwable propagated = subscribe(filter, exchange, terminal);

        assertNull(propagated, "committed responses complete quietly instead of re-rendering");
        assertTrue(exchange.getResponse().isCommitted());
        String written = exchange.getResponse().getBodyAsString().block();
        assertNotNull(written);
        assertEquals("partial", written, "no second write may touch the body");
        assertNotEquals("上游不可达", written);
    }

    @Test
    void non5xxStatusAlreadySetIsNeverOverwritten() {
        MockServerWebExchange exchange = exchangeWithRoute("/x", "42");
        exchange.getResponse().setStatusCode(HttpStatus.BAD_REQUEST);
        ConnectException refused = new ConnectException("Connection refused");
        Throwable propagated = subscribe(filter, exchange, chain(Mono.error(refused)));

        assertSame(refused, propagated, "an already-set non-5xx status wins; error propagates");
        assertEquals(HttpStatus.BAD_REQUEST, exchange.getResponse().getStatusCode());
        // 错误传播 + 状态保持 400 即证明未覆盖未渲染（同上，未写体不可读）
    }

    @Test
    void already5xxStatusIsOverwrittenWithClassifiedSemantics() {
        MockServerWebExchange exchange = exchange("/x");
        exchange.getResponse().setStatusCode(HttpStatus.INTERNAL_SERVER_ERROR);
        subscribe(filter, exchange, chain(Mono.error(new ConnectException("Connection refused"))));
        assertEquals(HttpStatus.BAD_GATEWAY, exchange.getResponse().getStatusCode());
        assertEquals(50200, ((Number) body(exchange).get("code")).intValue());
    }

    /**
     * 真实栈上 {@code ReactorServerHttpResponse.getStatusCode()} 未显式设状态时回退
     * 读 Netty 底层响应（缺省 200 OK，永不为 null）——显式 200 与缺省 200 无法区分，
     * 故 200 一律视为「链上未决定」，放行映射（本用例锁定该语义）。
     */
    @Test
    void explicitOrFallback200DoesNotBlockMapping() {
        MockServerWebExchange exchange = exchange("/x");
        exchange.getResponse().setStatusCode(HttpStatus.OK);
        subscribe(filter, exchange, chain(Mono.error(new ConnectException("Connection refused"))));
        assertEquals(HttpStatus.BAD_GATEWAY, exchange.getResponse().getStatusCode());
        assertEquals(50200, ((Number) body(exchange).get("code")).intValue());
    }

    @Test
    void routeIdIsNullWhenNoRouteAttribute() {
        MockServerWebExchange exchange = exchange("/x");
        subscribe(filter, exchange, chain(Mono.error(new ConnectException("Connection refused"))));
        assertEquals(HttpStatus.BAD_GATEWAY, exchange.getResponse().getStatusCode());
        Map<?, ?> json = body(exchange);
        assertTrue(json.containsKey("route_id"));
        assertNull(json.get("route_id"));
    }

    @Test
    void engineTraceIdIsEchoedInHeaderAndBody() {
        MockServerWebExchange exchange = exchange("/x");
        exchange.getAttributes().put(GatewayConstants.TRACE_ID_KEY, "trace-abc-123");
        subscribe(filter, exchange, chain(Mono.error(new ConnectException("Connection refused"))));

        assertEquals("trace-abc-123",
                exchange.getResponse().getHeaders().getFirst("X-Trace-Id"));
        assertEquals("trace-abc-123", body(exchange).get("trace_id"));
    }

    private static void assertIterableEquals(java.util.List<?> expected, Iterable<?> actual) {
        int i = 0;
        for (Object o : actual) {
            assertTrue(i < expected.size(), "more fields than expected");
            assertEquals(expected.get(i), o, "field order mismatch at " + i);
            i++;
        }
        assertEquals(expected.size(), i, "fewer fields than expected");
    }
}
