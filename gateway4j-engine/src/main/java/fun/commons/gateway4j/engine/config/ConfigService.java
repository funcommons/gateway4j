package fun.commons.gateway4j.engine.config;

import fun.commons.gateway4j.common.model.Plugin;
import fun.commons.gateway4j.common.model.Route;
import fun.commons.gateway4j.common.model.RouteCondition;
import fun.commons.gateway4j.common.model.RouteFilter;
import fun.commons.gateway4j.common.model.RoutePluginBinding;
import fun.commons.gateway4j.common.model.RoutePredicate;
import fun.commons.gateway4j.engine.config.cache.PluginConfigCache;
import fun.commons.gateway4j.engine.config.cache.RouteConfigCache;
import fun.commons.gateway4j.engine.config.cache.RouteFilterCache;
import fun.commons.gateway4j.engine.config.cache.RoutePredicateCache;
import fun.commons.gateway4j.engine.config.event.ConfigChangeEvent;
import fun.commons.gateway4j.engine.plugin.chain.ChainEntry;
import fun.commons.gateway4j.engine.plugin.chain.EffectiveConfigs;
import fun.commons.gateway4j.engine.plugin.runtime.PluginInstanceRegistry;
import fun.commons.gateway4j.engine.route.dispatcher.RouteDispatcher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.Pattern;

public class ConfigService implements org.springframework.context.EnvironmentAware {

    private static final Logger log = LoggerFactory.getLogger(ConfigService.class);

    private static final String STATUS_PUBLISHED = "PUBLISHED";

    /** P2-2 多环境：数据面环境标识配置项（{@code gateway4j.env}，缺省 default）。 */
    public static final String ENV_PROPERTY = "gateway4j.env";

    private static final Pattern ENV_PATTERN = Pattern.compile(Route.ENVIRONMENT_PATTERN);

    /** 当前数据面环境（volatile：loadAllConfig 与请求线程并发读）。 */
    private volatile String environment = Route.DEFAULT_ENVIRONMENT;

    private final RouteConfigCache routeCache;
    private final PluginConfigCache pluginCache;
    private final RoutePredicateCache routePredicateCache;
    private final RouteFilterCache routeFilterCache;
    private final RouteDispatcher routeDispatcher;
    private final ApplicationEventPublisher eventPublisher;
    private final Supplier<List<Route>> routeLoader;
    private final Supplier<List<RouteCondition>> conditionLoader;
    private final Supplier<List<Plugin>> pluginLoader;
    private final Supplier<List<RoutePluginBinding>> bindingLoader;
    private final Supplier<List<RoutePredicate>> routePredicateLoader;
    private final Supplier<List<RouteFilter>> routeFilterLoader;
    private final PluginInstanceRegistry pluginRegistry;
    private volatile List<RoutePluginBinding> bindings = List.of();

    /**
     * S24 位置模型（ADR-023）：共享段 + 路由段链索引的<b>单字段不可变快照</b>。
     * 装载期整体建好、以一个 volatile 引用原子发布——reload 窗口里请求线程要么读到
     * 完整旧代、要么读到完整新代，不可能再出现「新共享段 + 旧路由段」的拼接代
     * （S24-B2a A2 收口：原先两个独立 volatile 字段各自发布，有拼接窗口）。
     */
    private volatile ChainIndex chainIndex = ChainIndex.EMPTY;
    /** 四层模型反向父节点索引（targetRouteId → sourceRouteId，装载期构建，O(1) 回溯祖先插件）。 */
    private volatile Map<Long, Long> conditionParentByTarget = Map.of();

    /**
     * 链索引快照（共享段 + 逐路由路由段）。两个部分均为不可变拷贝；构造时 null 归空。
     */
    public record ChainIndex(List<ChainEntry> shared, Map<Long, List<ChainEntry>> routes) {
        /** 空快照（未装载 / 装载空库时的初值）。 */
        public static final ChainIndex EMPTY = new ChainIndex(List.of(), Map.of());

        public ChainIndex {
            shared = shared == null ? List.of() : List.copyOf(shared);
            routes = routes == null || routes.isEmpty() ? Map.of() : Map.copyOf(routes);
        }
    }

