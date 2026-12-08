package fun.commons.gateway4j.engine.filter;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import fun.commons.gateway4j.common.constant.GatewayConstants;
import fun.commons.gateway4j.common.model.Plugin;
import fun.commons.gateway4j.common.model.Route;
import fun.commons.gateway4j.common.model.RoutePluginBinding;
import fun.commons.gateway4j.engine.config.ConfigService;
import fun.commons.gateway4j.engine.config.cache.PluginConfigCache;
import fun.commons.gateway4j.engine.config.cache.RouteConfigCache;
import fun.commons.gateway4j.engine.plugin.runtime.PluginInstanceRegistry;
import fun.commons.gateway4j.engine.route.dispatcher.RouteDispatcher;
import fun.commons.gateway4j.engine.route.matcher.RouteConditionMatcher;
import fun.commons.gateway4j.engine.route.matcher.RoutePathMatcher;
import fun.commons.gateway4j.plugin.api.GatewayPlugin;
import fun.commons.gateway4j.plugin.api.PluginChain;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.http.HttpStatus;

import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.util.retry.Retry;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * S23-B2 引擎单链洋葱模型契约（契约 §16.6 目标模型 1/3/4）+ S24 位置模型（契约 §16.7）：
 *
 * <ul>
 *   <li>每请求一条链：<b>位置</b>装配——共享段（route_id IS NULL 的绑定，sort 升序、
 *       同序 binding id 兜底）→ 路由段（route_id = r 的绑定，同款排序）→
 *       <b>终点 = 转发</b>；一个定义只出一个生效位置（路由段覆盖共享段）。</li>
 *   <li>每位置配置：生效配置 = 定义配置 ‖ binding_config（浅合并），插件经
 *       ctx.config() 取（SPI 新重载）；on_error 同样取自生效配置。</li>
 *   <li>index 0 最外层：排前者<b>前置段先执行、后置段后执行</b>（前置正序、后置倒序）。</li>
 *   <li>短路 = 插件不调 chain.execute：不转发，外层插件后置段照常执行。</li>
 *   <li>转发失败标记（FORWARD_ERROR_ATTR / FORWARD_STATUS_KEY）在<b>转发终点</b>设置、
 *       每次尝试前清空（重试成功不误标）；错误原样上抛到最外层
 *       {@link UpstreamErrorMappingFilter}。</li>
 *   <li>转发成功之后插件后置段抛错 → 吞掉（fail-open），响应照常写回。</li>
 * </ul>
 */
class PluginExecutionFilterTest {

    private List<String> execution;
    private List<Route> routes;
    private List<Plugin> plugins;
    private List<RoutePluginBinding> bindings;
    private PluginInstanceRegistry registry;
    private ConfigService configService;
    private PluginExecutionFilter filter;

    @BeforeEach
    void setUp() {
        execution = new ArrayList<>();
        routes = new ArrayList<>();
        plugins = new ArrayList<>();
        bindings = new ArrayList<>();
        registry = new PluginInstanceRegistry();
        RouteDispatcher dispatcher = new RouteDispatcher(new RoutePathMatcher(), new RouteConditionMatcher());
        configService = new ConfigService(new RouteConfigCache(), new PluginConfigCache(),
                dispatcher, event -> {}, () -> routes, () -> List.of(), () -> plugins,
                () -> bindings, registry);
        filter = new PluginExecutionFilter(configService, registry);
    }

    // ==================== 测试插件工厂 ====================

    /**
     * 会打点的洋葱插件：execute（前置段）记 {@code id:pre}，链完成后（后置段，
     * doOnSuccess/doOnError）记 {@code id:post} / {@code id:postErr}。
     */
    private void registerChatty(String pluginId, String phase) {
        registry.register(new GatewayPlugin() {
            @Override public String pluginId() { return pluginId; }
            @Override public String pluginName() { return pluginId; }
            @Override public String phase() { return phase; }
            @Override public int order() { return 0; }
            @Override public Mono<Void> execute(ServerWebExchange exchange, PluginChain chain) {
                execution.add(pluginId + ":pre");
                return chain.execute(exchange)
                        .doOnSuccess(v -> execution.add(pluginId + ":post"))
                        .doOnError(e -> execution.add(pluginId + ":postErr"));
            }
        });
    }

    /** 简单透传插件（只记前置段，旧测试锚沿用）。 */
    private void registerPassThrough(String pluginId, String phase) {
        registry.register(new GatewayPlugin() {
            @Override public String pluginId() { return pluginId; }
            @Override public String pluginName() { return pluginId; }
            @Override public String phase() { return phase; }
            @Override public int order() { return 0; }
            @Override public Mono<Void> execute(ServerWebExchange exchange, PluginChain chain) {
                execution.add(pluginId + ":" + phase);
                return chain.execute(exchange);
            }
        });
    }

    private Plugin row(long id, String pluginId, String phase, String scope, int sortOrder) {
        return Plugin.builder().id(id).pluginId(pluginId).pluginName(pluginId)
                .pluginType("BUILTIN").scope(scope)
                .status("ENABLED").sortOrder(sortOrder).config("{}").build();
    }

    private RoutePluginBinding binding(long id, long routeId, long pluginId, int sortOrder) {
        return RoutePluginBinding.builder().id(id).routeId(routeId).pluginId(pluginId)
                .sortOrder(sortOrder).build();
    }

    /** S24 位置模型：共享段位置 = route_id 为 null 的绑定（V1.9.0 迁移把 GLOBAL 行落成这种位置）。 */
    private RoutePluginBinding sharedBinding(long id, long pluginRowId, int sortOrder) {
        return RoutePluginBinding.builder().id(id).routeId(null).pluginId(pluginRowId)
                .sortOrder(sortOrder).build();
    }

    /**
     * S24 位置模型测试工厂：GLOBAL 行 + 它的共享段位置（迁移口径：binding sort 沿用行
     * sort，binding id 独立编号 100+行 id）。旧测试「塞一行 GLOBAL 行就进全局链」的写法
     * 一律改为「定义行 + 共享段位置」。
     */
    private Plugin globalRow(long id, String pluginId, String phase, int sortOrder) {
        plugins.add(row(id, pluginId, phase, "GLOBAL", sortOrder));
        bindings.add(sharedBinding(100L + id, id, sortOrder));
        return plugins.get(plugins.size() - 1);
    }

