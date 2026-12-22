package fun.commons.gateway4j.admin.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import fun.commons.framework4j.api.ApiCode;
import fun.commons.framework4j.web.ApiException;
import fun.commons.gateway4j.common.constant.GatewayConstants;
import fun.commons.gateway4j.common.mapper.PluginMapper;
import fun.commons.gateway4j.common.mapper.RouteConditionMapper;
import fun.commons.gateway4j.common.mapper.RoutePluginBindingMapper;
import fun.commons.gateway4j.common.constant.ErrorCode;
import fun.commons.gateway4j.common.exception.BusinessException;
import fun.commons.gateway4j.common.exception.CyclicReferenceException;
import fun.commons.gateway4j.common.model.Plugin;
import fun.commons.gateway4j.common.model.Route;
import fun.commons.gateway4j.common.model.RouteCondition;
import fun.commons.gateway4j.common.model.RoutePluginBinding;
import fun.commons.gateway4j.engine.route.validator.RouteValidator;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 路由配置导入导出。导出包自包含：引用关系用 route_name（route_key）和
 * plugin_id 字符串，不含雪花 ID，可跨环境导入。
 */
/**
 * 路由配置导入导出。导出包自包含：引用关系用 route_name（route_key）和
 * plugin_id 字符串，不含雪花 ID，可跨环境导入。
 *
 * <p>S13-B2：路由包携带 SCG 谓词/过滤器/metadata——导出经
 * {@link RouteScgService#loadDefinitionsByRoute} <b>整包批量装载</b>（恰好两条 IN
 * 查询，禁 N+1，含嵌套子路由）；导入写回（Path= 是 path 的唯一真相源，
 * 与 batch/PATCH 同口径；path 与 Path= 不一致整单拒收，不静默二选一）。</p>
 */
@Service
public class RouteTransferService {

    private final RouteService routeService;
    private final RouteConditionMapper conditionMapper;
    private final RoutePluginBindingMapper bindingMapper;
    private final PluginMapper pluginMapper;
    private final RouteScgService routeScgService;
    private final RouteValidator routeValidator;
    /** S18-B2 出站地址守卫：导入包每个节点的 upstreamUrl 过 CIDR 黑名单。 */
    private final UpstreamPolicyGuard upstreamPolicy;

    /** S13-B2：与 batch/PATCH 同一实例化方式的结构校验器（结构级拒收 10100）。 */
    private final ScgRouteDefinitionSupport scgSupport = new ScgRouteDefinitionSupport();

    public RouteTransferService(RouteService routeService,
                                RouteConditionMapper conditionMapper,
                                RoutePluginBindingMapper bindingMapper,
                                PluginMapper pluginMapper,
                                RouteScgService routeScgService,
                                RouteValidator routeValidator) {
        this(routeService, conditionMapper, bindingMapper, pluginMapper, routeScgService,
                routeValidator, null);
    }

    /** S18-B2 全参构造：守卫为 null 时用缺省黑名单（旧测试桩容忍）。 */
    @org.springframework.beans.factory.annotation.Autowired
    public RouteTransferService(RouteService routeService,
                                RouteConditionMapper conditionMapper,
                                RoutePluginBindingMapper bindingMapper,
                                PluginMapper pluginMapper,
                                RouteScgService routeScgService,
                                RouteValidator routeValidator,
                                UpstreamPolicyGuard upstreamPolicy) {
        this.routeService = routeService;
        this.conditionMapper = conditionMapper;
        this.bindingMapper = bindingMapper;
        this.pluginMapper = pluginMapper;
        this.routeScgService = routeScgService;
        this.routeValidator = routeValidator;
        this.upstreamPolicy = upstreamPolicy == null ? new UpstreamPolicyGuard() : upstreamPolicy;
    }

    // ==================== 导出 ====================

    public RoutePackage exportRoutes(List<Long> routeIds, String status) {
        return exportRoutes(routeIds, status, null);
    }

