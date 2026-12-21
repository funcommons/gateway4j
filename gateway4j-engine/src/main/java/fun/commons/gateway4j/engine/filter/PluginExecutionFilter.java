package fun.commons.gateway4j.engine.filter;

import fun.commons.gateway4j.common.constant.GatewayConstants;
import fun.commons.gateway4j.engine.config.ConfigService;
import fun.commons.gateway4j.engine.metrics.InFlightRequestTracker;
import fun.commons.gateway4j.engine.plugin.chain.ChainEntry;
import fun.commons.gateway4j.engine.plugin.chain.ConfiguredPlugin;
import fun.commons.gateway4j.engine.plugin.chain.FailSafePluginChainRunner;
import fun.commons.gateway4j.engine.plugin.metrics.PluginExecutionStats;
import fun.commons.gateway4j.engine.plugin.runtime.PluginInstanceRegistry;
import fun.commons.gateway4j.plugin.api.GatewayPlugin;
import fun.commons.gateway4j.plugin.api.PluginConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Bridges the gateway plugin chain into the SCG filter chain —— <b>S23-B2 单链洋葱模型</b>
 * （契约 §16.6 目标模型 1/3/4，ADR-022）+ <b>S24 位置模型</b>（契约 §16.7，ADR-023）：
 *
 * <pre>共享段（route_id IS NULL 的位置，sort 升序）→ 路由段（route_id = r 的位置，sort 升序）→ [转发（SCG routing filter）]</pre>
 *
 * <ul>
 *   <li><b>每请求只装配一条链（按位置）</b>：{@code configService.composeChain(routeId)}
 *       —— 装载期建好的位置索引（{@link ChainEntry} = 定义行 + 位置 id + 顺序 + 生效配置）
 *       里取「共享段去掉被本路由覆盖的位置 → 路由段」。<b>覆盖规则</b>：一条链里一个定义
 *       只出一个生效位置——路由段有该定义的位置就用它（配置与位置都以路由段为准），没有
 *       才用共享段的。scope / plugin_phase 都不参与过滤与排序（前者引擎零读，后者只是
 *       描述性元数据）。index 0 最外层：排前者<b>前置段先执行、后置段后执行</b>。</li>
 *   <li><b>每位置配置</b>：{@code appendInstances} 把位置生效配置（定义 ‖ binding_config
 *       浅合并）包进 {@link ConfiguredPlugin}；执行时 runner 只建一个请求级无配置
 *       PluginContext，位置配置由 ConfiguredPlugin 以不可变视图（{@code ctx.withConfig}
 *       ）绑给委托，插件经 {@code ctx.config()} 读取。</li>
 *   <li><b>终点 = 转发</b>：{@code FailSafePluginChainRunner.executeFn(exchange,
 *       this::forward)} 的续体就是 SCG 转发本身——Retry / CircuitBreaker 等算子包住
 *       的是整条下游（含转发），对上游故障可达（旧模型 PRE 链终点是 {@code Mono.empty()}，
 *       转发与 POST 链挂在后面，重试/熔断只包住「PRE 链余部」，F4）。</li>
 *   <li><b>短路</b> = 插件不调 {@code chain.execute}：转发不发生，外层插件的后置段
 *       （doOnSuccess / .then）照常执行——命中 / 鉴权拒绝 / Mock 都进日志与指标
 *       （旧模型整条 POST 链不跑）。</li>
 *   <li><b>转发失败标记在终点设置</b>：{@code FORWARD_ERROR_ATTR} = 异常简单类名、
 *       {@code GatewayConstants.FORWARD_STATUS_KEY} = {@code UpstreamFailure.classify}
 *       的状态（未分类 502），写在入口 exchange 的 attributes 上（mutate 不拷贝
 *       attributes，各视图共享）；每次转发尝试前清空（重试成功不误标）。错误原样
 *       上抛到最外层 {@link UpstreamErrorMappingFilter}。转发成功之后插件后置段抛错
 *       → runner 吞掉（fail-open，响应已产出不能再改写）。</li>
 *   <li>S11-4d：链上插件可把 mutated exchange 向下传（如响应装饰器），转发改用链的
 *       <b>最终 exchange</b>——mutation（rewrite/decorator）直达上游调用。</li>
 *   <li>Every plugin runs fail-open (see {@link FailSafePluginChainRunner}): a
 *       plugin error is logged and the chain continues.</li>
 * </ul>
 */
