package fun.commons.gateway4j.admin.controller;

import com.fasterxml.jackson.databind.JsonNode;
import fun.commons.framework4j.accesstoken.annotation.RequiresToken;
import fun.commons.framework4j.accesstoken.context.TokenContext;
import fun.commons.framework4j.audit.annotation.Auditable;
import fun.commons.framework4j.ratelimit.annotation.RateLimit;
import fun.commons.framework4j.web.ApiResponse;
import fun.commons.gateway4j.admin.service.ConfigSyncStatusService;
import fun.commons.gateway4j.admin.service.RouteBindingService;
import fun.commons.gateway4j.admin.service.RouteService;
import fun.commons.gateway4j.admin.service.ScgRouteDefinitionSupport;
import fun.commons.gateway4j.admin.service.ShadowCheckService;
import fun.commons.gateway4j.admin.service.UpstreamHealthProbe;
import fun.commons.gateway4j.common.constant.ErrorCode;
import fun.commons.gateway4j.common.exception.BusinessException;
import fun.commons.gateway4j.common.exception.CyclicReferenceException;
import fun.commons.gateway4j.common.exception.DepthExceededException;
import fun.commons.gateway4j.common.model.Route;
import fun.commons.gateway4j.common.model.RouteCondition;
import fun.commons.gateway4j.common.model.RoutePluginBinding;
import fun.commons.gateway4j.admin.validation.ValidBackendRouteCreate;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 路由核心域端点：CRUD / 详情 / 生命周期（发布·下线·复制）/ 分发条件 / 插件绑定 /
 * 画布 / 版本快照 / 环境间 diff / 创建前校验。S20-B4 CP3 按职责拆分后本类只留
 * 单路由的读写与状态机；批量建/批量动作见 {@link RouteBulkController}，
 * 导入/导出/快照/回滚见 {@link RouteTransferController}，SCG 诊断与上游探测见
 * {@link RouteDiagnosisController}。URL 与方法签名一个不变（四个类共用
 * {@code @RequestMapping("/v1/routes")}），每方法的 {@code @Auditable} /
 * {@code @RateLimit} / 参数注解原样保留。
 */
@RestController
@RequestMapping("/v1/routes")
@RequiresToken("BEARER")
public class RouteController {

    private final RouteService routeService;
    private final RouteBindingService routeBindingService;
    private final ConfigSyncStatusService configSyncStatusService;
    /** S13-B3：列表树/详情的 shadow_warnings（逻辑单源；null 容忍——旧测试桩可不带）。 */
    private final ShadowCheckService shadowCheckService;
    /** D6：删路由时同步清理 Redis gateway4j:upstream:health 对应 field（可选注入，兼容旧测试桩）。 */
    @Autowired(required = false)
    private UpstreamHealthProbe upstreamHealthProbe;

    private final ScgRouteDefinitionSupport scgSupport = new ScgRouteDefinitionSupport();

    @Autowired
    public RouteController(RouteService routeService,
                           RouteBindingService routeBindingService,
                           ConfigSyncStatusService configSyncStatusService,
                           ShadowCheckService shadowCheckService) {
        this.routeService = routeService;
        this.routeBindingService = routeBindingService;
        this.configSyncStatusService = configSyncStatusService;
        this.shadowCheckService = shadowCheckService;
    }

    @GetMapping
    public List<Map<String, Object>> listRoutes(@RequestParam(name = "route_type", required = false) String routeType,
                                                @RequestParam(required = false) String status,
                                                @RequestParam(required = false) String keyword,
                                                @RequestParam(required = false) String tag,
                                                @RequestParam(required = false) String environment) {
        List<Map<String, Object>> tree = routeService.listRouteTree(routeType, status, keyword, tag, environment);
        // S13-B3：树节点补 shadow_warnings（键恒存在；已发布 BACKEND 才非空）。
        // null 容忍：旧测试桩（无该服务）跳过，其余行为不变。
        if (shadowCheckService != null) {
            shadowCheckService.attachToTree(tree);
        }
        return tree;
    }

