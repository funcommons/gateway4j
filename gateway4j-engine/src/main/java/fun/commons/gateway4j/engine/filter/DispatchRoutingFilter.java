package fun.commons.gateway4j.engine.filter;

import fun.commons.gateway4j.common.constant.ErrorCode;
import fun.commons.gateway4j.common.constant.GatewayConstants;
import fun.commons.gateway4j.common.model.Route;
import fun.commons.gateway4j.engine.config.ConfigService;
import fun.commons.gateway4j.engine.route.dispatcher.RouteDispatcher;
import fun.commons.gateway4j.engine.web.GatewayErrorResponses;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.filter.RouteToRequestUrlFilter;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.net.URI;
import java.util.Map;

/**
 * Executes DISPATCH (分发) routes inside the SCG filter chain.
 *
 * <p>DISPATCH routes are registered in {@code DynamicRouteLocator} as SCG routes
 * with a real path predicate and a placeholder upstream URI. When SCG matches a
 * DISPATCH route, this filter (running after {@link RouteToRequestUrlFilter},
 * before the routing filter) resolves the actual target sub-route via
 * {@link RouteDispatcher} (HEADER/QUERY/BODY/GROOVY conditions, nested dispatch,
 * cycle & depth guards) and rewrites {@code GATEWAY_REQUEST_URL_ATTR} to the
 * target upstream. The standard SCG routing filter then performs the forward —
 * request body, headers and query are preserved, the request path is NOT
 * rewritten.</p>
 *
 * <p>解析失败的两种出口都在本过滤器内直接写出统一信封（S17-B2，不再落 Netty 兜底，
 * 也不再有裸 code=404/502 + 英文文案）：① 所有条件都不匹配 / 加权通道无可解析候选
 * → HTTP 404 + code=40401「分发路由无匹配分支」（{@code ErrorCode.DISPATCH_NO_BRANCH_MATCHED}）；
 * ② 条件命中但目标不可解析（草稿/未发布/不存在，{@link TargetNotRegisteredException}）
 * 或目标 upstream 无效（既有「invalid upstream」并入）→ HTTP 502 + code=50202
 * 「分支目标未注册：{目标名}」（{@code ErrorCode.DISPATCH_TARGET_NOT_REGISTERED}，
 * body 另含 {@code target_route}）。两者 body 都带 {@code route_id}（SCG 命中的分发
 * 路由 id）与 {@code trace_id}（与 {@code X-Trace-Id} 头同值）。子路由解析成功后的
 * 转发期上游故障不在此处置——错误原样传播给最外层 UpstreamErrorMappingFilter
 * （502/50200 语义不变）。Backend (BACKEND) routes are not touched and pass
 * straight through.</p>
 */
public class DispatchRoutingFilter implements GlobalFilter, org.springframework.core.Ordered {

    private static final Logger log = LoggerFactory.getLogger(DispatchRoutingFilter.class);

    /** After RouteToRequestUrlFilter (10000), well before NettyRoutingFilter (Integer.MAX_VALUE). */
    public static final int DISPATCH_FILTER_ORDER = RouteToRequestUrlFilter.ROUTE_TO_URL_FILTER_ORDER + 10;

    private final ConfigService configService;
    private final RouteDispatcher routeDispatcher;

    public DispatchRoutingFilter(ConfigService configService, RouteDispatcher routeDispatcher) {
        this.configService = configService;
        this.routeDispatcher = routeDispatcher;
    }

    @Override
    public int getOrder() {
        return DISPATCH_FILTER_ORDER;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        org.springframework.cloud.gateway.route.Route scgRoute =
                exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR);
        if (scgRoute == null) {
            return chain.filter(exchange);
        }
        Long routeId = parseRouteId(scgRoute.getId());
        if (routeId == null || !configService.isDispatchRoute(routeId)) {
            return chain.filter(exchange);
        }
        log.debug("Dispatch route {} handling request {}", routeId, exchange.getRequest().getPath().value());