    /** 一致性巡检开关配置项（{@code gateway4j.config.consistency-patrol.enabled}，默认开）。 */
    public static final String PATROL_ENABLED_PROPERTY = "gateway4j.config.consistency-patrol.enabled";

    /** S20-B5：Spring Environment 存根（仅容器实例会注入；巡检读开关用）。 */
    private volatile org.springframework.core.env.Environment patrolEnvironment;

    public ConfigService(RouteConfigCache routeCache, PluginConfigCache pluginCache,
                         RouteDispatcher routeDispatcher, ApplicationEventPublisher eventPublisher,
                         Supplier<List<Route>> routeLoader, Supplier<List<RouteCondition>> conditionLoader,
                         Supplier<List<Plugin>> pluginLoader) {
        this(routeCache, pluginCache, routeDispatcher, eventPublisher, routeLoader,
                conditionLoader, pluginLoader, () -> List.of(), new PluginInstanceRegistry());
    }

    public ConfigService(RouteConfigCache routeCache, PluginConfigCache pluginCache,
                         RouteDispatcher routeDispatcher, ApplicationEventPublisher eventPublisher,
                         Supplier<List<Route>> routeLoader, Supplier<List<RouteCondition>> conditionLoader,
                         Supplier<List<Plugin>> pluginLoader,
                         Supplier<List<RoutePluginBinding>> bindingLoader,
                         PluginInstanceRegistry pluginRegistry) {
        this(routeCache, pluginCache, new RoutePredicateCache(), routeDispatcher, eventPublisher,
                routeLoader, conditionLoader, pluginLoader, bindingLoader, () -> List.of(), pluginRegistry);
    }

    /**
     * S12-1 形态构造器（无 filter 装配）：S12-7a 起委托全参构造——
     * filter 缓存/装载缺省为空，行为与 S12-1 完全一致（老调用点零改动）。
     */
    public ConfigService(RouteConfigCache routeCache, PluginConfigCache pluginCache,
                         RoutePredicateCache routePredicateCache,
                         RouteDispatcher routeDispatcher, ApplicationEventPublisher eventPublisher,
                         Supplier<List<Route>> routeLoader, Supplier<List<RouteCondition>> conditionLoader,
                         Supplier<List<Plugin>> pluginLoader,
                         Supplier<List<RoutePluginBinding>> bindingLoader,
                         Supplier<List<RoutePredicate>> routePredicateLoader,
                         PluginInstanceRegistry pluginRegistry) {
        this(routeCache, pluginCache, routePredicateCache, new RouteFilterCache(), routeDispatcher,
                eventPublisher, routeLoader, conditionLoader, pluginLoader, bindingLoader,
                routePredicateLoader, () -> List.of(), pluginRegistry);
    }

    /**
     * S12-1 起新增 {@code routePredicateCache} / {@code routePredicateLoader}：
     * 路由级 SCG 原生谓词行（gw_route_predicate）一次性取数后按 route_id 内存分组。
     * S12-7a 起新增 {@code routeFilterCache} / {@code routeFilterLoader}：
     * 路由级 SCG 原生 filter 行（gw_route_filter），同款取数口径。
     */
    public ConfigService(RouteConfigCache routeCache, PluginConfigCache pluginCache,
                         RoutePredicateCache routePredicateCache, RouteFilterCache routeFilterCache,
                         RouteDispatcher routeDispatcher, ApplicationEventPublisher eventPublisher,
                         Supplier<List<Route>> routeLoader, Supplier<List<RouteCondition>> conditionLoader,
                         Supplier<List<Plugin>> pluginLoader,
                         Supplier<List<RoutePluginBinding>> bindingLoader,
                         Supplier<List<RoutePredicate>> routePredicateLoader,
                         Supplier<List<RouteFilter>> routeFilterLoader,
                         PluginInstanceRegistry pluginRegistry) {
        this.routeCache = routeCache;
        this.pluginCache = pluginCache;
        this.routePredicateCache = routePredicateCache == null ? new RoutePredicateCache() : routePredicateCache;
        this.routeFilterCache = routeFilterCache == null ? new RouteFilterCache() : routeFilterCache;
        this.routeDispatcher = routeDispatcher;
        this.eventPublisher = eventPublisher;
        this.routeLoader = routeLoader;
        this.conditionLoader = conditionLoader;
        this.pluginLoader = pluginLoader;
        this.bindingLoader = bindingLoader;
        this.routePredicateLoader = routePredicateLoader;
        this.routeFilterLoader = routeFilterLoader;
        this.pluginRegistry = pluginRegistry;
    }