    /** 路由详情（修复 D3：前端编辑回显依赖此接口）。 */
    @GetMapping("/{id}")
    public Route getRoute(@PathVariable Long id) {
        Route route = routeService.getById(id);
        if (route == null) {
            throw new BusinessException(ErrorCode.ROUTE_NOT_FOUND);
        }
        // S13-B1：详情带出 SCG 谓词与 filter 定义串（Route.predicates/filters 瞬态字段，
        // 装载收拢在 RouteScgService；其它返回 Route 的端点不填充、字段保持 null）
        routeService.fillScgDefinitions(route);
        // S13-B3：详情补 shadow_warnings（仅已发布 BACKEND 非空，其余空数组、键恒存在；
        // 旧构造（测试桩）不带该服务时跳过）
        if (shadowCheckService != null) {
            route.setShadowWarnings(shadowCheckService.warningsForRoute(route));
        }
        return route;
    }

    /**
     * OPT-6：per-route 同步状态 = 全局网关水位（{@link ConfigSyncStatusService#readSyncStatus()}）
     * + 该路由行 config_version 现值。in_sync 沿用全局口径不做 per-route 版本比较
     * （route_config_version 是「该行上次发布时的版本」，与全局水位天然不等，
     * 任一路由发布即抬全局版本——OPT-6 裁决）。
     */
    @GetMapping("/{id}/sync-status")
    public ApiResponse<Map<String, Object>> routeSyncStatus(@PathVariable Long id) {
        Route route = routeService.getById(id);
        if (route == null) {
            throw new BusinessException(ErrorCode.ROUTE_NOT_FOUND);
        }
        Map<String, Object> status = configSyncStatusService.readSyncStatus();
        // gateway 可为 null（available=false 降级）→ LinkedHashMap 拼装（Map.of 拒 null value）
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("route_id", id);
        data.put("route_config_version", route.getConfigVersion());
        data.putAll(status);
        return ApiResponse.success(data);
    }

    @RateLimit(limit = 30, window = "1m", scope = "ip")
    @PostMapping
    @Auditable(action = "CREATE_ROUTE", targetType = "ROUTE")
    public Route createRoute(@Valid @RequestBody RouteCreateRequest request) {
        String host = request.host() != null && !request.host().isBlank() ? request.host().trim() : null;
        String resolvedName = request.routeName() != null && !request.routeName().isBlank()
                ? request.routeName().trim()
                : defaultRouteName(request.routeType(), host, request.path(), request.upstreamUrl());
        String metadataJson = request.metadata() != null
                ? scgSupport.parseMetadataObject(request.metadata())
                : "{}";
        Route route = Route.builder()
                .routeName(resolvedName)
                .routeType(request.routeType())
                .host(host)
                .path(request.path())
                .upstreamUrl(request.upstreamUrl())
                .parentRouteId(request.parentRouteId())
                .sortOrder(request.sortOrder() != null ? request.sortOrder() : 1)
                .remark(request.remark())
                .tags(request.tags() != null ? request.tags() : "")
                .metadata(metadataJson)
                // P2-2 多环境：可选 environment，缺省由 RouteService 归一为 default
                .environment(request.environment())
                .build();
        // D-08：POST 创建同步支持可选 predicates / filters（与 PATCH 同口径校验并落库，杜绝静默丢配置）
        if (request.predicates() != null) {
            List<String> predicates = scgSupport.sanitizeDefinitions(request.predicates());
            for (String def : predicates) {
                scgSupport.requireDefinitionLength(resolvedName, def, "谓词");
            }
            route.setPredicates(predicates);
        }
        if (request.filters() != null) {
            List<String> filters = scgSupport.sanitizeDefinitions(request.filters());
            for (String def : filters) {
                scgSupport.requireDefinitionLength(resolvedName, def, "过滤器");
            }
            route.setFilters(filters);
        }
        Route created = routeService.createRouteWithBindings(route, request.conditions(),
                toBindings(request.bindings(), request.pluginIds()));
        routeService.fillScgDefinitions(created);
        return created;
    }

