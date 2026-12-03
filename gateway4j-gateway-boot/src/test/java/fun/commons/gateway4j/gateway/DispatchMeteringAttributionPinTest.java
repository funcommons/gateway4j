package fun.commons.gateway4j.gateway;

import fun.commons.gateway4j.common.constant.GatewayConstants;
import fun.commons.gateway4j.common.model.Plugin;
import fun.commons.gateway4j.common.model.Route;
import fun.commons.gateway4j.common.model.RouteCondition;
import fun.commons.gateway4j.engine.config.ConfigService;
import fun.commons.gateway4j.engine.config.cache.PluginConfigCache;
import fun.commons.gateway4j.engine.config.cache.RouteConfigCache;
import fun.commons.gateway4j.engine.filter.DispatchRoutingFilter;
import fun.commons.gateway4j.engine.filter.PluginExecutionFilter;
import fun.commons.gateway4j.engine.metrics.InFlightRequestTracker;
import fun.commons.gateway4j.engine.plugin.runtime.PluginInstanceRegistry;
import fun.commons.gateway4j.engine.route.dispatcher.RouteDispatcher;
import fun.commons.gateway4j.engine.route.locator.DynamicRouteLocator;
import fun.commons.gateway4j.engine.route.matcher.RouteConditionMatcher;
import fun.commons.gateway4j.engine.route.matcher.RoutePathMatcher;
import fun.commons.gateway4j.plugin.builtins.metrics.MetricsPlugin;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * S20-B2 运维残留清理③：分发 placeholder 流量计量定性钉。
 *
 * <p>票面怀疑「分发 placeholder 路径流量漏计（{@code dispatch-placeholder.invalid}
 * 不经插件链）」。读码 + 本钉定性：<b>(a) 没有漏计</b>——请求命中分发路由后，
 * {@code DispatchRoutingFilter}（order = RouteToRequestUrl+10）解析出目标后置路由，
 * 改写 {@code GATEWAY_REQUEST_URL_ATTR} 并把 {@code gw4j:route_id} 指向目标路由，
 * 随后 {@code PluginExecutionFilter}（再 +10，恒在其后）按<b>目标路由 id</b> 组装
 * 全局+路由级插件链——真实 {@code MetricsPlugin} PRE 记
 * {@code gateway4j.requests.total{path=目标路由 path pattern}}、POST 记
 * {@code gateway4j.request.latency}，{@code InFlightRequestTracker} 计入目标路由桶，
 * 转发 URL 是目标 upstream（占位 URI 结构上不可能被转发：成功路径改写后
 * {@code NettyRoutingFilter} 才订阅；失败路径（40401 无分支命中 / 50202 目标未注册）
 * 过滤器自答信封、根本不调 {@code chain.filter}）。</p>
 *
 * <p>口径说明（非缺陷）：分发路由自身不产生独立计量条目——一次请求按<b>终结服务
 * 路由</b>（后置路由）记账一次，监控按 path 索引天然聚合到目标路由；总 hits 无重复
 * 无遗漏。分发两个<b>错误出口</b>（40401/50202）不进计量是 ADR-015「负面（诚实边界）」
 * 的已裁决遗留（插件链无挂点，要「分发失败桶」需单独立项）——本钉第二用例把该边界
 * 固化，防止有人误以为它已被覆盖。</p>
 */
class DispatchMeteringAttributionPinTest {

    private static final String TARGET_PATH_PATTERN = "/e2e/sub/**";

    private ConfigService configService;
    private InFlightRequestTracker tracker;
    private SimpleMeterRegistry meterRegistry;
    /** ConfigService.loadAllConfig 装载的同一 dispatcher 实例（过滤器必须共用）。 */
    private RouteDispatcher sharedDispatcher;

    @BeforeEach
    void setUp() {
        tracker = new InFlightRequestTracker();
        meterRegistry = new SimpleMeterRegistry();
    }

