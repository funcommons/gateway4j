package fun.commons.gateway4j.engine.config;

import fun.commons.gateway4j.common.model.Plugin;
import fun.commons.gateway4j.common.model.Route;
import fun.commons.gateway4j.common.model.RouteCondition;
import fun.commons.gateway4j.common.model.RoutePluginBinding;
import fun.commons.gateway4j.engine.config.cache.PluginConfigCache;
import fun.commons.gateway4j.engine.config.cache.RouteConfigCache;
import fun.commons.gateway4j.engine.config.event.ConfigChangeEvent;
import fun.commons.gateway4j.engine.plugin.chain.ChainEntry;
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
    private List<RoutePluginBinding> bindings;

    @BeforeEach
    void setUp() {
        routes = new ArrayList<>();
        conditions = new ArrayList<>();
        plugins = new ArrayList<>();
        bindings = new ArrayList<>();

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
        plugins.add(Plugin.builder().id(1L).pluginId("security")
                .status("ENABLED").build());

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
     * S24 位置模型：共享段 = route_id IS NULL 的绑定（位置），定义行存在且 ENABLED 才进链；
     * binding sort_order 升序、同值按 binding id 升序兜底。scope 不再参与（引擎零读）。
     */
    @Test
    void sharedChainBuildsFromNullRouteBindingsWithSortAndBindingIdTieBreak() {
        List<Plugin> pluginRows = List.of(
                defRow(21L, "first-by-id", "ENABLED"),
                defRow(22L, "second-by-id", "ENABLED"),
                defRow(30L, "early", "ENABLED"),
                defRow(31L, "disabled", "DISABLED"),
                defRow(32L, "ghost-position", "ENABLED"));
        // 同 sort=1 的两个位置：binding id 大的（22）先插 → id 兜底后应排后
        List<RoutePluginBinding> bindingRows = List.of(
                sharedBinding(202L, 22L, 1),
                sharedBinding(201L, 21L, 1),
                sharedBinding(200L, 30L, 0),
                sharedBinding(203L, 31L, 2),   // DISABLED 定义 → 不进共享段
                sharedBinding(204L, 999L, 3)); // 定义行不存在 → 不进共享段

        ConfigService withBindings = serviceWithBindings(() -> pluginRows, () -> bindingRows);
        withBindings.loadAllConfig();

        assertEquals(List.of(200L, 201L, 202L),
                withBindings.getSharedChain().stream().map(ChainEntry::bindingId).toList(),
                "共享段：route_id 为空的绑定、ENABLED 定义、binding sort 升序、同序按 binding id 升序");
        assertTrue(withBindings.getSharedChain().stream()
                        .noneMatch(e -> e.rowId() == 31L),
                "DISABLED 定义（row 31）不进共享段（其所有位置都不执行）");
    }

    /** S24 位置模型：路由段 = route_id = r 的绑定，同款过滤与排序；无绑定路由 → 空链。 */
    @Test
    void routeChainBuildsFromRouteBindingsWithEnabledFilterAndSort() {
        List<Plugin> pluginRows = List.of(
                defRow(3L, "rpre", "ENABLED"),
                defRow(4L, "disabled", "DISABLED"),
                defRow(1L, "dual", "ENABLED"));
        List<RoutePluginBinding> bindingRows = List.of(
                RoutePluginBinding.builder().id(4L).routeId(7L).pluginId(4L).sortOrder(2).build(),
                sharedBinding(100L, 1L, 0),
                RoutePluginBinding.builder().id(3L).routeId(7L).pluginId(3L).sortOrder(1).build(),
                RoutePluginBinding.builder().id(5L).routeId(8L).pluginId(3L).sortOrder(0).build());

        ConfigService withBindings = serviceWithBindings(() -> pluginRows, () -> bindingRows);
        withBindings.loadAllConfig();

        assertEquals(List.of(3L),
                withBindings.getRouteChain(7L).stream().map(ChainEntry::bindingId).toList(),
                "路由段=route_id=7 的绑定：DISABLED 定义（binding 4）不进、binding sort 升序");
        assertEquals(1, withBindings.getRouteChain(8L).size(), "别的路由的绑定不串");
        assertTrue(withBindings.getRouteChain(9L).isEmpty(), "无绑定路由 → 空链");
        assertTrue(withBindings.getRouteChain(null).isEmpty(), "routeId=null → 无路由段（null → 空）");
    }

    /**
     * S24 覆盖规则（契约 §16.7 目标模型 3）：一条链里一个定义只出一个生效位置——路由段有
     * 该定义的位置就用它，共享段那份被去掉；否则共享段的照常生效。
     */
    @Test
    void composeChainDropsSharedEntriesCoveredByRouteSegment() {
        List<Plugin> pluginRows = List.of(
                defRow(21L, "dual", "ENABLED"),
                defRow(22L, "shared-only", "ENABLED"));
        List<RoutePluginBinding> bindingRows = List.of(
                sharedBinding(100L, 21L, 0),
                sharedBinding(101L, 22L, 1),
                RoutePluginBinding.builder().id(200L).routeId(7L).pluginId(21L).sortOrder(5).build());

        ConfigService withBindings = serviceWithBindings(() -> pluginRows, () -> bindingRows);
        withBindings.loadAllConfig();

        assertEquals(List.of(101L, 200L),
                withBindings.composeChain(7L).stream().map(ChainEntry::bindingId).toList(),
                "有效链 = 共享段去掉被路由段覆盖的定义(21) + 路由段；共享段在前、路由段在后");
        assertEquals(List.of(100L, 101L),
                withBindings.composeChain(8L).stream().map(ChainEntry::bindingId).toList(),
                "没有路由段位置的路由：共享段原样（不覆盖）");
        assertEquals(List.of(100L, 101L),
                withBindings.composeChain(null).stream().map(ChainEntry::bindingId).toList(),
                "routeId=null 的 composeChain 只有共享段");
    }

    /**
     * S24-B2a（A2 收口）：共享段 / 路由段合并为单个不可变快照（单字段 volatile 原子
     * 发布）——reload 窗口里请求线程不可能再读到「新共享段 + 旧路由段」的拼接代。
     * 快照对象同一性：一次装载产出的 shared 与 routes 恒为同一代；下一次装载整体
     * 替换出全新快照对象，旧引用继续自洽（读到的两段仍是它装载时的那一代）。
     */
    @Test
    void chainIndexSnapshotIsSingleGenerationAndAtomicallyReplaced() {
        List<Plugin> pluginRows = new ArrayList<>(List.of(defRow(61L, "shared-gen", "ENABLED")));
        List<RoutePluginBinding> bindingRows = new ArrayList<>(List.of(
                sharedBinding(400L, 61L, 0),
                RoutePluginBinding.builder().id(401L).routeId(7L).pluginId(61L).sortOrder(1).build()));
        ConfigService withBindings = serviceWithBindings(() -> pluginRows, () -> bindingRows);
        withBindings.loadAllConfig();

        ConfigService.ChainIndex firstGen = withBindings.chainIndex();
        assertEquals(List.of(400L), firstGen.shared().stream().map(ChainEntry::bindingId).toList());
        assertEquals(List.of(401L), firstGen.routes().get(7L).stream().map(ChainEntry::bindingId).toList());

        // 第二代装载：共享段与路由段同时换代 → 新快照对象两段都是第二代，旧快照整体不变
        pluginRows.set(0, defRow(62L, "gen-two", "ENABLED"));
        bindingRows.set(0, sharedBinding(500L, 62L, 0));
        bindingRows.set(1, RoutePluginBinding.builder().id(501L).routeId(7L).pluginId(62L).sortOrder(1).build());
        withBindings.loadAllConfig();

        ConfigService.ChainIndex secondGen = withBindings.chainIndex();
        assertFalse(secondGen == firstGen, "换代必须整体替换出新的快照对象");
        assertEquals(List.of(500L), secondGen.shared().stream().map(ChainEntry::bindingId).toList(),
                "第二代替换后共享段是新代");
        assertEquals(List.of(501L), secondGen.routes().get(7L).stream().map(ChainEntry::bindingId).toList(),
                "第二代替换后路由段与新共享段同代");
        assertEquals(List.of(400L), firstGen.shared().stream().map(ChainEntry::bindingId).toList(),
                "旧快照对象不可变：共享段仍第一代");
        assertEquals(List.of(401L), firstGen.routes().get(7L).stream().map(ChainEntry::bindingId).toList(),
                "旧快照对象不可变：路由段仍第一代");
    }

    /** S24 每位置配置：ChainEntry 携带生效配置 = 定义配置 ‖ binding_config（浅合并）。 */
    @Test
    void chainEntriesCarryMergedEffectiveConfig() {
        List<Plugin> pluginRows = List.of(
                Plugin.builder().id(41L).pluginId("with-override").pluginName("w")
                        .pluginType("BUILTIN").status("ENABLED")
                        .config("{\"a\":1,\"b\":2}").build(),
                Plugin.builder().id(42L).pluginId("no-override").pluginName("n")
                        .pluginType("BUILTIN").status("ENABLED")
                        .config("{\"keep\":true}").build());
        List<RoutePluginBinding> bindingRows = List.of(
                sharedBindingWithConfig(100L, 41L, 0, "{\"b\":3,\"c\":4}"),
                RoutePluginBinding.builder().id(101L).routeId(7L).pluginId(42L).sortOrder(0)
                        .bindingConfig(null).build());

        ConfigService withBindings = serviceWithBindings(() -> pluginRows, () -> bindingRows);
        withBindings.loadAllConfig();

        assertEquals("{\"a\":1,\"b\":3,\"c\":4}", withBindings.getSharedChain().get(0).effectiveConfig(),
                "共享段位置：生效配置 = 定义 ‖ 位置覆盖（同名键位置覆盖）");
        assertEquals("{\"keep\":true}", withBindings.getRouteChain(7L).get(0).effectiveConfig(),
                "binding_config 为 null → 生效配置就是定义配置");
    }

    /** ChainEntry 三要素：定义行 + 位置 id（binding id）+ 顺序（binding sort，null 视 0）。 */
    @Test
    void chainEntryCarriesDefinitionRowPositionIdAndOrder() {
        List<Plugin> pluginRows = List.of(defRow(51L, "p", "ENABLED"));
        List<RoutePluginBinding> bindingRows = List.of(
                RoutePluginBinding.builder().id(300L).routeId(7L).pluginId(51L).build()); // sort_order 缺省 0

        ConfigService withBindings = serviceWithBindings(() -> pluginRows, () -> bindingRows);
        withBindings.loadAllConfig();

        ChainEntry entry = withBindings.getRouteChain(7L).get(0);
        assertEquals(51L, entry.rowId(), "ChainEntry 定格定义行主键");
        assertEquals("p", entry.pluginId(), "ChainEntry.pluginId = 定义行类型键");
        assertEquals(300L, entry.bindingId(), "ChainEntry.bindingId = 位置 id（绑定 id）");
        assertEquals(0, entry.order(), "binding sort_order 缺省视 0");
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
        plugins.add(Plugin.builder().id(1L).pluginId("security")
                .status("ENABLED").configVersion(5L).build());
        // null config_version tolerated (treated as 0)
        plugins.add(Plugin.builder().id(2L).pluginId("metrics")
                .status("ENABLED").build());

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

    // ==================== S24 位置模型：共享段 / 路由段索引（原 S14-B4 双跑防线的位置模型等价） ====================

    private ConfigService serviceWithBindings(java.util.function.Supplier<List<Plugin>> pluginRows,
                                              java.util.function.Supplier<List<RoutePluginBinding>> bindingRows) {
        RouteDispatcher dispatcher = new RouteDispatcher(new RoutePathMatcher(), new RouteConditionMatcher());
        return new ConfigService(new RouteConfigCache(), new PluginConfigCache(), dispatcher, event -> {},
                () -> routes, () -> conditions, pluginRows, bindingRows, new PluginInstanceRegistry());
    }

    /** 位置模型下的定义行：scope/sort_order 引擎不再读（字段 B2a 才删），测试一律不给。 */
    private Plugin defRow(long id, String pluginId, String status) {
        return Plugin.builder().id(id).pluginId(pluginId).pluginName(pluginId)
                .pluginType("BUILTIN").status(status).config("{}").build();
    }

    /** 共享段位置：route_id 为 null 的绑定。 */
    private RoutePluginBinding sharedBinding(long id, long pluginRowId, int sortOrder) {
        return RoutePluginBinding.builder().id(id).routeId(null).pluginId(pluginRowId)
                .sortOrder(sortOrder).build();
    }

    private RoutePluginBinding sharedBindingWithConfig(long id, long pluginRowId, int sortOrder, String bindingConfig) {
        return RoutePluginBinding.builder().id(id).routeId(null).pluginId(pluginRowId)
                .sortOrder(sortOrder).bindingConfig(bindingConfig).build();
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
    void sharedChainKeepsServingAfterExplicitReloadWithoutTimeAdvancement() {
        // 行为钉：刷新语义只由 loadAllConfig → refreshAll 显式驱动，不依赖任何
        // TTL 过期/时间推进（结构钉「无 expireAfterWrite」见 ConfigCacheNoTtlPinTest；
        // Caffeine Ticker 注入需给缓存类加构造参数，未做，说明见 ADR-021）。
        // S24 位置模型：断言对象从「全局行」换为「共享段位置」（GLOBAL 行需有共享段绑定才执行）。
        plugins.add(Plugin.builder().id(1L).pluginId("logging")
                .status("ENABLED").build());
        bindings.add(fun.commons.gateway4j.common.model.RoutePluginBinding.builder()
                .id(100L).routeId(null).pluginId(1L).sortOrder(1).build());
        configService = serviceWithBindings(() -> plugins, () -> bindings);
        configService.loadAllConfig();

        // 无任何时间推进，重复读持续返回共享段插件链（修复前语义依赖 5 分钟 TTL 窗口）
        for (int i = 1; i <= 3; i++) {
            assertEquals(1, configService.getSharedChain().size(),
                    "第 " + i + " 次读仍应返回共享段链");
        }

        // 换一行插件再显式 reload：立即生效，不等任何过期窗口
        plugins.clear();
        bindings.clear();
        plugins.add(Plugin.builder().id(2L).pluginId("logging2")
                .status("ENABLED").build());
        bindings.add(fun.commons.gateway4j.common.model.RoutePluginBinding.builder()
                .id(101L).routeId(null).pluginId(2L).sortOrder(1).build());
        configService.loadAllConfig();
        assertEquals(1, configService.getSharedChain().size());
        assertEquals(2L, configService.getSharedChain().get(0).rowId(),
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
        pluginSource.add(Plugin.builder().id(1L).pluginId("logging")
                .status("ENABLED").build());
        predicateSource.add(predicateRow(1L, 1L, "Host=old.example.com", 0));
        filterSource.add(filterRow(1L, 1L, "AddRequestHeader=X-Old,1", 0));
        patrolled.loadAllConfig();

        // 源侧四类配置各增一行（模拟推送与轮询都失联时的静默漂移）
        routeSource.add(Route.builder().id(2L).routeType("BACKEND").path("/p2").build());
        pluginSource.add(Plugin.builder().id(2L).pluginId("metrics")
                .status("ENABLED").build());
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