public class PluginExecutionFilter implements GlobalFilter, org.springframework.core.Ordered {

    private static final Logger log = LoggerFactory.getLogger(PluginExecutionFilter.class);

    /**
     * After {@link DispatchRoutingFilter} (so the serving route is already known
     * for dispatch flows) and well before the routing filter (Integer.MAX_VALUE),
     * which means plugin pre-sections run before the upstream call and post-sections
     * after the forward has produced its outcome.
     */
    public static final int PLUGIN_FILTER_ORDER = DispatchRoutingFilter.DISPATCH_FILTER_ORDER + 10;

    /**
     * Set by the builtin RewritePlugin (gateway4j-plugin-builtins) when a PRE
     * rewrite rule matched; the engine consumes it here to actually rewrite the
     * forwarded request path (the plugin itself cannot touch the SCG forward).
     * Keep in sync with RewritePlugin — key = GatewayConstants.PLUGIN_CONTEXT_PREFIX + "rewrite_uri".
     */
    static final String REWRITE_URI_ATTR = "gw4j:rewrite_uri";

    /**
     * Serving route's configured path pattern (e.g. {@code /api/user/**}), exposed
     * to plugins for per-route metric tagging. Keep the literal in sync with
     * MetricsPlugin ("gw4j:routePathPattern") — plugin-api cannot carry the key.
     */
    public static final String ROUTE_PATH_PATTERN_ATTR = "gw4j:routePathPattern";

    /**
     * Set by {@link DispatchRoutingFilter} when an auth control request (e.g. OAuth callback
     * or {@code /logout}) falls through without a matching dispatch branch so downstream
     * auth plugins can handle it, while preventing the terminal SCG routing filter from
     * forwarding to a placeholder {@code no://op} URI if no plugin short-circuits.
     */
    public static final String SKIP_FORWARD_ATTR = "gw4j:skipForward";

    /**
     * Set at the FORWARD TERMINAL on a forward failure — value is the exception
     * simple name (e.g. {@code AnnotatedConnectException}). Outer plugin
     * post-sections (MetricsPlugin) count upstream errors even though the response
     * status is not rendered yet. Cleared before every forward attempt so a
     * successful retry leaves no stale marker. Keep the literal in sync with
     * MetricsPlugin ("gw4j:forwardError").
     */
    public static final String FORWARD_ERROR_ATTR = "gw4j:forwardError";

    private final ConfigService configService;
    private final PluginInstanceRegistry pluginRegistry;
    private final InFlightRequestTracker inFlightTracker;
    private final PluginExecutionStats executionStats;

    /**
     * S11a 影子回放共享口令（{@code gateway4j.debug.shadow-token}）；{@code null}/blank
     * 表示影子识别关闭（任何头都不构成影子请求）。空/不匹配一律按普通流量计数。
     */
    private final String shadowToken;

    public PluginExecutionFilter(ConfigService configService, PluginInstanceRegistry pluginRegistry) {
        this(configService, pluginRegistry, null, null);
    }

    /** 影子识别关闭的等价构造（既有调用方兼容口径）。 */
    public PluginExecutionFilter(ConfigService configService, PluginInstanceRegistry pluginRegistry,
                                 InFlightRequestTracker inFlightTracker, PluginExecutionStats executionStats) {
        this(configService, pluginRegistry, inFlightTracker, executionStats, null);
    }

    public PluginExecutionFilter(ConfigService configService, PluginInstanceRegistry pluginRegistry,
                                 InFlightRequestTracker inFlightTracker, PluginExecutionStats executionStats,
                                 String shadowToken) {
        this.configService = configService;
        this.pluginRegistry = pluginRegistry;
        this.inFlightTracker = inFlightTracker;
        this.executionStats = executionStats;
        this.shadowToken = shadowToken;
    }