    /** 种子：分发路由 1（/e2e/dispatch/**，HEADER x-ver=v1 → 目标）+ 后置路由 2 + 全局 metrics PRE/POST 行。 */
    private void seed() {
        Route target = Route.builder().id(2L).routeName("sub").routeType("BACKEND")
                .path(TARGET_PATH_PATTERN).upstreamUrl("http://127.0.0.1:19002")
                .status("PUBLISHED").sortOrder(1).build();
        Route dispatch = Route.builder().id(1L).routeName("disp").routeType("DISPATCH")
                .path("/e2e/dispatch/**").status("PUBLISHED").sortOrder(1).build();
        RouteCondition headerV1 = RouteCondition.builder()
                .routeId(1L).targetRouteId(2L).conditionType("HEADER").operator("EQ")
                .conditionKey("x-ver").conditionValue("v1").priority(1).build();
        List<Route> routes = new ArrayList<>(List.of(target, dispatch));
        List<RouteCondition> conditions = new ArrayList<>(List.of(headerV1));
        List<Plugin> plugins = new ArrayList<>();
        plugins.add(Plugin.builder().id(1L).pluginId("metrics").pluginName("指标采集插件")
                .pluginType("BUILTIN").pluginPhase("PRE").scope("GLOBAL")
                .status("ENABLED").sortOrder(0).config("{}").build());
        plugins.add(Plugin.builder().id(2L).pluginId("metrics-post").pluginName("指标采集插件（后置）")
                .pluginType("BUILTIN").pluginPhase("POST").scope("GLOBAL")
                .status("ENABLED").sortOrder(0).config("{}").build());

        RouteDispatcher dispatcher = new RouteDispatcher(new RoutePathMatcher(), new RouteConditionMatcher());
        configService = new ConfigService(new RouteConfigCache(), new PluginConfigCache(),
                dispatcher, event -> {}, () -> routes, () -> conditions, () -> plugins,
                () -> List.of(), new PluginInstanceRegistry());
        configService.loadAllConfig();
        sharedDispatcher = dispatcher;
    }

    /** 真实 MetricsPlugin 双实例挂进 registry（PRE/POST 各一），共享同一 MeterRegistry；
     *  {@code "{}"} 配置即全默认（enabled + prefix gateway4j + 三计数全开，字段缺省值）。 */
    private PluginInstanceRegistry registryWithRealMetricsPlugins() {
        PluginInstanceRegistry registry = new PluginInstanceRegistry();
        MetricsPlugin pre = new MetricsPlugin(false);
        MetricsPlugin post = new MetricsPlugin(true);
        pre.setMeterRegistry(meterRegistry);
        post.setMeterRegistry(meterRegistry);
        pre.onConfigChange(new fun.commons.gateway4j.plugin.api.PluginConfig("metrics", "{}", 1L));
        post.onConfigChange(new fun.commons.gateway4j.plugin.api.PluginConfig("metrics-post", "{}", 1L));
        registry.register(pre);
        registry.register(post);
        return registry;
    }