    @RateLimit(limit = 30, window = "1m", scope = "ip")
    @PatchMapping("/{id}")
    @Auditable(action = "UPDATE_ROUTE", targetType = "ROUTE", targetIdSpel = "#id")
    public Route updateRoute(@PathVariable Long id, @Valid @RequestBody RouteUpdateRequest request) {
        // P1-5 乐观锁：expected_version 可缺省（不校验，兼容旧调用）；携带且 ≠ 当前
        // config_version → 10402（与 ApiCode.STATE_CONFLICT 同码，语义即状态冲突）。
        // 画布「应用到路由树」（/canvas/apply）走 diff 流、天然并发安全，豁免不校验。
        if (request.expectedVersion() != null) {
            Route current = routeService.getById(id);
            if (current != null) {
                long currentVersion = current.getConfigVersion() != null ? current.getConfigVersion() : 0L;
                if (request.expectedVersion() != currentVersion) {
                    throw new BusinessException(ErrorCode.ROUTE_VERSION_CONFLICT);
                }
            }
        }
        Route route = new Route();
        route.setId(id);
        // T1 修复（H7a 发现的既有隐蔽缺陷）：先抵消 Lombok @Builder.Default 在
        // new Route() 时注入的默认值（status=DRAFT、sort_order=0、tags=""、
        // config_version=0、environment=default），让「null = 请求未携带」语义成立
        // ——否则 PATCH 只改备注会把 OFFLINE 路由静默重置为 DRAFT，并把
        // sort_order/tags/config_version 踩成默认值。服务层再做白名单拷贝兜底。
        route.setStatus(null);
        route.setSortOrder(null);
        route.setTags(null);
        route.setConfigVersion(null);
        // S13-B1：metadata 同为 @Builder.Default 字段（new Route() 时已带 "{}"）——
        // 不置 null 会让每次 PATCH 都把既有 metadata 踩成 "{}"（MyBatis-Plus 只跳过 null）。
        // 归一后的值由 applyScgDefinitionPatch 在请求确实携带时写回。
        route.setMetadata(null);
        if (request.routeName() != null) route.setRouteName(request.routeName());
        if (request.host() != null) route.setHost(request.host().trim());
        if (request.path() != null) route.setPath(request.path());
        if (request.upstreamUrl() != null) route.setUpstreamUrl(request.upstreamUrl());
        if (request.parentRouteId() != null) route.setParentRouteId(request.parentRouteId());
        if (request.sortOrder() != null) route.setSortOrder(request.sortOrder());
        if (request.remark() != null) route.setRemark(request.remark());
        if (request.tags() != null) route.setTags(request.tags());
        // P2-2 多环境：不携带 environment = 维持既有环境不变。必须显式置 null——
        // Route 的 @Builder.Default 字段在 new Route() 时已带 "default"，不置 null
        // 会让 updateById 把既有环境踩回 default（MyBatis-Plus 只跳过 null 字段）。
        route.setEnvironment(request.environment());
        // S13-B1：可选 predicates/filters/metadata 改写（null = 未携带不动；携带 = 整体
        // 替换）。校验与 Path= 抽取在此前置拒收（10100，与 batch 同口径），归一结果
        // 挂 patch 实体由服务层在同一事务里替换落库。
        applyScgDefinitionPatch(id, route, request);
        routeService.updateRouteWithBindings(route, request.conditions(),
                toBindings(request.bindings(), request.pluginIds()));
        Route updated = routeService.getById(id);
        // S13-B1：PATCH 响应带填充后的 predicates/filters
        routeService.fillScgDefinitions(updated);
        return updated;
    }