    @Override
    public int getOrder() {
        return PLUGIN_FILTER_ORDER;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        exchange.getAttributes().putIfAbsent(GatewayConstants.REQUEST_START_TIME_KEY, System.nanoTime());
        // S11a 影子请求识别（廉价操作：一次头读 + 字符串比对）：口令匹配才置
        // SHADOW_KEY attr（MetricsPlugin 早退与 PluginExecutionStats 守卫据此豁免
        // 统计）；空/不匹配一律按普通流量处理（防伪造头逃逸统计）。
        boolean shadow = isShadowRequest(exchange);
        if (shadow) {
            exchange.getAttributes().put(GatewayConstants.SHADOW_KEY, Boolean.TRUE);
        }
        Long routeId = resolveRouteId(exchange);
        exposeRoutePathPattern(exchange, routeId);

        // P1-1 in-flight gauge: counted from plugin-chain start until this filter's
        // Mono terminates (forward + post-sections included). Requests that never match
        // a route never reach this filter (fail fast with 404) and are not counted;
        // a route whose path pattern is unreadable lands in the "_other" bucket.
        // Shadow (debug replay) requests are NOT counted; the doFinally decrement
        // below stays untouched — decrementing a never-incremented bucket is a
        // safe no-op.
        String inFlightBucket = inFlightTracker == null ? null
                : inFlightTracker.bucketFor(exchange.getAttribute(ROUTE_PATH_PATTERN_ATTR));
        if (inFlightTracker != null && !shadow) {
            inFlightTracker.increment(inFlightBucket);
        }

        // 影子请求不记插件级统计（ok/skipped/error 全豁免）：runner 侧传 null 即关，
        // 编排期 skipped 由 appendInstances 走 exchange-aware record 守卫。
        PluginExecutionStats activeStats = shadow ? null : executionStats;

        // S24 位置模型单链：共享段（外→内）→ 路由段 → 转发终点；scope 引擎零读
        List<GatewayPlugin> plugins = compose(routeId, exchange);
        if (log.isDebugEnabled() && !plugins.isEmpty()) {
            log.debug("Plugin chain for route {}: chain={}", routeId, ids(plugins));
        }

        return new FailSafePluginChainRunner(plugins, activeStats)
                .executeFn(exchange, forwarding -> forward(exchange, forwarding, chain))
                .doFinally(signal -> {
                    if (inFlightTracker != null) {
                        inFlightTracker.decrement(inFlightBucket);
                    }
                });
    }

    /**
     * S23-B2 转发终点：收到的是链的最终 exchange（S11-4d 语义保留——插件 mutate 的
     * 视图直达转发）。失败标记口径：{@code FORWARD_ERROR_ATTR} = 异常简单类名、
     * {@code FORWARD_STATUS_KEY} = classify 状态（未分类 502），写在入口 exchange 的
     * attributes 上（mutate 不拷贝 attributes，各视图共享）。
     *
     * <p>每次转发尝试（订阅）前清空标记——重试算子重订阅本续体时，第一次失败的标记
     * 在第二次尝试前被清掉，重试成功不误标；最后一次失败则标记就位，外层后置段与
     * {@link UpstreamErrorMappingFilter} 读取。</p>
     */
    private Mono<Void> forward(ServerWebExchange entry, ServerWebExchange forwarding,
                               GatewayFilterChain chain) {
        if (forwarding.getResponse().isCommitted()) {
            // 短路插件已写出响应（或链开始前已提交）：转发不得再跑
            log.debug("Response committed before forward, skipping forward");
            return Mono.empty();
        }
        if (Boolean.TRUE.equals(forwarding.getAttribute(SKIP_FORWARD_ATTR))) {
            // 无上游转发目标（例如 DISPATCH 无分支放行给认证插件但插件未短路）：交回外层兜底 40401
            return Mono.empty();
        }
        applyRewrite(forwarding);
        return chain.filter(forwarding)
                .doOnSubscribe(s -> clearForwardFailureMarkers(entry))
                .doOnError(markForwardFailure(entry));
    }

    /** 清空入口 exchange 上的转发失败标记（每次转发尝试前调用——重试成功不误标）。 */
    private void clearForwardFailureMarkers(ServerWebExchange entry) {
        entry.getAttributes().remove(FORWARD_ERROR_ATTR);
        entry.getAttributes().remove(GatewayConstants.FORWARD_STATUS_KEY);
    }