    public void loadAllConfig() {
        List<Route> routes = routeLoader.get();
        List<RouteCondition> conditions = conditionLoader.get();
        Map<Long, Long> parentByTarget = new HashMap<>();
        if (conditions != null) {
            for (RouteCondition c : conditions) {
                if (c.getTargetRouteId() != null && c.getRouteId() != null) {
                    parentByTarget.putIfAbsent(c.getTargetRouteId(), c.getRouteId());
                }
            }
        }
        this.conditionParentByTarget = Map.copyOf(parentByTarget);
        List<Plugin> plugins = pluginLoader.get();
        List<RoutePluginBinding> bindings = bindingLoader.get();

        // P2-2 多环境：装载查询按当前 environment 过滤（等效 SQL 侧
        // WHERE environment = ?，单 env 部署全部行为 'default'，零行为变化）。
        List<Route> envRoutes = filterByEnvironment(routes);
        routeCache.refreshAll(envRoutes);
        pluginCache.refreshAll(plugins);
        routePredicateCache.refreshAll(loadRoutePredicates());
        routeFilterCache.refreshAll(loadRouteFilters());
        // Push persisted plugin config into runtime plugin instances (fail-open per plugin).
        pluginRegistry.applyPluginConfigs(plugins);

        // The data plane (dispatcher path/condition matching + SCG registration via
        // DynamicRouteLocator's supplier) only ever serves PUBLISHED routes.
        List<Route> publishedRoutes = envRoutes.stream()
                .filter(r -> STATUS_PUBLISHED.equals(r.getStatus()))
                .toList();
        routeDispatcher.updateRoutes(publishedRoutes, conditions);

        this.bindings = bindings == null ? List.of() : bindings;
        // S24 位置模型：装载期建共享段 / 路由段位置索引（定义行 ENABLED、位置顺序与
        // 生效配置都在此定格，请求期只读），两段合成一个不可变快照原子发布。
        this.chainIndex = new ChainIndex(buildChainEntries(this.bindings, null),
                buildRouteChains(this.bindings));

        log.info("Config loaded: environment={}, routes={} (published={}), conditions={}, plugins={}, bindings={}, sharedChain={}, routePredicates={}, routeFilters={}",
                environment, envRoutes.size(), publishedRoutes.size(), conditions.size(), plugins.size(),
                this.bindings.size(), this.chainIndex.shared().size(), routePredicateCache.size(), routeFilterCache.size());
        eventPublisher.publishEvent(new fun.commons.gateway4j.engine.config.event.ConfigLoadedEvent(
                this, plugins, maxConfigVersion(envRoutes, plugins)));
        eventPublisher.publishEvent(new org.springframework.cloud.gateway.event.RefreshRoutesEvent(this));
    }

    /**
     * S12-1：装载路由级 SCG 原生谓词行。
     *
     * <p>fail-safe：gw_route_predicate 表尚未由迁移脚本建出（管理面未升级）时，
     * 取数失败只降级为「无谓词」，绝不拖垮整个配置装载。</p>
     */
    private List<RoutePredicate> loadRoutePredicates() {
        if (routePredicateLoader == null) {
            return List.of();
        }
        try {
            List<RoutePredicate> predicates = routePredicateLoader.get();
            return predicates == null ? List.of() : predicates;
        } catch (Exception e) {
            log.warn("Load route predicates failed (gw_route_predicate unavailable?), "
                    + "continuing without route-level SCG predicates: {}", e.getMessage());
            return List.of();
        }
    }