    /**
     * S13-B1：PATCH 的 SCG 定义串归一（结构校验前置拒收，口径 = batch 的
     * {@link ScgRouteDefinitionSupport}，10100）：
     * <ul>
     *   <li><b>predicates</b>：清洗（去空白丢空串）→ 长度校验 → Path= 抽取。携带时
     *       Path= 是 path 的唯一真相源：抽取结果写回 patch.path（无 Path= 落 null，
     *       服务层据此显式清除既有 path）；请求同时携带 path 且与抽取结果不一致 →
     *       10100「路径请只通过 Path= 谓词表达」；只带 path 不带 predicates 维持现状
     *       （只改 path，谓词不动）。携带 [] = 谓词清空。S13-B2 护栏：抽取结果为 null
     *       且目标是 DISPATCH 路由 → 10100 拒收（分发路由没有路径时永远无法命中；
     *       BACKEND 允许无 Path=，SCG 原生语义）。</li>
     *   <li><b>filters</b>：清洗 + 长度校验，与 batch 同口径；写入侧不做语义校验
     *       （未知过滤器名由引擎装配期兜底）。</li>
     *   <li><b>metadata</b>：须为 JSON object（接受 JSON 对象或内容为对象的 JSON
     *       字符串）→ 紧凑 JSON 串；非法 → 10100。</li>
     * </ul>
     */
    private void applyScgDefinitionPatch(Long routeId, Route patch, RouteUpdateRequest request) {
        // 错误文案的路由标识：PATCH 时点无现成路由名（避免为文案多查一次库），用 id 表述
        String routeLabel = String.valueOf(routeId);
        if (request.predicates() != null) {
            List<String> predicates = scgSupport.sanitizeDefinitions(request.predicates());
            for (String definition : predicates) {
                scgSupport.requireDefinitionLength(routeLabel, definition, "谓词");
            }
            ScgRouteDefinitionSupport.PathExtraction extraction =
                    scgSupport.extractPath(routeLabel, predicates);
            if (request.path() != null && !request.path().equals(extraction.path())) {
                throw ScgRouteDefinitionSupport.paramError("路径请只通过 Path= 谓词表达"
                        + "（path 与 Path= 同时携带且不一致：" + request.path()
                        + " ≠ " + extraction.path() + "）");
            }
            // S13-B2 护栏：DISPATCH 路由的 path 不可被 PATCH 变成 null（去掉 Path= 谓词）
            // ——分发路由没有路径时永远无法命中。BACKEND 允许无 Path=（SCG 原生语义：
            // 只靠 Host 等谓词匹配）。path 为 null 且请求未携 path 的情形已被上面的
            // 一致性校验拦下，能走到这里的 null 即「无 Path=」。
            if (extraction.path() == null) {
                Route current = routeService.getById(routeId);
                if (current != null && "DISPATCH".equals(current.getRouteType())) {
                    throw ScgRouteDefinitionSupport.paramError("路由 " + routeLabel
                            + " 是分发路由：去掉 Path= 谓词后没有匹配路径，永远无法命中，"
                            + "拒收（分发路由的路径必须由 Path= 谓词表达）");
                }
            }
            // Path= 是 path 的唯一真相源：抽取结果（含 null = 无 Path=）写回 patch.path
            patch.setPath(extraction.path());
            patch.setPredicates(extraction.remainingPredicates());
        }
        if (request.filters() != null) {
            List<String> filters = scgSupport.sanitizeDefinitions(request.filters());
            for (String definition : filters) {
                scgSupport.requireDefinitionLength(routeLabel, definition, "filter");
            }
            patch.setFilters(filters);
        }
        if (request.metadata() != null) {
            patch.setMetadata(scgSupport.parseMetadataObject(request.metadata()));
        }
    }

    private List<RouteService.BindingInput> toBindings(List<BindingRequest> bindings, List<Long> pluginIds) {
        if (bindings != null) {
            return bindings.stream()
                    .map(b -> new RouteService.BindingInput(b.pluginId(), b.bindingConfig()))
                    .toList();
        }
        if (pluginIds != null) {
            return pluginIds.stream()
                    .map(id -> new RouteService.BindingInput(id, "{}"))
                    .toList();
        }
        return null;
    }