    /**
     * 导出（P2-2 多环境）：environment 可选筛选（null = 全环境）；导出包顶层
     * 携带 environment 指纹——所选路由同属一个环境时为该环境标识，混合导出为
     * "mixed"，供导入侧预检展示与审计。
     */
    public RoutePackage exportRoutes(List<Long> routeIds, String status, String environment) {
        boolean envFilter = environment != null && !environment.isEmpty();
        List<Route> routes;
        if (routeIds != null && !routeIds.isEmpty()) {
            routes = routeService.listByIds(routeIds);
        } else if (status != null && !status.isEmpty()) {
            routes = envFilter
                    ? routeService.listRoutes(null, status, null, null, environment)
                    : routeService.listRoutes(null, status, null);
        } else {
            routes = envFilter
                    ? routeService.listRoutes(null, null, null, null, environment)
                    : routeService.listRoutes(null, null, null);
        }
        if (routes.isEmpty()) {
            return new RoutePackage("1.0", System.currentTimeMillis(), List.of(),
                    envFilter ? environment : null);
        }

        Set<Long> includeIds = collectWithDescendants(routes);
        List<Route> all = routeService.listByIds(includeIds);
        Map<Long, String> nameById = all.stream()
                .collect(Collectors.toMap(Route::getId, Route::getRouteName));

        List<RouteCondition> conditions = conditionMapper.selectList(
                new LambdaQueryWrapper<RouteCondition>().in(RouteCondition::getRouteId, includeIds));
        Map<Long, List<RouteCondition>> condByRoute = conditions.stream()
                .collect(Collectors.groupingBy(RouteCondition::getRouteId));

        List<RoutePluginBinding> bindings = bindingMapper.selectList(
                new LambdaQueryWrapper<RoutePluginBinding>().in(RoutePluginBinding::getRouteId, includeIds));
        Map<Long, List<RoutePluginBinding>> bindByRoute = bindings.stream()
                .collect(Collectors.groupingBy(RoutePluginBinding::getRouteId));

        // S13-B2：SCG 谓词/过滤器整包批量装载（恰好两条 IN 查询，禁 N+1；含嵌套子路由）
        Map<Long, RouteScgService.ScgDefinitions> scgByRoute =
                routeScgService.loadDefinitionsByRoute(includeIds);

        Map<Long, Plugin> pluginById = new HashMap<>();
        List<Long> pluginIds = bindings.stream().map(RoutePluginBinding::getPluginId).distinct().toList();
        if (!pluginIds.isEmpty()) {
            pluginMapper.selectByIds(pluginIds).forEach(p -> pluginById.put(p.getId(), p));
        }

        Map<Long, List<Route>> childrenMap = new HashMap<>();
        List<Route> roots = new ArrayList<>();
        for (Route r : all) {
            if (r.getParentRouteId() != null && includeIds.contains(r.getParentRouteId())) {
                childrenMap.computeIfAbsent(r.getParentRouteId(), k -> new ArrayList<>()).add(r);
            } else {
                roots.add(r);
            }
        }
        roots.sort((a, b) -> Integer.compare(
                a.getSortOrder() != null ? a.getSortOrder() : 0,
                b.getSortOrder() != null ? b.getSortOrder() : 0));

        List<RoutePackage.RouteNode> nodes = roots.stream()
                .map(r -> toNode(r, childrenMap, condByRoute, bindByRoute, pluginById, nameById, scgByRoute))
                .toList();
        // 环境指纹：请求显式指定 environment 时以其为准（筛选结果必然同环境）；
        // 否则按所选路由去重——单环境取该值，混合环境 "mixed"。
        String fingerprint;
        if (environment != null && !environment.isEmpty()) {
            fingerprint = environment;
        } else {
            java.util.Set<String> envs = all.stream()
                    .map(RouteTransferService::environmentOf)
                    .collect(Collectors.toCollection(java.util.LinkedHashSet::new));
            fingerprint = envs.size() == 1 ? envs.iterator().next() : MIXED_ENVIRONMENT;
        }
        return new RoutePackage("1.0", System.currentTimeMillis(), nodes, fingerprint);
    }

    private Set<Long> collectWithDescendants(List<Route> roots) {
        Set<Long> ids = new HashSet<>();
        List<Long> queue = roots.stream().map(Route::getId).toList();
        ids.addAll(queue);
        while (!queue.isEmpty()) {
            List<Route> children = routeService.list(new LambdaQueryWrapper<Route>()
                    .in(Route::getParentRouteId, queue));
            queue = children.stream().map(Route::getId)
                    .filter(id -> !ids.contains(id)).toList();
            ids.addAll(queue);
        }
        return ids;
    }