    /** S12-1：某路由携带的 SCG 原生谓词定义串（按 sort_order 升序）。 */
    public List<String> getRoutePredicateDefinitions(Long routeId) {
        return routePredicateCache.getDefinitions(routeId);
    }

    /**
     * S12-7a：装载路由级 SCG 原生 filter 行。
     *
     * <p>fail-safe：gw_route_filter 表尚未由迁移脚本建出（管理面未升级）时，
     * 取数失败只降级为「无 filter」，绝不拖垮整个配置装载。</p>
     */
    private List<RouteFilter> loadRouteFilters() {
        if (routeFilterLoader == null) {
            return List.of();
        }
        try {
            List<RouteFilter> filters = routeFilterLoader.get();
            return filters == null ? List.of() : filters;
        } catch (Exception e) {
            log.warn("Load route filters failed (gw_route_filter unavailable?), "
                    + "continuing without route-level SCG filters: {}", e.getMessage());
            return List.of();
        }
    }

    /** S12-7a：某路由携带的 SCG 原生 filter 定义串（按 sort_order 升序）。 */
    public List<String> getRouteFilterDefinitions(Long routeId) {
        return routeFilterCache.getDefinitions(routeId);
    }

    /**
     * P2-2 多环境：把装载到的路由行按当前 environment 过滤。
     *
     * <p>environment 为 null/blank 的行（迁移前的存量数据、旧客户端写入）视为
     * {@link Route#DEFAULT_ENVIRONMENT}，保证向后兼容；其他环境的行不进缓存、
     * 不进分发器，本环境的 gateway 完全无感。</p>
     */
    private List<Route> filterByEnvironment(List<Route> routes) {
        if (routes == null) {
            return List.of();
        }
        String env = this.environment;
        return routes.stream()
                .filter(r -> env.equals(environmentOf(r)))
                .toList();
    }

    /** 路由行的有效环境：null/blank 归一为 default（向后兼容；口径在 common，admin/engine 共用）。 */
    public static String environmentOf(Route route) {
        return route == null ? Route.DEFAULT_ENVIRONMENT : Route.environmentOr(route.getEnvironment());
    }

    /**
     * Spring 装配回调：从 {@code gateway4j.env} 读取环境标识（缺省 default）。
     * 仅 Spring 容器创建的实例会触发（@Bean 返回对象同样走 Aware 回调）；
     * 直接 new 的实例保持 default，可用 {@link #setEnvironment(String)} 显式指定。
     */
    @Override
    public void setEnvironment(org.springframework.core.env.Environment springEnvironment) {
        // S20-B5：暂存 Environment 供一致性巡检读开关（@ConfigurationProperties 不适用于
        // 本类的多构造器直接 new 形态）；巡检开关为 null 安全——直接 new 的实例视为开启。
        this.patrolEnvironment = springEnvironment;
        String configured = springEnvironment.getProperty(ENV_PROPERTY, Route.DEFAULT_ENVIRONMENT);
        applyEnvironment(configured);
    }

    /** 显式指定数据面环境（测试 / 非容器装配用）；非法值告警并回退 default（fail-open）。 */
    public void setEnvironment(String environment) {
        applyEnvironment(environment);
    }

    private void applyEnvironment(String configured) {
        if (configured == null || configured.isBlank()) {
            this.environment = Route.DEFAULT_ENVIRONMENT;
            return;
        }
        String trimmed = configured.trim();
        if (!ENV_PATTERN.matcher(trimmed).matches()) {
            log.warn("Invalid {} '{}' (expected {}), falling back to '{}'",
                    ENV_PROPERTY, configured, Route.ENVIRONMENT_PATTERN, Route.DEFAULT_ENVIRONMENT);
            this.environment = Route.DEFAULT_ENVIRONMENT;
            return;
        }
        this.environment = trimmed;
    }

    /** 当前数据面环境标识（恒非 null，已按白名单校验）。 */
    public String getEnvironment() {
        return environment;
    }