    /** 在入口 exchange 上设置转发失败标记（异常简单类名 + classify 映射状态）。 */
    private java.util.function.Consumer<Throwable> markForwardFailure(ServerWebExchange entry) {
        return forwardError -> {
            entry.getAttributes().put(FORWARD_ERROR_ATTR, forwardError.getClass().getSimpleName());
            // S17-B1 D-1: expose the mapped HTTP status for post-section observers too —
            // the final 502/504 is only rendered by the outermost UpstreamErrorMappingFilter
            // afterwards, so the plugin cannot read it off the response yet. Classification
            // stays single-sourced in UpstreamFailure.classify (no second exception-name
            // map); unclassified errors fall back to 502 (the safe default for a failed
            // forward — same bucket UpstreamErrorMappingFilter leaves them in).
            UpstreamErrorMappingFilter.UpstreamFailure failure =
                    UpstreamErrorMappingFilter.UpstreamFailure.classify(forwardError);
            entry.getAttributes().put(GatewayConstants.FORWARD_STATUS_KEY,
                    failure != null ? failure.status.value() : HttpStatus.BAD_GATEWAY.value());
        };
    }

    /**
     * Applies a PRE-phase path rewrite requested by the builtin RewritePlugin
     * ({@code gw4j:rewrite_uri} attribute) to the SCG forward URL. Runs after
     * {@link DispatchRoutingFilter} (which set {@code GATEWAY_REQUEST_URL_ATTR}
     * to the target upstream, keeping the original path) and before the routing
     * filter subscribes, so the forward carries the rewritten path. Only the
     * path is replaced; scheme/authority/query are preserved.
     */
    private void applyRewrite(ServerWebExchange exchange) {
        String rewritten = exchange.getAttribute(REWRITE_URI_ATTR);
        if (rewritten == null || rewritten.isBlank()) {
            return;
        }
        URI current = exchange.getRequiredAttribute(ServerWebExchangeUtils.GATEWAY_REQUEST_URL_ATTR);
        String path = rewritten.startsWith("/") ? rewritten : "/" + rewritten;
        try {
            URI target = new URI(current.getScheme(), current.getRawAuthority(),
                    path.isEmpty() ? "/" : path, current.getRawQuery(), current.getRawFragment());
            exchange.getAttributes().put(ServerWebExchangeUtils.GATEWAY_REQUEST_URL_ATTR, target);
            log.info("Rewrite applied: {}{} -> {}{}", current.getRawAuthority(), current.getRawPath(),
                    target.getRawAuthority(), target.getRawPath());
        } catch (Exception e) {
            log.warn("Rewrite target '{}' invalid for upstream URI {}, keeping original path: {}",
                    rewritten, current, e.getMessage());
        }
    }

    /**
     * Exposes the serving route's configured path pattern (gw4j:routePathPattern)
     * for per-route metric tagging (MetricsPlugin → /v1/monitor/routes/status, which
     * indexes meters by the route's configured path). Fail-open: an unreadable
     * route row only degrades metrics tagging, never the request.
     */
    private void exposeRoutePathPattern(ServerWebExchange exchange, Long routeId) {
        if (routeId == null || exchange.getAttributes().containsKey(ROUTE_PATH_PATTERN_ATTR)) {
            return;
        }
        try {
            fun.commons.gateway4j.common.model.Route route = configService.getRoute(routeId);
            if (route != null && route.getPath() != null && !route.getPath().isBlank()) {
                exchange.getAttributes().put(ROUTE_PATH_PATTERN_ATTR, route.getPath());
                return;
            }
            // D-02：四层模型下最终 SERVICE 节点无 path（path=null），沿 dispatchPath 逆序回溯
            // 取所属 RULE（路径）节点的 path pattern，确保监控指标归因键一致且不产生高基数。
            Object resolvedObj = exchange.getAttribute(GatewayConstants.RESOLVED_ROUTE_KEY);
            if (resolvedObj instanceof fun.commons.gateway4j.engine.route.dispatcher.ResolvedRoute resolved
                    && resolved.dispatchPath() != null) {
                java.util.List<Long> chain = resolved.dispatchPath();
                for (int i = chain.size() - 1; i >= 0; i--) {
                    fun.commons.gateway4j.common.model.Route hop = configService.getRoute(chain.get(i));
                    if (hop != null && hop.getPath() != null && !hop.getPath().isBlank()) {
                        exchange.getAttributes().put(ROUTE_PATH_PATTERN_ATTR, hop.getPath());
                        return;
                    }
                }
            }
        } catch (Exception e) {
            log.debug("Cannot expose route path pattern for route {}: {}", routeId, e.getMessage());
        }
    }

