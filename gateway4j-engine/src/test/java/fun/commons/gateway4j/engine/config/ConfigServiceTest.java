package fun.commons.gateway4j.engine.config;

import fun.commons.gateway4j.common.model.Plugin;
import fun.commons.gateway4j.common.model.Route;
import fun.commons.gateway4j.common.model.RouteCondition;
import fun.commons.gateway4j.common.model.RoutePluginBinding;
import fun.commons.gateway4j.engine.config.cache.PluginConfigCache;
import fun.commons.gateway4j.engine.config.cache.RouteConfigCache;
import fun.commons.gateway4j.engine.config.event.ConfigChangeEvent;
import fun.commons.gateway4j.engine.plugin.runtime.PluginInstanceRegistry;
import fun.commons.gateway4j.engine.route.dispatcher.RouteDispatcher;
import fun.commons.gateway4j.engine.route.matcher.RouteConditionMatcher;
import fun.commons.gateway4j.engine.route.matcher.RoutePathMatcher;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ConfigServiceTest {

    private ConfigService configService;
    private List<Route> routes;
    private List<RouteCondition> conditions;
    private List<Plugin> plugins;

    @BeforeEach
    void setUp() {
        routes = new ArrayList<>();
        conditions = new ArrayList<>();
        plugins = new ArrayList<>();

        RouteConfigCache routeCache = new RouteConfigCache();
        PluginConfigCache pluginCache = new PluginConfigCache();
        RouteDispatcher dispatcher = new RouteDispatcher(new RoutePathMatcher(), new RouteConditionMatcher());
        ApplicationEventPublisher publisher = event -> {};

        configService = new ConfigService(routeCache, pluginCache, dispatcher, publisher,
                () -> routes, () -> conditions, () -> plugins);
    }

    @Test
    void loadAllConfigPopulatesCaches() {
        routes.add(Route.builder().id(1L).routeType("BACKEND").path("/api/users").build());
        plugins.add(Plugin.builder().id(1L).pluginId("security").pluginPhase("PRE")
                .scope("GLOBAL").status("ENABLED").sortOrder(1).build());

        configService.loadAllConfig();

        assertNotNull(configService.getRoute(1L));
        assertNotNull(configService.getPlugin(1L));
        assertEquals(1, configService.getAllRoutes().size());
    }

    @Test
    void getMissingRouteReturnsNull() {
        assertNull(configService.getRoute(999L));
    }

    @Test
    void onConfigChangeReloadsRoutes() {
        routes.add(Route.builder().id(1L).routeType("BACKEND").path("/api/users").build());
        configService.loadAllConfig();
        assertNotNull(configService.getRoute(1L));

        routes.clear();
        ConfigChangeEvent event = new ConfigChangeEvent(this, "ROUTE", 1L, 2L, "UPDATE");
        configService.onConfigChange(event);

        assertNull(configService.getRoute(1L));
    }

    /**
     * S23-B2 去相位：{@code getGlobalPlugins()} 无参——GLOBAL + ENABLED 全量返回，
     * sort_order 升序、同序按行 id 升序兜底（plugin_phase 不再参与过滤/排序）。
     */
    @Test
    void getGlobalPluginsReturnsAllEnabledGlobalRowsSortedWithIdTieBreak() {
        // 同 sort_order=1 的两行：id 顺序与插入顺序故意相反 → 断言 id 兜底
        plugins.add(Plugin.builder().id(22L).pluginId("second-by-id").pluginPhase("POST")
                .scope("GLOBAL").status("ENABLED").sortOrder(1).build());
        plugins.add(Plugin.builder().id(21L).pluginId("first-by-id").pluginPhase("PRE")
                .scope("GLOBAL").status("ENABLED").sortOrder(1).build());
        // sort 0 严格在前
        plugins.add(Plugin.builder().id(30L).pluginId("early").pluginPhase("AROUND")
                .scope("GLOBAL").status("ENABLED").sortOrder(0).build());
        // ROUTE 行与 DISABLED 行不进全局链（相位不影响）
        plugins.add(Plugin.builder().id(31L).pluginId("route-row").pluginPhase("PRE")
                .scope("ROUTE").status("ENABLED").sortOrder(0).build());
        plugins.add(Plugin.builder().id(32L).pluginId("disabled").pluginPhase("PRE")
                .scope("GLOBAL").status("DISABLED").sortOrder(0).build());
        configService.loadAllConfig();

        List<Long> ids = configService.getGlobalPlugins().stream()
                .map(Plugin::getId).toList();
        assertEquals(List.of(30L, 21L, 22L), ids,
                "GLOBAL+ENABLED 全量、sort 升序、同 sort 按 id 升序；plugin_phase 不过滤");
    }

    @Test
    void loadedEventCarriesMaxConfigVersionAcrossRoutesAndPlugins() {
        List<fun.commons.gateway4j.engine.config.event.ConfigLoadedEvent> events = new ArrayList<>();
        RouteDispatcher dispatcher = new RouteDispatcher(new RoutePathMatcher(), new RouteConditionMatcher());
        ApplicationEventPublisher publisher = event -> {
            if (event instanceof fun.commons.gateway4j.engine.config.event.ConfigLoadedEvent loaded) {
                events.add(loaded);
            }
        };
        ConfigService publishing = new ConfigService(new RouteConfigCache(), new PluginConfigCache(),
                dispatcher, publisher, () -> routes, () -> conditions, () -> plugins);

        routes.add(Route.builder().id(1L).routeType("BACKEND").path("/a")
                .configVersion(3L).status("PUBLISHED").build());
        routes.add(Route.builder().id(2L).routeType("BACKEND").path("/b")
                .configVersion(7L).status("PUBLISHED").build());
        plugins.add(Plugin.builder().id(1L).pluginId("security").pluginPhase("PRE")
                .scope("GLOBAL").status("ENABLED").sortOrder(1).configVersion(5L).build());
        // null config_version tolerated (treated as 0)
        plugins.add(Plugin.builder().id(2L).pluginId("metrics").pluginPhase("POST")
                .scope("GLOBAL").status("ENABLED").sortOrder(2).build());

        publishing.loadAllConfig();

        assertEquals(1, events.size());
        assertEquals(7L, events.get(0).getMaxConfigVersion(), "max over routes ∪ plugins");
    }

    // ==================== P2-2 多环境：按 gateway4j.env 装载过滤 ====================

    private Route publishedBackend(long id, String path, String environment) {
        Route r = Route.builder().id(id).routeType("BACKEND").path(path)
                .status("PUBLISHED").build();
        r.setEnvironment(environment);
        return r;
    }

    @Test
    void defaultEnvironmentLoadsNullEnvAndDefaultRowsOnly() {
        routes.add(publishedBackend(1L, "/null-env", null));
        routes.add(publishedBackend(2L, "/default-env", "default"));
        routes.add(publishedBackend(3L, "/staging-env", "staging"));

        configService.loadAllConfig();

        // null 环境视为 default（向后兼容），staging 隔离
        assertEquals(2, configService.getAllRoutes().size());
        assertNotNull(configService.getRoute(1L));
        assertNotNull(configService.getRoute(2L));
        assertNull(configService.getRoute(3L));
        assertEquals("default", configService.getEnvironment());
    }

    @Test
    void stagingEnvironmentIsolatesFromDefault() {
        routes.add(publishedBackend(1L, "/default-env", "default"));
        routes.add(publishedBackend(2L, "/staging-env", "staging"));
        routes.add(publishedBackend(3L, "/staging-draft", "staging")); // 非 PUBLISHED

        configService.setEnvironment("staging");
        configService.loadAllConfig();

        assertEquals(2, configService.getAllRoutes().size());
        assertNull(configService.getRoute(1L), "default 环境的路由不进 staging 网关");
        assertNotNull(configService.getRoute(2L));
    }

    @Test
    void blankEnvironmentNormalizesToDefault() {
        routes.add(publishedBackend(1L, "/blank-env", "  "));
        routes.add(publishedBackend(2L, "/x", "default"));

        configService.loadAllConfig();

        assertEquals(2, configService.getAllRoutes().size());
        assertNotNull(configService.getRoute(1L));
    }

    @Test
    void invalidEnvironmentFallsBackToDefault() {
        configService.setEnvironment("PROD_UPPER!");
        assertEquals("default", configService.getEnvironment(), "非法 env 回退 default（fail-open）");
    }

    @Test
    void blankEnvConfigFallsBackToDefault() {
        configService.setEnvironment("  ");
        assertEquals("default", configService.getEnvironment());
    }

    @Test
    void customEnvironmentNamesAccepted() {
        configService.setEnvironment("prod-01_a");
        assertEquals("prod-01_a", configService.getEnvironment());
    }

    @Test
    void springEnvironmentPropertyWiresEnv() {
        // 模拟 Spring 容器 EnvironmentAware 回调（@Bean 返回对象同样走此回调）
        org.springframework.core.env.Environment mock = new org.springframework.core.env.Environment() {
            @Override public String[] getActiveProfiles() { return new String[0]; }
            @Override public String[] getDefaultProfiles() { return new String[0]; }
            @Override public boolean acceptsProfiles(String... profiles) { return false; }
            @Override public boolean acceptsProfiles(org.springframework.core.env.Profiles profiles) { return false; }
            @Override public boolean containsProperty(String key) { return "gateway4j.env".equals(key); }
            @Override public String getProperty(String key) { return "gateway4j.env".equals(key) ? "staging" : null; }
            @Override public String getProperty(String key, String defaultValue) {
                String v = getProperty(key);
                return v != null ? v : defaultValue;
            }
            @Override public <T> T getProperty(String key, Class<T> targetType) { return null; }
            @Override public <T> T getProperty(String key, Class<T> targetType, T defaultValue) { return defaultValue; }
            @Override public String getRequiredProperty(String key) throws IllegalStateException {
                String v = getProperty(key);
                if (v == null) throw new IllegalStateException("required: " + key);
                return v;
            }
            @Override public <T> T getRequiredProperty(String key, Class<T> targetType) throws IllegalStateException {
                return targetType.cast(getRequiredProperty(key));
            }
            @Override public String resolvePlaceholders(String text) { return text; }
            @Override public String resolveRequiredPlaceholders(String text) throws IllegalArgumentException { return text; }
        };
        configService.setEnvironment(mock);
        assertEquals("staging", configService.getEnvironment(), "gateway4j.env 应经 EnvironmentAware 注入");
    }

    // ==================== S14-B4：路由绑定不装 GLOBAL 作用域行（防双跑） ====================

    private ConfigService serviceWithBindings(java.util.function.Supplier<List<Plugin>> pluginRows,
                                              java.util.function.Supplier<List<RoutePluginBinding>> bindingRows) {
        RouteDispatcher dispatcher = new RouteDispatcher(new RoutePathMatcher(), new RouteConditionMatcher());
        return new ConfigService(new RouteConfigCache(), new PluginConfigCache(), dispatcher, event -> {},
                () -> routes, () -> conditions, pluginRows, bindingRows, new PluginInstanceRegistry());
    }

    @Test
    void routeBoundRowsExcludeGlobalScopeButKeepRouteRowsAndEnabledFilter() {
        List<Plugin> pluginRows = List.of(
                // 历史 seed 场景：GLOBAL 作用域插件同时被路由绑定（若不过滤会对命中路由双跑）
                Plugin.builder().id(1L).pluginId("logging").pluginName("logging")
                        .pluginType("BUILTIN").pluginPhase("PRE").scope("GLOBAL")
                        .status("ENABLED").sortOrder(1).config("{}").build(),
                Plugin.builder().id(3L).pluginId("rpre").pluginName("rpre")
                        .pluginType("BUILTIN").pluginPhase("PRE").scope("ROUTE")
                        .status("ENABLED").sortOrder(1).config("{}").build(),
                Plugin.builder().id(4L).pluginId("disabled").pluginName("disabled")
                        .pluginType("BUILTIN").pluginPhase("PRE").scope("ROUTE")
                        .status("DISABLED").sortOrder(2).config("{}").build());
        List<RoutePluginBinding> bindingRows = List.of(
                RoutePluginBinding.builder().id(2L).routeId(7L).pluginId(1L).sortOrder(0).build(),
                RoutePluginBinding.builder().id(3L).routeId(7L).pluginId(3L).sortOrder(1).build(),
                RoutePluginBinding.builder().id(4L).routeId(7L).pluginId(4L).sortOrder(2).build());

        ConfigService withBindings = serviceWithBindings(() -> pluginRows, () -> bindingRows);
        withBindings.loadAllConfig();

        List<Plugin> rows = withBindings.getRouteBoundPluginRows(7L);
        assertEquals(1, rows.size(),
                "GLOBAL 行不进路由链（全局位已执行）；既有 ENABLED 过滤不变");
        assertEquals(3L, rows.get(0).getId(), "ROUTE 作用域的 ENABLED 行照常返回");
        assertEquals(1, withBindings.getGlobalPlugins().size(),
                "全局位不受影响：GLOBAL ENABLED 行仍由 getGlobalPlugins 装配");
    }

    /** S23-B2：绑定 sort_order 升序之外，同序按 binding id 升序兜底（确定性链序）。 */
    @Test
    void routeBoundRowsTieBreakByBindingIdAscending() {
        List<Plugin> pluginRows = List.of(
                Plugin.builder().id(51L).pluginId("bind-second").pluginName("b2")
                        .pluginType("BUILTIN").pluginPhase("PRE").scope("ROUTE")
                        .status("ENABLED").sortOrder(1).config("{}").build(),
                Plugin.builder().id(52L).pluginId("bind-first").pluginName("b1")
                        .pluginType("BUILTIN").pluginPhase("POST").scope("ROUTE")
                        .status("ENABLED").sortOrder(1).config("{}").build());
        // 同 binding sort_order=1，binding id 大的（plugin 51）先插 → id 兜底后应排后
        List<RoutePluginBinding> bindingRows = List.of(
                RoutePluginBinding.builder().id(202L).routeId(7L).pluginId(51L).sortOrder(1).build(),
                RoutePluginBinding.builder().id(201L).routeId(7L).pluginId(52L).sortOrder(1).build());

        ConfigService withBindings = serviceWithBindings(() -> pluginRows, () -> bindingRows);
        withBindings.loadAllConfig();

        assertEquals(List.of(52L, 51L),
                withBindings.getRouteBoundPluginRows(7L).stream().map(Plugin::getId).toList(),
                "同 binding sort_order 按 binding id 升序兜底");
    }

    @Test
    void routeBoundRowsForOtherRouteUnaffected() {
        List<Plugin> pluginRows = List.of(Plugin.builder().id(3L).pluginId("rpre").pluginName("rpre")
                .pluginType("BUILTIN").pluginPhase("PRE").scope("ROUTE")
                .status("ENABLED").sortOrder(1).config("{}").build());
        List<RoutePluginBinding> bindingRows = List.of(
                RoutePluginBinding.builder().id(3L).routeId(8L).pluginId(3L).sortOrder(0).build());

        ConfigService withBindings = serviceWithBindings(() -> pluginRows, () -> bindingRows);
        withBindings.loadAllConfig();

        assertTrue(withBindings.getRouteBoundPluginRows(7L).isEmpty(), "别的路由的绑定不串");
        assertEquals(1, withBindings.getRouteBoundPluginRows(8L).size());
    }

    // ---------------- S20-B3 覆盖率补齐：SCG 行装载 fail-safe / 事件分发全分支 ----------------

    private fun.commons.gateway4j.common.model.RoutePredicate predicateRow(Long id, Long routeId, String def, int order) {
        fun.commons.gateway4j.common.model.RoutePredicate p = new fun.commons.gateway4j.common.model.RoutePredicate();
        p.setId(id);
        p.setRouteId(routeId);
        p.setDefinition(def);
        p.setSortOrder(order);
        return p;
    }

    private fun.commons.gateway4j.common.model.RouteFilter filterRow(Long id, Long routeId, String def, int order) {
        fun.commons.gateway4j.common.model.RouteFilter f = new fun.commons.gateway4j.common.model.RouteFilter();
        f.setId(id);
        f.setRouteId(routeId);
        f.setDefinition(def);
        f.setSortOrder(order);
        return f;
    }

    @Test
    void scgPredicateAndFilterRowsLoadIntoDefinitionQueries() {
        RouteConfigCache routeCache = new RouteConfigCache();
        PluginConfigCache pluginCache = new PluginConfigCache();
        RouteDispatcher dispatcher = new RouteDispatcher(new RoutePathMatcher(), new RouteConditionMatcher());
        var predicateCache = new fun.commons.gateway4j.engine.config.cache.RoutePredicateCache();
        var filterCache = new fun.commons.gateway4j.engine.config.cache.RouteFilterCache();
        List<fun.commons.gateway4j.common.model.RoutePredicate> predicates = new ArrayList<>();
        List<fun.commons.gateway4j.common.model.RouteFilter> filters = new ArrayList<>();
        var cacheNullService = new ConfigService(routeCache, pluginCache, predicateCache, filterCache, dispatcher,
                event -> { },
                () -> routes, () -> conditions, () -> plugins,
                () -> List.of(), () -> predicates, () -> filters,
                new PluginInstanceRegistry());

        routes.add(Route.builder().id(7L).routeType("BACKEND").path("/scg").build());
        predicates.add(predicateRow(1L, 7L, "Host=api.example.com", 0));
        filters.add(filterRow(1L, 7L, "AddRequestHeader=X-Trace,1", 0));
        cacheNullService.loadAllConfig();

        assertEquals(List.of("Host=api.example.com"), cacheNullService.getRoutePredicateDefinitions(7L));
        assertEquals(List.of("AddRequestHeader=X-Trace,1"), cacheNullService.getRouteFilterDefinitions(7L));
    }

    @Test
    void scgRowLoaderFailureDegradesToEmptyWithoutBreakingLoad() {
        RouteConfigCache routeCache = new RouteConfigCache();
        PluginConfigCache pluginCache = new PluginConfigCache();
        RouteDispatcher dispatcher = new RouteDispatcher(new RoutePathMatcher(), new RouteConditionMatcher());
        var cacheService = new ConfigService(routeCache, pluginCache, null, null, dispatcher,
                event -> { },
                () -> routes, () -> conditions, () -> plugins,
                () -> List.of(),
                () -> { throw new IllegalStateException("gw_route_predicate missing"); },
                () -> { throw new IllegalStateException("gw_route_filter missing"); },
                new PluginInstanceRegistry());
        routes.add(Route.builder().id(8L).routeType("BACKEND").path("/degrade").build());

        assertDoesNotThrow(cacheService::loadAllConfig);
        assertTrue(cacheService.getRoutePredicateDefinitions(8L).isEmpty());
        assertTrue(cacheService.getRouteFilterDefinitions(8L).isEmpty());
    }

    @Test
    void configChangeEventsDispatchPerTypeAndUnknownTypeIsIgnored() {
        routes.add(Route.builder().id(1L).routeType("BACKEND").path("/api/users").build());
        configService.loadAllConfig();

        // PLUGIN / GLOBAL_PLUGIN / 未知类型 → 各分支执行且不抛（全量重载路径）
        assertDoesNotThrow(() -> configService.onConfigChange(
                new ConfigChangeEvent(this, "PLUGIN", 1L, 2L, "UPDATE")));
        assertDoesNotThrow(() -> configService.onConfigChange(
                new ConfigChangeEvent(this, "GLOBAL_PLUGIN", null, 3L, "CREATE")));
        assertDoesNotThrow(() -> configService.onConfigChange(
                new ConfigChangeEvent(this, "SOMETHING_NEW", 9L, 4L, "UPDATE")));
        assertNotNull(configService.getRoute(1L), "重载后路由仍在");
    }

    @Test
    void nullCachesFallBackToDefaults() {
        RouteConfigCache routeCache = new RouteConfigCache();
        PluginConfigCache pluginCache = new PluginConfigCache();
        RouteDispatcher dispatcher = new RouteDispatcher(new RoutePathMatcher(), new RouteConditionMatcher());
        // predicate/filter 缓存传 null → 构造器自建（缺省形态向后兼容）
        var fallback = new ConfigService(routeCache, pluginCache, null, null, dispatcher,
                event -> { },
                () -> routes, () -> conditions, () -> plugins,
                () -> List.of(), () -> List.of(), () -> List.of(),
                new PluginInstanceRegistry());
        routes.add(Route.builder().id(9L).routeType("BACKEND").path("/null-cache").build());
        assertDoesNotThrow(fallback::loadAllConfig);
    }

    // ==================== S20-B5 / ADR-021：配置缓存无 TTL（行为钉 + 一致性巡检） ====================

    @Test
    void globalPluginsKeepServingAfterExplicitReloadWithoutTimeAdvancement() {
        // 行为钉：刷新语义只由 loadAllConfig → refreshAll 显式驱动，不依赖任何
        // TTL 过期/时间推进（结构钉「无 expireAfterWrite」见 ConfigCacheNoTtlPinTest；
        // Caffeine Ticker 注入需给缓存类加构造参数，未做，说明见 ADR-021）。
        plugins.add(Plugin.builder().id(1L).pluginId("logging").pluginPhase("PRE")
                .scope("GLOBAL").status("ENABLED").sortOrder(1).build());
        configService.loadAllConfig();

        // 无任何时间推进，重复读持续返回全局插件链（修复前语义依赖 5 分钟 TTL 窗口）
        for (int i = 1; i <= 3; i++) {
            assertEquals(1, configService.getGlobalPlugins().size(),
                    "第 " + i + " 次读仍应返回全局插件链");
        }

        // 换一行插件再显式 reload：立即生效，不等任何过期窗口
        plugins.clear();
        plugins.add(Plugin.builder().id(2L).pluginId("logging2").pluginPhase("PRE")
                .scope("GLOBAL").status("ENABLED").sortOrder(1).build());
        configService.loadAllConfig();
        assertEquals(1, configService.getGlobalPlugins().size());
        assertEquals(2L, configService.getGlobalPlugins().get(0).getId(),
                "显式 reload 后立即生效（不等 TTL）");
    }

    /** S20-B5 巡检装配：13 参全量构造（含谓词/filter 装载），路由装载可注入计数器/故障。 */
    private ConfigService patrolService(java.util.function.Supplier<List<Route>> routeLoader,
                                        List<Plugin> pluginSource,
                                        List<fun.commons.gateway4j.common.model.RoutePredicate> predicateSource,
                                        List<fun.commons.gateway4j.common.model.RouteFilter> filterSource) {
        RouteDispatcher dispatcher = new RouteDispatcher(new RoutePathMatcher(), new RouteConditionMatcher());
        return new ConfigService(new RouteConfigCache(), new PluginConfigCache(),
                new fun.commons.gateway4j.engine.config.cache.RoutePredicateCache(),
                new fun.commons.gateway4j.engine.config.cache.RouteFilterCache(),
                dispatcher, event -> { },
                routeLoader, () -> conditions, () -> pluginSource, () -> List.of(),
                () -> predicateSource, () -> filterSource,
                new PluginInstanceRegistry());
    }

    @Test
    void consistencyPatrolSelfHealsAllFourCacheDrifts() {
        List<Route> routeSource = new ArrayList<>();
        List<Plugin> pluginSource = new ArrayList<>();
        List<fun.commons.gateway4j.common.model.RoutePredicate> predicateSource = new ArrayList<>();
        List<fun.commons.gateway4j.common.model.RouteFilter> filterSource = new ArrayList<>();
        java.util.concurrent.atomic.AtomicInteger routeLoads = new java.util.concurrent.atomic.AtomicInteger();
        ConfigService patrolled = patrolService(() -> {
            routeLoads.incrementAndGet();
            return routeSource;
        }, pluginSource, predicateSource, filterSource);

        routeSource.add(Route.builder().id(1L).routeType("BACKEND").path("/p1").build());
        pluginSource.add(Plugin.builder().id(1L).pluginId("logging").pluginPhase("PRE")
                .scope("GLOBAL").status("ENABLED").sortOrder(1).build());
        predicateSource.add(predicateRow(1L, 1L, "Host=old.example.com", 0));
        filterSource.add(filterRow(1L, 1L, "AddRequestHeader=X-Old,1", 0));
        patrolled.loadAllConfig();

        // 源侧四类配置各增一行（模拟推送与轮询都失联时的静默漂移）
        routeSource.add(Route.builder().id(2L).routeType("BACKEND").path("/p2").build());
        pluginSource.add(Plugin.builder().id(2L).pluginId("metrics").pluginPhase("POST")
                .scope("GLOBAL").status("ENABLED").sortOrder(2).build());
        predicateSource.add(predicateRow(2L, 2L, "Host=new.example.com", 0));
        filterSource.add(filterRow(2L, 2L, "AddRequestHeader=X-New,1", 0));

        patrolled.patrolConsistency();

        assertEquals(2, patrolled.getAllRoutes().size(), "路由漂移被巡检拉回");
        assertNotNull(patrolled.getPlugin(2L), "插件漂移被巡检拉回");
        assertEquals(List.of("Host=new.example.com"), patrolled.getRoutePredicateDefinitions(2L),
                "路由级谓词漂移被巡检拉回");
        assertEquals(List.of("AddRequestHeader=X-New,1"), patrolled.getRouteFilterDefinitions(2L),
                "路由级 filter 漂移被巡检拉回");
        assertEquals(3, routeLoads.get(), "恰好一次 reload：初次装载 + 巡检读源 + 漂移 reload");
    }

    @Test
    void consistencyPatrolIsNoOpWhenCachesMatchSource() {
        List<Route> routeSource = new ArrayList<>();
        routeSource.add(Route.builder().id(1L).routeType("BACKEND").path("/p1").build());
        java.util.concurrent.atomic.AtomicInteger routeLoads = new java.util.concurrent.atomic.AtomicInteger();
        ConfigService patrolled = patrolService(() -> {
            routeLoads.incrementAndGet();
            return routeSource;
        }, new ArrayList<>(), new ArrayList<>(), new ArrayList<>());

        patrolled.loadAllConfig();
        patrolled.patrolConsistency();

        assertEquals(2, routeLoads.get(), "一致则不 reload（仅多一次巡检读源）");
        assertEquals(1, patrolled.getAllRoutes().size());
    }

    @Test
    void consistencyPatrolDisabledSkipsHealAndSourceRead() {
        List<Route> routeSource = new ArrayList<>();
        routeSource.add(Route.builder().id(1L).routeType("BACKEND").path("/p1").build());
        java.util.concurrent.atomic.AtomicInteger routeLoads = new java.util.concurrent.atomic.AtomicInteger();
        ConfigService patrolled = patrolService(() -> {
            routeLoads.incrementAndGet();
            return routeSource;
        }, new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
        org.springframework.mock.env.MockEnvironment env = new org.springframework.mock.env.MockEnvironment();
        env.setProperty(ConfigService.PATROL_ENABLED_PROPERTY, "false");
        patrolled.setEnvironment(env);
        patrolled.loadAllConfig();

        routeSource.add(Route.builder().id(2L).routeType("BACKEND").path("/p2").build());
        patrolled.patrolConsistency();

        assertEquals(1, patrolled.getAllRoutes().size(), "巡检被关：漂移不被拉回");
        assertEquals(1, routeLoads.get(), "巡检被关：连源都不读（零开销）");
    }

    @Test
    void consistencyPatrolFailOpenOnSourceReadFailure() {
        List<Route> routeSource = new ArrayList<>();
        routeSource.add(Route.builder().id(1L).routeType("BACKEND").path("/p1").build());
        java.util.concurrent.atomic.AtomicInteger routeLoads = new java.util.concurrent.atomic.AtomicInteger();
        ConfigService patrolled = patrolService(() -> {
            if (routeLoads.incrementAndGet() > 1) {
                throw new IllegalStateException("db down");
            }
            return routeSource;
        }, new ArrayList<>(), new ArrayList<>(), new ArrayList<>());

        patrolled.loadAllConfig();
        assertDoesNotThrow(patrolled::patrolConsistency);
        assertEquals(1, patrolled.getAllRoutes().size(), "源读失败：fail-open，不 reload、缓存原样");
        assertNotNull(patrolled.getRoute(1L));
    }
}