    /** Max config_version over the loaded route + plugin rows (P1-3 sync-status "version"). */
    static long maxConfigVersion(List<Route> routes, List<Plugin> plugins) {
        long max = 0;
        if (routes != null) {
            for (Route route : routes) {
                if (route != null && route.getConfigVersion() != null) {
                    max = Math.max(max, route.getConfigVersion());
                }
            }
        }
        if (plugins != null) {
            for (Plugin plugin : plugins) {
                if (plugin != null && plugin.getConfigVersion() != null) {
                    max = Math.max(max, plugin.getConfigVersion());
                }
            }
        }
        return max;
    }

    public Route getRoute(Long id) {
        return routeCache.getRoute(id);
    }

    public Plugin getPlugin(Long id) {
        return pluginCache.getPlugin(id);
    }

    public List<Route> getAllRoutes() {
        return routeCache.getAllRoutes();
    }

    public boolean isDispatchRoute(Long routeId) {
        if (routeId == null) {
            return false;
        }
        Route route = routeCache.getRoute(routeId);
        return route != null && "DISPATCH".equals(route.getRouteType());
    }

    // ==================== S24 位置模型：共享段 / 路由段链索引（ADR-023） ====================

    /**
     * 当前链索引快照（单字段 volatile 读）：一次装载产出的共享段与路由段恒为同一代，
     * 供编排期诊断 / 测试断言「两段同时代」。
     */
    public ChainIndex chainIndex() {
        return chainIndex;
    }

    /**
     * 共享段位置（只读快照）：route_id IS NULL 的绑定、定义行存在且 ENABLED，
     * binding sort_order 升序、同值按 binding id 升序。对所有路由生效。
     */
    public List<ChainEntry> getSharedChain() {
        return chainIndex.shared();
    }

    /** 某路由的路由段位置：route_id = routeId 的绑定，同款过滤与排序；无绑定 → 空链（null → 空）。 */
    public List<ChainEntry> getRouteChain(Long routeId) {
        if (routeId == null) {
            return List.of();
        }
        return chainIndex.routes().getOrDefault(routeId, List.of());
    }

    /**
     * 有效链（契约 §16.7 目标模型 3）：<b>共享段去掉被本路由覆盖的位置 → 路由段 → 转发</b>。
     * 覆盖规则：一条链里一个定义只出一个生效位置——路由段有该定义（按定义行 id）的位置
     * 就用它（配置与位置都以路由段为准），没有才用共享段的（否则 logging / metrics 双跑，
     * 正是 S14-B4 修的病，在位置模型下的等价物）。{@code routeId = null} → 只有共享段。
     */
    public List<ChainEntry> composeChain(Long routeId) {
        return composeChainForPath(routeId == null ? List.of() : List.of(routeId));
    }

    /**
     * 四层模型多级链路插件装配（网关共享段 → 祖先域名 → 路径节点 → 服务节点）：
     * 按传入的 {@code routeChain}（外→内）并沿 parentRouteId / gw_route_condition 自动补齐祖先节点，
     * 逐层合并插件绑定，内层同插件定义（rowId）覆盖外层位置与生效配置。
     */
    public List<ChainEntry> composeChainForPath(List<Long> routeChain) {
        ChainIndex snapshot = chainIndex;
        List<ChainEntry> shared = snapshot.shared();
        if (routeChain == null || routeChain.isEmpty()) {
            return shared;
        }
        // 沿首节点向上回溯祖先（parentRouteId 优先，其次 condition 反向边），保证从子路径入口进入时
        // 也能继承父域名节点上绑定的插件（如 * 上的 dingtalk / watermark）。
        List<Long> fullPath = new ArrayList<>();
        Set<Long> visited = new LinkedHashSet<>();
        Long head = routeChain.get(0);
        if (head != null) {
            List<Long> ancestors = new ArrayList<>();
            Long cur = findParentRouteId(head);
            while (cur != null && visited.add(cur)) {
                ancestors.add(cur);
                cur = findParentRouteId(cur);
            }
            for (int i = ancestors.size() - 1; i >= 0; i--) {
                fullPath.add(ancestors.get(i));
            }
        }
        for (Long id : routeChain) {
            if (id != null && visited.add(id)) {
                fullPath.add(id);
            }
        }

        List<List<ChainEntry>> layers = new ArrayList<>(fullPath.size() + 1);
        layers.add(shared);
        boolean hasRoutePlugin = false;
        for (Long id : fullPath) {
            List<ChainEntry> seg = snapshot.routes().getOrDefault(id, List.of());
            if (!seg.isEmpty()) {
                layers.add(seg);
                hasRoutePlugin = true;
            }
        }
        if (!hasRoutePlugin) {
            return shared;
        }

        // 从内向外记录已被内层覆盖的插件 rowId，外层只保留未被覆盖的项
        List<List<ChainEntry>> filteredReversed = new ArrayList<>(layers.size());
        Set<Long> coveredRowIds = new LinkedHashSet<>();
        for (int i = layers.size() - 1; i >= 0; i--) {
            List<ChainEntry> layer = layers.get(i);
            List<ChainEntry> kept = new ArrayList<>(layer.size());
            for (ChainEntry entry : layer) {
                if (coveredRowIds.add(entry.rowId())) {
                    kept.add(entry);
                }
            }
            filteredReversed.add(kept);
        }
        List<ChainEntry> composed = new ArrayList<>();
        for (int i = filteredReversed.size() - 1; i >= 0; i--) {
            composed.addAll(filteredReversed.get(i));
        }
        return List.copyOf(composed);
    }

