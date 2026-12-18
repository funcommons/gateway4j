package fun.commons.gateway4j.engine.filter;

import fun.commons.gateway4j.common.constant.ErrorCode;
import fun.commons.gateway4j.common.constant.GatewayConstants;
import fun.commons.gateway4j.common.security.OutboundAddressGuard;
import fun.commons.gateway4j.engine.web.GatewayErrorResponses;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.core.Ordered;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;

import java.net.URI;
import java.time.Duration;
import java.util.Map;

/**
 * S18-B2 数据面出站守卫（docs/archive/ui-v2/实施契约.md §16.1 S18-B2 数据面部分）：对
 * <b>最终上游 URL</b>（{@code GATEWAY_REQUEST_URL_ATTR}——BACKEND 由
 * RouteToRequestUrlFilter 从路由 upstream 生成；DISPATCH 由
 * {@link DispatchRoutingFilter} 解析分支目标后覆写；插件链还可能经 RewritePlugin
 * 改写 path）做 CIDR 黑名单检查，命中在真实外连（NettyRoutingFilter）之前自答。
 *
 * <p>顺序 {@link #OUTBOUND_GUARD_FILTER_ORDER} = PluginExecutionFilter + 10（10030）：
 * 严格晚于分发解析（10010）与插件链改写（10020）——检查的必须是转发真正会用的地址；
 * 严格早于 Netty 转发（MAX_VALUE）——拦截发生在任何真实网络 I/O 之前。</p>
 *
 * <p>命中 → HTTP 502 + 统一信封 {@code {code:50203 目标地址被安全策略禁止, data:null,
 * success:false, fail:true, route_id, trace_id}}（{@code ErrorCode.UPSTREAM_BLOCKED_BY_POLICY}，
 * 5xxxx 数据面镜像段；route_id 优先取分发解析出的目标路由 {@code gw4j:routeId}，
 * 缺省回落 SCG 路由 id）+ {@code X-Trace-Id} 头。判定结果按 <b>URL 字符串</b> Caffeine
 * 缓存 30s（上限 1000 条）——黑名单检查需要 DNS 解析，不能每个请求都打；TTL 即黑名单
 * 更新的最长生效延迟（管理面 yml 改 {@code gateway4j.security.blocked-cidrs} 需重启
 * 本守卫的 bean，缓存 TTL 只影响重复判定的解析成本）。</p>
 *
 * <p>守卫 bean 由 {@code SecurityGuardConfiguration} 提供（与 admin 探测/回放同一
 * {@code gateway4j.security.blocked-cidrs} 口径）。</p>
 */
public class OutboundGuardFilter implements GlobalFilter, Ordered {

    /** order：PluginExecutionFilter(10020) + 10 —— 分发/插件链之后、Netty 转发之前。 */
    public static final int OUTBOUND_GUARD_FILTER_ORDER =
            PluginExecutionFilter.PLUGIN_FILTER_ORDER + 10;

    private static final Logger log = LoggerFactory.getLogger(OutboundGuardFilter.class);

    private final OutboundAddressGuard guard;
    private final Cache<String, Boolean> verdicts;

    public OutboundGuardFilter(OutboundAddressGuard guard) {
        this(guard, Caffeine.newBuilder()
                .maximumSize(1000)
                .expireAfterWrite(Duration.ofSeconds(30))
                .build());
    }

    /** 全量构造（测试注入缓存/计数解析器）。 */
    OutboundGuardFilter(OutboundAddressGuard guard, Cache<String, Boolean> verdicts) {
        this.guard = guard == null ? new OutboundAddressGuard() : guard;
        this.verdicts = verdicts;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        URI target = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_REQUEST_URL_ATTR);
        if (target == null || target.getScheme() == null) {
            // 未到转发语义（无最终上游属性）——直接放行
            return chain.filter(exchange);
        }
        Boolean verdict = verdicts.get(target.toString(), url -> guard.blocked(url));
        if (!Boolean.TRUE.equals(verdict)) {
            return chain.filter(exchange);
        }
        String routeId = routeIdOf(exchange);
        String traceId = GatewayErrorResponses.traceId(exchange);
        log.warn("[出站守卫] 上游地址被安全策略禁止，已在真实外连前拦截: route_id={} target={}",
                routeId, target);
        Map<String, Object> body = GatewayErrorResponses.envelope(
                ErrorCode.UPSTREAM_BLOCKED_BY_POLICY.code(), ErrorCode.UPSTREAM_BLOCKED_BY_POLICY.message());
        body.put("route_id", routeId);
        body.put("trace_id", traceId);
        if (exchange.getResponse().isCommitted()) {
            return exchange.getResponse().setComplete();
        }
        return GatewayErrorResponses.respond(exchange, HttpStatus.BAD_GATEWAY, body, traceId);
    }

    /** 分发解析出的目标路由 id 优先（gw4j:routeId），缺省回落 SCG 路由 id。 */
    private String routeIdOf(ServerWebExchange exchange) {
        Object resolved = exchange.getAttribute(GatewayConstants.ROUTE_ID_KEY);
        if (resolved != null) {
            return String.valueOf(resolved);
        }
        Route route = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR);
        return route != null ? String.valueOf(route.getId()) : null;
    }

    @Override
    public int getOrder() {
        return OUTBOUND_GUARD_FILTER_ORDER;
    }
}