    private void seedRoute() {
        routes.add(Route.builder().id(7L).routeName("r7").routeType("BACKEND")
                .path("/api/**").upstreamUrl("http://127.0.0.1:1").status("PUBLISHED").build());
    }

    private void load() {
        seedRoute();
        configService.loadAllConfig();
    }

    private MockServerWebExchange exchange() {
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/api/x").build()).build();
        exchange.getAttributes().put(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR,
                org.springframework.cloud.gateway.route.Route.async().id("7").uri(URI.create("http://127.0.0.1:1"))
                        .asyncPredicate(e -> Mono.just(true)).build());
        return exchange;
    }

    // ==================== ① 链序：单链、前置正序、后置倒序、同序 id 兜底 ====================

    /**
     * 单链洋葱（位置模型口径）：共享段（binding sort 升序）→ 路由段（binding sort 升序）
     * → 转发终点。会打点插件证明「排前者前置段先执行、后置段后执行」——PRE / POST 相位
     * 混排也按位置 sort 一条链排（plugin_phase 只作描述性元数据）。
     */
    @Test
    void singleChainRunsPreSegmentsInOrderAndPostSegmentsInReverse() {
        registerChatty("pa", "PRE");    // 共享段 sort 1（最外层）
        registerChatty("pb", "POST");   // 共享段 sort 2
        registerChatty("pc", "PRE");    // 共享段 sort 3
        registerChatty("pd", "POST");   // 路由段 binding sort 1（最内层）
        globalRow(11L, "pa", "PRE", 1);
        globalRow(12L, "pb", "POST", 2);
        globalRow(13L, "pc", "PRE", 3);
        plugins.add(row(14L, "pd", "POST", "ROUTE", 1));
        bindings.add(binding(101L, 7L, 14L, 1));
        load();

        List<String> forwards = new ArrayList<>();
        filter.filter(exchange(), ex -> {
            forwards.add("forward");
            return Mono.empty();
        }).block();

        assertEquals(List.of("pa:pre", "pb:pre", "pc:pre", "pd:pre"), execution.subList(0, 4),
                "前置段按链序正序执行（共享段 sort 升序 → 路由段 sort 升序），相位不参与排序");
        assertEquals(List.of("forward"), forwards, "转发恰好一次、在链的终点");
        assertEquals(List.of("pd:post", "pc:post", "pb:post", "pa:post"),
                execution.subList(4, 8),
                "后置段严格倒序（洋葱回程：靠内插件后置段先执行）——旧模型 POST 链在转发后另跑，无此语义");
        assertEquals(8, execution.size(), "四个插件各记前置段 + 后置段各一次");
    }

    /**
     * 同 sort_order 的共享段位置按 binding id 升序兜底（旧行为：全局行按「行 id」兜底——
     * 位置模型下顺序只属于位置，兜底键自然是位置 id）。
     */
    @Test
    void sameSortOrderSharedEntriesTieBreakByBindingIdAscending() {
        registerPassThrough("second-by-id", "PRE");  // binding id 202
        registerPassThrough("first-by-id", "PRE");   // binding id 201
        plugins.add(row(22L, "second-by-id", "PRE", "GLOBAL", 5));
        plugins.add(row(21L, "first-by-id", "PRE", "GLOBAL", 5));
        bindings.add(sharedBinding(202L, 22L, 5));
        bindings.add(sharedBinding(201L, 21L, 5));
        load();

        filter.filter(exchange(), ex -> Mono.empty()).block();

        assertEquals(List.of("first-by-id:PRE", "second-by-id:PRE"), execution,
                "同 sort_order 的共享段位置按 binding id 升序兜底（确定性链序）");
    }

    /** 同 sort_order 的路由段绑定按 binding id 升序兜底。 */
    @Test
    void sameSortOrderBindingsTieBreakByBindingIdAscending() {
        registerPassThrough("bind-second", "PRE");  // binding id 202
        registerPassThrough("bind-first", "PRE");   // binding id 201
        plugins.add(row(31L, "bind-second", "PRE", "ROUTE", 1));
        plugins.add(row(32L, "bind-first", "PRE", "ROUTE", 1));
        bindings.add(binding(202L, 7L, 31L, 1));
        bindings.add(binding(201L, 7L, 32L, 1));
        load();

        filter.filter(exchange(), ex -> Mono.empty()).block();

        assertEquals(List.of("bind-first:PRE", "bind-second:PRE"), execution,
                "同 binding sort_order 按 gw_route_plugin_binding.id 升序兜底");
    }

    @Test
    void routeBoundRowsDoNotRunForOtherRoutes() {
        registerPassThrough("gpre", "PRE");
        registerPassThrough("rpre", "PRE");
        globalRow(1L, "gpre", "PRE", 5);
        plugins.add(row(3L, "rpre", "PRE", "ROUTE", 1));
        bindings.add(binding(102L, 7L, 3L, 1));
        load();

        // pretend SCG matched another route id
        MockServerWebExchange exchange = exchange();
        exchange.getAttributes().put(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR,
                org.springframework.cloud.gateway.route.Route.async().id("99").uri(URI.create("http://127.0.0.1:1"))
                        .asyncPredicate(e -> Mono.just(true)).build());
        filter.filter(exchange, ex -> Mono.empty()).block();

        assertFalse(execution.contains("rpre:PRE"), "路由段位置只对该路由生效");
        assertTrue(execution.contains("gpre:PRE"), "共享段位置对所有路由生效");
    }

    /**
     * S24 覆盖规则（原 S14-B4 双跑防线的位置模型等价）：一个定义同时有共享段位置与
     * 路由段位置 → 该路由的有效链只出路由段那份（共享段那份被覆盖去掉），恰好执行一次。
     */
    @Test
    void sharedPositionOverriddenByRoutePositionRunsExactlyOnce() {
        registerPassThrough("gpre", "PRE");
        registerPassThrough("rpre", "PRE");
        plugins.add(row(1L, "gpre", "PRE", "GLOBAL", 5));
        plugins.add(row(3L, "rpre", "PRE", "ROUTE", 1));
        bindings.add(sharedBinding(103L, 1L, 0));
        bindings.add(binding(104L, 7L, 1L, 0));
        bindings.add(binding(105L, 7L, 3L, 1));
        load();

        filter.filter(exchange(), ex -> Mono.empty()).block();

        assertEquals(1, execution.stream().filter("gpre:PRE"::equals).count(),
                "路由段有该定义的位置 → 只经路由段执行一次（共享段那份被覆盖）");
        assertTrue(execution.contains("rpre:PRE"), "路由段其余位置照常执行");
    }