    /** 查找路由的父节点 ID：优先 parent_route_id，缺省再查 condition 指向该节点的源路由（O(1)）。 */
    private Long findParentRouteId(Long routeId) {
        Route r = routeCache.getRoute(routeId);
        if (r != null && r.getParentRouteId() != null) {
            return r.getParentRouteId();
        }
        return conditionParentByTarget.get(routeId);
    }

    /**
     * 从绑定行建一段链位置：定义行存在且 ENABLED 才进链（DISABLED 定义的所有位置都不
     * 执行）；binding sort_order 升序、同值按 binding id 升序兜底（确定性链序）；
     * 生效配置 = 定义配置 ‖ binding_config（{@link EffectiveConfigs#merge} 浅合并）。
     *
     * @param routeId 目标路由 id；{@code null} = 共享段（只取 route_id IS NULL 的绑定）
     */
    private List<ChainEntry> buildChainEntries(List<RoutePluginBinding> bindingRows, Long routeId) {
        List<RoutePluginBinding> positions = new ArrayList<>();
        for (RoutePluginBinding b : bindingRows) {
            if (routeId == null ? b.getRouteId() == null : routeId.equals(b.getRouteId())) {
                positions.add(b);
            }
        }
        positions.sort(Comparator
                .comparing((RoutePluginBinding b) -> b.getSortOrder() != null ? b.getSortOrder() : 0)
                .thenComparing(b -> b.getId() != null ? b.getId() : Long.MAX_VALUE));
        List<ChainEntry> entries = new ArrayList<>(positions.size());
        for (RoutePluginBinding b : positions) {
            Plugin row = pluginCache.getPlugin(b.getPluginId());
            if (row == null || !"ENABLED".equals(row.getStatus())) {
                continue;
            }
            long bindingId = b.getId() != null ? b.getId() : 0L;
            int order = b.getSortOrder() != null ? b.getSortOrder() : 0;
            entries.add(ChainEntry.of(row, bindingId, order,
                    EffectiveConfigs.merge(row.getConfig(), b.getBindingConfig())));
        }
        return List.copyOf(entries);
    }

    /** 按 route_id 分组建路由段索引（route_id 为 null 的绑定不属于任何路由段）。 */
    private Map<Long, List<ChainEntry>> buildRouteChains(List<RoutePluginBinding> bindingRows) {
        Map<Long, List<RoutePluginBinding>> grouped = new HashMap<>();
        for (RoutePluginBinding b : bindingRows) {
            if (b.getRouteId() != null) {
                grouped.computeIfAbsent(b.getRouteId(), k -> new ArrayList<>()).add(b);
            }
        }
        Map<Long, List<ChainEntry>> chains = new HashMap<>(grouped.size());
        for (Map.Entry<Long, List<RoutePluginBinding>> e : grouped.entrySet()) {
            chains.put(e.getKey(), buildChainEntries(e.getValue(), e.getKey()));
        }
        return Map.copyOf(chains);
    }