    @RateLimit(limit = 30, window = "1m", scope = "ip")
    @DeleteMapping("/{id}")
    @Auditable(action = "DELETE_ROUTE", targetType = "ROUTE", targetIdSpel = "#id")
    public void deleteRoute(@PathVariable Long id) {
        routeService.deleteRoute(id);
        if (upstreamHealthProbe != null) {
            upstreamHealthProbe.evictRoute(id);
        }
    }

    @RateLimit(limit = 30, window = "1m", scope = "ip")
    @PostMapping("/{id}/publish")
    @Auditable(action = "PUBLISH_ROUTE", targetType = "ROUTE", targetIdSpel = "#id")
    public Route publishRoute(@PathVariable Long id,
                              @RequestBody(required = false) PublishRequest request) {
        // 可选 change_description 随方法参数被 framework4j-audit 切面（logArgs 默认 true）
        // 序列化进审计行 args_json，不带 body 的旧调用完全兼容。
        routeService.publishRoute(id,
                request != null ? request.changeDescription() : null,
                resolveActor());
        return routeService.getById(id);
    }

    @RateLimit(limit = 30, window = "1m", scope = "ip")
    @PostMapping("/{id}/offline")
    @Auditable(action = "OFFLINE_ROUTE", targetType = "ROUTE", targetIdSpel = "#id")
    public Route offlineRoute(@PathVariable Long id) {
        routeService.offlineRoute(id, resolveActor());
        return routeService.getById(id);
    }

    /** 从现有身份设施取登录名；开放 API/系统内部调用等无登录态时归 system。 */
    private String resolveActor() {
        try {
            Object username = TokenContext.getClaim("username");
            return username != null && !String.valueOf(username).isBlank()
                    ? String.valueOf(username) : "system";
        } catch (Exception e) {
            return "system";
        }
    }

    @PostMapping("/validate")
    public Map<String, Object> validateRoute(@RequestBody RouteValidateRequest request) {
        try {
            routeService.validateRoute(request.routeId(), request.conditions());
            return Map.of("is_valid", true, "errors", List.of());
        } catch (CyclicReferenceException e) {
            return Map.of("is_valid", false, "errors", List.of(
                    Map.of("error_code", "CYCLIC_REFERENCE",
                            "message", e.getMessage(),
                            "route_id", request.routeId() != null ? String.valueOf(request.routeId()) : null)
            ));
        } catch (DepthExceededException e) {
            return Map.of("is_valid", false, "errors", List.of(
                    Map.of("error_code", "DEPTH_EXCEEDED",
                            "message", e.getMessage(),
                            "route_id", request.routeId() != null ? String.valueOf(request.routeId()) : null)
            ));
        }
    }

    // ==================== 路由复制 ====================

    /** 深复制（含 conditions/bindings/tags，不含画布）为新 DRAFT 路由，返回新实体。 */
    @RateLimit(limit = 30, window = "1m", scope = "ip")
    @PostMapping("/{id}/duplicate")
    @Auditable(action = "DUPLICATE_ROUTE", targetType = "ROUTE", targetIdSpel = "#id")
    public Route duplicateRoute(@PathVariable Long id) {
        return routeService.duplicateRoute(id);
    }

    @RateLimit(limit = 30, window = "1m", scope = "ip")
    @PostMapping("/{id}/conditions")
    @Auditable(action = "ADD_CONDITION", targetType = "ROUTE", targetIdSpel = "#id")
    public RouteCondition addCondition(@PathVariable Long id, @RequestBody RouteCondition condition) {
        return routeService.addCondition(id, condition);
    }

    @RateLimit(limit = 30, window = "1m", scope = "ip")
    @PutMapping("/{id}/conditions/{condId}")
    @Auditable(action = "UPDATE_CONDITION", targetType = "ROUTE", targetIdSpel = "#id")
    public RouteCondition updateCondition(@PathVariable Long id, @PathVariable Long condId,
                                          @RequestBody RouteCondition patch) {
        return routeService.updateCondition(id, condId, patch);
    }