    @Test
    void unknownPluginIdIsSkippedNotFatal() {
        registerPassThrough("gpre", "PRE");
        globalRow(1L, "gpre", "PRE", 1);
        plugins.add(row(2L, "no-such-plugin", "PRE", "GLOBAL", 2));
        bindings.add(sharedBinding(102L, 2L, 2));
        load();

        filter.filter(exchange(), ex -> Mono.empty()).block();

        assertEquals(List.of("gpre:PRE"), execution);
    }

    // ==================== S24 位置模型：共享段（route_id IS NULL 的绑定） ====================

    /**
     * 位置模型核心（契约 §16.7 目标模型 2/3）：执行只看位置——没有任何位置（绑定）的
     * 定义行不执行（旧行为：scope=GLOBAL 的行不问绑定就进全局链，本用例在旧引擎下红）。
     */
    @Test
    void definitionWithoutAnyPositionDoesNotExecute() {
        registerPassThrough("placed", "PRE");
        registerPassThrough("orphan", "PRE");
        plugins.add(row(1L, "placed", "PRE", "GLOBAL", 1));
        plugins.add(row(2L, "orphan", "PRE", "GLOBAL", 2));
        bindings.add(sharedBinding(100L, 1L, 1));
        load();

        filter.filter(exchange(), ex -> Mono.empty()).block();

        assertEquals(List.of("placed:PRE"), execution,
                "无位置的定义行不得执行（旧引擎：GLOBAL 行无绑定也进全局链——RED）");
    }

    /**
     * 共享段位置对所有路由生效（契约 §16.7 目标模型 2/3）：绑定 route_id 为 null = 共享段，
     * 对任意命中路由（含无路由段绑定的路由）都执行。
     */
    @Test
    void sharedSegmentBindingExecutesForEveryRoute() {
        registerPassThrough("shared", "PRE");
        plugins.add(row(1L, "shared", "PRE", "GLOBAL", 1));
        bindings.add(sharedBinding(100L, 1L, 1));
        load();

        filter.filter(exchange(), ex -> Mono.empty()).block();

        assertEquals(List.of("shared:PRE"), execution,
                "共享段位置（route_id null）必须对命中路由执行");
    }

    // ==================== ② 转发终点：恰好一次、收到链的最终 exchange、rewrite 生效 ====================

    @Test
    void forwardRunsExactlyOnceWithTheFinalChainExchange() {
        registerChatty("p1", "PRE");
        globalRow(41L, "p1", "PRE", 1);

        java.util.concurrent.atomic.AtomicInteger forwardCalls = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicReference<ServerWebExchange> forwarded = new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.atomic.AtomicReference<ServerWebExchange> pluginSaw = new java.util.concurrent.atomic.AtomicReference<>();
        registry.register(new GatewayPlugin() {
            @Override public String pluginId() { return "mutator"; }
            @Override public String pluginName() { return pluginId(); }
            @Override public String phase() { return "PRE"; }
            @Override public int order() { return 0; }
            @Override public Mono<Void> execute(ServerWebExchange ex, PluginChain chain) {
                execution.add("mutator:pre");
                ServerWebExchange mutated = ex.mutate().response(
                        new org.springframework.http.server.reactive.ServerHttpResponseDecorator(ex.getResponse()) {}
                ).build();
                pluginSaw.set(mutated);
                return chain.execute(mutated);
            }
        });
        globalRow(42L, "mutator", "PRE", 2);
        load();

        filter.filter(exchange(), ex -> {
            forwardCalls.incrementAndGet();
            forwarded.set(ex);
            return Mono.empty();
        }).block();

        assertEquals(1, forwardCalls.get(), "转发恰好一次（旧模型转发在 .then 里，本锚不变）");
        assertNotNull(pluginSaw.get());
        assertSame(pluginSaw.get(), forwarded.get(),
                "转发收到的是链的最终 exchange（S11-4d mutate 传播语义保留）");
    }

    @Test
    void rewriteAttributeRewritesForwardUrlPathOnly() {
        registerPassThrough("gpre", "PRE");
        globalRow(1L, "gpre", "PRE", 1);
        load();
        MockServerWebExchange exchange = exchange();
        exchange.getAttributes().put(PluginExecutionFilter.REWRITE_URI_ATTR, "/real/x");
        exchange.getAttributes().put(ServerWebExchangeUtils.GATEWAY_REQUEST_URL_ATTR,
                URI.create("http://127.0.0.1:1/e2e/gw/svc-a/x?y=1"));
        URI forwarded = captureForwardedUrl(exchange);

        assertEquals("http://127.0.0.1:1/real/x?y=1", String.valueOf(forwarded));
    }

    @Test
    void forwardUrlUntouchedWithoutRewriteAttribute() {
        registerPassThrough("gpre", "PRE");
        globalRow(1L, "gpre", "PRE", 1);
        load();
        MockServerWebExchange exchange = exchange();
        exchange.getAttributes().put(ServerWebExchangeUtils.GATEWAY_REQUEST_URL_ATTR,
                URI.create("http://127.0.0.1:1/e2e/gw/svc-a/x"));
        URI forwarded = captureForwardedUrl(exchange);

        assertEquals("http://127.0.0.1:1/e2e/gw/svc-a/x", String.valueOf(forwarded));
    }