    /**
     * Serving route id: set by DispatchRoutingFilter for dispatch flows (target
     * sub-route), otherwise the SCG-matched route id (BACKEND flow).
     */
    private Long resolveRouteId(ServerWebExchange exchange) {
        Object resolved = exchange.getAttribute(GatewayConstants.ROUTE_ID_KEY);
        if (resolved instanceof Long id) {
            return id;
        }
        org.springframework.cloud.gateway.route.Route scgRoute =
                exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR);
        if (scgRoute == null) {
            return null;
        }
        try {
            return Long.valueOf(scgRoute.getId());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * S24 位置模型装配（装载期索引 + 请求期 O(1) 组装）：共享段去掉被本路由路由段
     * 覆盖的位置 → 路由段（覆盖规则：一条链里一个定义只出一个生效位置）。
     * {@code routeId = null} → 只有共享段。index 0 最外层。
     */
    private List<GatewayPlugin> compose(Long routeId, ServerWebExchange exchange) {
        List<GatewayPlugin> composed = new ArrayList<>();
        List<Long> chain = null;
        Object resolvedAttr = exchange.getAttribute(GatewayConstants.RESOLVED_ROUTE_KEY);
        if (resolvedAttr instanceof fun.commons.gateway4j.engine.route.dispatcher.ResolvedRoute resolved
                && resolved.dispatchPath() != null
                && !resolved.dispatchPath().isEmpty()) {
            chain = resolved.dispatchPath();
        } else if (routeId != null) {
            chain = List.of(routeId);
        }
        appendInstances(composed, configService.composeChainForPath(chain), exchange);
        return composed;
    }

    /**
     * S11a：口令匹配（配置口令非空且 {@code X-Gw4j-Shadow} 头值相等）→ 影子请求。
     * 廉价操作：一次头读 + 一次字符串 equals，热路径零反射零正则。
     */
    private boolean isShadowRequest(ServerWebExchange exchange) {
        if (shadowToken == null || shadowToken.isBlank()) {
            return false;
        }
        return shadowToken.equals(exchange.getRequest().getHeaders().getFirst(GatewayConstants.SHADOW_HEADER));
    }

    /**
     * Maps chain positions ({@link ChainEntry}) to runtime instances; positions
     * whose plugin_id has no instance are skipped (counted as {@code skipped}
     * in the execution stats). Each position's <b>effective config</b>
     * (definition ‖ binding override, merged at load time) travels along on the
     * ConfiguredPlugin — used both for the generic on_error policy extraction
     * and, at execution time, bound to the delegate via
     * {@code ctx.withConfig(...)} (S24 位置模型：每位置配置).
     */
    private void appendInstances(List<GatewayPlugin> target, List<ChainEntry> entries,
                                 ServerWebExchange exchange) {
        if (entries == null) {
            return;
        }
        for (ChainEntry entry : entries) {
            GatewayPlugin instance = pluginRegistry.find(entry.pluginId());
            if (instance == null) {
                log.debug("Plugin row {} (plugin_id={}, type={}) has no runtime instance, skipping",
                        entry.rowId(), entry.pluginId(), entry.pluginType());
                if (executionStats != null) {
                    // exchange-aware 守卫：影子请求的编排期 skipped 一并豁免。
                    // S23-B4a：plugin_phase 列已删（行模型去相位），编排期 skipped 无相位
                    // 可标 → null（Meter 的 phase 标签退化为 unknown）；链内执行仍由
                    // FailSafePluginChainRunner 以实例 phase() 打标。
                    executionStats.record(exchange, entry.pluginId(), entry.pluginName(),
                            null, PluginExecutionStats.Result.SKIPPED);
                }
                continue;
            }
            target.add(new ConfiguredPlugin(instance, entry.order(),
                    new PluginConfig(entry.pluginId(), entry.effectiveConfig(), entry.configVersion())));
        }
    }

    private List<String> ids(List<GatewayPlugin> plugins) {
        return plugins.stream().map(GatewayPlugin::pluginId).filter(Objects::nonNull).toList();
    }
}
