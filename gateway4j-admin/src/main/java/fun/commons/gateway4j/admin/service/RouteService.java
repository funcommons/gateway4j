package fun.commons.gateway4j.admin.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import fun.commons.framework4j.api.ApiCode;
import fun.commons.framework4j.web.ApiException;
import fun.commons.gateway4j.common.mapper.RouteConditionMapper;
import fun.commons.gateway4j.common.mapper.RouteMapper;
import fun.commons.gateway4j.common.mapper.RoutePluginBindingMapper;
import fun.commons.gateway4j.common.exception.BusinessException;
import fun.commons.gateway4j.common.constant.ErrorCode;
import fun.commons.gateway4j.common.model.Route;
import fun.commons.gateway4j.common.model.RouteCondition;
import fun.commons.gateway4j.common.model.RoutePluginBinding;
import fun.commons.gateway4j.common.model.Plugin;
import fun.commons.gateway4j.engine.config.event.ConfigChangeEvent;
import fun.commons.gateway4j.engine.route.validator.RouteValidator;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class RouteService extends ServiceImpl<RouteMapper, Route> {

    private final RouteConditionMapper conditionMapper;
    private final RoutePluginBindingMapper bindingMapper;
    private final RouteValidator routeValidator;
    private final PluginService pluginService;
    private final ApplicationEventPublisher eventPublisher;
    private final RouteScgService routeScgService;
    private final UpstreamPolicyGuard upstreamPolicy;
    private final BuiltinPluginTypeRegistry builtinPluginTypeRegistry;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private RouteVersionService routeVersionService;

    public RouteService(RouteConditionMapper conditionMapper,
                        RoutePluginBindingMapper bindingMapper,
                        RouteValidator routeValidator,
                        @Lazy PluginService pluginService,
                        ApplicationEventPublisher eventPublisher,
                        RouteScgService routeScgService) {
        this(conditionMapper, bindingMapper, routeValidator, pluginService, eventPublisher,
                routeScgService, null);
    }

    public RouteService(RouteConditionMapper conditionMapper,
                        RoutePluginBindingMapper bindingMapper,
                        RouteValidator routeValidator,
                        @Lazy PluginService pluginService,
                        ApplicationEventPublisher eventPublisher,
                        RouteScgService routeScgService,
                        UpstreamPolicyGuard upstreamPolicy) {
        this(conditionMapper, bindingMapper, routeValidator, pluginService, eventPublisher,
                routeScgService, upstreamPolicy, new BuiltinPluginTypeRegistry());
    }

    @org.springframework.beans.factory.annotation.Autowired
    public RouteService(RouteConditionMapper conditionMapper,
                        RoutePluginBindingMapper bindingMapper,
                        RouteValidator routeValidator,
                        @Lazy PluginService pluginService,
                        ApplicationEventPublisher eventPublisher,
                        RouteScgService routeScgService,
                        UpstreamPolicyGuard upstreamPolicy,
                        BuiltinPluginTypeRegistry builtinPluginTypeRegistry) {
        this.conditionMapper = conditionMapper;
        this.bindingMapper = bindingMapper;
        this.routeValidator = routeValidator;
        this.pluginService = pluginService;
        this.eventPublisher = eventPublisher;
        this.routeScgService = routeScgService;
        this.upstreamPolicy = upstreamPolicy == null ? new UpstreamPolicyGuard() : upstreamPolicy;
        this.builtinPluginTypeRegistry = builtinPluginTypeRegistry == null
                ? new BuiltinPluginTypeRegistry() : builtinPluginTypeRegistry;
    }

    private void publishRouteChange(Long routeId, Long version, String changeType) {
        eventPublisher.publishEvent(new ConfigChangeEvent(this, "ROUTE", routeId, version, changeType));
    }

    public List<Route> listRoutes(String routeType, String status, String keyword) {
        return listRoutes(routeType, status, keyword, null);
    }

    public List<Route> listRoutes(String routeType, String status, String keyword, String tag) {
        return listRoutes(routeType, status, keyword, tag, null);
    }

    /**
     * 路由列表（阶段二 T4：tag 精确筛选——tags 为逗号分隔字符串，
     * 命中其中一项即返回，如 tags="prod,pay" 时 tag=prod 命中）。
     *
     * <p>P2-2 多环境：environment 可选精确筛选；null/blank = 不过滤（全环境），
     * 与多环境前的列表行为一致。</p>
     */
    public List<Route> listRoutes(String routeType, String status, String keyword, String tag, String environment) {
        LambdaQueryWrapper<Route> wrapper = new LambdaQueryWrapper<Route>()
                .orderByAsc(Route::getSortOrder)
                .orderByAsc(Route::getId);
        if (routeType != null) {
            wrapper.eq(Route::getRouteType, routeType);
        }
        if (status != null) {
            wrapper.eq(Route::getStatus, status);
        }
        if (keyword != null && !keyword.isEmpty()) {
            wrapper.like(Route::getRouteName, keyword);
        }
        if (tag != null && !tag.isEmpty()) {
            // (',' || tags || ',') LIKE '%,tag,%' 实现逗号分隔项精确匹配；转义 LIKE 通配符
            wrapper.apply("(',' || tags || ',') LIKE {0}",
                    "%," + escapeLike(tag) + ",%");
        }
        if (environment != null && !environment.isEmpty()) {
            wrapper.eq(Route::getEnvironment, environment);
        }
        return list(wrapper);
    }

    /**
     * Build a route tree: top-level routes (parent_route_id null) with nested
     * children, each node carrying its bound plugins summary.
     */
    public List<Map<String, Object>> listRouteTree(String routeType, String status, String keyword) {
        return listRouteTree(routeType, status, keyword, null);
    }

    public List<Map<String, Object>> listRouteTree(String routeType, String status, String keyword, String tag) {
        return listRouteTree(routeType, status, keyword, tag, null);
    }

    /** 路由树（P2-2 多环境：可选 environment 精确筛选，节点附带 environment 字段）。 */
    public List<Map<String, Object>> listRouteTree(String routeType, String status, String keyword,
                                                   String tag, String environment) {
        // S7-5：keyword 不下推 SQL——LIKE(route_name) 会漏 path 命中（搜索域 = route_name OR
        // path），改为全量拉取后内存过滤；查询数与 keyword 空时完全一致（零新增查询）。
        List<Route> all = listRoutes(routeType, status, null, tag, environment);
        // S13-B1：整页路由 id 批量装载谓词与过滤器（恰好两条 IN 查询）后分发到各节点
        // ——禁 N+1（每节点一查在路由树页必炸；RouteServiceTest 钉死调用次数不随路由数增长）
        Map<Long, RouteScgService.ScgDefinitions> scgDefsByRoute = routeScgService
                .loadDefinitionsByRoute(all.stream().map(Route::getId)
                        .filter(java.util.Objects::nonNull).toList());
        Map<Long, List<RoutePluginBinding>> bindingsByRoute = new HashMap<>();
        for (RoutePluginBinding b : bindingMapper.selectList(null)) {
            bindingsByRoute.computeIfAbsent(b.getRouteId(), k -> new ArrayList<>()).add(b);
        }
        Map<Long, Plugin> pluginMap = new HashMap<>();
        List<Long> pluginIds = bindingMapper.selectList(null).stream()
                .map(RoutePluginBinding::getPluginId).distinct().toList();
        if (!pluginIds.isEmpty()) {
            for (Plugin p : pluginService.listByIds(pluginIds)) {
                pluginMap.put(p.getId(), p);
            }
        }
        // S7-5 平铺契约：keyword 非空（null/"" 均视为未提供）→ 命中行平铺返回，children 恒=[]、
        // 节点 schema 与树模式完全一致（唯一消费方 ⌘K 面板本就拍平，树形信息零价值）。
        // 顺带修复既有缺陷：keyword 下推 + 树装配照旧时，命中子路由会因子行挂进 childrenMap
        // 而父行不在结果集（非 root）被静默丢弃——平铺案该行直接可见。
        if (keyword != null && !keyword.isEmpty()) {
            List<Map<String, Object>> flat = new ArrayList<>();
            for (Route r : all) {
                if (matchesKeyword(r, keyword)) {
                    // childrenMap 传空 Map：平铺行无嵌套 children
                    flat.add(toTreeNode(r, Map.of(), bindingsByRoute, pluginMap, scgDefsByRoute));
                }
            }
            return flat;
        }
        Map<Long, List<Route>> childrenMap = new HashMap<>();
        List<Route> roots = new ArrayList<>();
        for (Route r : all) {
            if (r.getParentRouteId() == null) {
                roots.add(r);
            } else {
                childrenMap.computeIfAbsent(r.getParentRouteId(), k -> new ArrayList<>()).add(r);
            }
        }
        List<Map<String, Object>> tree = new ArrayList<>();
        for (Route root : roots) {
            tree.add(toTreeNode(root, childrenMap, bindingsByRoute, pluginMap, scgDefsByRoute));
        }
        return tree;
    }

    /**
     * S7-5 keyword 内存过滤：搜索域 = route_name OR path，忽略大小写（与 ⌘K 前端客户端
     * 兜底过滤 matches 的 toLowerCase 口径一致——服务端先行过滤后，大小写差异不再由客户端消化）。
     */
    private boolean matchesKeyword(Route route, String keyword) {
        String kw = keyword.toLowerCase(java.util.Locale.ROOT);
        return (route.getRouteName() != null && route.getRouteName().toLowerCase(java.util.Locale.ROOT).contains(kw))
                || (route.getPath() != null && route.getPath().toLowerCase(java.util.Locale.ROOT).contains(kw));
    }

    private Map<String, Object> toTreeNode(Route route, Map<Long, List<Route>> childrenMap,
                                           Map<Long, List<RoutePluginBinding>> bindingsByRoute,
                                           Map<Long, Plugin> pluginMap,
                                           Map<Long, RouteScgService.ScgDefinitions> scgDefsByRoute) {
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("id", String.valueOf(route.getId()));
        node.put("route_name", route.getRouteName());
        node.put("route_type", route.getRouteType());
        node.put("host", route.getHost());
        node.put("path", route.getPath());
        node.put("upstream_url", route.getUpstreamUrl());
        // S13-B1：SCG 谓词/过滤器定义串随节点带出（批量装载自 scgDefsByRoute，无行为空数组）
        RouteScgService.ScgDefinitions scgDefs =
                scgDefsByRoute.getOrDefault(route.getId(), RouteScgService.ScgDefinitions.EMPTY);
        node.put("predicates", scgDefs.predicates());
        node.put("filters", scgDefs.filters());
        node.put("status", route.getStatus());
        node.put("sort_order", route.getSortOrder());
        node.put("remark", route.getRemark());
        node.put("tags", route.getTags() != null ? route.getTags() : "");
        // P2-2 多环境：节点携带 environment（null 归一 default，兼容迁移前存量行）。
        // 注意用 common 的 Route.environmentOr——admin 侧不得引用 engine 的 ConfigService
        //（无 spring-cloud-gateway classpath，类加载即 NoClassDefFoundError）。
        node.put("environment", fun.commons.gateway4j.common.model.Route.environmentOr(route.getEnvironment()));
        node.put("config_version", route.getConfigVersion() != null ? String.valueOf(route.getConfigVersion()) : "0");
        node.put("created_at", route.getCreatedAt() != null ? route.getCreatedAt().toInstant().toEpochMilli() : 0L);
        node.put("updated_at", route.getUpdatedAt() != null ? route.getUpdatedAt().toInstant().toEpochMilli() : 0L);

        List<Map<String, Object>> plugins = new ArrayList<>();
        for (RoutePluginBinding b : bindingsByRoute.getOrDefault(route.getId(), List.of())) {
            Plugin p = pluginMap.get(b.getPluginId());
            if (p != null) {
                // S23-B4a：元素 = {plugin_id, plugin_name, status, sort_order}（去 plugin_phase，
                // 绑定序即执行序）；S23-B6 加 stages（E1b 实播打回补丁：项内 plugin_id 是行
                // 主键串，前端拿它查 builtin-types 目录永远 miss，阶段徽章从不渲染——目录
                // 口径内联，与模拟链路同口径；registry 是内存查表，无 N+1）
                Map<String, Object> ps = new LinkedHashMap<>();
                ps.put("plugin_id", String.valueOf(p.getId()));
                ps.put("plugin_name", p.getPluginName());
                // S17-U1 D-6：下发底层插件 status（ENABLED/DISABLED）——详情页「请求
                // 链路」据此把已停用插件的节点灰显 + 标注「已停用，不执行」（引擎与
                // 拓扑 TopologyChainService 均按 ENABLED 过滤，此前三处口径不一致）。
                ps.put("status", p.getStatus());
                ps.put("sort_order", b.getSortOrder());
                ps.put("stages", builtinPluginTypeRegistry.stagesOf(p));
                plugins.add(ps);
            }
        }
        node.put("plugins", plugins);

        List<Map<String, Object>> children = new ArrayList<>();
        for (Route child : childrenMap.getOrDefault(route.getId(), List.of())) {
            children.add(toTreeNode(child, childrenMap, bindingsByRoute, pluginMap, scgDefsByRoute));
        }
        node.put("children", children);
        return node;
    }

    public record BindingInput(Long pluginId, String bindingConfig) {}

    /**
     * 直插绑定前的 binding_config 逐条校验（S24-B3 A2，B2b 遗留收口）：与共享段端点 /
     * 绑定端点共用 {@link BindingConfigs#requireObject} 口径——必须为 JSON 对象（非法
     * JSON / 数组 / 标量 → PARAM_ERROR 10100）。在两个「直插绑定」写路径
     * （create / updateRouteWithBindings，后者是删旧插新的整体替换）的任何写库之前
     * 调用，坏入参零写库。
     */
    private static void validateBindingConfigs(List<BindingInput> bindings) {
        if (bindings == null) {
            return;
        }
        for (BindingInput bi : bindings) {
            BindingConfigs.requireObject(bi.bindingConfig());
        }
    }

    /**
     * 直插绑定前的同请求重复绑定校验（S24-B6，F 步评审遗留）：同一请求 {@code bindings[]}
     * 里重复 {@code plugin_id} 保存前即拒——STATE_CONFLICT(10402)「该插件已绑定该路由」
     * （与落库撞 {@code uk_binding_route_plugin} 的 ② 同码同文案），零写库。null
     * plugin_id 不入判重集（重复性只对「同一定义的两个位置」有意义，既有行为不动）。
     */
    private static void requireNoDuplicatePluginIds(List<BindingInput> bindings) {
        if (bindings == null) {
            return;
        }
        java.util.Set<Long> seen = new java.util.HashSet<>();
        for (BindingInput bi : bindings) {
            if (bi.pluginId() != null && !seen.add(bi.pluginId())) {
                throw new ApiException(ApiCode.STATE_CONFLICT, "该插件已绑定该路由");
            }
        }
    }

    /**
     * 绑定行直插（S24-B6）：并发 / 既有行撞 {@code uk_binding_route_plugin} 时把
     * {@code DuplicateKeyException} 翻成 STATE_CONFLICT(10402)「该插件已绑定该路由」
     * ——照 {@link RouteBindingService#bindPlugin} 的 catch + {@code initCause} 写法，
     * 只接该异常，不让它落 framework4j 通用 DataAccessExceptionAdvice（码泛化、文案不
     * 知所云）。事务回滚由调用方的 @Transactional 兜底，save 失败不发事件。
     * S20-B3 PreserveStackTrace：ApiException 无 cause 构造器，initCause 保链。
     */
    private void insertBindingOrStateConflict(RoutePluginBinding binding) {
        try {
            bindingMapper.insert(binding);
        } catch (org.springframework.dao.DuplicateKeyException e) {
            throw (ApiException) new ApiException(ApiCode.STATE_CONFLICT, "该插件已绑定该路由")
                    .initCause(e);
        }
    }

    @Transactional
    public Route createRoute(Route route, List<RouteCondition> conditions, List<Long> pluginIds) {
        List<BindingInput> bindings = pluginIds == null ? null
                : pluginIds.stream().map(id -> new BindingInput(id, "{}")).toList();
        return createRouteWithBindings(route, conditions, bindings);
    }

    @Transactional
    public Route createRouteWithBindings(Route route, List<RouteCondition> conditions, List<BindingInput> bindings) {
        // S18-B2：入库前对 upstream_url 做出站黑名单检查（link-local/云元数据 → 10100）
        upstreamPolicy.check(route.getUpstreamUrl());
        // S24-B3 A2（B2b 遗留收口）：直插绑定前对每个 binding_config 走与共享段 /
        // 绑定端点同一口径的 JSON 对象校验（非对象 → 10100，零写库——校验在任何
        // insert 之前，不让坏配置落到半建状态）
        validateBindingConfigs(bindings);
        // S24-B6：同一请求重复 plugin_id 保存前拒绝（10402，零写库）
        requireNoDuplicatePluginIds(bindings);
        if (route.getRouteName() == null || route.getRouteName().isBlank()) {
            if ("BACKEND".equals(route.getRouteType()) && route.getUpstreamUrl() != null && !route.getUpstreamUrl().isBlank()) {
                route.setRouteName(route.getUpstreamUrl().trim());
            } else if ("DISPATCH".equals(route.getRouteType())) {
                if (route.getHost() != null && !route.getHost().isBlank()) {
                    route.setRouteName(route.getHost().trim());
                } else if (route.getPath() != null && !route.getPath().isBlank()) {
                    route.setRouteName(route.getPath().trim());
                }
            }
        }
        validateRequiredFields(route, conditions);
        // P2-2 多环境：缺省落 default；非法值在入库前拒绝（白名单 ^[a-z0-9_-]{1,20}$）
        route.setEnvironment(normalizeEnvironment(route.getEnvironment()));
        // D-09：同环境重名明确返回领域码 10609（ROUTE_NAME_CONFLICT），不落通用 DB 唯一键兜底 10106
        if (route.getRouteName() != null && !route.getRouteName().isBlank()) {
            long dup = count(new LambdaQueryWrapper<Route>()
                    .eq(Route::getEnvironment, route.getEnvironment())
                    .eq(Route::getRouteName, route.getRouteName()));
            if (dup > 0) {
                throw new BusinessException(ErrorCode.ROUTE_NAME_CONFLICT);
            }
        }
        save(route);
        if (route.getPredicates() != null && !route.getPredicates().isEmpty()) {
            routeScgService.replacePredicates(route.getId(), route.getPredicates());
        }
        if (route.getFilters() != null && !route.getFilters().isEmpty()) {
            routeScgService.replaceFilters(route.getId(), route.getFilters());
        }
        if (conditions != null && !conditions.isEmpty()) {
            for (RouteCondition cond : conditions) {
                cond.setRouteId(route.getId());
                conditionMapper.insert(cond);
            }
            if ("DISPATCH".equals(route.getRouteType())) {
                validateNoCycle(route, conditions);
            }
        }
        if (bindings != null && !bindings.isEmpty()) {
            int order = 0;
            for (BindingInput bi : bindings) {
                RoutePluginBinding binding = RoutePluginBinding.builder()
                        .routeId(route.getId())
                        .pluginId(bi.pluginId())
                        .sortOrder(order)
                        .bindingConfig(bi.bindingConfig() != null ? bi.bindingConfig() : "{}")
                        .build();
                order++;
                insertBindingOrStateConflict(binding);
            }
        }
        publishRouteChange(route.getId(), route.getConfigVersion(), "CREATE");
        return route;
    }

    @Transactional
    public void updateRoute(Route route, List<RouteCondition> conditions, List<Long> pluginIds) {
        List<BindingInput> bindings = pluginIds == null ? null
                : pluginIds.stream().map(id -> new BindingInput(id, "{}")).toList();
        updateRouteWithBindings(route, conditions, bindings);
    }

    @Transactional
    public void updateRouteWithBindings(Route route, List<RouteCondition> conditions, List<BindingInput> bindings) {
        // S18-B2：PATCH 改 upstream_url 同样过出站黑名单（未携带 upstream 时 null 不拦）
        upstreamPolicy.check(route.getUpstreamUrl());
        // S24-B3 A2：同创建路径——直插绑定（本方法是删旧插新的整体替换）前先校验
        // 全部 binding_config（非对象 → 10100，零写库，防「删完旧绑定才炸」的半替换态）
        validateBindingConfigs(bindings);
        // S24-B6：同一请求重复 plugin_id 保存前拒绝（10402，零写库，同理防半替换态）
        requireNoDuplicatePluginIds(bindings);
        Route existing = getById(route.getId());
        if (existing == null) {
            throw new BusinessException(ErrorCode.ROUTE_NOT_FOUND);
        }
        if ("PUBLISHED".equals(existing.getStatus())) {
            // S20-B1 错误码卫生：PUBLISHED_ROUTE_IMMUTABLE(10616)，不再借 CONFIG_SYNC_FAILED(10605)
            throw new BusinessException(ErrorCode.PUBLISHED_ROUTE_IMMUTABLE);
        }
        // T1（H7a 发现的既有隐蔽缺陷）修复：load-modify-save + 显式字段白名单。
        // 入参 route 多由 `new Route()` 构造，Lombok @Builder.Default 字段在无参构造时
        // 已带默认值（status=DRAFT、sort_order=0、tags=""、config_version=0）——直接
        // updateById 会把这些未携带字段的既有值静默覆盖（如 PATCH 只改备注却把 OFFLINE
        // 路由重置为 DRAFT、sort_order/乐观锁版本清零）。因此只把「PATCH 可修改字段」
        // 从入参拷到 existing（null = 请求未携带，不覆盖既有值），其余一律维持 DB 现值。
        applyPatchableFields(existing, route);
        updateById(existing);
        // S13-B1 缺陷修复（V 实播真库抓到）：MyBatis-Plus 默认更新策略 NOT_NULL，
        // updateById 会跳过 null 字段——「携带 predicates 且无 Path=」的显式清除语义
        // 只落在内存实体上，真库 path 残留旧值。补一条定向 set-null UPDATE 才真正写 NULL。
        // 只在此精确条件下触发（携带 predicates 且抽取结果为 null），避免给其它以
        // 部分字段 Route 实体调 updateById 的路径误清 path；不改全局 update-strategy、
        // 不给 Route.path 加 updateStrategy=ALWAYS（同理防误清，见票面约束）。
        if (route.getPredicates() != null && route.getPath() == null) {
            clearPath(route.getId());
        }
        // S13-B1：SCG 谓词/过滤器整体替换（删旧插新；null = 请求未携带，谓词与 filter
        // 原样不动）。空列表 = 清空（删旧插零行）。与主更新同一事务。
        if (route.getPredicates() != null) {
            routeScgService.replacePredicates(route.getId(), route.getPredicates());
        }
        if (route.getFilters() != null) {
            routeScgService.replaceFilters(route.getId(), route.getFilters());
        }
        if (conditions != null) {
            conditionMapper.delete(new LambdaQueryWrapper<RouteCondition>()
                    .eq(RouteCondition::getRouteId, route.getId()));
            for (RouteCondition cond : conditions) {
                cond.setRouteId(route.getId());
                conditionMapper.insert(cond);
            }
            if ("DISPATCH".equals(existing.getRouteType())) {
                validateNoCycle(existing, conditions);
            }
        }
        if (bindings != null) {
            bindingMapper.delete(new LambdaQueryWrapper<RoutePluginBinding>()
                    .eq(RoutePluginBinding::getRouteId, route.getId()));
            int order = 0;
            for (BindingInput bi : bindings) {
                RoutePluginBinding binding = RoutePluginBinding.builder()
                        .routeId(route.getId())
                        .pluginId(bi.pluginId())
                        .sortOrder(order)
                        .bindingConfig(bi.bindingConfig() != null ? bi.bindingConfig() : "{}")
                        .build();
                order++;
                insertBindingOrStateConflict(binding);
            }
        }
        publishRouteChange(route.getId(), existing.getConfigVersion(), "UPDATE");
    }

    /**
     * PATCH 可修改字段白名单拷贝：把入参中非 null 的字段覆盖到既有实体上。
     * <p>
     * 只收 route_name/path/upstream_url/parent_route_id/sort_order/remark/tags/environment/
     * metadata —— status 只经 publish/offline 端点变更、route_type 创建后不可改、
     * config_version 只由乐观锁与发布流水推进，均不得经 PATCH 传入（入参里即便携带
     * @Builder.Default 的默认值也会被忽略）。environment 携带时校验白名单（P2-2），
     * 缺省不动既有环境。
     * <p>
     * S13-B1：path 特例——携带 predicates（瞬态字段，控制器已做完 Path= 抽取与
     * 「path 与 Path= 一致性」校验）时 Path= 谓词是 path 的唯一真相源：patch.path
     * 为 null 即「无 Path=」，<b>显式清除</b>既有 path（SCG 原生语义），不套
     * 「null = 未携带不动」规则。metadata 携带即覆盖（控制器已解析为紧凑 JSON 串）。
     */
    private void applyPatchableFields(Route target, Route patch) {
        if (patch.getRouteName() != null) {
            target.setRouteName(patch.getRouteName());
        }
        if (patch.getHost() != null) {
            target.setHost(patch.getHost().trim());
        }
        if (patch.getPath() != null) {
            target.setPath(patch.getPath());
        } else if (patch.getPredicates() != null) {
            // S13-B1：携带 predicates 且无 Path= → path 落 null（唯一真相源，显式清除）
            target.setPath(null);
        }
        if (patch.getUpstreamUrl() != null) {
            target.setUpstreamUrl(patch.getUpstreamUrl());
        }
        if (patch.getParentRouteId() != null) {
            target.setParentRouteId(patch.getParentRouteId());
        }
        if (patch.getSortOrder() != null) {
            target.setSortOrder(patch.getSortOrder());
        }
        if (patch.getRemark() != null) {
            target.setRemark(patch.getRemark());
        }
        if (patch.getTags() != null) {
            target.setTags(patch.getTags());
        }
        if (patch.getEnvironment() != null) {
            target.setEnvironment(normalizeEnvironment(patch.getEnvironment()));
        }
        if (patch.getMetadata() != null) {
            target.setMetadata(patch.getMetadata());
        }
    }

    /**
     * S13-B1：给 Route 实体填充 SCG 谓词与 filter 定义串（{@code predicates}/
     * {@code filters} 瞬态字段）——详情 GET /v1/routes/{id} 与 PATCH 响应消费；
     * 其它返回 Route 的端点不调用（字段保持 null）。批量装载见
     * {@link RouteScgService#loadDefinitionsByRoute}（两条 IN 查询，禁 N+1）。
     */
    public void fillScgDefinitions(Route route) {
        routeScgService.fillDefinitions(route);
    }

    /**
     * S13-B2：把 {@code gw_route.path} 真正置 NULL 的定向更新
     *（{@code LambdaUpdateWrapper.set(path, null)}）。MyBatis-Plus 默认更新策略
     * NOT_NULL 会把 null 字段排除在 UPDATE 语句外（updateById 静默跳过 null 列，
     * S13-B1 V 实播真库踩过）——「路由不该再有 path」的清除语义必须走本方法。
     * 现有调用方：PATCH 携带 predicates 且无 Path=（本类）；导入 OVERWRITE 包内
     * 无 path 且无 Path=（RouteTransferService）。
     */
    public void clearPath(Long routeId) {
        update(new LambdaUpdateWrapper<Route>()
                .eq(Route::getId, routeId)
                .set(Route::getPath, null));
    }

    /**
     * 删除路由（仅 DRAFT/OFFLINE；已发布不可删、被其它分发路由引用不可删——既有规则）。
     * <p>S13-B2 删除级联：条件行、插件绑定行（既有处理）之外，连带<b>逻辑删除</b>该路由的
     * 谓词行（gw_route_predicate）与 filter 行（gw_route_filter，均经
     * {@link RouteScgService#deleteDefinitions}，@TableLogic → UPDATE is_deleted=1），
     * 不再留孤儿行。批量删除（POST /v1/routes/bulk-delete）复用本方法，级联自然覆盖。</p>
     */
    @Transactional
    public void deleteRoute(Long routeId) {
        Route existing = getById(routeId);
        if (existing == null) {
            throw new BusinessException(ErrorCode.ROUTE_NOT_FOUND);
        }
        if ("PUBLISHED".equals(existing.getStatus())) {
            // S20-B4 错误码卫生：「已发布不可删」与「不可改」共用 PUBLISHED_ROUTE_IMMUTABLE(10616)
            // （同一用户动作「先下线」，detail 区分动作），不再借 CONFIG_SYNC_FAILED(10605)
            throw new BusinessException(ErrorCode.PUBLISHED_ROUTE_IMMUTABLE,
                    "删除被拒（PUBLISHED 状态）");
        }
        Long refCount = conditionMapper.selectCount(new LambdaQueryWrapper<RouteCondition>()
                .eq(RouteCondition::getTargetRouteId, routeId));
        if (refCount > 0) {
            // S20-B4：「被引用不可删」新开 ROUTE_REFERENCED(10619)，不再借 CONFIG_SYNC_FAILED(10605)
            throw new BusinessException(ErrorCode.ROUTE_REFERENCED);
        }
        getBaseMapper().deleteById(routeId);
        conditionMapper.delete(new LambdaQueryWrapper<RouteCondition>()
                .eq(RouteCondition::getRouteId, routeId));
        bindingMapper.delete(new LambdaQueryWrapper<RoutePluginBinding>()
                .eq(RoutePluginBinding::getRouteId, routeId));
        routeScgService.deleteDefinitions(routeId);
        if (routeVersionService != null) {
            routeVersionService.deleteByRouteId(routeId);
        }
        publishRouteChange(routeId, existing.getConfigVersion(), "DELETE");
    }

    /** 旧调用兼容入口（批量/OpenApi 等无身份上下文）：actor 记 system、无变更说明。 */
    @Transactional
    public void publishRoute(Long routeId) {
        publishRoute(routeId, null, "system");
    }

    /** 旧调用兼容入口（批量/OpenApi 等无身份上下文）：actor 记 system。 */
    @Transactional
    public void offlineRoute(Long routeId) {
        offlineRoute(routeId, "system");
    }

    @Transactional
    public void publishRoute(Long routeId, String changeDescription, String actor) {
        Route route = getById(routeId);
        if (route == null) {
            throw new BusinessException(ErrorCode.ROUTE_NOT_FOUND);
        }
        if (!"DRAFT".equals(route.getStatus()) && !"OFFLINE".equals(route.getStatus())) {
            // S20-B4：状态机违反 → STATE_CONFLICT(10402)（与乐观锁 ROUTE_VERSION_CONFLICT
            // 同码同义：资源当前状态与所请求操作冲突），不再借 CONFIG_SYNC_FAILED(10605)
            throw new ApiException(ApiCode.STATE_CONFLICT, "仅 DRAFT/OFFLINE 状态可发布");
        }
        // S18-B2：发布闸——存量被污染路由（绕过写路径直插库）发布即拒（10100）；
        // 前端发布预检（S13-U9）的 upstream 项经 /upstream-probe 拿到同口径「安全策略」文案标 fail
        upstreamPolicy.check(route.getUpstreamUrl());
        route.setStatus("PUBLISHED");
        route.setConfigVersion((route.getConfigVersion() != null ? route.getConfigVersion() : 0L) + 1);
        updateById(route);
        if (routeVersionService != null) {
            routeVersionService.recordSnapshot(route, "PUBLISH", changeDescription, actor);
        }
        publishRouteChange(routeId, route.getConfigVersion(), "PUBLISH");
    }

    @Transactional
    public void offlineRoute(Long routeId, String actor) {
        Route route = getById(routeId);
        if (route == null) {
            throw new BusinessException(ErrorCode.ROUTE_NOT_FOUND);
        }
        if (!"PUBLISHED".equals(route.getStatus())) {
            // S20-B4：状态机违反 → STATE_CONFLICT(10402)，不再借 CONFIG_SYNC_FAILED(10605)
            throw new ApiException(ApiCode.STATE_CONFLICT, "仅 PUBLISHED 状态可下线");
        }
        route.setStatus("OFFLINE");
        route.setConfigVersion((route.getConfigVersion() != null ? route.getConfigVersion() : 0L) + 1);
        updateById(route);
        if (routeVersionService != null) {
            routeVersionService.recordSnapshot(route, "OFFLINE", null, actor);
        }
        publishRouteChange(routeId, route.getConfigVersion(), "OFFLINE");
    }

    public void validateRoute(Long routeId, List<RouteCondition> conditions) {
        Route route = null;
        if (routeId != null) {
            route = getById(routeId);
            if (route == null) {
                throw new BusinessException(ErrorCode.ROUTE_NOT_FOUND);
            }
        }
        validateNoCycle(route, conditions);
        if (route != null) {
            routeValidator.validateDepth(route.getId(), buildConditionMap(route, conditions));
        }
    }

    @Transactional
    public RouteCondition addCondition(Long routeId, RouteCondition condition) {
        Route route = getById(routeId);
        if (route == null) {
            throw new BusinessException(ErrorCode.ROUTE_NOT_FOUND);
        }
        condition.setRouteId(routeId);
        conditionMapper.insert(condition);
        if ("DISPATCH".equals(route.getRouteType())) {
            validateNoCycle(route, List.of(condition));
        }
        publishRouteChange(routeId, route.getConfigVersion(), "UPDATE");
        return condition;
    }

    @Transactional
    public RouteCondition updateCondition(Long routeId, Long condId, RouteCondition patch) {
        RouteCondition existing = conditionMapper.selectById(condId);
        if (existing == null || !existing.getRouteId().equals(routeId)) {
            // S20-B4：条件不存在或不属于该路由 → CONDITION_NOT_FOUND(10618)，
            // 不再借 ROUTE_NOT_FOUND(10601)「路由未找到」+ message 覆写
            throw new BusinessException(ErrorCode.CONDITION_NOT_FOUND);
        }
        if (patch.getConditionType() != null) existing.setConditionType(patch.getConditionType());
        if (patch.getOperator() != null) existing.setOperator(patch.getOperator());
        if (patch.getConditionKey() != null) existing.setConditionKey(patch.getConditionKey());
        if (patch.getConditionValue() != null) existing.setConditionValue(patch.getConditionValue());
        if (patch.getTargetRouteId() != null) existing.setTargetRouteId(patch.getTargetRouteId());
        if (patch.getPriority() != null) existing.setPriority(patch.getPriority());
        conditionMapper.updateById(existing);
        Route route = getById(routeId);
        if (route != null && "DISPATCH".equals(route.getRouteType())) {
            validateNoCycle(route, null);
        }
        if (route != null) {
            publishRouteChange(routeId, route.getConfigVersion(), "UPDATE");
        }
        return existing;
    }

    @Transactional
    public void deleteCondition(Long routeId, Long condId) {
        RouteCondition existing = conditionMapper.selectById(condId);
        if (existing == null || !existing.getRouteId().equals(routeId)) {
            // S20-B4：CONDITION_NOT_FOUND(10618)（与 updateCondition 同码）
            throw new BusinessException(ErrorCode.CONDITION_NOT_FOUND);
        }
        conditionMapper.deleteById(condId);
        Route route = getById(routeId);
        if (route != null) {
            publishRouteChange(routeId, route.getConfigVersion(), "UPDATE");
        }
    }

    public List<Route> listChildren(Long routeId) {
        Route route = getById(routeId);
        if (route == null) {
            throw new BusinessException(ErrorCode.ROUTE_NOT_FOUND);
        }
        return list(new LambdaQueryWrapper<Route>()
                .eq(Route::getParentRouteId, routeId)
                .orderByAsc(Route::getSortOrder));
    }

    @Transactional
    public void sortRoutes(List<Long> routeIds) {
        if (routeIds == null || routeIds.isEmpty()) {
            // S20-B4：必填缺失 = 纯入参 → PARAM_MISSING(10101)
            throw new ApiException(ApiCode.PARAM_MISSING, "route_ids 不能为空");
        }
        int order = 0;
        for (Long id : routeIds) {
            Route route = getById(id);
            if (route != null) {
                route.setSortOrder(order);
                order++;
                updateById(route);
            }
        }
    }

    /** LIKE 通配符转义（PostgreSQL 默认转义符为反斜杠）。 */
    private String escapeLike(String raw) {
        return raw.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    // ==================== P2-2 多环境 ====================

    /**
     * environment 归一：null/blank → default（向后兼容旧请求/旧导入包）；
     * 非白名单（^[a-z0-9_-]{1,20}$）→ 业务异常。
     */
    public static String normalizeEnvironment(String raw) {
        if (raw == null || raw.isBlank()) {
            return Route.DEFAULT_ENVIRONMENT;
        }
        String value = raw.trim();
        if (!value.matches(Route.ENVIRONMENT_PATTERN)) {
            // S20-B4：携带但取值非法 = 纯入参 → PARAM_ERROR(10100)（与契约 §19.1.5
            // 字段级校验口径一致），不再借 CONFIG_SYNC_FAILED(10605)
            throw new ApiException(ApiCode.PARAM_ERROR,
                    "environment 须为 1-20 位小写字母、数字、下划线或中划线（^[a-z0-9_-]{1,20}$）");
        }
        return value;
    }

    // ==================== 阶段二 T3：路由复制 ====================

    /**
     * 深复制路由（含 conditions/bindings/tags，不含画布）为新 DRAFT 路由。
     * route_name 原名 + "_copy" 截断到 50；命中唯一索引时追加 _2/_3… 兜底。
     * <p>S13-B2 复制连带：metadata 一并复制（null 落缺省 "{}"），谓词与 filter 行经
     * {@link RouteScgService#copyDefinitions} 连带复制（相对顺序保持，已逻辑删除的行
     * 不进副本）——否则副本一旦发布，Host 限制等全部消失（S13 巡检实测缺陷）。</p>
     */
    @Transactional
    public Route duplicateRoute(Long routeId) {
        Route source = getById(routeId);
        if (source == null) {
            throw new BusinessException(ErrorCode.ROUTE_NOT_FOUND);
        }
        Route copy = Route.builder()
                .routeName(deriveCopyName(source.getRouteName()))
                .routeType(source.getRouteType())
                .path(source.getPath())
                .upstreamUrl(source.getUpstreamUrl())
                .status("DRAFT")
                .sortOrder(source.getSortOrder())
                .remark(source.getRemark())
                .tags(source.getTags())
                // S13-B2 复制连带：metadata 一并复制（null = 存量行缺列 → 落缺省 {}）
                .metadata(source.getMetadata() != null ? source.getMetadata() : "{}")
                // P2-2 多环境：副本留在源路由的环境内（否则 default 会与源环境同名冲突）
                .environment(source.getEnvironment())
                .build();
        save(copy);
        for (RouteCondition cond : conditionMapper.selectList(new LambdaQueryWrapper<RouteCondition>()
                .eq(RouteCondition::getRouteId, routeId))) {
            conditionMapper.insert(RouteCondition.builder()
                    .routeId(copy.getId())
                    .targetRouteId(cond.getTargetRouteId())
                    .conditionType(cond.getConditionType())
                    .operator(cond.getOperator())
                    .conditionKey(cond.getConditionKey())
                    .conditionValue(cond.getConditionValue())
                    .priority(cond.getPriority())
                    .build());
        }
        int order = 0;
        for (RoutePluginBinding binding : bindingMapper.selectList(new LambdaQueryWrapper<RoutePluginBinding>()
                .eq(RoutePluginBinding::getRouteId, routeId))) {
            // S20-B3 AssignmentInOperand：自增移出三元表达式（仅缺省 sort_order 时消费序号）
            Integer sortOrder = binding.getSortOrder() != null ? binding.getSortOrder() : order;
            if (binding.getSortOrder() == null) {
                order++;
            }
            bindingMapper.insert(RoutePluginBinding.builder()
                    .routeId(copy.getId())
                    .pluginId(binding.getPluginId())
                    .sortOrder(sortOrder)
                    .bindingConfig(binding.getBindingConfig() != null ? binding.getBindingConfig() : "{}")
                    .build());
        }
        // S13-B2 复制连带：谓词 + filter 行复制到副本（相对顺序保持，sort_order 从 0 重建）
        routeScgService.copyDefinitions(routeId, copy.getId());
        publishRouteChange(copy.getId(), copy.getConfigVersion(), "CREATE");
        return copy;
    }

    private String deriveCopyName(String original) {
        String base = original + "_copy";
        if (base.length() > 50) {
            base = base.substring(0, 50);
        }
        String candidate = base;
        int i = 1;
        while (count(new LambdaQueryWrapper<Route>().eq(Route::getRouteName, candidate)) > 0) {
            i++;
            String suffix = "_" + i;
            candidate = base.length() + suffix.length() <= 50
                    ? base + suffix
                    : base.substring(0, 50 - suffix.length()) + suffix;
            if (i >= 99) {
                // S20-B4：业务规则（候选名耗尽）→ BUSINESS_RULE_ERROR(10106)，不再借 10605
                throw new ApiException(ApiCode.BUSINESS_RULE_ERROR,
                        "无法生成副本路由名，请先重命名原路由");
            }
        }
        return candidate;
    }

    /**
     * 创建必填校验。S20-B4 错误码卫生：纯入参校验不再借 CONFIG_SYNC_FAILED(10605)——
     * 必填缺失 → PARAM_MISSING(10101)；结构规则（分发须有条件）→ PARAM_ERROR(10100)。
     */
    private void validateRequiredFields(Route route, List<RouteCondition> conditions) {
        if (route.getRouteName() == null || route.getRouteName().isEmpty()) {
            throw new ApiException(ApiCode.PARAM_MISSING, "路由名称不能为空");
        }
        if (route.getRouteType() == null) {
            throw new ApiException(ApiCode.PARAM_MISSING, "路由类型不能为空");
        }
        if ("BACKEND".equals(route.getRouteType())) {
            if (route.getUpstreamUrl() == null || route.getUpstreamUrl().isEmpty()) {
                throw new ApiException(ApiCode.PARAM_MISSING, "后端路由上游地址不能为空");
            }
        }
    }

    private void validateNoCycle(Route route, List<RouteCondition> conditions) {
        if (conditions == null || conditions.isEmpty()) {
            return;
        }
        java.util.Map<Long, List<RouteCondition>> conditionMap = buildConditionMap(route, conditions);
        routeValidator.validateCyclicReference(route != null ? route.getId() : -1L, conditionMap);
    }

    private java.util.Map<Long, List<RouteCondition>> buildConditionMap(Route route, List<RouteCondition> conditions) {
        java.util.Map<Long, List<RouteCondition>> conditionMap = new java.util.HashMap<>();
        if (route != null && route.getId() != null) {
            conditionMap.put(route.getId(), conditions);
            List<RouteCondition> existingConditions = conditionMapper.selectList(
                    new LambdaQueryWrapper<RouteCondition>()
                            .ne(RouteCondition::getRouteId, route.getId()));
            for (RouteCondition cond : existingConditions) {
                conditionMap.computeIfAbsent(cond.getRouteId(), k -> new java.util.ArrayList<>()).add(cond);
            }
        } else {
            conditionMap.put(-1L, conditions);
        }
        return conditionMap;
    }
}