    @Test
    void s20b3RewriteUriAttrReplacesForwardPathKeepingAuthority() {
        registerPassThrough("gpre", "PRE");
        globalRow(1L, "gpre", "PRE", 1);
        load();
        MockServerWebExchange exchange = exchange();
        exchange.getAttributes().put(ServerWebExchangeUtils.GATEWAY_REQUEST_URL_ATTR,
                java.net.URI.create("http://127.0.0.1:1/orig/path?keep=1"));
        // 模拟上游 PRE 插件（变量段分发改写）置入的重写目标
        exchange.getAttributes().put(PluginExecutionFilter.REWRITE_URI_ATTR, "/rewritten/target");

        java.util.concurrent.atomic.AtomicReference<java.net.URI> forwarded = new java.util.concurrent.atomic.AtomicReference<>();
        filter.filter(exchange, ex -> {
            forwarded.set((java.net.URI) ex.getAttributes().get(ServerWebExchangeUtils.GATEWAY_REQUEST_URL_ATTR));
            return reactor.core.publisher.Mono.empty();
        }).block();

        assertNotNull(forwarded.get());
        assertEquals("/rewritten/target", forwarded.get().getRawPath());
        assertEquals("keep=1", forwarded.get().getRawQuery(), "query 保留");
        assertEquals("127.0.0.1", forwarded.get().getHost(), "authority 保留");
    }

    /** Runs the filter and returns the forward URL as the (simulated) routing filter sees it. */
    private URI captureForwardedUrl(MockServerWebExchange exchange) {
        java.util.concurrent.atomic.AtomicReference<URI> seen = new java.util.concurrent.atomic.AtomicReference<>();
        filter.filter(exchange, ex -> {
            seen.set(ex.getRequiredAttribute(ServerWebExchangeUtils.GATEWAY_REQUEST_URL_ATTR));
            return Mono.empty();
        }).block();
        return seen.get();
    }

    // ==================== ③ 短路：不转发、外层插件后置段照常执行 ====================

    /**
     * 靠内插件直接写响应、不委派 → 不转发；外层插件的后置段（doOnSuccess）照常执行
     * （契约目标模型 3：命中 / 拒绝 / Mock 都进日志与指标——旧模型整条 POST 链不跑）。
     */
    @Test
    void shortCircuitSkipsForwardButStillRunsOuterPostSegments() {
        registerChatty("outer", "PRE");   // sort 1（外层）
        registry.register(new GatewayPlugin() {
            @Override public String pluginId() { return "shortcircuit"; }
            @Override public String pluginName() { return pluginId(); }
            @Override public String phase() { return "PRE"; }
            @Override public int order() { return 0; }
            @Override public Mono<Void> execute(ServerWebExchange ex, PluginChain chain) {
                execution.add("shortcircuit:pre");
                ex.getResponse().setStatusCode(HttpStatus.I_AM_A_TEAPOT);
                return ex.getResponse().writeWith(Mono.just(ex.getResponse().bufferFactory()
                        .wrap("short-circuited".getBytes())));
            }
        });
        globalRow(51L, "outer", "PRE", 1);
        globalRow(52L, "shortcircuit", "PRE", 2);
        load();

        MockServerWebExchange exchange = exchange();
        java.util.concurrent.atomic.AtomicBoolean forwarded = new java.util.concurrent.atomic.AtomicBoolean();
        filter.filter(exchange, ex -> {
            forwarded.set(true);
            return Mono.empty();
        }).block();

        assertFalse(forwarded.get(), "短路（不委派）必须跳过转发");
        assertEquals(List.of("outer:pre", "shortcircuit:pre", "outer:post"), execution,
                "外层插件前置段先执行，短路后其后置段照常执行（旧模型靠内插件根本不执行，"
                        + "短路发生在转发后则整条 POST 链不跑）");
        assertEquals(HttpStatus.I_AM_A_TEAPOT, exchange.getResponse().getStatusCode());
    }

    /** 链开始前响应已 committed → 不转发、不报错（forward 入口的 isCommitted 守卫锚）。 */
    @Test
    void committedResponseBeforeChainSkipsForwardWithoutError() {
        registerPassThrough("gpre", "PRE");
        globalRow(1L, "gpre", "PRE", 1);
        load();
        MockServerWebExchange exchange = exchange();
        exchange.getResponse().setStatusCode(HttpStatus.I_AM_A_TEAPOT);
        exchange.getResponse().writeWith(Mono.just(
                exchange.getResponse().bufferFactory().wrap("already".getBytes()))).block();
        assertTrue(exchange.getResponse().isCommitted());

        java.util.concurrent.atomic.AtomicBoolean forwarded = new java.util.concurrent.atomic.AtomicBoolean();
        assertDoesNotThrow(() -> filter.filter(exchange, ex -> {
            forwarded.set(true);
            return Mono.empty();
        }).block());

        assertFalse(forwarded.get(), "响应已提交 → 不转发");
    }

    // ==================== ④ 转发失败：终点标记 + 外层后置段可见 + 原样上抛 ====================

    /**
     * 转发失败 → FORWARD_ERROR_ATTR / FORWARD_STATUS_KEY 在<b>转发终点</b>设置，
     * 外层插件的 doOnError（后置段）能看到标记，错误原样上抛（到最外层
     * UpstreamErrorMappingFilter）。旧模型标记在 POST 链错误路径上设置、外层 PRE
     * 插件的后置段先于标记执行——看不到标记（RED 差异点）。
     */
    @Test
    void forwardFailureMarksAtTerminalAndOuterPostSegmentSeesIt() {
        registerChatty("outer", "PRE");
        globalRow(61L, "outer", "PRE", 1);
        load();

        MockServerWebExchange exchange = exchange();
        java.net.ConnectException connectRefused = new java.net.ConnectException("Connection refused: /127.0.0.1:1");

        Exception thrown = assertThrows(Exception.class,
                () -> filter.filter(exchange, ex -> Mono.error(connectRefused)).block());

        // block() 会把受检异常包成 ReactiveException——解包后必须还是同一个错误实例
        assertSame(connectRefused, reactor.core.Exceptions.unwrap(thrown),
                "错误原样上抛（UpstreamErrorMappingFilter 兜底口径不变）");
        assertEquals(List.of("outer:pre", "outer:postErr"), execution, "外层插件后置段在错误路径执行");
        assertEquals("ConnectException", exchange.getAttribute(PluginExecutionFilter.FORWARD_ERROR_ATTR),
                "外层后置段执行时标记必须已在终点设置（旧模型此刻标记还没置——RED 差异）");
        assertEquals(502, ((Number) exchange.getAttribute(GatewayConstants.FORWARD_STATUS_KEY)).intValue(),
                "拒连按 UpstreamFailure.classify 映射 502");
    }

