package fun.commons.gateway4j.admin.controller;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import fun.commons.framework4j.api.ApiCode;
import fun.commons.framework4j.accesstoken.annotation.RequiresToken;
import fun.commons.framework4j.accesstoken.context.TokenContext;
import fun.commons.framework4j.audit.annotation.Auditable;
import fun.commons.framework4j.ratelimit.annotation.RateLimit;
import fun.commons.framework4j.web.ApiException;
import fun.commons.framework4j.web.ApiResponse;
import fun.commons.gateway4j.admin.service.ConfigSyncStatusService;
import fun.commons.gateway4j.admin.service.ImportSnapshotService;
import fun.commons.gateway4j.admin.service.RouteBatchService;
import fun.commons.gateway4j.admin.service.RouteBindingService;
import fun.commons.gateway4j.admin.service.RouteEnvironmentDiffService;
import fun.commons.gateway4j.admin.service.RouteCanvasApplyService;
import fun.commons.gateway4j.admin.service.RouteCanvasService;
import fun.commons.gateway4j.admin.service.ImportPackageGuard;
import fun.commons.gateway4j.admin.service.RoutePackage;
import fun.commons.gateway4j.admin.service.RouteService;
import fun.commons.gateway4j.admin.service.RouteTransferService;
import fun.commons.gateway4j.admin.service.ScgDiagnoseService;
import fun.commons.gateway4j.admin.service.ScgRouteDefinitionSupport;
import fun.commons.gateway4j.admin.service.ShadowCheckService;
import fun.commons.gateway4j.admin.service.UpstreamHealthProbe;
import fun.commons.gateway4j.admin.service.RouteVersionService;
import fun.commons.gateway4j.common.constant.ErrorCode;
import fun.commons.gateway4j.common.exception.BusinessException;
import fun.commons.gateway4j.common.exception.CyclicReferenceException;
import fun.commons.gateway4j.common.exception.DepthExceededException;
import fun.commons.gateway4j.common.model.Route;
import fun.commons.gateway4j.common.model.RouteCanvas;
import fun.commons.gateway4j.common.model.RouteCondition;
import fun.commons.gateway4j.common.model.RoutePluginBinding;
import fun.commons.gateway4j.common.model.RouteVersion;
import fun.commons.gateway4j.admin.validation.ValidBackendRouteCreate;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

@RestController
@RequestMapping("/v1/routes")
@RequiresToken("BEARER")
public class RouteController {

    private final RouteService routeService;
    private final RouteCanvasService routeCanvasService;
    private final RouteCanvasApplyService routeCanvasApplyService;
    private final RouteBindingService routeBindingService;
    private final RouteTransferService routeTransferService;
    private final ImportSnapshotService importSnapshotService;
    private final RouteEnvironmentDiffService routeEnvironmentDiffService;
    private final RouteVersionService routeVersionService;
    private final ConfigSyncStatusService configSyncStatusService;
    private final RouteBatchService routeBatchService;
    /** S13-B3：SCG 能力清单/定义串校验（引擎支持类缺席时降级 degraded，不假装空数据）。 */
    private final ScgDiagnoseService scgDiagnoseService;
    /** S13-B3：遮蔽诊断（scg-shadow-check 与列表/详情 shadow_warnings 逻辑单源）。 */
    private final ShadowCheckService shadowCheckService;
    /** S15-B3：按需探测上游（upstream-probe 端点委托；与定时探测同源 probe 逻辑）。 */
    private final UpstreamHealthProbe upstreamHealthProbe;
    /** S18-B4：导入包安全门（体积/严格解析/可选 HMAC 签名），@InjectMocks 桩容忍 null。 */
    private final ImportPackageGuard importPackageGuard;

    /**
     * S13-B1：SCG 定义串共享结构校验器（无状态；与 RouteBatchService 同一实例化方式，
     * batch 与 PATCH 两条写路径共用同一套口径，不给存量构造器添参数）。
     */
    private final ScgRouteDefinitionSupport scgSupport = new ScgRouteDefinitionSupport();