    @RateLimit(limit = 30, window = "1m", scope = "ip")
    @DeleteMapping("/{id}/conditions/{condId}")
    @Auditable(action = "DELETE_CONDITION", targetType = "ROUTE", targetIdSpel = "#id")
    public void deleteCondition(@PathVariable Long id, @PathVariable Long condId) {
        routeService.deleteCondition(id, condId);
    }

    @GetMapping("/{id}/children")
    public List<Route> listChildren(@PathVariable Long id) {
        return routeService.listChildren(id);
    }

    @RateLimit(limit = 30, window = "1m", scope = "ip")
    @PutMapping("/sort")
    @Auditable(action = "SORT_ROUTES", targetType = "ROUTE")
    public void sortRoutes(@RequestBody SortRoutesRequest request) {
        routeService.sortRoutes(request.routeIds());
    }

    @GetMapping("/{id}/plugins")
    public List<Map<String, Object>> listBindings(@PathVariable Long id) {
        return routeBindingService.listBindings(id);
    }

    @RateLimit(limit = 30, window = "1m", scope = "ip")
    @PostMapping("/{id}/plugins")
    @Auditable(action = "BIND_PLUGIN", targetType = "ROUTE", targetIdSpel = "#id")
    public RoutePluginBinding bindPlugin(@PathVariable Long id, @RequestBody BindPluginRequest request) {
        return routeBindingService.bindPlugin(id, request.pluginId(), request.bindingConfig());
    }

    @RateLimit(limit = 30, window = "1m", scope = "ip")
    @PutMapping("/{id}/plugins/{bindingId}")
    @Auditable(action = "UPDATE_BINDING", targetType = "ROUTE", targetIdSpel = "#id")
    public RoutePluginBinding updateBinding(@PathVariable Long id, @PathVariable Long bindingId,
                                            @RequestBody UpdateBindingRequest request) {
        return routeBindingService.updateBinding(id, bindingId, request.bindingConfig(), request.sortOrder());
    }

    @RateLimit(limit = 30, window = "1m", scope = "ip")
    @DeleteMapping("/{id}/plugins/{bindingId}")
    @Auditable(action = "UNBIND_PLUGIN", targetType = "ROUTE", targetIdSpel = "#id")
    public void unbindPlugin(@PathVariable Long id, @PathVariable Long bindingId) {
        routeBindingService.unbindPlugin(id, bindingId);
    }

    @RateLimit(limit = 30, window = "1m", scope = "ip")
    @PutMapping("/{id}/plugins/sort")
    @Auditable(action = "SORT_ROUTE_PLUGINS", targetType = "ROUTE", targetIdSpel = "#id")
    public void sortRoutePlugins(@PathVariable Long id, @RequestBody SortBindingsRequest request) {
        // S23-B4a：body 只认 binding_ids（旧客户端多带的 plugin_phase 由 Jackson 忽略）
        routeBindingService.sortBindings(id, request.bindingIds());
    }

    @GetMapping("/{id}/plugin-chain")
    public Map<String, Object> getPluginChain(@PathVariable Long id) {
        return routeBindingService.getPluginChain(id);
    }

    private static String defaultRouteName(String routeType, String host, String path, String upstreamUrl) {
        String candidate = null;
        if ("BACKEND".equals(routeType)) {
            candidate = upstreamUrl != null && !upstreamUrl.isBlank() ? upstreamUrl.trim() : null;
        } else if ("DISPATCH".equals(routeType)) {
            if (host != null && !host.isBlank()) {
                candidate = host.trim();
            } else if (path != null && !path.isBlank()) {
                candidate = path.trim();
            }
        }
        if (candidate != null && candidate.length() > 255) {
            return candidate.substring(0, 255);
        }
        return candidate;
    }