    private RoutePackage.RouteNode toNode(Route route,
                                          Map<Long, List<Route>> childrenMap,
                                          Map<Long, List<RouteCondition>> condByRoute,
                                          Map<Long, List<RoutePluginBinding>> bindByRoute,
                                          Map<Long, Plugin> pluginById,
                                          Map<Long, String> nameById,
                                          Map<Long, RouteScgService.ScgDefinitions> scgByRoute) {
        List<RoutePackage.ConditionNode> condNodes = condByRoute.getOrDefault(route.getId(), List.of())
                .stream()
                .map(c -> new RoutePackage.ConditionNode(
                        c.getConditionType(), c.getOperator(), c.getConditionKey(), c.getConditionValue(),
                        nameById.get(c.getTargetRouteId()), c.getPriority()))
                .toList();

        List<RoutePackage.PluginNode> pluginNodes = bindByRoute.getOrDefault(route.getId(), List.of())
                .stream()
                .map(b -> {
                    Plugin p = pluginById.get(b.getPluginId());
                    return new RoutePackage.PluginNode(
                            p != null ? p.getPluginId() : String.valueOf(b.getPluginId()),
                            b.getBindingConfig(), b.getSortOrder());
                })
                .toList();

        List<RoutePackage.RouteNode> childNodes = childrenMap.getOrDefault(route.getId(), List.of())
                .stream()
                .map(c -> toNode(c, childrenMap, condByRoute, bindByRoute, pluginById, nameById, scgByRoute))
                .toList();

        // S13-B2：谓词/过滤器定义串（组内 sort_order→id 有序；无行为空数组）+ metadata 随节点带出
        RouteScgService.ScgDefinitions scg =
                scgByRoute.getOrDefault(route.getId(), RouteScgService.ScgDefinitions.EMPTY);
        return new RoutePackage.RouteNode(
                route.getRouteName(), route.getRouteType(), route.getPath(), route.getUpstreamUrl(),
                route.getSortOrder(), route.getRemark(), condNodes, pluginNodes, childNodes,
                scg.predicates(), scg.filters(), route.getMetadata(), route.getHost());
    }

    // ==================== 导入 ====================

    @Transactional
    public Map<String, Object> importRoutes(RoutePackage pkg, String strategy) {
        return importRoutes(pkg, strategy, null);
    }