    @Autowired
    public RouteController(RouteService routeService, RouteCanvasService routeCanvasService,
                           RouteCanvasApplyService routeCanvasApplyService,
                           RouteBindingService routeBindingService,
                           RouteTransferService routeTransferService,
                           ImportSnapshotService importSnapshotService,
                           RouteEnvironmentDiffService routeEnvironmentDiffService,
                           RouteVersionService routeVersionService,
                           ConfigSyncStatusService configSyncStatusService,
                           RouteBatchService routeBatchService,
                           ScgDiagnoseService scgDiagnoseService,
                           ShadowCheckService shadowCheckService,
                           UpstreamHealthProbe upstreamHealthProbe,
                           ImportPackageGuard importPackageGuard) {
        this.routeService = routeService;
        this.routeCanvasService = routeCanvasService;
        this.routeCanvasApplyService = routeCanvasApplyService;
        this.routeBindingService = routeBindingService;
        this.routeTransferService = routeTransferService;
        this.importSnapshotService = importSnapshotService;
        this.routeEnvironmentDiffService = routeEnvironmentDiffService;
        this.routeVersionService = routeVersionService;
        this.configSyncStatusService = configSyncStatusService;
        this.routeBatchService = routeBatchService;
        this.scgDiagnoseService = scgDiagnoseService;
        this.shadowCheckService = shadowCheckService;
        this.upstreamHealthProbe = upstreamHealthProbe;
        this.importPackageGuard = importPackageGuard == null
                ? new ImportPackageGuard("") : importPackageGuard;
    }

    /** 旧 8 参构造（存量调用方兼容，同 ImportRequest/BulkIdsRequest 旧参构造风格）：
     * 同步状态/batch/SCG 诊断/遮蔽诊断/按需探测服务缺省 null（对应能力在本实例上不可用）。 */
    public RouteController(RouteService routeService, RouteCanvasService routeCanvasService,
                           RouteCanvasApplyService routeCanvasApplyService,
                           RouteBindingService routeBindingService,
                           RouteTransferService routeTransferService,
                           ImportSnapshotService importSnapshotService,
                           RouteEnvironmentDiffService routeEnvironmentDiffService,
                           RouteVersionService routeVersionService) {
        this(routeService, routeCanvasService, routeCanvasApplyService, routeBindingService,
                routeTransferService, importSnapshotService, routeEnvironmentDiffService,
                routeVersionService, null, null, null, null, null, null);
    }

    @GetMapping
    public List<Map<String, Object>> listRoutes(@RequestParam(name = "route_type", required = false) String routeType,
                                                @RequestParam(required = false) String status,
                                                @RequestParam(required = false) String keyword,
                                                @RequestParam(required = false) String tag,
                                                @RequestParam(required = false) String environment) {
        List<Map<String, Object>> tree = routeService.listRouteTree(routeType, status, keyword, tag, environment);
        // S13-B3：树节点补 shadow_warnings（键恒存在；已发布 BACKEND 才非空）。
        // null 容忍：旧 12 参构造（测试桩）不带该服务时跳过，其余行为不变。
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
        Route route = Route.builder()
                .routeName(request.routeName())
                .routeType(request.routeType())
                .path(request.path())
                .upstreamUrl(request.upstreamUrl())
                .parentRouteId(request.parentRouteId())
                .sortOrder(request.sortOrder() != null ? request.sortOrder() : 1)
                .remark(request.remark())
                .tags(request.tags() != null ? request.tags() : "")
                // P2-2 多环境：可选 environment，缺省由 RouteService 归一为 default
                .environment(request.environment())
                .build();
        return routeService.createRouteWithBindings(route, request.conditions(),
                toBindings(request.bindings(), request.pluginIds()));
    }

    // ==================== S12-7b：批量建路由（SCG RouteDefinition 1:1 形态，契约 §19.1） ====================

