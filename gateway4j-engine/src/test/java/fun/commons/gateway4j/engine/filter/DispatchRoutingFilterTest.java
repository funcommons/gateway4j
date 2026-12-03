package fun.commons.gateway4j.engine.filter;

import fun.commons.gateway4j.common.constant.GatewayConstants;
import fun.commons.gateway4j.common.model.Route;
import fun.commons.gateway4j.common.model.RouteCondition;
import fun.commons.gateway4j.engine.config.ConfigService;
import fun.commons.gateway4j.engine.config.cache.PluginConfigCache;
import fun.commons.gateway4j.engine.config.cache.RouteConfigCache;
import fun.commons.gateway4j.engine.route.dispatcher.RouteDispatcher;
import fun.commons.gateway4j.engine.route.locator.DynamicRouteLocator;
import fun.commons.gateway4j.engine.route.matcher.RouteConditionMatcher;
import fun.commons.gateway4j.engine.route.matcher.RoutePathMatcher;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;

import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class DispatchRoutingFilterTest {

    private RouteDispatcher dispatcher;
    private ConfigService configService;
    private DispatchRoutingFilter filter;
    private List<Route> routes;
    private List<RouteCondition> conditions;

    @BeforeEach
    void setUp() {
        routes = new ArrayList<>();
        conditions = new ArrayList<>();
        dispatcher = new RouteDispatcher(new RoutePathMatcher(), new RouteConditionMatcher());
        configService = new ConfigService(new RouteConfigCache(), new PluginConfigCache(),
                dispatcher, event -> {}, () -> routes, () -> conditions, () -> List.of());
        filter = new DispatchRoutingFilter(configService, dispatcher);
    }

    private void seedDispatchSetup() {
        Route target = Route.builder().id(2L).routeName("sub").routeType("BACKEND")
                .path("/e2e/sub/**").upstreamUrl("http://127.0.0.1:19002")
                .status("PUBLISHED").sortOrder(1).build();
        Route dispatch = Route.builder().id(1L).routeName("disp").routeType("DISPATCH")
                .path("/e2e/dispatch/**").status("PUBLISHED").sortOrder(1).build();
        RouteCondition headerV1 = RouteCondition.builder()
                .routeId(1L).targetRouteId(2L).conditionType("HEADER").operator("EQ")
                .conditionKey("x-ver").conditionValue("v1").priority(1).build();
        routes.add(target);
        routes.add(dispatch);
        conditions.add(headerV1);
        configService.loadAllConfig();
    }

    private MockServerWebExchange exchange(String path, String routeId, String headerVer) {
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get(path).header("x-ver", headerVer).build()).build();
        exchange.getAttributes().put(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR,
                org.springframework.cloud.gateway.route.Route.async().id(routeId).uri(URI.create(DynamicRouteLocator.DISPATCH_PLACEHOLDER_URI))
                        .asyncPredicate(e -> Mono.just(true)).build());
        return exchange;
    }

    private GatewayFilterChain chain(boolean[] chained) {
        return ex -> {
            chained[0] = true;
            return Mono.empty();
        };
    }

    @Test
    void dispatchResolvesTargetAndRewritesRequestUrl() {
        seedDispatchSetup();
        MockServerWebExchange exchange = exchange("/e2e/dispatch/ping?k=v", "1", "v1");
        boolean[] chained = {false};

        filter.filter(exchange, chain(chained)).block();

        assertTrue(chained[0]);
        URI url = exchange.getRequiredAttribute(ServerWebExchangeUtils.GATEWAY_REQUEST_URL_ATTR);
        assertEquals("http://127.0.0.1:19002/e2e/dispatch/ping?k=v", url.toString());
        assertEquals(2L, (Long) exchange.getAttribute(GatewayConstants.ROUTE_ID_KEY));
    }

    @Test
    void dispatchWithoutMatchingConditionReturns404() {
        seedDispatchSetup();
        MockServerWebExchange exchange = exchange("/e2e/dispatch/ping", "1", "v2");
        boolean[] chained = {false};

        filter.filter(exchange, chain(chained)).block();

        assertFalse(chained[0], "request must not be forwarded");
        assertEquals(HttpStatus.NOT_FOUND, exchange.getResponse().getStatusCode());
    }

    /**
     * S17-B2：无分支命中的 404 必须是语义化信封——code=40401「分发路由无匹配分支」，
     * body 尾带 route_id + trace_id（与 X-Trace-Id 头同值），不再出裸 404 + 英文文案。
     */
    @Test
    void dispatch404CarriesJsonEnvelopeAndTraceHeader() {
        seedDispatchSetup();
        MockServerWebExchange exchange = exchange("/e2e/dispatch/ping", "1", "v2");
        boolean[] chained = {false};

        filter.filter(exchange, chain(chained)).block();

        // envelope shape identical to GatewayErrorAdvice + route_id/trace_id (S14-B7 同形)
        String body = exchange.getResponse().getBodyAsString().block();
        assertNotNull(body);
        Map<?, ?> json = fun.commons.gateway4j.common.util.JsonUtils.parseObject(body, Map.class);
        assertEquals(40401, ((Number) json.get("code")).intValue(), "无分支命中 → 40401");
        assertEquals("分发路由无匹配分支", json.get("message"));
        assertEquals(Boolean.FALSE, json.get("success"));
        assertEquals(Boolean.TRUE, json.get("fail"));
        assertTrue(json.containsKey("data"));
        assertNull(json.get("data"));
        assertEquals("1", json.get("route_id"), "route_id = SCG 命中的分发路由 id");
        // contract field order
        assertIterableEquals(List.of("code", "message", "data", "success", "fail", "route_id", "trace_id"),
                ((java.util.LinkedHashMap<?, ?>) json).keySet());

        // headers: JSON content type + trace id (engine attr if set, else UUID)
        assertEquals("application/json", String.valueOf(
                exchange.getResponse().getHeaders().getContentType()));
        String traceId = exchange.getResponse().getHeaders().getFirst("X-Trace-Id");
        assertNotNull(traceId, "X-Trace-Id header must be present");
        assertFalse(traceId.isBlank());
        assertEquals(traceId, json.get("trace_id"), "头与 body trace_id 同值");

        // a pre-set engine trace id must be echoed verbatim, not replaced
        MockServerWebExchange withTrace = exchange("/e2e/dispatch/ping", "1", "v2");
        withTrace.getAttributes().put(GatewayConstants.TRACE_ID_KEY, "trace-abc-123");
        filter.filter(withTrace, chain(new boolean[1])).block();
        assertEquals("trace-abc-123",
                withTrace.getResponse().getHeaders().getFirst("X-Trace-Id"));
    }

    /**
     * S17-B2：条件命中但目标是草稿/未发布/不存在 → 502 + code=50202
     * 「分支目标未注册：{目标名}」，body 带 route_id/target_route/trace_id。
     * 不再静默 continue 到低优先级分支（流量落到操作者没有配置的分支会掩盖配置缺陷）。
     */
    @Test
    void draftTargetAnswers50202WithTargetName() {
        Route draftTarget = Route.builder().id(4L).routeName("payment_service").routeType("BACKEND")
                .path("/e2e/draft/**").upstreamUrl("http://127.0.0.1:19004")
                .status("DRAFT").sortOrder(4).build();
        Route dispatch = Route.builder().id(1L).routeName("disp").routeType("DISPATCH")
                .path("/e2e/dispatch/**").status("PUBLISHED").sortOrder(1).build();
        RouteCondition toDraft = RouteCondition.builder()
                .routeId(1L).targetRouteId(4L).conditionType("HEADER").operator("EQ")
                .conditionKey("x-ver").conditionValue("draft").priority(1).build();
        routes.add(draftTarget);
        routes.add(dispatch);
        conditions.add(toDraft);
        configService.loadAllConfig();

        MockServerWebExchange exchange = exchange("/e2e/dispatch/x", "1", "draft");
        boolean[] chained = {false};
        filter.filter(exchange, chain(chained)).block();

        assertFalse(chained[0], "目标未注册不得转发（更不得落 Netty 兜底）");
        assertEquals(HttpStatus.BAD_GATEWAY, exchange.getResponse().getStatusCode());
        Map<?, ?> json = fun.commons.gateway4j.common.util.JsonUtils
                .parseObject(exchange.getResponse().getBodyAsString().block(), Map.class);
        assertEquals(50202, ((Number) json.get("code")).intValue());
        assertEquals("分支目标未注册：payment_service", json.get("message"), "message 必须含目标名");
        assertEquals("1", json.get("route_id"));
        assertEquals("payment_service", json.get("target_route"));
        assertNotNull(json.get("trace_id"));
        assertEquals(Boolean.FALSE, json.get("success"));
    }

    /**
     * S17-B2 回归钉：已发布子路由解析成功后走真实转发路径——转发失败（上游不可达）
     * 的错误必须原样传播（不吞、不改判 50202），由最外层 UpstreamErrorMappingFilter
     * 按 cause 分类渲染 502/50200（E2E 另验）。条件命中目标未注册（50202）只属于
     * 「解析期配置缺陷」，与「转发期上游故障」是两种出口。
     */
    @Test
    void publishedSubRouteUpstreamFailureStillPropagatesToOuterMapping() {
        seedDispatchSetup(); // sub (id=2, PUBLISHED, upstream 127.0.0.1:19002 unreachable)
        MockServerWebExchange exchange = exchange("/e2e/dispatch/ping", "1", "v1");
        boolean[] chained = {false};

        RuntimeException thrown = assertThrows(RuntimeException.class, () ->
                filter.filter(exchange, ex -> {
                    chained[0] = true;
                    return Mono.error(new java.net.ConnectException("Connection refused"));
                }).block());

        assertTrue(chained[0], "已发布子路由必须真实转发（解析成功不走错误出口）");
        assertNotNull(exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_REQUEST_URL_ATTR),
                "转发 URL 已改写到子路由上游");
        assertTrue(String.valueOf(thrown).contains("Connection refused"),
                "转发期上游故障必须原样传播给最外层 UpstreamErrorMappingFilter（502/50200 语义不变），实际: " + thrown);
        assertFalse(exchange.getResponse().isCommitted(), "解析期不得写响应（错误出口只在解析失败时触发）");
    }

    /**
     * S17-B2：既有「目标 upstream 无效」并入 50202 文案——同一配置缺陷语义
     * （分支目标不可用），message 同样带目标名，body 带 route_id/target_route/trace_id。
     */
    @Test
    void dispatchInvalidUpstreamReturns50202WithTargetName() {
        Route brokenTarget = Route.builder().id(3L).routeName("broken").routeType("BACKEND")
                .path("/e2e/broken/**").upstreamUrl("   ")
                .status("PUBLISHED").sortOrder(1).build();
        Route dispatch = Route.builder().id(1L).routeName("disp").routeType("DISPATCH")
                .path("/e2e/dispatch/**").status("PUBLISHED").sortOrder(1).build();
        RouteCondition toBroken = RouteCondition.builder()
                .routeId(1L).targetRouteId(3L).conditionType("HEADER").operator("EQ")
                .conditionKey("x-ver").conditionValue("broken").priority(1).build();
        routes.add(brokenTarget);
        routes.add(dispatch);
        conditions.add(toBroken);
        configService.loadAllConfig();

        MockServerWebExchange exchange = exchange("/e2e/dispatch/x", "1", "broken");
        boolean[] chained = {false};
        filter.filter(exchange, chain(chained)).block();

        assertFalse(chained[0]);
        assertEquals(HttpStatus.BAD_GATEWAY, exchange.getResponse().getStatusCode());
        Map<?, ?> json = fun.commons.gateway4j.common.util.JsonUtils
                .parseObject(exchange.getResponse().getBodyAsString().block(), Map.class);
        assertEquals(50202, ((Number) json.get("code")).intValue(), "upstream 无效并入 50202");
        assertEquals("分支目标未注册：broken", json.get("message"));
        assertEquals("broken", json.get("target_route"));
        assertEquals("1", json.get("route_id"));
        assertEquals(Boolean.FALSE, json.get("success"));
        assertNotNull(exchange.getResponse().getHeaders().getFirst("X-Trace-Id"));
    }

    @Test
    void backendRoutePassesThroughUntouched() {
        seedDispatchSetup();
        MockServerWebExchange exchange = exchange("/e2e/sub/ping", "2", "v1");
        boolean[] chained = {false};

        filter.filter(exchange, chain(chained)).block();

        assertTrue(chained[0]);
        assertNull(exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_REQUEST_URL_ATTR));
    }

    @Test
    void requestWithoutRouteAttributePassesThrough() {
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/x").build()).build();
        boolean[] chained = {false};

        filter.filter(exchange, chain(chained)).block();

        assertTrue(chained[0]);
    }

    // ---------------- S20-B3 覆盖率补齐：filter 合同 / 非数值路由 id / 已提交响应防御 ----------------

    @Test
    void s20b3FilterOrderContractAndNonNumericScgRouteId() {
        assertEquals(DispatchRoutingFilter.DISPATCH_FILTER_ORDER, filter.getOrder(), "order 合同钉住");

        // SCG route id 非数值 → parseRouteId → null → 无 DISPATCH 语义 → 透传 chain
        MockServerWebExchange exchange = exchange("/e2e/dispatch/ping", "not-a-number", "v1");
        boolean[] chained = {false};
        org.junit.jupiter.api.Assertions.assertDoesNotThrow(
                () -> filter.filter(exchange, chain(chained)).block());
        assertTrue(chained[0], "非数值 route id → 非 dispatch 语义 → 放行");
    }

    @Test
    void s20b3CommittedResponseShortCircuitsErrorEnvelope() {
        // 目标草稿 → 本应 502/50202；响应已提交 → respond 走防御分支（不再渲染信封）
        Route draft = Route.builder().id(3L).routeName("draft").routeType("BACKEND")
                .path("/e2e/draft/**").upstreamUrl("http://draft").status("DRAFT").sortOrder(1).build();
        Route dispatch = Route.builder().id(1L).routeName("disp").routeType("DISPATCH")
                .path("/e2e/dispatch/**").status("PUBLISHED").sortOrder(1).build();
        RouteCondition toDraft = RouteCondition.builder()
                .routeId(1L).targetRouteId(3L).conditionType("HEADER").operator("EQ")
                .conditionKey("x-ver").conditionValue("draft").priority(1).build();
        routes.add(draft);
        routes.add(dispatch);
        conditions.add(toDraft);
        configService.loadAllConfig();

        MockServerWebExchange exchange = exchange("/e2e/dispatch/x", "1", "draft");
        exchange.getResponse().setComplete().block(); // 预提交
        boolean[] chained = {false};
        filter.filter(exchange, chain(chained)).block();
        assertFalse(chained[0]);
    }
}