    /** 读超时 → FORWARD_STATUS_KEY = 504；未分类异常 → 兜底 502。 */
    @Test
    void forwardStatusKeyMatchesUpstreamFailureClassification() {
        registerChatty("outer", "PRE");
        globalRow(61L, "outer", "PRE", 1);
        load();
        List<Throwable> errors = List.of(
                reactor.netty.http.client.PrematureCloseException.TEST_EXCEPTION,
                new io.netty.handler.timeout.ReadTimeoutException(),
                new RuntimeException("mystery upstream failure"));
        List<Integer> expected = List.of(502, 504, 502);
        for (int i = 0; i < errors.size(); i++) {
            MockServerWebExchange exchange = exchange();
            Throwable error = errors.get(i);

            assertThrows(Exception.class, () ->
                    filter.filter(exchange, ex -> Mono.error(error)).block());

            assertEquals(error.getClass().getSimpleName(),
                    exchange.getAttribute(PluginExecutionFilter.FORWARD_ERROR_ATTR),
                    "错误[" + i + "] 必须带 FORWARD_ERROR_ATTR 标记");
            assertEquals(expected.get(i),
                    ((Number) exchange.getAttribute("gw4j:forwardStatus")).intValue(),
                    "错误[" + i + "] 的映射状态必须与 classify 结论一致（拒连/提前关闭→502、读超时→504、未分类→502）");
            assertTrue(execution.contains("outer:postErr"),
                    "错误[" + i + "] 外层插件后置段必须执行（观察者语义）");
            execution.clear();
        }
    }

    // ==================== ⑤ 重试重订阅：标记在第二次尝试前清空 ====================

    /**
     * 重试插件（重订阅下游）+ SCG 链第一次失败第二次成功：标记在每次转发尝试前清空
     * （doOnSubscribe），最终<b>无标记</b>（重试成功不误标），请求正常完成——洋葱模型下
     * 重试算子包住转发本身（契约 F4 修正：旧模型 retry 只包 PRE 链余部，对上游故障
     * 结构上不可达，本用例在旧模型恒以转发失败告终且 attempts=1）。
     */
    @Test
    void retryResubscriptionClearsFailureMarkersBeforeEachAttempt() {
        registry.register(new GatewayPlugin() {
            @Override public String pluginId() { return "retry-once"; }
            @Override public String pluginName() { return pluginId(); }
            @Override public String phase() { return "PRE"; }
            @Override public int order() { return 0; }
            @Override public Mono<Void> execute(ServerWebExchange ex, PluginChain chain) {
                execution.add("retry-once:pre");
                return chain.execute(ex).retryWhen(Retry.maxInARow(1));
            }
        });
        globalRow(71L, "retry-once", "PRE", 1);
        load();

        java.util.concurrent.atomic.AtomicInteger attempts = new java.util.concurrent.atomic.AtomicInteger();
        MockServerWebExchange exchange = exchange();

        // Mono.defer = 冷链（与真 SCG 链同构：每次订阅重新走下游，重试才会真正重发）
        assertDoesNotThrow(() -> filter.filter(exchange, ex -> Mono.defer(() -> {
            if (attempts.incrementAndGet() == 1) {
                return Mono.error(new java.net.ConnectException("Connection refused (attempt 1)"));
            }
            return Mono.empty();
        })).block());

        assertEquals(2, attempts.get(), "重试算子必须重订阅到转发终点（第二次尝试真正重发上游）");
        assertNull(exchange.getAttribute(PluginExecutionFilter.FORWARD_ERROR_ATTR),
                "重试成功后不得残留第一次失败的标记（每次尝试前清空）");
        assertNull(exchange.getAttribute(GatewayConstants.FORWARD_STATUS_KEY),
                "FORWARD_STATUS_KEY 同样不残留");
    }

    // ==================== ⑥ 转发成功后后置段抛错 → 吞掉（fail-open） ====================

    /**
     * 转发成功之后外层插件后置段抛错：响应已产出、不能再改写 → 整条请求 Mono 正常
     * 完成（runner 吞掉），不把错误抛给客户端。
     */
    @Test
    void postForwardSectionFailureAfterSuccessfulForwardIsSwallowed() {
        java.util.concurrent.atomic.AtomicBoolean forwarded = new java.util.concurrent.atomic.AtomicBoolean();
        registry.register(new GatewayPlugin() {
            @Override public String pluginId() { return "post-boom"; }
            @Override public String pluginName() { return pluginId(); }
            @Override public String phase() { return "PRE"; }
            @Override public int order() { return 0; }
            @Override public Mono<Void> execute(ServerWebExchange ex, PluginChain chain) {
                execution.add("post-boom:pre");
                return chain.execute(ex).then(Mono.defer(() -> {
                    execution.add("post-boom:post");
                    return Mono.error(new IllegalStateException("post segment exploded"));
                }));
            }
        });
        globalRow(81L, "post-boom", "PRE", 1);
        load();

        MockServerWebExchange exchange = exchange();
        assertDoesNotThrow(() -> filter.filter(exchange, ex -> {
            forwarded.set(true);
            return Mono.empty();
        }).block(), "转发成功后的后置段错误必须被吞（fail-open，响应照常写回）");

        assertTrue(forwarded.get(), "转发已成功");
        assertEquals(List.of("post-boom:pre", "post-boom:post"), execution);
    }

    /** 吞错必须打 WARN（含异常 toString）。 */
    @Test
    void swallowedPostForwardFailureLogsWarn() {
        registry.register(new GatewayPlugin() {
            @Override public String pluginId() { return "post-boom"; }
            @Override public String pluginName() { return pluginId(); }
            @Override public String phase() { return "PRE"; }
            @Override public int order() { return 0; }
            @Override public Mono<Void> execute(ServerWebExchange ex, PluginChain chain) {
                return chain.execute(ex).then(Mono.error(new IllegalStateException("post segment exploded")));
            }
        });
        globalRow(81L, "post-boom", "PRE", 1);
        load();

        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        ch.qos.logback.classic.Logger runnerLogger =
                context.getLogger(fun.commons.gateway4j.engine.plugin.chain.FailSafePluginChainRunner.class);
        ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> appender =
                new ch.qos.logback.core.read.ListAppender<>();
        appender.start();
        runnerLogger.addAppender(appender);
        Level oldLevel = runnerLogger.getLevel();
        runnerLogger.setLevel(Level.DEBUG);
        try {
            filter.filter(exchange(), ex -> Mono.empty()).block();
        } finally {
            runnerLogger.detachAppender(appender);
            runnerLogger.setLevel(oldLevel);
        }

        assertTrue(appender.list.stream()
                        .anyMatch(event -> event.getLevel() == Level.WARN
                                && event.getFormattedMessage().contains("post segment exploded")),
                "吞错必须打一行 WARN（含异常 toString）");
    }