    /**
     * 批量建路由：一次性落成 N 条 SCG {@code RouteDefinition} 1:1 路由
     * （{@code uri} + {@code predicates[]} + {@code filters[]} + {@code order} +
     * {@code metadata}），取代已删除的 K8s Ingress 形态端点
     * {@code POST /v1/routes/ingress}（S12-3 → S12-7b，避免双真相源）。
     *
     * <p>映射与校验口径见 {@link RouteBatchService}；整个请求一个事务，中途失败
     * 全量回滚；返回 {@code data.created[] = {route_id, route_name, uri, path,
     * predicates_count, filters_count}}。</p>
     */
    @RateLimit(limit = 30, window = "1m", scope = "ip")
    @PostMapping("/batch")
    @Auditable(action = "CREATE_ROUTES_BATCH", targetType = "ROUTE")
    public ApiResponse<BatchCreateResult> createRoutesBatch(
            @Valid @RequestBody BatchCreateRequest request) {
        return ApiResponse.success(routeBatchService.createBatch(request));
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
    }

    @RateLimit(limit = 30, window = "1m", scope = "ip")
    @PostMapping("/{id}/publish")
    @Auditable(action = "PUBLISH_ROUTE", targetType = "ROUTE", targetIdSpel = "#id")
    public Route publishRoute(@PathVariable Long id,
                              @RequestBody(required = false) PublishRequest request) {
        // P2-4 流程档轻量：可选 change_description 随方法参数被 framework4j-audit
        // 切面（logArgs 默认 true）序列化进审计行 args_json——审计 action 仍为
        // PUBLISH_ROUTE，不带 body 的旧调用完全兼容。
        // 契约 §4 S5a：change_description + actor 透传进发布事务，落版本快照。
        routeService.publishRoute(id,
                request != null ? request.changeDescription() : null,
                resolveActor());
        return routeService.getById(id);
    }

    /** P2-5 环境间 diff：route_name 对齐，逐字段比对（见 RouteEnvironmentDiffService）。 */
    @GetMapping("/environment-diff")
    public Map<String, Object> environmentDiff(@RequestParam String from, @RequestParam String to) {
        return routeEnvironmentDiffService.diff(from, to);
    }

    @RateLimit(limit = 30, window = "1m", scope = "ip")
    @PostMapping("/{id}/offline")
    @Auditable(action = "OFFLINE_ROUTE", targetType = "ROUTE", targetIdSpel = "#id")
    public Route offlineRoute(@PathVariable Long id) {
        // 契约 §4 S5a：actor 透传进下线事务，落版本快照
        routeService.offlineRoute(id, resolveActor());
        return routeService.getById(id);
    }

    // ==================== S13-B3：SCG 诊断能力（能力清单 / 定义串校验 / 遮蔽检查） ====================

    /**
     * SCG 能力清单：supported=true 名单取自引擎支持类，并上「SCG 自带但本仓不收」的
     * 工厂（supported=false + reason + alternative 指向本仓等价插件）。本 JVM 无 SCG
     * classpath 时 degraded=true（不假装空数据是事实）。
     */
    @GetMapping("/scg-capabilities")
    public ApiResponse<Map<String, Object>> scgCapabilities() {
        return ApiResponse.success(scgDiagnoseService.capabilities());
    }

    /** 批量校验 SCG 定义串（逐条 OK/UNKNOWN/INVALID/UNSUPPORTED，顺序与入参一致）。 */
    @PostMapping("/scg-validate")
    public ApiResponse<Map<String, Object>> scgValidate(
            @RequestBody ScgValidateRequest request) {
        return ApiResponse.success(scgDiagnoseService.validate(
                new ScgDiagnoseService.ValidateRequest(request.predicates(), request.filters())));
    }

    /**
     * 遮蔽检查：route_id（已存路由）与草稿字段（path/route_type/order/environment/
     * parent_route_id）可同时给，以库存路由为底、草稿字段覆盖对应值。
     * parent_route_id（可选）：未保存草稿若打算挂在某分发路由下，前端会带上——
     * 该分发路由及其祖先不参与遮蔽判定（子路由经父接住是设计，不是遮蔽）。
     * 只读诊断，不改仲裁行为。
     */
    @PostMapping("/scg-shadow-check")
    public ApiResponse<Map<String, Object>> scgShadowCheck(
            @RequestBody ScgShadowCheckRequest request) {
        List<Map<String, Object>> warnings = shadowCheckService.check(request.routeId(),
                request.path(), request.routeType(), request.order(), request.environment(),
                request.parentRouteId());
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("warnings", warnings);
        return ApiResponse.success(data);
    }