        java.util.concurrent.atomic.AtomicBoolean resolved =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        return routeDispatcher.dispatchFrom(routeId, exchange)
                .doOnNext(r -> resolved.set(true))
                .flatMap(resolvedRoute -> forward(exchange, resolvedRoute, chain))
                // NOTE: forward()/chain.filter() complete EMPTY (Mono<Void>), so a plain
                // switchIfEmpty would fire after successful forwarding; only 404 when
                // dispatch() itself produced no resolution.
                .switchIfEmpty(Mono.defer(() -> {
                    if (resolved.get()) {
                        return Mono.empty();
                    }
                    // OAuth2 回调（?authCode=&state=）或 /logout 落在域名入口 DISPATCH 路由且无子分支时，
                    // 允许先交给下游 PluginExecutionFilter（如 DingTalkPlugin）短路处理，避免误报 40401。
                    if (isAuthControlRequest(exchange)
                            && !configService.composeChain(routeId).isEmpty()) {
                        exchange.getAttributes().put(GatewayConstants.ROUTE_ID_KEY, routeId);
                        exchange.getAttributes().put(PluginExecutionFilter.SKIP_FORWARD_ATTR, Boolean.TRUE);
                        return chain.filter(exchange)
                                .then(Mono.defer(() -> exchange.getResponse().isCommitted()
                                        ? Mono.empty()
                                        : respondNoBranchMatched(exchange, scgRoute)));
                    }
                    return respondNoBranchMatched(exchange, scgRoute);
                }))
                // S17-B2：解析期「条件命中但目标不可解析」（草稿/未发布/不存在）→
                // 502/50202 信封（含目标名）。只接本异常类型——DepthExceeded/
                // CyclicReference 照旧上抛（管理面口径），转发期上游故障（chain.filter
                // 的错误）类型不符原样传播给最外层 UpstreamErrorMappingFilter。
                .onErrorResume(fun.commons.gateway4j.engine.route.dispatcher.TargetNotRegisteredException.class,
                        e -> respondTargetNotRegistered(exchange, scgRoute, e.targetRouteId()));
    }

    private Mono<Void> forward(ServerWebExchange exchange,
                               fun.commons.gateway4j.engine.route.dispatcher.ResolvedRoute resolved,
                               GatewayFilterChain chain) {
        URI target = buildTargetUri(exchange.getRequest().getURI(), resolved.upstreamUrl());
        if (target == null) {
            // S17-B2：既有「目标 upstream 无效」并入 50202 文案（同一配置缺陷语义：
            // 分支目标不可用；目标名一并给出，运维可直接定位草稿/坏配置分支）。
            log.warn("Dispatch route resolved to invalid upstream '{}' for target {}, returning 502/50202",
                    resolved.upstreamUrl(), resolved.routeId());
            return respondTargetNotRegistered(exchange, scgRouteOf(exchange), resolved.routeId());
        }
        exchange.getAttributes().put(ServerWebExchangeUtils.GATEWAY_REQUEST_URL_ATTR, target);
        exchange.getAttributes().put(GatewayConstants.RESOLVED_ROUTE_KEY, resolved);
        exchange.getAttributes().put(GatewayConstants.ROUTE_ID_KEY, resolved.routeId());
        log.debug("Dispatch forwarding route={} path={} to upstream={}",
                resolved.routeId(), resolved.matchedPath(), resolved.upstreamUrl());
        return chain.filter(exchange);
    }

    private static boolean isAuthControlRequest(ServerWebExchange exchange) {
        var params = exchange.getRequest().getQueryParams();
        if (params.containsKey("authCode") && params.containsKey("state")) {
            return true;
        }
        String path = exchange.getRequest().getPath().value();
        if (path == null) {
            return false;
        }
        return path.equals("/logout")
                || path.endsWith("/logout")
                || path.contains("/_dingtalk/");
    }

    /** Keeps the original request path/query; swaps scheme://authority to the target upstream. */
    private URI buildTargetUri(URI original, String upstreamUrl) {
        if (upstreamUrl == null || upstreamUrl.isBlank()) {
            return null;
        }
        try {
            URI upstream = URI.create(upstreamUrl.trim());
            return new URI(upstream.getScheme(), upstream.getRawAuthority(),
                    original.getRawPath(), original.getRawQuery(), original.getRawFragment());
        } catch (Exception e) {
            log.warn("Cannot build target URI from upstream '{}': {}", upstreamUrl, e.getMessage());
            return null;
        }
    }

    /**
     * ① 无分支命中出口（S17-B2）：HTTP 404 + code=40401「分发路由无匹配分支」信封，
     * body 尾带 {@code route_id}（SCG 命中的分发路由 id）+ {@code trace_id}。info 级
     * 单行日志（分发 happy path 保持 debug——按请求打 info 太吵）。
     */
    private Mono<Void> respondNoBranchMatched(ServerWebExchange exchange,
                                              org.springframework.cloud.gateway.route.Route scgRoute) {
        log.info("Dispatch route {} matched path {} but no branch matched, returning 404/40401",
                scgRoute.getId(), exchange.getRequest().getPath().value());
        String traceId = GatewayErrorResponses.traceId(exchange);
        Map<String, Object> body = dispatchBody(ErrorCode.DISPATCH_NO_BRANCH_MATCHED.code(),
                ErrorCode.DISPATCH_NO_BRANCH_MATCHED.message(), scgRoute.getId(), null, traceId);
        return respond(exchange, HttpStatus.NOT_FOUND, body, traceId);
    }

    /**
     * ② 分支目标未注册出口（S17-B2）：HTTP 502 + code=50202「分支目标未注册：{目标名}」
     * 信封，body 尾带 {@code route_id}/{@code target_route}/{@code trace_id}。目标名经
     * ConfigService 全量路由表（routeCache 含草稿）解析——草稿不在已发布 routeMap，
     * dispatcher 只能报 id；查不到（行已删）回退 {@code "#<id>"}。
     */
    private Mono<Void> respondTargetNotRegistered(ServerWebExchange exchange,
                                                  org.springframework.cloud.gateway.route.Route scgRoute,
                                                  Long targetRouteId) {
        String targetName = targetRouteId == null ? "未知" : routeNameOf(targetRouteId);
        log.info("Dispatch route {} branch target {} ({}) not registered, returning 502/50202",
                scgRoute.getId(), targetRouteId, targetName);
        String traceId = GatewayErrorResponses.traceId(exchange);
        String message = ErrorCode.DISPATCH_TARGET_NOT_REGISTERED.message() + "：" + targetName;
        Map<String, Object> body = dispatchBody(ErrorCode.DISPATCH_TARGET_NOT_REGISTERED.code(),
                message, scgRoute.getId(), targetName, traceId);
        return respond(exchange, HttpStatus.BAD_GATEWAY, body, traceId);
    }

    /** 信封体：前五键与 {@link GatewayErrorResponses#envelope} 逐键同序，尾追加分发语义键。 */
    private Map<String, Object> dispatchBody(int code, String message, Object routeId,
                                             String targetRoute, String traceId) {
        Map<String, Object> body = GatewayErrorResponses.envelope(code, message);
        body.put("route_id", String.valueOf(routeId));
        if (targetRoute != null) {
            body.put("target_route", targetRoute);
        }
        body.put("trace_id", traceId);
        return body;
    }

    /** 目标名解析（全量路由表含草稿；删除/未知回退 {@code "#<id>"}，fail-open 不抛）。 */
    private String routeNameOf(Long targetRouteId) {
        try {
            Route route = configService.getRoute(targetRouteId);
            if (route != null && route.getRouteName() != null && !route.getRouteName().isBlank()) {
                return route.getRouteName();
            }
        } catch (Exception e) {
            log.debug("Cannot resolve route name for dispatch target {}: {}", targetRouteId, e.getMessage());
        }
        return "#" + targetRouteId;
    }

    private org.springframework.cloud.gateway.route.Route scgRouteOf(ServerWebExchange exchange) {
        return exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR);
    }

    private Mono<Void> respond(ServerWebExchange exchange, HttpStatus status,
                               Map<String, Object> body, String traceId) {
        if (exchange.getResponse().isCommitted()) {
            // defensive: nothing sensible to render anymore
            return exchange.getResponse().setComplete();
        }
        return GatewayErrorResponses.respond(exchange, status, body, traceId);
    }

    private Long parseRouteId(String id) {
        try {
            return Long.valueOf(id);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