    // ==================== ⑦ 转发前插件抛错：fail-open 继续 / on_error=close 503 ====================

    /** 转发前插件异步抛错（未委派）→ fail-open 继续链、转发照常执行。 */
    @Test
    void pluginFailureBeforeForwardIsFailOpenAndForwardStillRuns() {
        registry.register(new GatewayPlugin() {
            @Override public String pluginId() { return "boom-before"; }
            @Override public String pluginName() { return pluginId(); }
            @Override public String phase() { return "PRE"; }
            @Override public int order() { return 0; }
            @Override public Mono<Void> execute(ServerWebExchange ex, PluginChain chain) {
                execution.add("boom-before:pre");
                return Mono.error(new IllegalStateException("exploded before delegating"));
            }
        });
        registerPassThrough("after", "PRE");
        globalRow(91L, "boom-before", "PRE", 1);
        globalRow(92L, "after", "PRE", 2);
        load();

        java.util.concurrent.atomic.AtomicBoolean forwarded = new java.util.concurrent.atomic.AtomicBoolean();
        assertDoesNotThrow(() -> filter.filter(exchange(), ex -> {
            forwarded.set(true);
            return Mono.empty();
        }).block());

        assertTrue(forwarded.get(), "fail-open 后转发照常执行");
        assertEquals(List.of("boom-before:pre", "after:PRE"), execution, "链继续到下一插件");
    }