    /** scg-validate 入参。 */
    public record ScgValidateRequest(List<String> predicates, List<String> filters) {}

    /** scg-shadow-check 入参（route_id 与草稿字段二选一或组合；parent_route_id 见上）。 */
    public record ScgShadowCheckRequest(Long routeId, String path, String routeType,
                                        Integer order, String environment, Long parentRouteId) {}

    // ==================== S15-B3：发布前检查按需探测上游 ====================

    /**
     * 按需探测某路由的 {@code upstream_url}（发布前检查卡「上游可达性」行）：
     * 复用定时探测的 HEAD→GET 兜底与 5s 超时口径（{@link UpstreamHealthProbe#probe}），
     * 同步返回单次结果。<b>只探测不落任何状态</b>——不写 Redis 健康 HASH、不影响
     * /v1/monitor/routes/status 的定时探测快照（快照仍由定时探测独占）。
     *
     * <p><b>读语义 POST</b>（同 route-simulate / scg-shadow-check）：无状态变更 →
     * 不挂 {@code @Auditable}、无 Idempotency-Key 要求；鉴权走类级 {@code @RequiresToken}。
     * 错误：路由不存在 → 10601（ROUTE_NOT_FOUND）；无上游地址（分发根路由等 uri 空）→
     * 10100（{@code ApiCode.PARAM_ERROR}，配置不完整类错误，「该路由没有上游地址」）。
     * 探测本身不可达不是错误——信封层照常成功，reachable=false + error 带原因。
     * 契约见 docs/API_CONTRACT.md §21.1。</p>
     */
    @RateLimit(limit = 30, window = "1m", scope = "ip")
    @PostMapping("/{id}/upstream-probe")
    public ApiResponse<Map<String, Object>> upstreamProbe(@PathVariable Long id) {
        Route route = routeService.getById(id);
        if (route == null) {
            throw new BusinessException(ErrorCode.ROUTE_NOT_FOUND);
        }
        String url = route.getUpstreamUrl();
        if (url == null || url.isBlank()) {
            throw new ApiException(ApiCode.PARAM_ERROR, "该路由没有上游地址");
        }
        UpstreamHealthProbe.ProbeResult result = upstreamHealthProbe.probe(url);
        // LinkedHashMap：error/status_code 允许 null（Map.of 拒 null value）；键 snake_case 直给
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("url", url);
        data.put("reachable", result.reachable());
        data.put("status_code", result.statusCode());
        data.put("latency_ms", result.latencyMs());
        data.put("method", result.method());
        data.put("checked_at", result.checkedAt());
        data.put("error", result.error());
        return ApiResponse.success(data);
    }

    // ==================== 契约 §4 S5a：路由版本快照 ====================

    /** 版本时间线：某路由全部快照，config_version 倒序。 */
    @GetMapping("/{id}/versions")
    public ApiResponse<List<RouteVersion>> listVersions(@PathVariable Long id) {
        return ApiResponse.success(routeVersionService.listVersions(id));
    }