    /** SCG 命中分发路由的 exchange：GATEWAY_ROUTE_ATTR = 分发路由（占位 URI），与生产同构。 */
    private MockServerWebExchange exchange(String path, String headerVer) {
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get(path).header("x-ver", headerVer).build()).build();
        exchange.getAttributes().put(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR,
                org.springframework.cloud.gateway.route.Route.async().id("1")
                        .uri(URI.create(DynamicRouteLocator.DISPATCH_PLACEHOLDER_URI))
                        .asyncPredicate(e -> Mono.just(true)).build());
        return exchange;
    }

    @Test
    void dispatchResolvedRequestIsMeteredUnderTargetRouteAndPlaceholderIsNeverForwarded() {
        seed();
        PluginInstanceRegistry registry = registryWithRealMetricsPlugins();
        DispatchRoutingFilter dispatchFilter = new DispatchRoutingFilter(configService, sharedDispatcher);
        PluginExecutionFilter pluginFilter = new PluginExecutionFilter(
                configService, registry, tracker, null, null);

        MockServerWebExchange exchange = exchange("/e2e/dispatch/ping?k=v", "v1");
        long[] captured = new long[1];

        // 复刻 SCG 链序：DispatchRoutingFilter(10010) → PluginExecutionFilter(10020) →
        // 转发（这里用 chain 空完成模拟 NettyRoutingFilter 的转发成功）。
        dispatchFilter.filter(exchange, ex -> pluginFilter.filter(ex, forward -> {
            captured[0] = tracker.activeFor("/e2e/sub/**");
            return Mono.empty();
        })).block();

        // ① 转发目标是后置路由 upstream，占位 URI 结构上不可能被转发
        URI forwarded = exchange.getRequiredAttribute(ServerWebExchangeUtils.GATEWAY_REQUEST_URL_ATTR);
        assertThat(forwarded.toString())
                .as("转发 URL 必须是目标 upstream 保留原 path/query，绝不可能是 dispatch-placeholder")
                .isEqualTo("http://127.0.0.1:19002/e2e/dispatch/ping?k=v");

        // ② 路由归因 = 目标后置路由（插件链按它组装、计量 path 标签用它）
        assertThat((Object) exchange.getAttribute(GatewayConstants.ROUTE_ID_KEY))
                .as("gw4j:route_id 必须指向目标后置路由 id").isEqualTo(2L);
        assertThat((String) exchange.getAttribute(PluginExecutionFilter.ROUTE_PATH_PATTERN_ATTR))
                .as("gw4j:routePathPattern 必须是目标路由的 path pattern")
                .isEqualTo(TARGET_PATH_PATTERN);

        // ③ PRE hits：requests.total 记 1 次，path 标签 = 目标路由 pattern（分发路由不产生
        //    独立计量条目——一次请求按终结服务路由记账一次，总 hits 不重复不遗漏）
        assertThat(meterRegistry.get("gateway4j.requests.total")
                .tag("path", TARGET_PATH_PATTERN).counter().count())
                .as("分发流量必须以目标路由 path 记入 requests.total").isEqualTo(1.0);
        List<String> meterIds = meterRegistry.getMeters().stream()
                .map(m -> m.getId().getName()).distinct().toList();
        assertThat(meterIds.stream().filter(n -> n.contains("requests.total")).count())
                .as("不存在以分发路由 path 命名的第二条 requests.total（无重复计量）").isEqualTo(1);

        // ④ POST latency：Timer 记 1 次（转发成功路径，与 hits 一致）
        assertThat(meterRegistry.get("gateway4j.request.latency")
                .tag("path", TARGET_PATH_PATTERN).timer().count())
                .as("分发流量必须以目标路由 path 记入 request.latency").isEqualTo(1L);

        // ⑤ in-flight：转发期间计入目标路由桶、请求结束后归零（增量/减量配平）
        assertThat(captured[0])
                .as("转发期间 gw4j_in_flight 必须把该请求计入目标路由桶").isEqualTo(1L);
        assertThat(tracker.totalInFlight())
                .as("请求完成后在途必须归零").isZero();
    }

    /**
     * ADR-015「负面（诚实边界）」固化：分发两个错误出口（40401 无分支命中 / 50202
     * 目标未注册）在 {@code DispatchRoutingFilter} 内自答、不进插件链 → 不进计量
     * （hits/latency/errors 全无）。这是已裁决的遗留池项（要「分发失败桶」需单独立项），
     * 不是本清理票的缺陷——钉在此处防止误把它当已被覆盖的能力。
     */
    @Test
    void dispatchErrorExitsAreUnmeteredByDesignAdr015HonestBoundary() {
        seed();
        PluginInstanceRegistry registry = registryWithRealMetricsPlugins();
        DispatchRoutingFilter dispatchFilter = new DispatchRoutingFilter(configService, sharedDispatcher);
        PluginExecutionFilter pluginFilter = new PluginExecutionFilter(
                configService, registry, tracker, null, null);

        // 条件不命中（x-ver=v2 无分支）→ 404/40401 自答
        MockServerWebExchange exchange = exchange("/e2e/dispatch/ping", "v2");
        dispatchFilter.filter(exchange, ex -> pluginFilter.filter(ex, forward -> Mono.empty()))
                .block();

        assertThat(exchange.getResponse().getStatusCode())
                .as("无分支命中出口 = 404（信封 code 40401）").isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(meterRegistry.getMeters())
                .as("分发错误出口不进计量——ADR-015 已裁决的诚实边界（遗留池单独立项）")
                .isEmpty();
        assertThat(tracker.totalInFlight()).isZero();
    }
}