    @ValidBackendRouteCreate
    public record RouteCreateRequest(
            @Size(max = 255, message = "名称最长 255 字符")
            String routeName,
            @NotBlank(message = "路由类型不能为空")
            @Pattern(regexp = "^(DISPATCH|BACKEND)$", message = "路由类型仅支持 DISPATCH/BACKEND")
            String routeType,
            @Pattern(regexp = "^/\\S+$", message = "路径须以 / 开头且不含空白字符")
            String path,
            @Pattern(regexp = "^https?://\\S+$", message = "上游地址须为 http:// 或 https:// 开头的 URL")
            String upstreamUrl,
            Long parentRouteId,
            // S16-B3-3：与 PATCH/batch 统一为 @Min(0)——SCG order 缺省 0、引擎排序
            // null 归 0 升序（DynamicRouteLocator）、种子路由也有 0；旧 @Min(1) 是
            // 历史遗留的不对称（POST 缺省仍落 1，见 createRoute）
            @Min(value = 0, message = "排序值最小为 0")
            @Max(value = 9999, message = "排序值最大为 9999")
            Integer sortOrder,
            @Size(max = 200, message = "备注最长 200 字符")
            String remark,
            @Size(max = 200, message = "标签最长 200 字符")
            String tags,
            @Pattern(regexp = "^[a-z0-9_-]{1,20}$", message = "环境标识须为 1-20 位小写字母、数字、下划线或中划线")
            String environment,
            List<RouteCondition> conditions,
            List<Long> pluginIds,
            List<BindingRequest> bindings,
            @Size(max = 255, message = "域名最长 255 字符")
            @Pattern(regexp = "^(\\*|(\\*\\.)?[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?(?:\\.[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?)*(?::\\d{1,5})?)$",
                    message = "域名格式不合法（支持 *、*.example.com 或合法域名/主机名）")
            String host,
            JsonNode metadata,
            List<String> predicates,
            List<String> filters
    ) {
        public RouteCreateRequest(String routeName, String routeType, String path, String upstreamUrl,
                                  Long parentRouteId, Integer sortOrder, String remark, String tags,
                                  String environment, List<RouteCondition> conditions,
                                  List<Long> pluginIds, List<BindingRequest> bindings) {
            this(routeName, routeType, path, upstreamUrl, parentRouteId, sortOrder, remark, tags,
                    environment, conditions, pluginIds, bindings, null, null, null, null);
        }

        public RouteCreateRequest(String routeName, String routeType, String path, String upstreamUrl,
                                  Long parentRouteId, Integer sortOrder, String remark, String tags,
                                  String environment, List<RouteCondition> conditions,
                                  List<Long> pluginIds, List<BindingRequest> bindings, String host) {
            this(routeName, routeType, path, upstreamUrl, parentRouteId, sortOrder, remark, tags,
                    environment, conditions, pluginIds, bindings, host, null, null, null);
        }

        public RouteCreateRequest(String routeName, String routeType, String path, String upstreamUrl,
                                  Long parentRouteId, Integer sortOrder, String remark, String tags,
                                  String environment, List<RouteCondition> conditions,
                                  List<Long> pluginIds, List<BindingRequest> bindings,
                                  String host, JsonNode metadata) {
            this(routeName, routeType, path, upstreamUrl, parentRouteId, sortOrder, remark, tags,
                    environment, conditions, pluginIds, bindings, host, metadata, null, null);
        }
    }