    /** 两版本逐字段 diff：平铺 {field, from, to}，未变字段不输出（字段集同 EnvDiff）。 */
    @GetMapping("/{id}/versions/diff")
    public ApiResponse<List<Map<String, Object>>> diffVersions(@PathVariable Long id,
                                                               @RequestParam Long from,
                                                               @RequestParam Long to) {
        return ApiResponse.success(routeVersionService.diff(id, from, to));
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

    @GetMapping("/{id}/canvas")
    public RouteCanvas getCanvas(@PathVariable Long id) {
        return routeCanvasService.getCanvas(id);
    }

    @RateLimit(limit = 30, window = "1m", scope = "ip")
    @PutMapping("/{id}/canvas")
    @Auditable(action = "SAVE_CANVAS", targetType = "ROUTE", targetIdSpel = "#id")
    public void saveCanvas(@PathVariable Long id, @RequestBody CanvasRequest request) {
        // 修复 D19：前端发送 {canvas_data: {nodes, edges}} 对象而非字符串
        routeCanvasService.saveCanvas(id,
                request.canvasData() != null ? request.canvasData().toString() : null);
    }

    // ==================== 阶段二 T1：画布「应用到路由树」 ====================

    /**
     * 从画布 nodes/edges 反推子路由与分发条件并落库。
     * dry_run=true 只返回 diff 报告；dry_run=false 事务执行并附执行结果。
     */
    @RateLimit(limit = 30, window = "1m", scope = "ip")
    @PostMapping("/{id}/canvas/apply")
    @Auditable(action = "APPLY_CANVAS", targetType = "ROUTE", targetIdSpel = "#id")
    public Map<String, Object> applyCanvas(@PathVariable Long id,
                                           @RequestBody RouteCanvasApplyService.CanvasApplyRequest request) {
        return routeCanvasApplyService.applyCanvas(id, request);
    }

    // ==================== 阶段二 T2：导入快照与回滚 ====================

    /** 把当前全量路由（含 conditions/bindings/tags）序列化存档，返回 {snapshot_id, route_count}。 */
    @PostMapping("/import/snapshot")
    @Auditable(action = "CREATE_IMPORT_SNAPSHOT", targetType = "ROUTE")
    @RateLimit(limit = 30, window = "1m", scope = "ip")
    public Map<String, Object> createImportSnapshot() {
        return importSnapshotService.createSnapshot();
    }

    /**
     * 事务内清空当前路由数据并按快照恢复（S18-B5：dry_run=true 只读预览不写；
     * 真回滚必须 confirm_snapshot_id 等于快照 id）。2/min/IP——破坏性操作最低额度。
     */
    @PostMapping("/import/rollback")
    @Auditable(action = "ROLLBACK_IMPORT_SNAPSHOT", targetType = "ROUTE",
            targetIdSpel = "#request.snapshotId()")
    @RateLimit(limit = 2, window = "1m", scope = "ip")
    public Map<String, Object> rollbackImport(@RequestBody RollbackRequest request) {
        // S18-B5：dry_run 只读预览；真回滚由服务层强制 confirm_snapshot_id 等于快照 id
        if (Boolean.TRUE.equals(request.dryRun())) {
            return importSnapshotService.previewRollback(request.snapshotId());
        }
        return importSnapshotService.rollback(request.snapshotId(), request.confirmSnapshotId());
    }

    // ==================== 阶段二 T3：路由复制与批量操作 ====================

    /** 深复制（含 conditions/bindings/tags，不含画布）为新 DRAFT 路由，返回新实体。 */
    @RateLimit(limit = 30, window = "1m", scope = "ip")
    @PostMapping("/{id}/duplicate")
    @Auditable(action = "DUPLICATE_ROUTE", targetType = "ROUTE", targetIdSpel = "#id")
    public Route duplicateRoute(@PathVariable Long id) {
        return routeService.duplicateRoute(id);
    }

    /** 批量发布（逐个执行单条逻辑：仅 DRAFT/OFFLINE 可发布），返回 {succeeded, failed}；
     * 请求体 change_description 透传至各路由发布快照（缺省 null）。 */
    @PostMapping("/bulk-publish")
    @Auditable(action = "BULK_PUBLISH_ROUTES", targetType = "ROUTE")
    @RateLimit(limit = 30, window = "1m", scope = "ip")
    public Map<String, Object> bulkPublish(@RequestBody BulkIdsRequest request) {
        return bulkExecute(request.ids(),
                id -> routeService.publishRoute(id, request.changeDescription(), "system"));
    }

    /** 批量下线（仅 PUBLISHED 可下线）。 */
    @PostMapping("/bulk-offline")
    @Auditable(action = "BULK_OFFLINE_ROUTES", targetType = "ROUTE")
    @RateLimit(limit = 30, window = "1m", scope = "ip")
    public Map<String, Object> bulkOffline(@RequestBody BulkIdsRequest request) {
        return bulkExecute(request.ids(), routeService::offlineRoute);
    }

    /** 批量删除（PUBLISHED 不可删、被引用不可删——同单条逻辑，失败记入 failed）。 */
    @PostMapping("/bulk-delete")
    @Auditable(action = "BULK_DELETE_ROUTES", targetType = "ROUTE")
    @RateLimit(limit = 30, window = "1m", scope = "ip")
    public Map<String, Object> bulkDelete(@RequestBody BulkIdsRequest request) {
        return bulkExecute(request.ids(), routeService::deleteRoute);
    }

    /** 逐个执行既有单条逻辑，单条失败不影响其余（部分成功语义）。 */
    private Map<String, Object> bulkExecute(List<Long> ids, Consumer<Long> action) {
        if (ids == null || ids.isEmpty()) {
            // S20-B1 错误码卫生：纯入参校验落 PARAM_ERROR(10100)，不再借 CONFIG_SYNC_FAILED(10605)
            throw new ApiException(ApiCode.PARAM_ERROR, "ids 不能为空");
        }
        List<Map<String, Object>> succeeded = new ArrayList<>();
        List<Map<String, Object>> failed = new ArrayList<>();
        for (Long id : ids) {
            try {
                action.accept(id);
                Map<String, Object> ok = new LinkedHashMap<>();
                ok.put("id", id);
                succeeded.add(ok);
            } catch (BusinessException e) {
                Map<String, Object> bad = new LinkedHashMap<>();
                bad.put("id", id);
                bad.put("reason", e.getMessage() != null ? e.getMessage() : "操作失败");
                failed.add(bad);
            } catch (Exception e) {
                Map<String, Object> bad = new LinkedHashMap<>();
                bad.put("id", id);
                bad.put("reason", "操作失败");
                failed.add(bad);
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("succeeded", succeeded);
        result.put("failed", failed);
        return result;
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
        routeBindingService.sortBindings(id, request.pluginPhase(), request.bindingIds());
    }

    @GetMapping("/{id}/plugin-chain")
    public Map<String, Object> getPluginChain(@PathVariable Long id) {
        return routeBindingService.getPluginChain(id);
    }

    @GetMapping("/export")
    public RoutePackage exportRoutes(@RequestParam(name = "route_ids", required = false) List<Long> routeIds,
                                     @RequestParam(required = false) String status,
                                     @RequestParam(required = false) String environment) {
        return routeTransferService.exportRoutes(routeIds, status, environment);
    }

    @PostMapping("/import")
    @Auditable(action = "IMPORT_ROUTES", targetType = "ROUTE")
    @RateLimit(limit = 30, window = "1m", scope = "ip")
    public Map<String, Object> importRoutes(
            @RequestBody String rawBody,
            @RequestHeader(name = "X-Package-Signature", required = false) String packageSignature) {
        // S18-B4：体积上限 → 可选验签（配置了就强制）→ 严格解析（未知字段拒收）
        importPackageGuard.checkSize(rawBody);
        importPackageGuard.verifySignature(rawBody, packageSignature);
        ImportPackageGuard.ParsedImportRequest request = importPackageGuard.parseImportRequest(rawBody);
        return routeTransferService.importRoutes(request.data(), request.strategy(),
                request.targetEnvironment());
    }

    @PostMapping("/import/validate")
    @RateLimit(limit = 30, window = "1m", scope = "ip")
    public Map<String, Object> validateImport(
            @RequestBody String rawBody,
            @RequestParam(required = false) String environment,
            @RequestHeader(name = "X-Package-Signature", required = false) String packageSignature) {
        // S18-B4：与正式导入同一道安全门（体积/验签/严格解析）
        importPackageGuard.checkSize(rawBody);
        importPackageGuard.verifySignature(rawBody, packageSignature);
        return routeTransferService.validateImport(importPackageGuard.parsePackage(rawBody), environment);
    }

    @ValidBackendRouteCreate
    public record RouteCreateRequest(
            @NotBlank(message = "路由名称不能为空")
            @Pattern(regexp = "^[a-zA-Z0-9_]{2,50}$", message = "路由名称须为 2-50 位字母、数字或下划线")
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
            List<BindingRequest> bindings
    ) {}

    /**
     * PATCH 路由请求体（所有字段可选，null = 未携带不改既有值）。
     *
     * <p>S13-B1 新增可选 {@code predicates}/{@code filters}/{@code metadata}
     * （SCG 谓词/过滤器定义串与 JSONB 元数据的改写入口；校验口径 = batch，
     * 见 {@link ScgRouteDefinitionSupport} 与 {@code RouteBatchService}）；
     * {@code sortOrder} 的 {@code @Min} 同步放宽为 0（SCG order 缺省 0、batch
     * 缺省即 0、种子路由也有 0）。</p>
     */
    public record RouteUpdateRequest(
            @Pattern(regexp = "^[a-zA-Z0-9_]{2,50}$", message = "路由名称须为 2-50 位字母、数字或下划线")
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
            JsonNode metadata
    ) {
        /**
         * 旧 12 参构造（存量调用方兼容，同 BulkIdsRequest 旧参构造风格）：
         * SCG 谓词/过滤器与 metadata 缺省 = 未携带（不改既有值）。
         */
        public RouteUpdateRequest(String routeName, String path, String upstreamUrl, Long parentRouteId,
                                  Integer sortOrder, String remark, String tags, String environment,
                                  List<RouteCondition> conditions, List<Long> pluginIds,
                                  List<BindingRequest> bindings, Long expectedVersion) {
            this(routeName, path, upstreamUrl, parentRouteId, sortOrder, remark, tags, environment,
                    conditions, pluginIds, bindings, expectedVersion, null, null, null);
        }
    }

    public record BindingRequest(Long pluginId, String bindingConfig) {}

    // ==================== S12-7b：批量建路由请求/响应（SCG RouteDefinition 1:1 形态，契约 §19.1） ====================

    /**
     * S12-7b 批量建路由请求体（SCG {@code RouteDefinition} 1:1 形态）。
     *
     * <p>顶层字段 {@code routes[]}（非空），每项 = 一条 SCG 路由定义。全部字段显式
     * {@code @JsonProperty} 钉死 JSON 名（不依赖全局 snake_case 策略开关）；未知字段
     * 忽略（旧 K8s 形态的 {@code rules[]} / {@code pathType} / 冗余 {@code upstream_url}
     * 等一律不认 —— 单一真相源 = {@code uri}）。</p>
     *
     * <p>S12-7b 前身为 S12-3 的 {@code IngressCreateRequest}（K8s Ingress 形态），
     * 已随本票删除。</p>
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record BatchCreateRequest(
            @NotEmpty(message = "routes 不能为空（至少一条路由）")
            @Valid
            @JsonProperty("routes") List<BatchRouteRequest> routes
    ) {}

    /**
     * 一条路由 = 一条 SCG {@code RouteDefinition}：
     * {@code name/uri/predicates[]/filters[]/order/metadata/environment/remark/tags}。
     *
     * <p>字段级校验 → framework4j 统一 {@code 10100}（REQUIRED_MISSING/FORMAT_INVALID，
     * AdminGlobalExceptionHandler 口径）；结构级（Path= 唯一性、定义串长度）在
     * {@link RouteBatchService} 内前置拒收，同 10100。</p>
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record BatchRouteRequest(
            @NotBlank(message = "路由名称不能为空")
            @Pattern(regexp = "^[a-zA-Z0-9_]{2,50}$", message = "路由名称须为 2-50 位字母、数字或下划线")
            @JsonProperty("name") String name,
            @NotBlank(message = "上游地址不能为空")
            @Pattern(regexp = "^https?://\\S+$",
                    message = "上游地址须为 http:// 或 https:// 开头的完整上游地址（例：http://user-service:8080）")
            @JsonProperty("uri") String uri,
            /** SCG 原生谓词定义串；{@code Path=} 谓词被抽取落 gw_route.path（§19.1.3），不落谓词行。 */
            @JsonProperty("predicates") List<String> predicates,
            /** SCG 原生 filter 定义串（如 {@code AddRequestHeader=X-Foo, bar}），逐条落 gw_route_filter。 */
            @JsonProperty("filters") List<String> filters,
            /** 与 SCG {@code RouteDefinition.order} 同名同义；缺省 0 → gw_route.sort_order。 */
            @JsonProperty("order") Integer order,
            /** SCG {@code RouteDefinition.metadata} 同形（JSON object）→ gw_route.metadata（JSONB）。 */
            @JsonProperty("metadata") JsonNode metadata,
            @Pattern(regexp = "^[a-z0-9_-]{1,20}$", message = "环境标识须为 1-20 位小写字母、数字、下划线或中划线")
            @JsonProperty("environment") String environment,
            @Size(max = 200, message = "备注最长 200 字符")
            @JsonProperty("remark") String remark,
            @Size(max = 200, message = "标签最长 200 字符")
            @JsonProperty("tags") String tags
    ) {}

    /** 响应 data：本次批量创建成功的路由清单。 */
    public record BatchCreateResult(
            @JsonProperty("created") List<BatchCreatedRoute> created
    ) {}

    /**
     * 单条创建结果（route_id 序列化为字符串，雪花 ID → String 契约）；
     * {@code path} = 抽取出的 {@code Path=} 谓词值（无 Path 谓词时为 null）。
     */
    public record BatchCreatedRoute(
            @JsonProperty("route_id") Long routeId,
            @JsonProperty("route_name") String routeName,
            @JsonProperty("uri") String uri,
            @JsonProperty("path") String path,
            @JsonProperty("predicates_count") int predicatesCount,
            @JsonProperty("filters_count") int filtersCount
    ) {}

    public record RouteValidateRequest(
            Long routeId,
            List<RouteCondition> conditions
    ) {}

    /** 修复 D19：前端发送对象（{nodes, edges}），Jackson 直接绑定为 JsonNode。 */
    public record CanvasRequest(JsonNode canvasData) {}

    public record SortRoutesRequest(List<Long> routeIds) {}

    public record BindPluginRequest(Long pluginId, String bindingConfig) {}

    public record UpdateBindingRequest(String bindingConfig, Integer sortOrder) {}

    public record SortBindingsRequest(String pluginPhase, List<Long> bindingIds) {}

    /** P2-2 多环境：target_environment 可选（缺省 default）；旧包（无 environment 字段）同样落 default。 */
    public record ImportRequest(RoutePackage data, String strategy, String targetEnvironment) {
        /** 旧两参构造（存量调用方兼容）。 */
        public ImportRequest(RoutePackage data, String strategy) {
            this(data, strategy, null);
        }
    }

    /** 阶段二 T2：回滚请求。 */
    /**
     * S18-B5 回滚安全：dry_run=true 只读预览（快照信息/当前计数/将删/将恢复/差异摘要，
     * 不写任何表、不发事件）；真回滚必须 confirm_snapshot_id 等于 snapshot_id，
     * 否则 10100「需确认快照 id」。端点限流 2/min/IP。
     */
    public record RollbackRequest(Long snapshotId, Boolean dryRun, String confirmSnapshotId) {
        /** 旧单参构造（存量调用方兼容：真回滚口径，confirm 未带 → 服务层拒收）。 */
        public RollbackRequest(Long snapshotId) {
            this(snapshotId, null, null);
        }
    }

    /**
     * 阶段二 T3：批量操作请求（ids 为路由 id 数组）。
     * P2-4 流程档轻量：可选 change_description 随请求进入审计行 args_json
     * （action=BULK_PUBLISH_ROUTES），缺省兼容旧调用。
     */
    public record BulkIdsRequest(List<Long> ids, String changeDescription) {
        /** 旧单参构造（存量调用方兼容）。 */
        public BulkIdsRequest(List<Long> ids) {
            this(ids, null);
        }
    }

    /** P2-4 流程档轻量：发布变更说明（可选——UI 侧必填，API 侧可选，兼容旧调用）。 */
    public record PublishRequest(String changeDescription) {}
}
