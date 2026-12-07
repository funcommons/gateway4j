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
import fun.commons.gateway4j.engine.plugin.runtime.PluginInstanceRegistry;
import fun.commons.gateway4j.engine.route.dispatcher.RouteDispatcher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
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

        log.info("Config loaded: environment={}, routes={} (published={}), conditions={}, plugins={}, bindings={}, routePredicates={}, routeFilters={}",
                environment, envRoutes.size(), publishedRoutes.size(), conditions.size(), plugins.size(),
                this.bindings.size(), routePredicateCache.size(), routeFilterCache.size());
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

    /**
     * 全局插件行（S23-B2 去相位）：GLOBAL + ENABLED 全量，sort_order 升序、同序按行
     * id 升序兜底。{@code plugin_phase} 不再参与过滤/排序。
     */
    public List<Plugin> getGlobalPlugins() {
        return pluginCache.getGlobalPlugins();
    }

    /**
     * Enabled plugin rows bound to the given route, ordered by binding sort_order
     * （同序按 binding id 升序兜底，S23-B2 单链化链序确定性）。
     *
     * <p>S14-B4 绑定到 GLOBAL 行双跑修复：单行模型下一个插件要么 GLOBAL（全局位
     * 已执行，见 {@link #getGlobalPlugins()}）要么 ROUTE；历史上绑定到路由的
     * GLOBAL 行在此排除，避免同一插件对命中路由执行两次。既有 ENABLED 过滤不变。</p>
     */
    public List<Plugin> getRouteBoundPluginRows(Long routeId) {
        if (routeId == null) {
            return List.of();
        }
        return bindings.stream()
                .filter(b -> routeId.equals(b.getRouteId()))
                .sorted(Comparator
                        .comparing((RoutePluginBinding b) -> b.getSortOrder() != null ? b.getSortOrder() : 0)
                        .thenComparing(b -> b.getId() != null ? b.getId() : Long.MAX_VALUE))
                .map(b -> pluginCache.getPlugin(b.getPluginId()))
                .filter(p -> p != null && "ENABLED".equals(p.getStatus())
                        && !"GLOBAL".equals(p.getScope()))
                .toList();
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