    /**
     * PATCH 路由请求体（所有字段可选，null = 未携带不改既有值）。
     *
     * <p>S13-B1 新增可选 {@code predicates}/{@code filters}/{@code metadata}
     * （SCG 谓词/过滤器定义串与 JSONB 元数据的改写入口；校验口径 = batch，
     * 见 {@link ScgRouteDefinitionSupport} 与 RouteBatchService）；
     * {@code sortOrder} 的 {@code @Min} 同步放宽为 0（SCG order 缺省 0、batch
     * 缺省即 0、种子路由也有 0）。</p>
     */
    public record RouteUpdateRequest(
            @Size(max = 255, message = "名称最长 255 字符")
            String routeName,
            @Pattern(regexp = "^/\\S+$", message = "路径须以 / 开头且不含空白字符")
            String path,
            @Pattern(regexp = "^https?://\\S+$", message = "上游地址须为 http:// 或 https:// 开头的 URL")
            String upstreamUrl,
            Long parentRouteId,
            @Min(value = 0, message = "排序值最小为 0")
            @Max(value = 9999, message = "排序值最大为 9999")
            Integer sortOrder,
            @Size(max = 200, message = "备注最长 200 字符")
            String remark,
            @Size(max = 200, message = "标签最长 200 字符")
            String tags,
            @Pattern(regexp = "^[a-z0-9_-]{1,20}$", message = "环境标识须为 1-20 位小写字母、数字、下划线或中划线")
            String environment,
            List<RouteCondition> conditions,
            List<Long> pluginIds,
            List<BindingRequest> bindings,
            /** P1-5 乐观锁：可缺省 = 不校验；携带且 ≠ 当前 config_version → 10402。 */
            Long expectedVersion,
            /**
             * S13-B1：SCG 原生谓词定义串列表。未携带（null）= 谓词不动；携带 = 整体替换
             * （删旧插新，[] 即清空）。携带时 Path= 谓词是 path 的唯一真相源：抽取结果写回
             * gw_route.path（无 Path= 落 null）；同时携带 path 且与抽取结果不一致 → 10100。
             */
            List<String> predicates,
            /**
             * S13-B1：SCG 原生 filter 定义串列表。未携带 = 不动；携带 = 整体替换。结构校验
             * 与 batch 同口径（去空白丢空串、≤500），写入侧不做语义校验（引擎装配期兜底）。
             */
            List<String> filters,
            /**
             * S13-B1：元数据（JSONB gw_route.metadata）。须为 JSON object（接受 JSON 对象
             * 或内容为 JSON 对象的 JSON 字符串），落紧凑 JSON 串；非法 → 10100。未携带 = 不动。
             */
            JsonNode metadata,
            @Size(max = 255, message = "域名最长 255 字符")
            @Pattern(regexp = "^(\\*|(\\*\\.)?[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?(?:\\.[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?)*(?::\\d{1,5})?)$",
                    message = "域名格式不合法（支持 *、*.example.com 或合法域名/主机名）")
            String host
    ) {
        /**
         * 旧 12 参构造（存量调用方兼容，同 BulkIdsRequest 旧参构造风格）：
         * SCG 谓词/过滤器、metadata 与 host 缺省 = 未携带（不改既有值）。
         */
        public RouteUpdateRequest(String routeName, String path, String upstreamUrl, Long parentRouteId,
                                  Integer sortOrder, String remark, String tags, String environment,
                                  List<RouteCondition> conditions, List<Long> pluginIds,
                                  List<BindingRequest> bindings, Long expectedVersion) {
            this(routeName, path, upstreamUrl, parentRouteId, sortOrder, remark, tags, environment,
                    conditions, pluginIds, bindings, expectedVersion, null, null, null, null);
        }

        public RouteUpdateRequest(String routeName, String path, String upstreamUrl, Long parentRouteId,
                                  Integer sortOrder, String remark, String tags, String environment,
                                  List<RouteCondition> conditions, List<Long> pluginIds,
                                  List<BindingRequest> bindings, Long expectedVersion,
                                  List<String> predicates, List<String> filters, JsonNode metadata) {
            this(routeName, path, upstreamUrl, parentRouteId, sortOrder, remark, tags, environment,
                    conditions, pluginIds, bindings, expectedVersion, predicates, filters, metadata, null);
        }
    }

    public record BindingRequest(Long pluginId, String bindingConfig) {}

    public record RouteValidateRequest(
            Long routeId,
            List<RouteCondition> conditions
    ) {}

    public record SortRoutesRequest(List<Long> routeIds) {}

    public record BindPluginRequest(Long pluginId, String bindingConfig) {}

    public record UpdateBindingRequest(String bindingConfig, Integer sortOrder) {}

    /** S23-B4a：只留 binding_ids（旧客户端的 plugin_phase 由 Jackson 忽略）。 */
    public record SortBindingsRequest(List<Long> bindingIds) {}

    /** P2-4 流程档轻量：发布变更说明（可选——UI 侧必填，API 侧可选，兼容旧调用）。 */
    public record PublishRequest(String changeDescription) {}
}