    /**
     * 导入（P2-2 多环境）：目标环境 = 请求可选参数（缺省/旧包 = default）。
     * 冲突比对收敛在目标环境内——同 environment 内同名即冲突（SKIP/OVERWRITE/ERROR
     * 语义不变），环境不同即视为新增（对应 (environment, route_name) 联合唯一索引）。
     * 新建路由落目标环境；OVERWRITE 命中的既有路由不改变其环境。
     *
     * <p>S16-B2（A 方案）：OVERWRITE 命中 <b>status=PUBLISHED</b> 的路由 → 该节点
     * <b>拒绝</b>：errors 进 {@code route_name="x", message="路由已发布，请先下线再
     * 导入覆盖"}，不写库、不改状态、不清子行，其余节点语义不动（按节点收集 errors，
     * 非整包原子拒绝）。改动须经「下线 → 改 → 发布」走正常发布流——旧「原地改配置
     * + 强制 DRAFT 直接写表」绕过版本轨迹/推送/审计，2026-12-02 用户裁决废除。
     * 预检侧以 {@code published_conflicts} 同步标注（见 {@link #validateImport}）。</p>
     *
     * <p>S13-B2：包内 SCG 谓词/过滤器/metadata 一并落库——写库前对每个节点做结构
     * 解析（{@link #resolveNodeScg}，坏定义 / path 与 Path= 不一致 → 10100
     * <b>整单拒收</b>，不静默二选一）。新建路由按抽取结果落 path（无 Path= 且包内
     * 无 path → path 落 null）、metadata 缺省 {}、谓词/过滤器按声明顺序落行
     *（sort_order 从 0）；OVERWRITE 命中既有路由时谓词/过滤器<b>整体替换</b>，
     * 包内无 path 且无 Path= 时经 {@link RouteService#clearPath} 定向置 NULL
     *（updateById 的 NOT_NULL 策略跳过 null 列）。旧包（字段 null = 无）不写 SCG 行。</p>
     */
    @Transactional
    public Map<String, Object> importRoutes(RoutePackage pkg, String strategy, String targetEnvironment) {
        if (pkg == null || pkg.routes() == null) {
            // S20-B4 错误码卫生：必填缺失 = 纯入参 → PARAM_MISSING(10101)，不再借 10605
            throw new ApiException(ApiCode.PARAM_MISSING, "导入包不能为空");
        }
        // S18-B4：结构与字段口径校验（名称/路径/上游/深度/数量）——与预检同一入口
        checkPackageStructure(pkg);
        if (!List.of("SKIP", "OVERWRITE", "ERROR").contains(strategy)) {
            // S20-B4：取值非法 = 纯入参 → PARAM_ERROR(10100)
            throw new ApiException(ApiCode.PARAM_ERROR, "strategy 必须为 SKIP/OVERWRITE/ERROR");
        }
        String targetEnv = RouteService.normalizeEnvironment(targetEnvironment);

        List<RoutePackage.RouteNode> flat = new ArrayList<>();
        flatten(pkg.routes(), flat);

        // S13-B2：写库前解析全部节点的 SCG 定义（结构坏 → 10100 整单拒收，不留半成品）
        Map<RoutePackage.RouteNode, NodeScg> scgByNode = new LinkedHashMap<>();
        for (RoutePackage.RouteNode node : flat) {
            scgByNode.put(node, resolveNodeScg(node));
        }

        int created = 0;
        int updated = 0;
        int skipped = 0;
        List<Map<String, Object>> errors = new ArrayList<>();
        Map<String, Long> idByName = new HashMap<>();

        // 第一遍：建/改路由主体（仅在目标环境内比对同名）
        for (RoutePackage.RouteNode node : flat) {
            Route existing = findByNameInEnv(node.routeName(), targetEnv);
            NodeScg scg = scgByNode.get(node);
            try {
                if (existing == null) {
                    Route route = buildRoute(node, scg, targetEnv);
                    routeService.save(route);
                    wireScgDefinitions(route.getId(), node, scg);
                    idByName.put(node.routeName(), route.getId());
                    created++;
                } else if ("SKIP".equals(strategy)) {
                    idByName.put(node.routeName(), existing.getId());
                    skipped++;
                } else if ("ERROR".equals(strategy)) {
                    errors.add(Map.of("route_name", node.routeName(), "message", "同名路由已存在"));
                } else { // OVERWRITE
                    // S16-B2（A 方案）：已发布路由是线上事实，导入不得静默踢下线——
                    // 该节点拒绝（进 errors，其余节点语义不动），改动须经「下线 → 改 →
                    // 发布」走正常发布流（版本轨迹/推送/审计齐全）。旧行为是原地改配置
                    // + 强制打回 DRAFT 且直接写表（绕过发布流），2026-12-02 用户裁决废除。
                    if ("PUBLISHED".equals(existing.getStatus())) {
                        errors.add(Map.of("route_name", node.routeName(),
                                "message", "路由已发布，请先下线再导入覆盖"));
                        continue;
                    }
                    applyNode(existing, node, scg);
                    routeService.updateById(existing);
                    clearChildren(existing.getId());
                    wireScgDefinitions(existing.getId(), node, scg);
                    // NOT_NULL 策略会跳过 updateById 里的 null path（S13-B1 前车之鉴）——
                    // 包内无 path 且无 Path= 时走定向 set-null 更新真正写 NULL
                    if (scg.path() == null) {
                        routeService.clearPath(existing.getId());
                    }
                    idByName.put(node.routeName(), existing.getId());
                    updated++;
                }
            } catch (Exception e) {
                errors.add(Map.of("route_name", node.routeName(), "message", e.getMessage()));
            }
        }

        // 第二遍：条件 + 插件绑定
        Map<String, Plugin> pluginByPid = loadPluginsByPid();
        for (RoutePackage.RouteNode node : flat) {
            Long routeId = idByName.get(node.routeName());
            if (routeId == null) continue;
            wireConditions(routeId, node, idByName, targetEnv, errors);
            wireBindings(routeId, node, pluginByPid, errors);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("environment", targetEnv);
        result.put("package_environment", packageEnvironmentOf(pkg));
        result.put("total", flat.size());
        result.put("created", created);
        result.put("updated", updated);
        result.put("skipped", skipped);
        result.put("errors", errors);
        return result;
    }

    private void wireConditions(Long routeId, RoutePackage.RouteNode node,
                                Map<String, Long> idByName, String environment,
                                List<Map<String, Object>> errors) {
        if (node.conditions() == null) return;
        for (RoutePackage.ConditionNode c : node.conditions()) {
            Long targetId = idByName.get(c.targetRouteKey());
            if (targetId == null) {
                // 条件目标与环境约束一致：只在目标环境内找（跨环境引用视为目标缺失）
                Route target = findByNameInEnv(c.targetRouteKey(), environment);
                targetId = target != null ? target.getId() : null;
            }
            if (targetId == null) {
                errors.add(Map.of("route_name", node.routeName(),
                        "message", "条件目标路由不存在: " + c.targetRouteKey()));
                continue;
            }
            RouteCondition cond = RouteCondition.builder()
                    .routeId(routeId)
                    .conditionType(c.conditionType())
                    .operator(c.operator())
                    .conditionKey(c.conditionKey())
                    .conditionValue(c.conditionValue())
                    .targetRouteId(targetId)
                    .priority(c.priority() != null ? c.priority() : 0)
                    .build();
            conditionMapper.insert(cond);
        }
    }

    private void wireBindings(Long routeId, RoutePackage.RouteNode node,
                              Map<String, Plugin> pluginByPid, List<Map<String, Object>> errors) {
        if (node.plugins() == null) return;
        int order = 0;
        // S24-B6（F 步评审遗留）：同一节点（同一路由）同一插件的重复绑定条目跳过第二条
        // ——判重键 = 插件行主键（uk_binding_route_plugin 的唯一键口径），重复条记入既有
        // errors 并 continue（不撞唯一索引、不整包失败）
        java.util.Set<Long> seenPluginRowIds = new java.util.HashSet<>();
        for (RoutePackage.PluginNode p : node.plugins()) {
            Plugin plugin = pluginByPid.get(p.pluginId());
            if (plugin == null) {
                errors.add(Map.of("route_name", node.routeName(),
                        "message", "插件不存在: " + p.pluginId()));
                continue;
            }
            if (!seenPluginRowIds.add(plugin.getId())) {
                errors.add(Map.of("route_name", node.routeName(),
                        "message", "插件 " + p.pluginId() + " 重复绑定同一路由（该条已跳过）"));
                continue;
            }
            // S24-B3 A2：binding_config 必须是 JSON 对象（与共享段 / 绑定端点 /
            // 路由创建更新同口径 BindingConfigs）——导入不整包失败：
            // 该条记入既有 errors 列表并跳过（不插绑定行），其余条目照常落
            if (!BindingConfigs.isObjectOrNull(p.bindingConfig())) {
                errors.add(Map.of("route_name", node.routeName(),
                        "message", "插件 " + p.pluginId()
                                + " 的 binding_config 必须是 JSON 对象（该条已跳过）"));
                continue;
            }
            // S20-B3 AssignmentInOperand：序号自增移出构建器链表达式（原 order++ 在三元内）
            Integer sortOrder = p.sortOrder() != null ? p.sortOrder() : order;
            if (p.sortOrder() == null) {
                order++;
            }
            RoutePluginBinding binding = RoutePluginBinding.builder()
                    .routeId(routeId)
                    .pluginId(plugin.getId())
                    .sortOrder(sortOrder)
                    .bindingConfig(p.bindingConfig() != null ? p.bindingConfig() : "{}")
                    .build();
            bindingMapper.insert(binding);
        }
    }

    // ==================== 预检 ====================


    /**
     * S18-B4 导入包结构校验（docs/archive/ui-v2/实施契约.md §16.1）：importRoutes 与
     * validateImport 同一入口（预检拒收的，正式导入必然拒收）。口径复用创建侧：
     * 名称 {@link RouteBatchService#NAME_PATTERN}、路径 {@code ^/\S+$}、上游
     * {@code ^https?://\S+$}；嵌套深度 ≤ {@link GatewayConstants#MAX_DISPATCH_DEPTH}（5）、
     * 包内路由总数 ≤ {@link #MAX_PACKAGE_ROUTES}（200）。任一违规 → 10100 整单拒收。
     */
    static final int MAX_PACKAGE_ROUTES = 200;

    public void checkPackageStructure(RoutePackage pkg) {
        if (pkg == null || pkg.routes() == null || pkg.routes().isEmpty()) {
            throw new ApiException(ApiCode.PARAM_ERROR, "导入包不能为空");
        }
        int[] count = {0};
        walkStructure(pkg.routes(), 1, count);
    }

    private void walkStructure(List<RoutePackage.RouteNode> nodes, int depth, int... count) {
        if (nodes == null || nodes.isEmpty()) {
            return;
        }
        if (depth > GatewayConstants.MAX_DISPATCH_DEPTH) {
            throw new ApiException(ApiCode.PARAM_ERROR,
                    "导入包分发嵌套深度超限（≤" + GatewayConstants.MAX_DISPATCH_DEPTH + "）");
        }
        for (RoutePackage.RouteNode node : nodes) {
            if (node == null) {
                continue;
            }
            count[0]++;
            if (count[0] > MAX_PACKAGE_ROUTES) {
                throw new ApiException(ApiCode.PARAM_ERROR,
                        "导入包路由数量超上限（≤" + MAX_PACKAGE_ROUTES + "）");
            }
            // D-06：名称校验与创建侧对齐（支持域名/路径/上游地址形态，如 api.example.com、*.demo.example.com、/api/user/**）
            if (node.routeName() == null || node.routeName().isBlank()
                    || node.routeName().length() > 255
                    || node.routeName().chars().anyMatch(Character::isWhitespace)) {
                throw new ApiException(ApiCode.PARAM_ERROR,
                        "导入包路由名称不合法（不能为空、不含空白且不超过 255 字符）: " + node.routeName());
            }
            if (node.routeType() == null
                    || (!"DISPATCH".equals(node.routeType()) && !"BACKEND".equals(node.routeType()))) {
                throw new ApiException(ApiCode.PARAM_ERROR,
                        "导入包路由类型不合法（仅支持 DISPATCH/BACKEND）: " + node.routeType());
            }
            if (node.path() != null && !node.path().isBlank() && !node.path().matches("^/\\S+$")) {
                throw new ApiException(ApiCode.PARAM_ERROR,
                        "导入包路由路径不合法（须以 / 开头且不含空白）: " + node.path());
            }
            if (node.upstreamUrl() != null && !node.upstreamUrl().isBlank()
                    && !node.upstreamUrl().matches("^https?://\\S+$")) {
                throw new ApiException(ApiCode.PARAM_ERROR,
                        "导入包上游地址不合法（须为 http:// 或 https:// 开头）: " + node.upstreamUrl());
            }
            // S18-B2：入库前对上游做出站黑名单检查（link-local/云元数据 → 10100）
            upstreamPolicy.check(node.upstreamUrl());
            walkStructure(node.children(), depth + 1, count);
        }
    }

    public Map<String, Object> validateImport(RoutePackage pkg) {
        return validateImport(pkg, null);
    }

    /**
     * 预检（P2-2 多环境）：返回体新增 {@code environment}（目标环境，缺省 default）
     * 与 {@code package_environment}（包内指纹，旧包为 default）；conflicts 按
     * 目标环境内同名比对——环境不同的同名路由不冲突，将按新增处理。
     *
     * <p>S13-B2：新增 {@code invalid_definitions}——包内 SCG 定义串的结构校验结果
     *（空/超长/多个 Path= / {@code path} 与 {@code Path=} 不一致等，口径与正式导入
     * 完全一致），每条为可读文案（含路由名）；非空 → is_valid=false。</p>
     */
    public Map<String, Object> validateImport(RoutePackage pkg, String targetEnvironment) {
        // S18-B4：结构与字段口径校验（与正式导入同一入口）
        checkPackageStructure(pkg);
        String targetEnv = RouteService.normalizeEnvironment(targetEnvironment);
        List<String> conflicts = new ArrayList<>();
        List<String> missingPlugins = new ArrayList<>();
        List<String> missingTargets = new ArrayList<>();
        List<String> cycleWarnings = new ArrayList<>();
        List<String> invalidDefinitions = new ArrayList<>();

        if (pkg == null || pkg.routes() == null) {
            return Map.of("is_valid", false, "conflicts", conflicts,
                    "published_conflicts", List.of(),
                    "missing_plugins", missingPlugins, "missing_targets", missingTargets,
                    "environment", targetEnv,
                    "package_environment", packageEnvironmentOf(pkg),
                    "cycle_warnings", List.of("导入包为空"),
                    "invalid_definitions", List.of());
        }

        List<RoutePackage.RouteNode> flat = new ArrayList<>();
        flatten(pkg.routes(), flat);
        Set<String> namesInPkg = flat.stream().map(RoutePackage.RouteNode::routeName)
                .collect(Collectors.toSet());

        // S16-B2：PUBLISHED 同名显式标注（OVERWRITE 导入将被拒）——预检只提示，
        // 不算 invalid（拒收发生在导入侧，按节点进 errors）
        List<String> publishedConflicts = new ArrayList<>();

        for (RoutePackage.RouteNode node : flat) {
            Route existing = findByNameInEnv(node.routeName(), targetEnv);
            if (existing != null) {
                conflicts.add(node.routeName());
                if ("PUBLISHED".equals(existing.getStatus())) {
                    publishedConflicts.add(node.routeName());
                }
            }
            // S13-B2：SCG 定义串结构校验（与正式导入同一解析器 → 预检结果 = 导入行为）；
            // 收集式——同一节点全部问题一次报全、互不遮蔽（fail-fast 只在正式导入侧）
            String label = node.routeName() == null ? "?" : node.routeName();
            ScgRouteDefinitionSupport.NodeDefinitionReport report = scgSupport.checkDefinitions(
                    label, node.predicates(), node.filters(), node.path());
            invalidDefinitions.addAll(report.problems());
            if (node.plugins() != null) {
                for (RoutePackage.PluginNode p : node.plugins()) {
                    if (findPluginByPid(p.pluginId()) == null && !missingPlugins.contains(p.pluginId())) {
                        missingPlugins.add(p.pluginId());
                    }
                    // S24-B3 A2 逐条校验点：binding_config 非对象在预检里同样标出
                    //（与 missing_plugins 同一不对称口径——预检标 invalid 供用户修正，
                    // 正式导入侧该条记 errors 并跳过、不整包失败）
                    if (!BindingConfigs.isObjectOrNull(p.bindingConfig())) {
                        invalidDefinitions.add(label + ": 插件 " + p.pluginId()
                                + " 的 binding_config 必须是 JSON 对象（导入时该条将跳过）");
                    }
                }
            }
            if (node.conditions() != null) {
                for (RoutePackage.ConditionNode c : node.conditions()) {
                    String key = c.targetRouteKey();
                    if (key == null) continue;
                    if (!namesInPkg.contains(key) && findByNameInEnv(key, targetEnv) == null
                            && !missingTargets.contains(key)) {
                        missingTargets.add(key);
                    }
                }
            }
        }

        // 循环检测：用包内名字构造虚拟 ID 图
        Map<String, Long> virtualIds = new HashMap<>();
        long vid = 1;
        for (RoutePackage.RouteNode node : flat) {
            virtualIds.put(node.routeName(), vid);
            vid++;
        }
        Map<Long, List<RouteCondition>> condMap = new HashMap<>();
        for (RoutePackage.RouteNode node : flat) {
            if (node.conditions() == null) continue;
            Long from = virtualIds.get(node.routeName());
            for (RoutePackage.ConditionNode c : node.conditions()) {
                Long to = virtualIds.get(c.targetRouteKey());
                if (to != null) {
                    condMap.computeIfAbsent(from, k -> new ArrayList<>())
                            .add(RouteCondition.builder().routeId(from).targetRouteId(to).build());
                }
            }
        }
        for (RoutePackage.RouteNode node : flat) {
            Long from = virtualIds.get(node.routeName());
            try {
                routeValidator.validateCyclicReference(from, condMap);
            } catch (CyclicReferenceException e) {
                cycleWarnings.add(node.routeName() + ": " + e.getMessage());
            }
        }

        boolean valid = missingPlugins.isEmpty() && missingTargets.isEmpty()
                && cycleWarnings.isEmpty() && invalidDefinitions.isEmpty();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("is_valid", valid);
        result.put("environment", targetEnv);
        result.put("package_environment", packageEnvironmentOf(pkg));
        result.put("conflicts", conflicts);
        result.put("published_conflicts", publishedConflicts);
        result.put("missing_plugins", missingPlugins);
        result.put("missing_targets", missingTargets);
        result.put("cycle_warnings", cycleWarnings);
        result.put("invalid_definitions", invalidDefinitions);
        return result;
    }

    // ==================== 内部工具 ====================

    /** P2-2 多环境：混合环境导出的顶层指纹值。 */
    public static final String MIXED_ENVIRONMENT = "mixed";

    /** 路由行的有效环境：null/blank 归一 default（向后兼容旧包/存量行；口径在 common）。 */
    private static String environmentOf(Route route) {
        return route == null ? Route.DEFAULT_ENVIRONMENT : Route.environmentOr(route.getEnvironment());
    }

    /** 包内环境指纹：旧包（无该字段）按 default 展示。 */
    private static String packageEnvironmentOf(RoutePackage pkg) {
        if (pkg == null || pkg.environment() == null || pkg.environment().isBlank()) {
            return Route.DEFAULT_ENVIRONMENT;
        }
        return pkg.environment();
    }

    private void flatten(List<RoutePackage.RouteNode> nodes,
                         List<RoutePackage.RouteNode> out) {
        if (nodes == null) return;
        for (RoutePackage.RouteNode node : nodes) {
            out.add(node);
            flatten(node.children(), out);
        }
    }

    /** P2-2 多环境：目标环境内的同名路由（唯一索引 (environment, route_name) 口径）。 */
    private Route findByNameInEnv(String routeName, String environment) {
        if (routeName == null) return null;
        return routeService.getOne(new LambdaQueryWrapper<Route>()
                .eq(Route::getRouteName, routeName)
                .eq(Route::getEnvironment, environment), false);
    }

    private Plugin findPluginByPid(String pluginId) {
        if (pluginId == null) return null;
        return pluginMapper.selectOne(new LambdaQueryWrapper<Plugin>()
                .eq(Plugin::getPluginId, pluginId));
    }

    private Map<String, Plugin> loadPluginsByPid() {
        return pluginMapper.selectList(null).stream()
                .collect(Collectors.toMap(Plugin::getPluginId, p -> p, (a, b) -> a));
    }

    private Route buildRoute(RoutePackage.RouteNode node, NodeScg scg, String environment) {
        return Route.builder()
                .routeName(node.routeName())
                .routeType(node.routeType())
                .host(node.host())
                // S13-B2：包内 predicates 带 Path= 时它是 path 的真相源（解析时已校验一致性）
                .path(scg.path())
                .upstreamUrl(node.upstreamUrl())
                .sortOrder(node.sortOrder() != null ? node.sortOrder() : 0)
                .remark(node.remark())
                // S13-B2：metadata 缺省 {}（旧包/未携带 → JSONB 缺省，不以 null 覆盖）
                .metadata(node.metadata() != null ? node.metadata() : "{}")
                // P2-2 多环境：新建路由落目标环境（旧包/缺省参数 = default）
                .environment(environment)
                .status("DRAFT")
                .build();
    }

    private void applyNode(Route existing, RoutePackage.RouteNode node, NodeScg scg) {
        existing.setRouteType(node.routeType());
        if (node.host() != null) existing.setHost(node.host());
        existing.setPath(scg.path());
        existing.setUpstreamUrl(node.upstreamUrl());
        if (node.sortOrder() != null) existing.setSortOrder(node.sortOrder());
        if (node.remark() != null) existing.setRemark(node.remark());
        // S13-B2：metadata 携带即整体替换（旧包 null = 无 → 既有值不动）
        if (node.metadata() != null) existing.setMetadata(node.metadata());
        // 注意：OVERWRITE 不改变既有路由的 environment（环境迁移不走导入通道）
        existing.setStatus("DRAFT");
    }

    // ==================== S13-B2：包内 SCG 定义解析与落库 ====================

    /**
     * 一个节点的 SCG 定义解析结果：落库 path（Path= 抽取优先）、清洗后的谓词与
     * filter 定义串。
     */
    private record NodeScg(String path, List<String> predicates, List<String> filters) {}

    /**
     * 解析节点内的 SCG 定义串（<b>fail-fast</b>：与预检共用
     * {@link ScgRouteDefinitionSupport#checkDefinitions} 同一份判定规则，取首条问题
     * 10100 整单拒收、零落库——首条错误信息与预检对应条目逐字一致）。
     * 旧包（predicates/filters 为 null）→ 全空、path 取包内 path。
     */
    private NodeScg resolveNodeScg(RoutePackage.RouteNode node) {
        String label = node.routeName() == null ? "?" : node.routeName();
        ScgRouteDefinitionSupport.NodeDefinitionReport report =
                scgSupport.checkDefinitions(label, node.predicates(), node.filters(), node.path());
        if (!report.problems().isEmpty()) {
            throw ScgRouteDefinitionSupport.paramError(report.problems().get(0));
        }
        // 无 Path= 时 path 取包内 path（旧包形态）；有 Path= 时报告里的即真相源
        String path = report.path() != null ? report.path() : node.path();
        return new NodeScg(path, report.predicates(), report.filters());
    }

    /**
     * 把节点的谓词/过滤器定义串落到路由上（新建 = 插行；OVERWRITE = 删旧插新整体替换，
     * 复用 PATCH 的 {@code replacePredicates}/{@code replaceFilters}，sort_order 从 0）。
     * 旧包（字段 null = 无）不动既有 SCG 行。
     */
    private void wireScgDefinitions(Long routeId, RoutePackage.RouteNode node, NodeScg scg) {
        if (node.predicates() != null) {
            routeScgService.replacePredicates(routeId, scg.predicates());
        }
        if (node.filters() != null) {
            routeScgService.replaceFilters(routeId, scg.filters());
        }
    }

    private void clearChildren(Long routeId) {
        conditionMapper.delete(new LambdaQueryWrapper<RouteCondition>()
                .eq(RouteCondition::getRouteId, routeId));
        bindingMapper.delete(new LambdaQueryWrapper<RoutePluginBinding>()
                .eq(RoutePluginBinding::getRouteId, routeId));
    }
}