    @EventListener
    public void onConfigChange(ConfigChangeEvent event) {
        switch (event.getConfigType()) {
            case "ROUTE" -> handleRouteChange(event);
            case "PLUGIN" -> handlePluginChange(event);
            case "GLOBAL_PLUGIN" -> handleGlobalPluginChange();
            // 未知类型（新增 config_type 未接线）忽略，避免误触发全量重载
            default -> { }
        }
    }

    private void handleRouteChange(ConfigChangeEvent event) {
        routeCache.invalidateRoute(event.getConfigId());
        loadAllConfig();
    }

    private void handlePluginChange(ConfigChangeEvent event) {
        pluginCache.invalidatePlugin(event.getConfigId());
        loadAllConfig();
    }

    private void handleGlobalPluginChange() {
        loadAllConfig();
    }

    // ==================== S20-B5 / ADR-021：一致性巡检（默认开，可关） ====================

    /**
     * 一致性巡检：四个配置缓存（路由 / 插件 / 路由级谓词 / 路由级 filter）的条目数
     * 与来源查询计数比对，漂移 → {@code log.warn} + 全量 {@link #loadAllConfig()}
     * 自愈。生产态由 {@code @Scheduled} 每 5 分钟触发一次（gateway-boot / admin-boot
     * 均已 {@code @EnableScheduling}；{@code gateway4j.config.consistency-patrol.*}
     * 可调间隔或关闭）。这是继 Redis 推送、60s 指纹轮询之后的最后一条一致性防线：
     * 缓存无 TTL 后（S20-B5），任何静默失同步（推送丢失、轮询缺口、手动误清缓存）
     * 在此被拉回。fail-open：来源读失败只告警不 reload，避免把 DB 抖动放大成配置清空。
     */
    @Scheduled(fixedDelayString = "${gateway4j.config.consistency-patrol.interval-ms:300000}",
            initialDelayString = "${gateway4j.config.consistency-patrol.interval-ms:300000}")
    public void patrolConsistency() {
        if (patrolEnvironment != null && !patrolEnvironment.getProperty(
                PATROL_ENABLED_PROPERTY, Boolean.class, Boolean.TRUE)) {
            return;
        }
        int expectedRoutes;
        int expectedPlugins;
        int expectedPredicates;
        int expectedFilters;
        try {
            expectedRoutes = filterByEnvironment(routeLoader.get()).size();
            expectedPlugins = pluginLoader.get().size();
            expectedPredicates = loadRoutePredicates().size();
            expectedFilters = loadRouteFilters().size();
        } catch (Exception e) {
            log.warn("Config consistency patrol skipped (config source read failed): {}", e.getMessage());
            return;
        }
        List<String> drift = new ArrayList<>(4);
        int cachedRoutes = routeCache.getAllRoutes().size();
        if (cachedRoutes != expectedRoutes) {
            drift.add("routes(cache=" + cachedRoutes + ",source=" + expectedRoutes + ")");
        }
        int cachedPlugins = pluginCache.getAllPlugins().size();
        if (cachedPlugins != expectedPlugins) {
            drift.add("plugins(cache=" + cachedPlugins + ",source=" + expectedPlugins + ")");
        }
        int cachedPredicates = routePredicateCache.size();
        if (cachedPredicates != expectedPredicates) {
            drift.add("routePredicates(cache=" + cachedPredicates + ",source=" + expectedPredicates + ")");
        }
        int cachedFilters = routeFilterCache.size();
        if (cachedFilters != expectedFilters) {
            drift.add("routeFilters(cache=" + cachedFilters + ",source=" + expectedFilters + ")");
        }
        if (drift.isEmpty()) {
            return;
        }
        log.warn("Config cache drift detected ({}), forcing full reload", String.join("; ", drift));
        loadAllConfig();
    }
}