    @Test
    void onErrorCloseConfigShortCircuitsWith503BeforeForward() {
        registry.register(new GatewayPlugin() {
            @Override public String pluginId() { return "strict"; }
            @Override public String pluginName() { return "strict"; }
            @Override public String phase() { return "PRE"; }
            @Override public int order() { return 0; }
            @Override public Mono<Void> execute(ServerWebExchange ex, PluginChain chain) {
                execution.add("strict:PRE");
                return Mono.error(new IllegalStateException("waf exploded"));
            }
        });
        plugins.add(Plugin.builder().id(9L).pluginId("strict").pluginName("strict")
                .pluginType("BUILTIN").scope("GLOBAL")
                .status("ENABLED").sortOrder(1).config("{\"on_error\":\"close\"}").build());
        bindings.add(sharedBinding(109L, 9L, 1));
        load();

        MockServerWebExchange exchange = exchange();
        java.util.concurrent.atomic.AtomicBoolean chained = new java.util.concurrent.atomic.AtomicBoolean();
        filter.filter(exchange, ex -> {
            chained.set(true);
            return Mono.empty();
        }).block();

        assertFalse(chained.get(), "on_error=close 必须在转发前短路");
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, exchange.getResponse().getStatusCode());
        assertTrue(exchange.getResponse().getBodyAsString().block().contains("\"code\":503"));
    }

    // ==================== ⑧ 元数据锚：startTime / routePathPattern / in-flight / skipped ====================

    @Test
    void startTimeAttributeIsSet() {
        registerPassThrough("gpre", "PRE");
        globalRow(1L, "gpre", "PRE", 1);
        load();
        MockServerWebExchange exchange = exchange();
        filter.filter(exchange, ex -> Mono.empty()).block();
        assertTrue(exchange.getAttributes().containsKey(GatewayConstants.REQUEST_START_TIME_KEY));
    }

    @Test
    void routePathPatternExposedForMetricTagging() {
        registerPassThrough("gpre", "PRE");
        globalRow(1L, "gpre", "PRE", 1);
        load();
        MockServerWebExchange exchange = exchange();
        filter.filter(exchange, ex -> Mono.empty()).block();
        assertEquals("/api/**", exchange.getAttribute(PluginExecutionFilter.ROUTE_PATH_PATTERN_ATTR));
    }

    @Test
    void inFlightCountIncrementsAndDecrementsAroundTheRequest() {
        fun.commons.gateway4j.engine.metrics.InFlightRequestTracker tracker =
                new fun.commons.gateway4j.engine.metrics.InFlightRequestTracker();
        filter = new PluginExecutionFilter(configService, registry, tracker,
                new fun.commons.gateway4j.engine.plugin.metrics.PluginExecutionStats());
        registerPassThrough("gpre", "PRE");
        globalRow(1L, "gpre", "PRE", 1);
        load();

        java.util.concurrent.atomic.AtomicLong seenDuringRequest = new java.util.concurrent.atomic.AtomicLong(-1);
        filter.filter(exchange(), ex -> {
            seenDuringRequest.set(tracker.activeFor("/api/**"));
            return Mono.empty();
        }).block();

        assertEquals(1L, seenDuringRequest.get(), "in-flight must be 1 while the request executes");
        assertEquals(0L, tracker.activeFor("/api/**"), "in-flight must drop back to 0 after completion");
    }

    @Test
    void inFlightDecrementsEvenWhenForwardFails() {
        fun.commons.gateway4j.engine.metrics.InFlightRequestTracker tracker =
                new fun.commons.gateway4j.engine.metrics.InFlightRequestTracker();
        filter = new PluginExecutionFilter(configService, registry, tracker, null);
        registerPassThrough("gpre", "PRE");
        globalRow(1L, "gpre", "PRE", 1);
        load();

        assertThrows(RuntimeException.class, () ->
                filter.filter(exchange(), ex -> Mono.error(new RuntimeException("upstream down"))).block());

        assertEquals(0L, tracker.activeFor("/api/**"), "doFinally must fire on error signals too");
    }

    @Test
    void inFlightWithoutRoutePatternFallsIntoOtherBucket() {
        fun.commons.gateway4j.engine.metrics.InFlightRequestTracker tracker =
                new fun.commons.gateway4j.engine.metrics.InFlightRequestTracker();
        filter = new PluginExecutionFilter(configService, registry, tracker, null);
        registerPassThrough("gpre", "PRE");
        globalRow(1L, "gpre", "PRE", 1);
        load();
        // no route attribute → no pattern → "_other"
        MockServerWebExchange noRoute = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/nowhere").build()).build();

        java.util.concurrent.atomic.AtomicLong seenDuringRequest = new java.util.concurrent.atomic.AtomicLong(-1);
        filter.filter(noRoute, ex -> {
            seenDuringRequest.set(tracker.activeFor("_other"));
            return Mono.empty();
        }).block();

        assertEquals(1L, seenDuringRequest.get(), "pattern-less requests are counted under _other");
        assertEquals(0L, tracker.activeFor("_other"), "and released after the request");
    }

    @Test
    void unregisteredPluginRowCountsAsSkippedInStats() {
        fun.commons.gateway4j.engine.plugin.metrics.PluginExecutionStats stats =
                new fun.commons.gateway4j.engine.plugin.metrics.PluginExecutionStats();
        filter = new PluginExecutionFilter(configService, registry, null, stats);

        registerPassThrough("gpre", "PRE");
        globalRow(1L, "gpre", "PRE", 1);
        // no runtime instance for "ghost" → composition-time skip, counted per request
        globalRow(2L, "ghost", "PRE", 2);
        load();

        filter.filter(exchange(), ex -> Mono.empty()).block();

        assertArrayEquals(new long[]{0, 1, 0}, stats.statsFor("ghost"));
        assertArrayEquals(new long[]{1, 0, 0}, stats.statsFor("gpre"));
    }

    // ==================== ⑨ S11-4d 锚：mutated exchange 传播到转发 ====================

    /**
     * PRE 插件 mutate exchange（response decorator）→ 装饰器必须穿过 runner 边界包住
     * 转发链真正使用的 response（S11-4c 回归钉，单链下语义保留）。
     */
    @Test
    void preResponseDecoratorReachesTheForwardChain() {
        registerPassThrough("gpre", "PRE");
        globalRow(1L, "gpre", "PRE", 1);
        MockServerWebExchange exchange = exchange();
        java.util.concurrent.atomic.AtomicInteger decoratorWrites = new java.util.concurrent.atomic.AtomicInteger();
        registry.register(new GatewayPlugin() {
            @Override public String pluginId() { return "decorator-pre"; }
            @Override public String pluginName() { return pluginId(); }
            @Override public String phase() { return "PRE"; }
            @Override public int order() { return 900; }
            @Override public Mono<Void> execute(ServerWebExchange ex, PluginChain chain) {
                execution.add("decorator-pre:PRE");
                org.springframework.http.server.reactive.ServerHttpResponseDecorator decorator =
                        new org.springframework.http.server.reactive.ServerHttpResponseDecorator(ex.getResponse()) {
                            @Override public Mono<Void> writeWith(
                                    org.reactivestreams.Publisher<? extends org.springframework.core.io.buffer.DataBuffer> body) {
                                decoratorWrites.incrementAndGet();
                                return super.writeWith(body);
                            }
                        };
                return chain.execute(ex.mutate().response(decorator).build());
            }
        });
        globalRow(10L, "decorator-pre", "PRE", 900);
        load();

        java.util.concurrent.atomic.AtomicReference<ServerWebExchange> seen =
                new java.util.concurrent.atomic.AtomicReference<>();
        filter.filter(exchange, ex -> {
            seen.set(ex);
            // simulated forward writes the upstream body through the response it received
            return ex.getResponse().writeWith(Mono.just(ex.getResponse().bufferFactory()
                    .wrap("upstream".getBytes())));
        }).block();

        assertNotNull(seen.get(), "forward chain must run");
        assertInstanceOf(org.springframework.http.server.reactive.ServerHttpResponseDecorator.class,
                seen.get().getResponse(),
                "forward must receive the PRE-mutated exchange (decorator survives the runner boundary)");
        assertEquals(1, decoratorWrites.get(), "forward response writes must flow through the decorator");
    }

    @Test
    void s20b3NonNumericScgRouteIdFallsBackToNullWithoutFailure() {
        registerPassThrough("gpre", "PRE");
        globalRow(1L, "gpre", "PRE", 1);
        load();
        MockServerWebExchange exchange = exchange();
        exchange.getAttributes().put(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR,
                org.springframework.cloud.gateway.route.Route.async().id("not-a-number")
                        .uri(URI.create("http://127.0.0.1:1"))
                        .asyncPredicate(e -> reactor.core.publisher.Mono.just(true)).build());
        GatewayFilterChain chain = ex -> reactor.core.publisher.Mono.empty();

        org.junit.jupiter.api.Assertions.assertDoesNotThrow(() -> filter.filter(exchange, chain).block());
        org.junit.jupiter.api.Assertions.assertTrue(
                exchange.getAttributes().containsKey(GatewayConstants.REQUEST_START_TIME_KEY));
    }

    @Test
    void s20b3FilterOrderContract() {
        org.junit.jupiter.api.Assertions.assertEquals(10020, filter.getOrder(),
                "插件链 filter order 合同（晚于 SCG 路由转发、早于响应写回）");
    }

    // ==================== S24 位置模型：每位置配置（binding_config 生效） ====================

    /** 记下引擎交给自己的 ctx.config() 的插件（新重载形态）。 */
    private void registerCtxCapturing(String pluginId, List<String> execution,
                                      java.util.concurrent.atomic.AtomicReference<String> configSeen) {
        registry.register(new GatewayPlugin() {
            @Override public String pluginId() { return pluginId; }
            @Override public String pluginName() { return pluginId; }
            @Override public String phase() { return "PRE"; }
            @Override public int order() { return 0; }
            @Override public Mono<Void> execute(fun.commons.gateway4j.plugin.api.PluginContext ctx,
                                                PluginChain chain) {
                execution.add(pluginId + ":pre");
                fun.commons.gateway4j.plugin.api.PluginConfig config = ctx.config();
                configSeen.set(config == null ? null : config.config());
                return chain.execute(ctx.exchange());
            }
            @Override public Mono<Void> execute(ServerWebExchange ex, PluginChain chain) {
                // 旧签名兜底（仅为满足接口；引擎走新重载路径）
                return execute(new fun.commons.gateway4j.plugin.api.DefaultPluginContext(ex), chain);
            }
        });
    }

    private static String jsonValue(String json, String key) {
        try {
            return fun.commons.gateway4j.common.util.JsonUtils.mapper().readTree(json).path(key).asText(null);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * 每位置配置（契约目标模型 4）：路由段位置的生效配置 = 定义配置 ‖ binding_config
     * （浅合并，同名键位置覆盖），插件经 ctx.config() 拿到它。旧行为 RED 点：
     * binding_config 引擎从不读、PluginContext 在请求路径上是死代码。
     */
    @Test
    void bindingConfigOverridesDefinitionConfigAtRoutePosition() {
        java.util.concurrent.atomic.AtomicReference<String> configSeen =
                new java.util.concurrent.atomic.AtomicReference<>();
        registerCtxCapturing("rpre", execution, configSeen);
        plugins.add(Plugin.builder().id(3L).pluginId("rpre").pluginName("rpre")
                .pluginType("BUILTIN").status("ENABLED")
                .config("{\"max_requests\":10,\"window_seconds\":60}").build());
        bindings.add(RoutePluginBinding.builder().id(103L).routeId(7L).pluginId(3L).sortOrder(1)
                .bindingConfig("{\"max_requests\":100}").build());
        load();

        filter.filter(exchange(), ex -> Mono.empty()).block();

        assertEquals("100", jsonValue(configSeen.get(), "max_requests"),
                "位置覆盖键覆盖定义配置（10 → 100）");
        assertEquals("60", jsonValue(configSeen.get(), "window_seconds"),
                "定义配置独有的键保留");
    }

    /**
     * 覆盖规则端到端（契约目标模型 3）：定义同时有共享段与路由段位置 → 该路由只跑路由段
     * 那份（拿路由段生效配置）；无路由段位置的路由跑共享段那份（拿共享段生效配置）。
     */
    @Test
    void routePositionOverridesSharedPositionWithItsOwnEffectiveConfig() {
        java.util.concurrent.atomic.AtomicReference<String> configSeen =
                new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.atomic.AtomicInteger runs = new java.util.concurrent.atomic.AtomicInteger();
        registry.register(new GatewayPlugin() {
            @Override public String pluginId() { return "dual"; }
            @Override public String pluginName() { return "dual"; }
            @Override public String phase() { return "PRE"; }
            @Override public int order() { return 0; }
            @Override public Mono<Void> execute(fun.commons.gateway4j.plugin.api.PluginContext ctx,
                                                PluginChain chain) {
                runs.incrementAndGet();
                configSeen.set(ctx.config() == null ? null : ctx.config().config());
                return chain.execute(ctx.exchange());
            }
            @Override public Mono<Void> execute(ServerWebExchange ex, PluginChain chain) {
                // 旧签名兜底（仅为满足接口；引擎走新重载路径）
                return execute(new fun.commons.gateway4j.plugin.api.DefaultPluginContext(ex), chain);
            }
        });
        plugins.add(Plugin.builder().id(1L).pluginId("dual").pluginName("dual")
                .pluginType("BUILTIN").status("ENABLED")
                .config("{\"v\":\"def\"}").build());
        bindings.add(RoutePluginBinding.builder().id(100L).routeId(null).pluginId(1L).sortOrder(0)
                .bindingConfig("{\"v\":\"shared\"}").build());
        bindings.add(RoutePluginBinding.builder().id(101L).routeId(7L).pluginId(1L).sortOrder(1)
                .bindingConfig("{\"v\":\"route7\"}").build());
        load();

        // 路由 7：路由段位置覆盖共享段 → 一次、路由段生效配置
        filter.filter(exchange(), ex -> Mono.empty()).block();
        assertEquals(1, runs.get(), "覆盖规则：一个定义在该路由的有效链里只出一个生效位置");
        assertEquals("route7", jsonValue(configSeen.get(), "v"),
                "生效的是路由段位置的生效配置");

        // 路由 99：无路由段位置 → 共享段那份生效
        MockServerWebExchange other = exchange();
        other.getAttributes().put(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR,
                org.springframework.cloud.gateway.route.Route.async().id("99")
                        .uri(URI.create("http://127.0.0.1:1"))
                        .asyncPredicate(e -> Mono.just(true)).build());
        filter.filter(other, ex -> Mono.empty()).block();
        assertEquals(2, runs.get());
        assertEquals("shared", jsonValue(configSeen.get(), "v"), "共享段位置的生效配置");
    }

    /** 共享段位置同样携带生效配置（定义 ‖ 共享段 binding_config），on_error 一并从生效配置取。 */
    @Test
    void sharedPositionEffectiveConfigFeedsOnErrorClose() {
        registry.register(new GatewayPlugin() {
            @Override public String pluginId() { return "strict"; }
            @Override public String pluginName() { return "strict"; }
            @Override public String phase() { return "PRE"; }
            @Override public int order() { return 0; }
            @Override public Mono<Void> execute(ServerWebExchange ex, PluginChain chain) {
                execution.add("strict:pre");
                return Mono.error(new IllegalStateException("waf exploded"));
            }
        });
        // 定义 open，共享段位置覆盖成 close → 生效配置决定短路
        plugins.add(Plugin.builder().id(9L).pluginId("strict").pluginName("strict")
                .pluginType("BUILTIN").status("ENABLED")
                .config("{\"on_error\":\"open\"}").build());
        bindings.add(RoutePluginBinding.builder().id(110L).routeId(null).pluginId(9L).sortOrder(1)
                .bindingConfig("{\"on_error\":\"close\"}").build());
        load();

        MockServerWebExchange exchange = exchange();
        java.util.concurrent.atomic.AtomicBoolean chained = new java.util.concurrent.atomic.AtomicBoolean();
        filter.filter(exchange, ex -> {
            chained.set(true);
            return Mono.empty();
        }).block();

        assertFalse(chained.get(), "on_error 取自生效配置（位置覆盖 close）→ 转发前短路");
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, exchange.getResponse().getStatusCode());
    }
}
