package fun.commons.gateway4j.gateway.config;

import fun.commons.gateway4j.common.mapper.PluginMapper;
import fun.commons.gateway4j.common.mapper.RouteConditionMapper;
import fun.commons.gateway4j.common.mapper.RouteFilterMapper;
import fun.commons.gateway4j.common.mapper.RouteMapper;
import fun.commons.gateway4j.common.mapper.RoutePluginBindingMapper;
import fun.commons.gateway4j.common.mapper.RoutePredicateMapper;
import fun.commons.gateway4j.common.model.Plugin;
import fun.commons.gateway4j.common.model.Route;
import fun.commons.gateway4j.common.model.RouteCondition;
import fun.commons.gateway4j.common.model.RouteFilter;
import fun.commons.gateway4j.common.model.RoutePluginBinding;
import fun.commons.gateway4j.common.model.RoutePredicate;
import fun.commons.gateway4j.engine.config.ConfigService;
import fun.commons.gateway4j.engine.config.sync.ConfigPushHandler;
import fun.commons.gateway4j.engine.config.sync.ConfigSyncService;
import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * S23-B1：引擎配置内容指纹单测。
 *
 * <p>指纹必须覆盖引擎 {@code loadAllConfig()} 装载的全部六类表
 * （routes / conditions / plugins / bindings / routePredicates / routeFilters）——
 * 此前只折叠 gw_route / gw_plugin，绑定/条件/SCG 行变更不改指纹，推送被
 * {@code ConfigPushHandler#checkVersion()} 丢弃，绑定变更在网关侧从不生效（F1）。</p>
 *
 * <p>同时约束：行序无关（{@code selectList(null)} 无 ORDER BY，UPDATE 后物理行序会变）、
 * 软删行不参与、空表输出稳定常量。</p>
 */
class ConfigFingerprintTest {

    private static final OffsetDateTime T0 =
            OffsetDateTime.parse("2026-12-07T10:00:00+08:00");

    private static List<Route> routes() {
        return new ArrayList<>(List.of(Route.builder()
                .id(1L).configVersion(3L).status("PUBLISHED").updatedAt(T0).build()));
    }

    private static List<RouteCondition> conditions() {
        return new ArrayList<>(List.of(RouteCondition.builder()
                .id(11L).routeId(1L).targetRouteId(2L).conditionType("HEADER")
                .operator("EQUALS").conditionKey("X-Version").conditionValue("v1")
                .priority(1).createdAt(T0).build()));
    }

    private static List<Plugin> plugins() {
        return new ArrayList<>(List.of(Plugin.builder()
                .id(5L).configVersion(1L).status("ENABLED").updatedAt(T0).build()));
    }

    private static List<RoutePluginBinding> bindings() {
        return new ArrayList<>(List.of(RoutePluginBinding.builder()
                .id(21L).routeId(1L).pluginId(5L).sortOrder(0)
                .bindingConfig("{\"mode\":\"add\"}").updatedAt(T0)
                .isDeleted(0).build()));
    }

    private static List<RoutePredicate> predicates() {
        return new ArrayList<>(List.of(RoutePredicate.builder()
                .id(31L).routeId(1L).definition("Host=**.example.com").sortOrder(0)
                .updatedAt(T0).isDeleted(0).build()));
    }

    private static List<RouteFilter> filters() {
        return new ArrayList<>(List.of(RouteFilter.builder()
                .id(41L).routeId(1L).definition("StripPrefix=1").sortOrder(0)
                .updatedAt(T0).isDeleted(0).build()));
    }

    private static long baseline() {
        return ConfigFingerprint.compute(routes(), conditions(), plugins(),
                bindings(), predicates(), filters());
    }

    /** 只改一条绑定的 sort_order → 指纹变（拖拽排序必须被网关感知）。 */
    @Test
    void bindingSortOrderChangeAltersFingerprint() {
        List<RoutePluginBinding> reordered = bindings();
        reordered.get(0).setSortOrder(7);
        assertNotEquals(baseline(), ConfigFingerprint.compute(routes(), conditions(),
                plugins(), reordered, predicates(), filters()));
    }

    /**
     * S24 位置模型：共享段位置（route_id 为 NULL 的绑定）同样参与指纹——
     * bindingRowHash 对 null route_id 安全（nvl 0），共享段增删 / 改配置必须被网关感知。
     */
    @Test
    void sharedChainBindingWithNullRouteIdAltersFingerprint() {
        List<RoutePluginBinding> withShared = bindings();
        withShared.add(RoutePluginBinding.builder().id(23L).routeId(null).pluginId(7L)
                .sortOrder(0).bindingConfig("{}").isDeleted(0).build());
        long withAdd = ConfigFingerprint.compute(routes(), conditions(), plugins(),
                withShared, predicates(), filters());
        assertNotEquals(baseline(), withAdd, "共享段位置（route_id NULL）必须参与指纹");

        // null route_id 与同 id 行删除（回到基线）指纹一致：行内容驱动，无 NPE
        List<RoutePluginBinding> removed = new ArrayList<>(withShared);
        removed.remove(removed.size() - 1);
        assertEquals(baseline(), ConfigFingerprint.compute(routes(), conditions(), plugins(),
                removed, predicates(), filters()));
    }

    /** 新增 / 删除一条绑定 → 指纹变。 */
    @Test
    void bindingAddOrRemoveAltersFingerprint() {
        List<RoutePluginBinding> added = bindings();
        added.add(RoutePluginBinding.builder().id(22L).routeId(1L).pluginId(6L)
                .sortOrder(1).bindingConfig("{}").isDeleted(0).build());
        long withAdd = ConfigFingerprint.compute(routes(), conditions(), plugins(),
                added, predicates(), filters());
        assertNotEquals(baseline(), withAdd);

        List<RoutePluginBinding> removed = new ArrayList<>();
        long withRemove = ConfigFingerprint.compute(routes(), conditions(), plugins(),
                removed, predicates(), filters());
        assertNotEquals(baseline(), withRemove);
        assertNotEquals(withAdd, withRemove);
    }

    /** 只改一条绑定的 binding_config → 指纹变。 */
    @Test
    void bindingConfigChangeAltersFingerprint() {
        List<RoutePluginBinding> reconfigured = bindings();
        reconfigured.get(0).setBindingConfig("{\"mode\":\"remove\"}");
        assertNotEquals(baseline(), ConfigFingerprint.compute(routes(), conditions(),
                plugins(), reconfigured, predicates(), filters()));
    }

    // ------------------------------------------------------------------
    // 实播 P1 回归钉（dbg-sort.py）：「两行互换某个字段值」必须改指纹。
    // 行哈希若是字段的线性函数、行间用可交换求和合并，则换位前后总和相等——
    // 拖拽排序（两行 swap sort_order）指纹纹丝不动，推送被 ConfigPushHandler
    // 以「指纹未变」丢弃，网关永不 reload。修复 = 行哈希并入求和前先做 fmix64
    // 非线性扩散；本组用例在无扩散的线性实现下必须全红。
    // ------------------------------------------------------------------

    /** ① 两条绑定互换 sort_order（拖拽排序的等价变换）→ 指纹必须变。 */
    @Test
    void bindingSortOrderSwapBetweenRowsAltersFingerprint() {
        List<RoutePluginBinding> pair = bindingPair();
        long before = ConfigFingerprint.compute(routes(), conditions(), plugins(),
                pair, predicates(), filters());

        swapSortOrder(pair);

        assertNotEquals(before, ConfigFingerprint.compute(routes(), conditions(),
                        plugins(), pair, predicates(), filters()),
                "两行互换 sort_order 必须改指纹（线性折叠 + 求和探测不到换位）");
    }

    /** ② 两条绑定互换 plugin_id → 指纹必须变（同款换位缺陷，不止 sort_order）。 */
    @Test
    void bindingPluginIdSwapBetweenRowsAltersFingerprint() {
        List<RoutePluginBinding> pair = bindingPair();
        long before = ConfigFingerprint.compute(routes(), conditions(), plugins(),
                pair, predicates(), filters());

        Long first = pair.get(0).getPluginId();
        pair.get(0).setPluginId(pair.get(1).getPluginId());
        pair.get(1).setPluginId(first);

        assertNotEquals(before, ConfigFingerprint.compute(routes(), conditions(),
                        plugins(), pair, predicates(), filters()),
                "两行互换 plugin_id 必须改指纹");
    }

    /** ③ 两条 SCG 谓词互换 definition → 指纹必须变。 */
    @Test
    void predicateDefinitionSwapBetweenRowsAltersFingerprint() {
        List<RoutePredicate> pair = new ArrayList<>(List.of(
                RoutePredicate.builder().id(31L).routeId(1L)
                        .definition("Host=**.example.com").sortOrder(0).isDeleted(0).build(),
                RoutePredicate.builder().id(32L).routeId(1L)
                        .definition("Path=/a/**").sortOrder(1).isDeleted(0).build()));
        long before = ConfigFingerprint.compute(routes(), conditions(), plugins(),
                bindings(), pair, filters());

        String first = pair.get(0).getDefinition();
        pair.get(0).setDefinition(pair.get(1).getDefinition());
        pair.get(1).setDefinition(first);

        assertNotEquals(before, ConfigFingerprint.compute(routes(), conditions(),
                        plugins(), bindings(), pair, filters()),
                "两行互换 definition 必须改指纹");
    }

    /** 两条绑定（sort_order 0 / 1，其余各不相同）的测试对。 */
    private static List<RoutePluginBinding> bindingPair() {
        return new ArrayList<>(List.of(
                RoutePluginBinding.builder().id(21L).routeId(1L).pluginId(5L)
                        .sortOrder(0).bindingConfig("{}").isDeleted(0).build(),
                RoutePluginBinding.builder().id(22L).routeId(1L).pluginId(6L)
                        .sortOrder(1).bindingConfig("{}").isDeleted(0).build()));
    }

    private static void swapSortOrder(List<RoutePluginBinding> bindings) {
        Integer first = bindings.get(0).getSortOrder();
        bindings.get(0).setSortOrder(bindings.get(1).getSortOrder());
        bindings.get(1).setSortOrder(first);
    }

    /** 只改一条分发条件 / SCG 谓词 / SCG filter 行 → 指纹变。 */
    @Test
    void conditionPredicateFilterChangeAltersFingerprint() {
        List<RouteCondition> changedCondition = conditions();
        changedCondition.get(0).setConditionValue("v2");
        assertNotEquals(baseline(), ConfigFingerprint.compute(routes(), changedCondition,
                plugins(), bindings(), predicates(), filters()), "分发条件行内容变更必须改指纹");

        List<RoutePredicate> changedPredicate = predicates();
        changedPredicate.get(0).setDefinition("Host=**.other.com");
        assertNotEquals(baseline(), ConfigFingerprint.compute(routes(), conditions(),
                plugins(), bindings(), changedPredicate, filters()), "SCG 谓词行变更必须改指纹");

        List<RouteFilter> changedFilter = filters();
        changedFilter.get(0).setDefinition("StripPrefix=2");
        assertNotEquals(baseline(), ConfigFingerprint.compute(routes(), conditions(),
                plugins(), bindings(), predicates(), changedFilter), "SCG filter 行变更必须改指纹");
    }

    /** 行顺序打乱 → 指纹不变（selectList(null) 无 ORDER BY，物理行序不稳定）。 */
    @Test
    void rowOrderDoesNotAffectFingerprint() {
        long base = baseline();
        assertEquals(base, ConfigFingerprint.compute(reversed(routes()), reversed(conditions()),
                reversed(plugins()), reversed(bindings()), reversed(predicates()), reversed(filters())));
    }

    /** 多行 + 乱序同样指纹不变。 */
    @Test
    void multiRowShuffleDoesNotAffectFingerprint() {
        List<RoutePluginBinding> many = bindings();
        many.add(RoutePluginBinding.builder().id(22L).routeId(1L).pluginId(6L)
                .sortOrder(1).bindingConfig("{}").isDeleted(0).build());
        many.add(RoutePluginBinding.builder().id(23L).routeId(1L).pluginId(7L)
                .sortOrder(2).bindingConfig("{\"a\":1}").isDeleted(0).build());
        long stable = ConfigFingerprint.compute(routes(), conditions(), plugins(),
                many, predicates(), filters());
        assertEquals(stable, ConfigFingerprint.compute(routes(), conditions(), plugins(),
                new ArrayList<>(Arrays.asList(many.get(2), many.get(0), many.get(1))),
                predicates(), filters()));
    }

    /** 软删行不参与：加入 is_deleted=1 的任何一行都不改变指纹（防软删后被物理清理造成假变化）。 */
    @Test
    void softDeletedRowsAreIgnored() {
        long base = baseline();

        List<RoutePluginBinding> withDeletedBinding = bindings();
        withDeletedBinding.add(RoutePluginBinding.builder().id(99L).routeId(1L).pluginId(9L)
                .sortOrder(9).bindingConfig("{\"x\":1}").isDeleted(1).build());
        assertEquals(base, ConfigFingerprint.compute(routes(), conditions(), plugins(),
                withDeletedBinding, predicates(), filters()), "软删绑定行不得参与指纹");

        List<RoutePredicate> withDeletedPredicate = predicates();
        withDeletedPredicate.add(RoutePredicate.builder().id(98L).routeId(1L)
                .definition("Method=POST").isDeleted(1).build());
        assertEquals(base, ConfigFingerprint.compute(routes(), conditions(), plugins(),
                bindings(), withDeletedPredicate, filters()), "软删谓词行不得参与指纹");

        List<RouteFilter> withDeletedFilter = filters();
        withDeletedFilter.add(RouteFilter.builder().id(97L).routeId(1L)
                .definition("SetStatus=301").isDeleted(1).build());
        assertEquals(base, ConfigFingerprint.compute(routes(), conditions(), plugins(),
                bindings(), predicates(), withDeletedFilter), "软删 filter 行不得参与指纹");

        List<Route> withDeletedRoute = routes();
        withDeletedRoute.add(Route.builder().id(96L).status("DRAFT").isDeleted(1).build());
        assertEquals(base, ConfigFingerprint.compute(withDeletedRoute, conditions(), plugins(),
                bindings(), predicates(), filters()), "软删路由行不得参与指纹");

        List<Plugin> withDeletedPlugin = plugins();
        withDeletedPlugin.add(Plugin.builder().id(95L).status("DISABLED").isDeleted(1).build());
        assertEquals(base, ConfigFingerprint.compute(routes(), conditions(), withDeletedPlugin,
                bindings(), predicates(), filters()), "软删插件行不得参与指纹");
    }

    /** 空表 → 稳定常量（多次计算一致）。 */
    @Test
    void emptyTablesYieldStableConstant() {
        long first = ConfigFingerprint.compute(new ArrayList<>(), new ArrayList<>(),
                new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
        long second = ConfigFingerprint.compute(new ArrayList<>(), new ArrayList<>(),
                new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
        assertEquals(first, second);
        assertEquals(first, ConfigFingerprint.compute(List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of()), "null 安全：任何一表为 null 同样按空表计");
    }

    /** null 列表按空表处理（Bean 装配期最早期调用不 NPE）。 */
    @Test
    void nullListsTreatedAsEmpty() {
        assertEquals(ConfigFingerprint.compute(List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of()),
                ConfigFingerprint.compute(null, null, null, null, null, null));
    }

    private static <T> List<T> reversed(List<T> rows) {
        List<T> copy = new ArrayList<>(rows);
        Collections.reverse(copy);
        return copy;
    }

    // ------------------------------------------------------------------
    // F1 修复端到端钉（网关侧生产装配同款）：supplier 不是凭空捏的，而是
    // ServerAutoConfiguration#configSyncService 六 mapper bean 方法直调。
    // 缺陷回放：admin 只改一条绑定的 sort_order 并推送，若指纹不含绑定，
    // ConfigPushHandler#checkVersion 返回 false → 推送被当「指纹未变」丢弃 →
    // 拖拽排序在网关侧从不生效。
    // ------------------------------------------------------------------

    /** 六 mapper 逐个 mock：指定表给真实行，其余给空表。 */
    private static void stubEmpty(RouteMapper routeMapper, RouteConditionMapper conditionMapper,
                                  PluginMapper pluginMapper, RoutePredicateMapper predicateMapper,
                                  RouteFilterMapper filterMapper) {
        when(routeMapper.selectList(null)).thenReturn(List.of());
        when(conditionMapper.selectList(null)).thenReturn(List.of());
        when(pluginMapper.selectList(null)).thenReturn(List.of());
        when(predicateMapper.selectList(null)).thenReturn(List.of());
        when(filterMapper.selectList(null)).thenReturn(List.of());
    }

    /** 只改一条绑定的 sort_order → ConfigSyncService#checkVersion 返回 true（F1）。 */
    @Test
    void bindingSortOrderChangeMakesCheckVersionReturnTrue() {
        RouteMapper routeMapper = mock(RouteMapper.class);
        RouteConditionMapper conditionMapper = mock(RouteConditionMapper.class);
        PluginMapper pluginMapper = mock(PluginMapper.class);
        RoutePredicateMapper predicateMapper = mock(RoutePredicateMapper.class);
        RouteFilterMapper filterMapper = mock(RouteFilterMapper.class);
        RoutePluginBindingMapper bindingMapper = mock(RoutePluginBindingMapper.class);
        stubEmpty(routeMapper, conditionMapper, pluginMapper, predicateMapper, filterMapper);
        List<RoutePluginBinding> bindings = bindings();
        when(bindingMapper.selectList(null)).thenReturn(bindings);

        ConfigSyncService syncService = new ServerAutoConfiguration().configSyncService(
                routeMapper, conditionMapper, pluginMapper, bindingMapper, predicateMapper, filterMapper);

        assertTrue(syncService.checkVersion(), "首查：基线即「变化」");
        assertFalse(syncService.checkVersion(), "已同步：无变化");

        bindings.get(0).setSortOrder(7);
        assertTrue(syncService.checkVersion(), "只改绑定 sort_order 也必须判为配置变化（F1）");
    }

    /**
     * 只改一条绑定的 sort_order 的推送不得被 debounce 丢掉：基线装载后重复推送
     * 走「ignored (fingerprint unchanged)」分支（reload 不增长），绑定 sort_order
     * 变更后同一条推送链路必须触发 {@code ConfigService#loadAllConfig()}。
     */
    @Test
    void bindingOnlyChangeIsNotDebouncedAwayByConfigPushHandler() {
        RouteMapper routeMapper = mock(RouteMapper.class);
        RouteConditionMapper conditionMapper = mock(RouteConditionMapper.class);
        PluginMapper pluginMapper = mock(PluginMapper.class);
        RoutePredicateMapper predicateMapper = mock(RoutePredicateMapper.class);
        RouteFilterMapper filterMapper = mock(RouteFilterMapper.class);
        RoutePluginBindingMapper bindingMapper = mock(RoutePluginBindingMapper.class);
        stubEmpty(routeMapper, conditionMapper, pluginMapper, predicateMapper, filterMapper);
        List<RoutePluginBinding> bindings = bindings();
        when(bindingMapper.selectList(null)).thenReturn(bindings);

        ConfigSyncService syncService = new ServerAutoConfiguration().configSyncService(
                routeMapper, conditionMapper, pluginMapper, bindingMapper, predicateMapper, filterMapper);
        AtomicInteger reloads = new AtomicInteger();
        ConfigService configService = new ConfigService(null, null, null, null,
                null, null, null, null, null) {
            @Override
            public void loadAllConfig() {
                reloads.incrementAndGet();
            }
        };
        ConfigPushHandler handler = new ConfigPushHandler(configService, syncService);

        handler.onMessage("gateway4j:config:changed", "{\"version\":1,\"changedType\":\"route\",\"at\":1}");
        handler.onMessage("gateway4j:config:changed", "{\"version\":1,\"changedType\":\"route\",\"at\":2}");
        assertEquals(1, reloads.get(), "重复推送仍被指纹守卫忽略（debounce 语义不变）");

        bindings.get(0).setSortOrder(7);
        handler.onMessage("gateway4j:config:changed", "{\"version\":1,\"changedType\":\"route\",\"at\":3}");
        assertEquals(2, reloads.get(), "绑定 sort_order 推送必须触发 loadAllConfig，不得走 ignored 分支（F1）");
    }

    /**
     * dbg-sort.py 实播 P1 的单测复刻：两条绑定 sort_order (0,1) ↔ (1,0) 来回换。
     * 换序后 {@code checkVersion()} 必须 true、换回再推送必须触发 loadAllConfig
     * ——线性折叠 + 可交换求和下换序指纹不变，推送被丢弃，网关一次都不 reload。
     */
    @Test
    void bindingSortSwapIsNotDebouncedAwayByConfigPushHandler() {
        RouteMapper routeMapper = mock(RouteMapper.class);
        RouteConditionMapper conditionMapper = mock(RouteConditionMapper.class);
        PluginMapper pluginMapper = mock(PluginMapper.class);
        RoutePredicateMapper predicateMapper = mock(RoutePredicateMapper.class);
        RouteFilterMapper filterMapper = mock(RouteFilterMapper.class);
        RoutePluginBindingMapper bindingMapper = mock(RoutePluginBindingMapper.class);
        stubEmpty(routeMapper, conditionMapper, pluginMapper, predicateMapper, filterMapper);
        List<RoutePluginBinding> bindings = bindingPair();
        when(bindingMapper.selectList(null)).thenReturn(bindings);

        ConfigSyncService syncService = new ServerAutoConfiguration().configSyncService(
                routeMapper, conditionMapper, pluginMapper, bindingMapper, predicateMapper, filterMapper);

        assertTrue(syncService.checkVersion(), "首查：基线即「变化」");
        assertFalse(syncService.checkVersion(), "已同步：无变化");

        // 换序 (0,1) → (1,0)：checkVersion 必须判为配置变化
        swapSortOrder(bindings);
        assertTrue(syncService.checkVersion(), "两行互换 sort_order 必须判为配置变化（实播 P1）");

        // 换回 (0,1)：本地当前是「换序后」状态 → 推送必须触发 loadAllConfig
        // （reloads 只数经 handler 的装载：基线走的是上面的 checkVersion 直调）
        swapSortOrder(bindings);
        AtomicInteger reloads = new AtomicInteger();
        ConfigService configService = new ConfigService(null, null, null, null,
                null, null, null, null, null) {
            @Override
            public void loadAllConfig() {
                reloads.incrementAndGet();
            }
        };
        new ConfigPushHandler(configService, syncService)
                .onMessage("gateway4j:config:changed", "{\"version\":1,\"changedType\":\"route\",\"at\":1}");
        assertEquals(1, reloads.get(), "换回序的推送必须触发 loadAllConfig，不得被指纹守卫丢弃");
    }
}
