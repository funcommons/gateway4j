package fun.commons.gateway4j.admin.controller;

import fun.commons.framework4j.accesstoken.annotation.RequiresToken;
import fun.commons.framework4j.web.ApiResponse;
import fun.commons.gateway4j.common.mapper.RouteConditionMapper;
import fun.commons.gateway4j.admin.service.MonitorTimeseriesService;
import fun.commons.gateway4j.admin.service.RecentErrorLogService;
import fun.commons.gateway4j.admin.service.RouteService;
import fun.commons.gateway4j.admin.service.RouteSimulateService;
import fun.commons.gateway4j.admin.service.RouteTrafficSummaryService;
import fun.commons.gateway4j.admin.service.TopologyChainService;
import fun.commons.gateway4j.admin.service.UpstreamHealthProbe;
import fun.commons.gateway4j.admin.service.UpstreamPolicyGuard;
import fun.commons.gateway4j.common.model.Route;
import fun.commons.gateway4j.common.model.RouteCondition;
import fun.commons.gateway4j.engine.plugin.chain.BypassRule;
import fun.commons.gateway4j.engine.plugin.chain.RequestBypassEvaluator;
import fun.commons.gateway4j.engine.route.simulate.SimulatedServerWebExchange;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequestMapping("/v1/monitor")
@RequiresToken("BEARER")
@Tag(name = "监控与拓扑", description = "路由流量汇总、时序指标、拓扑图、路由匹配模拟、错误/链路日志及 SSE 实时推送")
public class MonitorController {

    private final RouteService routeService;
    private final RouteConditionMapper conditionMapper;
    private final MonitorTimeseriesService timeseriesService;
    private final RouteSimulateService routeSimulateService;
    private final RouteTrafficSummaryService trafficSummaryService;
    private final UpstreamHealthProbe upstreamHealthProbe;
    private final TopologyChainService topologyChainService;
    @Autowired(required = false)
    private RecentErrorLogService recentErrorLogService;
    @Autowired(required = false)
    private UpstreamPolicyGuard upstreamPolicyGuard;

    private static final java.time.Duration PROBE_TIMEOUT = java.time.Duration.ofSeconds(3);
    private static final java.net.http.HttpClient PROBE_HTTP_CLIENT = java.net.http.HttpClient.newBuilder()
            .connectTimeout(PROBE_TIMEOUT)
            .followRedirects(java.net.http.HttpClient.Redirect.NEVER)
            .build();

    public MonitorController(RouteService routeService,
                             RouteConditionMapper conditionMapper,
                             MonitorTimeseriesService timeseriesService,
                             RouteSimulateService routeSimulateService,
                             RouteTrafficSummaryService trafficSummaryService,
                             UpstreamHealthProbe upstreamHealthProbe,
                             TopologyChainService topologyChainService) {
        this.routeService = routeService;
        this.conditionMapper = conditionMapper;
        this.timeseriesService = timeseriesService;
        this.routeSimulateService = routeSimulateService;
        this.trafficSummaryService = trafficSummaryService;
        this.upstreamHealthProbe = upstreamHealthProbe;
        this.topologyChainService = topologyChainService;
    }

    @Operation(
            summary = "查询路由实时状态与上游健康",
            description = "返回全部或指定路由的实时请求量、错误率、活跃连接数及定时探测得到的上游健康状态；Redis 不可用时通过 `degraded=true` 明确标记降级。"
    )
    @GetMapping("/routes/status")
    public List<Map<String, Object>> listRouteStatus(
            @Parameter(description = "可选，按路由 ID 过滤单条记录", example = "2133463966228357122") @RequestParam(name = "route_id", required = false) String routeId) {
        List<Route> routes;
        if (routeId != null) {
            Route route = routeService.getById(Long.valueOf(routeId));
            routes = route != null ? List.of(route) : List.of();
        } else {
            routes = routeService.listRoutes(null, null, null);
        }

        // P2-6：上游主动探测健康态一次性读全（HASH entries），行内按 route_id 取
        UpstreamHealthProbe.HealthSnapshot upstream = upstreamHealthProbe.readAllDetailed();

        List<Map<String, Object>> result = new ArrayList<>();
        for (Route route : routes) {
            Map<String, Object> status = buildStatus(route, upstream);
            result.add(status);
        }
        return result;
    }

    /**
     * 路由流量聚合（v2 列表页聚合，见 docs/archive/ui-v2/实施契约.md §4 S2）：
     * 近 24h hits/qps/p95/errors/状态码分布 + sparkline + 单上游健康，
     * Prometheus 优先、快照兜底，任何外部依赖异常不抛不 500。
     */
    @Operation(
            summary = "查询路由 24 小时流量汇总",
            description = "聚合各路由近 24 小时请求数（hits）、QPS、P95 延迟、错误数、状态码分布与迷你趋势图（sparkline），优先读取 Prometheus，不可用时回退 Redis 快照。",
            responses = {
                    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "返回各路由流量汇总列表",
                            content = @Content(mediaType = "application/json", examples = @ExampleObject(value = """
                                    {
                                      "code": 0,
                                      "message": "success",
                                      "data": [
                                        {
                                          "route_id": "2133463966228357122",
                                          "route_name": "user_service",
                                          "hits": 1240,
                                          "qps": 0.42,
                                          "p95_ms": 28.5,
                                          "errors": 2,
                                          "error_rate": 0.0016
                                        }
                                      ],
                                      "success": true
                                    }
                                    """)))
            }
    )
    @GetMapping("/routes/traffic-summary")
    public ApiResponse<List<Map<String, Object>>> routeTrafficSummary() {
        return ApiResponse.success(trafficSummaryService.summary());
    }

    /**
     * 路由模拟（S13-B4 重写）：回答「这个请求会被谁接住」+ 逐谓词真值表 +
     * 转发预览。匹配/求值语义与数据面 DynamicRouteLocator 同源（引擎 SCG 工厂 +
     * 模拟 exchange，禁自研近似）。remote_address 驱动 RemoteAddr 谓词与 DISPATCH
     * REMOTE_ADDR 条件；candidate 为未保存草稿（按顶层路由参与排序，可赢可输）。
     * 全部入参可选。
     */
    @Operation(
            summary = "模拟请求路由匹配（谁会接这个 URL）",
            description = "使用与数据面完全同源的 SCG 谓词工厂与分发决策引擎，模拟一个 HTTP 请求最终命中的路由节点、逐条谓词真值表与转发预览。可附带 `candidate` 未保存草稿参与仲裁排序。",
            responses = {
                    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "返回匹配结果、决策路径与逐谓词求值明细",
                            content = @Content(mediaType = "application/json", examples = @ExampleObject(value = """
                                    {
                                      "matched": true,
                                      "matched_route_id": "2133463966228357122",
                                      "matched_route_name": "user_service",
                                      "upstream_url": "http://user-service:8080",
                                      "forwarded_path": "/users/1",
                                      "trace": [
                                        {"route_id": "2133463966228357120", "matched": true, "reason": "Host=* 命中"}
                                      ]
                                    }
                                    """)))
            }
    )
    @PostMapping("/route-simulate")
    public Map<String, Object> routeSimulate(@RequestBody RouteSimulateRequest request) {
        RouteSimulateService.Candidate candidate = null;
        if (request.candidate() != null) {
            RouteSimulateRequest.CandidateDto dto = request.candidate();
            candidate = new RouteSimulateService.Candidate(
                    parseLong(dto.route_id()),
                    dto.route_name(),
                    dto.route_type(),
                    dto.path(),
                    dto.predicates(),
                    dto.filters(),
                    dto.order(),
                    dto.parent_route_id(),
                    dto.upstream_url());
        }
        return routeSimulateService.simulate(request.path(), request.method(),
                request.headers(), request.query(), request.remote_address(), candidate);
    }

    /** route_id / parent_route_id 字符串安全转 Long（非法值回落 null，不阻断模拟）。 */
    private static Long parseLong(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Long.valueOf(value.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * 路由指标（兼容端点，响应形状不变：route_id/time_range/granularity/data_points）。
     * 时序合成本体已平移至 {@link MonitorTimeseriesService}（snapshot 路径复用），
     * Prometheus 优先的新端点见 {@link #timeseries}。
     */
    @Operation(
            summary = "查询单路由指标时序（兼容端点）",
            description = "按路由 ID 查询历史指标平铺点位（兼容旧版前端契约），新场景建议使用 `/v1/monitor/timeseries`。"
    )
    @GetMapping("/routes/{id}/metrics")
    public Map<String, Object> routeMetrics(
            @Parameter(description = "路由主键 ID", example = "2133463966228357122") @PathVariable Long id,
            @Parameter(description = "时间范围（如 15m / 1h / 6h / 24h）", example = "1h") @RequestParam(name = "time_range", defaultValue = "1h") String timeRange,
            @Parameter(description = "时间粒度（如 1m / 5m / 15m）", example = "1m") @RequestParam(defaultValue = "1m") String granularity) {
        Route route = routeService.getById(id);
        String path = route != null ? route.getPath() : null;

        Map<String, Object> flat = timeseriesService.snapshotFlatPoints(path, timeRange, granularity);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("route_id", String.valueOf(id));
        result.put("time_range", flat.get("time_range"));
        result.put("granularity", flat.get("granularity"));
        result.put("data_points", flat.get("data_points"));
        // S13-B5：降级显式标记（快照读失败 → degraded:true，键恒在）
        result.put("degraded", flat.get("degraded"));
        if (flat.containsKey("degraded_reason")) {
            result.put("degraded_reason", flat.get("degraded_reason"));
        }
        return result;
    }

    /**
     * 路由指标时序（P1-6）：Prometheus 优先（gateway4j.monitor.prometheus-url 配置且
     * 可达时 source=prometheus），未配置/查询失败回退快照平铺（source=snapshot）。
     * 契约：{"source":"prometheus|snapshot","data_points":[{timestamp(ISO),
     * total_requests,error_count,error_rate,avg_latency_ms,p50/p95/p99_latency_ms}]}。
     */
    @Operation(
            summary = "查询单路由时序指标（Prometheus 优先）",
            description = "优先查询 Prometheus 返回各时间点的请求数、错误率、平均与 P50/P95/P99 延迟（`source=prometheus`）；Prometheus 不可达时自动回退 Redis 快照（`source=snapshot`）。"
    )
    @GetMapping("/timeseries")
    public Map<String, Object> timeseries(
            @Parameter(description = "路由主键 ID", required = true, example = "2133463966228357122") @RequestParam Long routeId,
            @Parameter(description = "时间范围（15m / 1h / 6h / 24h）", example = "1h") @RequestParam(defaultValue = "1h") String timeRange,
            @Parameter(description = "聚合步长（1m / 5m / 15m）", example = "1m") @RequestParam(defaultValue = "1m") String granularity) {
        return timeseriesService.timeseries(routeId, timeRange, granularity);
    }

    /**
     * 网关级聚合时序（P4b-2a，docs/archive/ui-v2/实施契约.md §4 P4 表）：6 条 range query
     * 全部网关级 sum 单序列聚合（无 path 过滤/分组、无 routeId 输入），Prometheus
     * 优先、快照兜底，service 侧语义见
     * {@link MonitorTimeseriesService#gatewayTimeseries}。返回 ApiResponse.success
     * 信封（区别于旧 {@link #timeseries} 的裸 Map）；类级 {@code @RequiresToken}
     * 沿用。
     *
     * <p><b>quantile_fallback 两处语义区分（契约 S2/S8 双注记）</b>：本端点所属
     * timeseries 侧 {@code quantile_fallback=true} = p50/p95/p99 <b>按 avg 退化
     * 填充</b>（有值，可直接画线）；S2 traffic-summary 侧 p95 缺失 = null 占位
     * （前端须判空）。监控大盘 v2 的文案与判空逻辑不得混用两种语义。</p>
     */
    @Operation(
            summary = "查询网关全局聚合时序指标",
            description = "返回整个网关维度的 QPS、错误率与延迟分位时序曲线（不区分路由），Prometheus 优先、Redis 快照兜底。"
    )
    @GetMapping("/gateway/timeseries")
    public ApiResponse<Map<String, Object>> gatewayTimeseries(
            @Parameter(description = "时间范围（15m / 1h / 6h / 24h）", example = "1h") @RequestParam(name = "time_range", defaultValue = "1h") String timeRange,
            @Parameter(description = "聚合步长（1m / 5m / 15m）", example = "1m") @RequestParam(name = "granularity", defaultValue = "1m") String granularity) {
        return ApiResponse.success(timeseriesService.gatewayTimeseries(timeRange, granularity));
    }

    /**
     * 拓扑（S13-B5）：节点 status 的合成指标来自本地注册表 + Redis 快照；快照读失败
     * （Redis 不可用）不再静默按 0——响应带 {@code degraded:true} + 中文一句话 reason，
     * 节点/边照常返回（尽量保留已拿到的部分数据）。
     *
     * <p>S14-B2 / S23-B4a：顶层 {@code global_chain} = 名字列表（GLOBAL+ENABLED 插件，
     * 执行的外→内序）+ 每节点 {@code route_plugins} = 名字列表（该路由绑定 ∧ 底层插件
     * ENABLED，绑定序；键恒在）。
     * 插件链数据由 {@link TopologyChainService} 提供（插件/绑定各一次查询）；读取失败 →
     * {@code global_chain=null} + {@code plugins_degraded:true} + 节点空链，拓扑其余部分
     * 照常。{@code plugins_degraded} 与既有 {@code degraded}（指标快照语义）互不相干。</p>
     */
    @Operation(
            summary = "获取路由拓扑图数据（节点、连线与插件链）",
            description = "返回完整拓扑图所需的 `nodes[]`、`edges[]`、`global_chain[]`（全局共享插件链）及各节点的 `route_plugins[]` 与健康状态。"
    )
    @GetMapping("/topology")
    public Map<String, Object> getTopology() {
        List<Route> routes = routeService.listRoutes(null, null, null);
        List<RouteCondition> conditions = conditionMapper.selectList(null);
        TopologyChainService.ChainData chains = topologyChainService.load(
                routes.stream().map(Route::getId).toList());

        Map<Long, Route> routeMap = new HashMap<>();
        for (Route route : routes) {
            routeMap.put(route.getId(), route);
        }

        // 提取分发路由的域名条件（HEADER + Host + EQ），供拓扑节点直接展示域名
        Map<Long, String> hostByRoute = new HashMap<>();
        for (RouteCondition cond : conditions) {
            if (cond.getRouteId() != null
                    && "HEADER".equals(cond.getConditionType())
                    && "Host".equals(cond.getConditionKey())
                    && "EQ".equals(cond.getOperator())
                    && cond.getConditionValue() != null
                    && !cond.getConditionValue().isBlank()) {
                hostByRoute.putIfAbsent(cond.getRouteId(), cond.getConditionValue().trim());
            }
        }

        boolean degraded = false;
        String degradedReason = null;
        List<Map<String, Object>> nodes = new ArrayList<>();
        for (Route route : routes) {
            MonitorTimeseriesService.PathMetrics metrics = timeseriesService.pathStatusMetrics(route.getPath());
            if (metrics.degraded()) {
                degraded = true;
                degradedReason = metrics.degradedReason();
            }
            Map<String, Object> node = new LinkedHashMap<>();
            node.put("id", String.valueOf(route.getId()));
            node.put("name", route.getRouteName());
            node.put("type", route.getRouteType());
            // S17-U3 S-10：路由生命周期状态（DRAFT/PUBLISHED/OFFLINE）单独下发——
            // 前端据此给草稿节点降饱和 + 「草稿」角标；下方 status 是流量健康位
            // （HEALTHY/ERROR），两者语义不同，字段不得混用。
            node.put("route_status", route.getStatus());
            node.put("status", metrics.total() > 0 && metrics.errorRate() > 0.05 ? "ERROR" : "HEALTHY");
            String host = (route.getHost() != null && !route.getHost().isBlank())
                    ? route.getHost().trim()
                    : hostByRoute.get(route.getId());
            if (host != null) {
                node.put("host", host);
            }
            if (route.getUpstreamUrl() != null && !route.getUpstreamUrl().isBlank()) {
                node.put("upstream_url", route.getUpstreamUrl().trim());
            }
            String nodeRole = extractNodeRole(route.getMetadata());
            if (nodeRole != null) {
                node.put("node_role", nodeRole);
            }
            node.put("route_plugins", chains.routeChains()
                    .getOrDefault(route.getId(), TopologyChainService.emptyChain()));
            List<String> bypassNames = chains.routeBypassNames()
                    .getOrDefault(route.getId(), List.of());
            node.put("bypass_count", bypassNames.size());
            if (!bypassNames.isEmpty()) {
                node.put("bypass_names", bypassNames);
            }
            nodes.add(node);
        }

        List<Map<String, Object>> edges = new ArrayList<>();
        for (RouteCondition cond : conditions) {
            Route source = routeMap.get(cond.getRouteId());
            Route target = routeMap.get(cond.getTargetRouteId());
            if (source != null && target != null) {
                Map<String, Object> edge = new LinkedHashMap<>();
                if (cond.getId() != null) {
                    edge.put("id", String.valueOf(cond.getId()));
                }
                edge.put("source_id", String.valueOf(cond.getRouteId()));
                edge.put("target_id", String.valueOf(cond.getTargetRouteId()));
                edge.put("condition_type", cond.getConditionType());
                edge.put("operator", cond.getOperator());
                edge.put("condition_key", cond.getConditionKey());
                edge.put("condition_value", cond.getConditionValue());
                edge.put("priority", cond.getPriority());
                edge.put("condition", formatConditionSummary(cond));
                edges.add(edge);
            }
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("nodes", nodes);
        result.put("edges", edges);
        result.put("global_chain", chains.globalChain());
        List<String> globalBypass = chains.globalBypassNames() != null ? chains.globalBypassNames() : List.of();
        result.put("global_bypass_count", globalBypass.size());
        if (!globalBypass.isEmpty()) {
            result.put("global_bypass_names", globalBypass);
        }
        result.put("plugins_degraded", chains.degraded());
        result.put("degraded", degraded);
        if (degraded) {
            result.put("degraded_reason", degradedReason);
        }
        return result;
    }

    private static String extractNodeRole(String metadata) {
        if (metadata == null || metadata.isBlank() || !metadata.contains("node_role")) {
            return null;
        }
        try {
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("\"node_role\"\\s*:\\s*\"([A-Za-z0-9_]+)\"")
                    .matcher(metadata);
            return m.find() ? m.group(1) : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static String formatConditionSummary(RouteCondition cond) {
        String type = cond.getConditionType() != null ? cond.getConditionType() : "";
        String op = cond.getOperator() != null ? cond.getOperator() : "";
        String key = cond.getConditionKey() != null ? cond.getConditionKey().trim() : "";
        String val = cond.getConditionValue() != null ? cond.getConditionValue().trim() : "";
        if ("PATH".equals(type) && !val.isEmpty()) {
            return val;
        }
        if (!key.isEmpty() && !val.isEmpty()) {
            return type + " " + key + " " + op + " " + val;
        }
        if (!key.isEmpty()) {
            return type + " " + op + " " + key;
        }
        if (!val.isEmpty()) {
            return type + " " + op + " " + val;
        }
        return (type + " " + op).trim();
    }

    /**
     * 路由状态行（S13-B5）：行级 {@code degraded}/{@code degraded_reason} ——合成指标的
     * 快照分量读失败（Redis 不可用）/上游健康态读失败时置 true，不再静默按 0/空。
     * upstream 字段口径不变（探测未覆盖/未跑 → null）。
     */
    private Map<String, Object> buildStatus(Route route, UpstreamHealthProbe.HealthSnapshot upstream) {
        MonitorTimeseriesService.PathMetrics metrics = timeseriesService.pathStatusMetrics(route.getPath());

        Map<String, Object> status = new LinkedHashMap<>();
        status.put("route_id", String.valueOf(route.getId()));
        status.put("route_name", route.getRouteName());
        status.put("status", metrics.total() > 0 && metrics.errorRate() > 0.05 ? "ERROR" : "HEALTHY");
        // P1-1：active_connections 不再硬编码 0 —— 读数据面指标快照的 active 字段
        // （在途请求数；旧版快照缺该字段时 MetricsSnapshotReader 回退 0）
        status.put("active_connections", metrics.active());
        status.put("total_requests", metrics.total());
        status.put("error_count", metrics.errors());
        status.put("error_rate", metrics.errorRate());
        // S13-B5：降级显式标记（快照读失败 或 上游健康读失败；键恒在，degraded=false 表示可信）
        boolean degraded = metrics.degraded() || (upstream != null && upstream.degraded());
        status.put("degraded", degraded);
        if (degraded) {
            status.put("degraded_reason", metrics.degraded() && metrics.degradedReason() != null
                    ? (upstream != null && upstream.degraded() && upstream.reason() != null
                            ? metrics.degradedReason() + "；" + upstream.reason()
                            : metrics.degradedReason())
                    : (upstream != null ? upstream.reason() : null));
        }
        status.put("upstream", upstream != null ? upstream.data().get(String.valueOf(route.getId())) : null);
        return status;
    }

    /** 最近错误/告警日志（gateway + admin 双端汇聚，兼容 framework4j-tracelog）。 */
    @Operation(
            summary = "查询最近错误与告警日志",
            description = "汇聚网关数据面（gateway）与管理面（admin）双端最近的 ERROR / WARN 日志（基于 framework4j-tracelog），支持按级别、应用名、关键词筛选，每条带 `trace_id` 可下钻查看完整链路。"
    )
    @GetMapping("/error-logs")
    public ApiResponse<List<Map<String, Object>>> recentErrorLogs(
            @Parameter(description = "日志级别过滤（ERROR / WARN / ALL）", example = "ERROR") @RequestParam(defaultValue = "ERROR") String level,
            @Parameter(description = "可选，按来源应用筛选（gateway / admin）", example = "gateway") @RequestParam(required = false) String app,
            @Parameter(description = "可选，日志内容或路径关键词模糊匹配", example = "timeout") @RequestParam(required = false) String keyword,
            @Parameter(description = "最多返回条数（1~200，默认 50）", example = "50") @RequestParam(defaultValue = "50") int limit) {
        if (recentErrorLogService == null) {
            return ApiResponse.success(List.of());
        }
        return ApiResponse.success(recentErrorLogService.listRecentErrors(level, app, keyword, limit));
    }

    /** 按 traceId 查询完整链路日志（委托 framework4j-tracelog TraceLogStore）。 */
    @Operation(
            summary = "按 traceId 查询完整请求链路日志",
            description = "根据单次请求的 `trace_id`（响应体或 `X-Trace-Id` 头）检索该请求在网关与管理端产生的全量结构化日志。"
    )
    @GetMapping("/trace-logs/{traceId}")
    public ApiResponse<List<Map<String, Object>>> traceLogs(
            @Parameter(description = "链路追踪 ID", example = "cca86aea-8b6e-41fe-82e7-e3ca83b1384d") @PathVariable String traceId,
            @Parameter(description = "可选，按日志级别过滤", example = "ERROR") @RequestParam(required = false) String level,
            @Parameter(description = "可选，关键词过滤") @RequestParam(required = false) String keyword) {
        if (recentErrorLogService == null) {
            return ApiResponse.success(List.of());
        }
        return ApiResponse.success(recentErrorLogService.queryTraceLogs(traceId, level, keyword));
    }

    /**
     * 在线测试放行规则（Feature #4）：基于模拟请求逐条评估 bypassRules 命中情况。
     */
    @Operation(
            summary = "在线测试插件放行规则（Bypass Rules）",
            description = "根据提供的模拟请求（URL/方法/Host/请求头/查询参数/Cookie/客户端 IP），使用引擎同源求值器逐条评估放行规则是否命中。"
    )
    @fun.commons.framework4j.ratelimit.annotation.RateLimit(limit = 30, window = "1m", scope = "ip")
    @PostMapping("/test-bypass")
    public ApiResponse<Map<String, Object>> testBypass(@RequestBody TestBypassRequest request) {
        List<BypassRule> rules = RequestBypassEvaluator.parseRulesFromList(
                request != null ? request.rules() : null);

        SimulatedServerWebExchange exchange = buildBypassTestExchange(request);

        boolean anyMatched = false;
        String matchedRuleName = null;
        List<Map<String, Object>> results = new ArrayList<>(rules.size());
        for (int i = 0; i < rules.size(); i++) {
            BypassRule rule = rules.get(i);
            boolean hit = RequestBypassEvaluator.matchesRule(exchange, rule);
            if (hit && !anyMatched) {
                anyMatched = true;
                matchedRuleName = (rule.getName() != null && !rule.getName().isBlank())
                        ? rule.getName() : ("Rule #" + (i + 1));
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("index", i);
            item.put("name", rule.getName());
            item.put("enabled", rule.isEnabled());
            item.put("matched", hit);
            results.add(item);
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("matched", anyMatched);
        data.put("matched_rule", matchedRuleName);
        data.put("results", results);
        return ApiResponse.success(data);
    }

    /**
     * 上游连通性即时探测（Feature #5）：经 SSRF 安全守卫校验后执行 3s 超时 HTTP HEAD（失败时回退 TCP 建连探测）。
     */
    @Operation(
            summary = "上游服务连通性即时探测",
            description = "支持直接传入 `upstream_url` 或按 `route_id` 查询路由上游地址，先经出站安全守卫（SSRF 防护）校验，再发起 3 秒超时轻量 HTTP HEAD 探测（协议异常时回退 TCP 建连检查）。"
    )
    @fun.commons.framework4j.ratelimit.annotation.RateLimit(limit = 30, window = "1m", scope = "ip")
    @PostMapping("/upstream-probe")
    public ApiResponse<Map<String, Object>> upstreamProbe(@RequestBody UpstreamProbeRequest request) {
        String targetUrl = resolveProbeTargetUrl(request);
        if (targetUrl == null || targetUrl.isBlank()) {
            return ApiResponse.success(probeResponse(false, null, 0L,
                    "缺少上游地址（请提供 upstream_url 或有效的 route_id）", null));
        }

        UpstreamPolicyGuard policy = upstreamPolicyGuard != null ? upstreamPolicyGuard : new UpstreamPolicyGuard();
        if (policy.blocked(targetUrl)) {
            return ApiResponse.success(probeResponse(false, null, 0L,
                    "目标地址被安全策略禁止（SSRF 防护拦截）", targetUrl));
        }

        long startNanos = System.nanoTime();
        java.net.URI uri;
        try {
            uri = java.net.URI.create(targetUrl);
        } catch (IllegalArgumentException e) {
            return ApiResponse.success(probeResponse(false, null, 0L,
                    "上游地址格式非法: " + e.getMessage(), targetUrl));
        }

        try {
            java.net.http.HttpRequest headReq = java.net.http.HttpRequest.newBuilder(uri)
                    .method("HEAD", java.net.http.HttpRequest.BodyPublishers.noBody())
                    .timeout(PROBE_TIMEOUT)
                    .build();
            java.net.http.HttpResponse<Void> resp = PROBE_HTTP_CLIENT.send(
                    headReq, java.net.http.HttpResponse.BodyHandlers.discarding());
            long latencyMs = Math.max(1L, (System.nanoTime() - startNanos) / 1_000_000L);
            int status = resp.statusCode();
            boolean reachable = status < 500;
            return ApiResponse.success(probeResponse(reachable, status, latencyMs,
                    reachable ? null : "上游返回 HTTP " + status, targetUrl));
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            long latencyMs = Math.max(1L, (System.nanoTime() - startNanos) / 1_000_000L);
            return ApiResponse.success(probeResponse(false, null, latencyMs, "探测被中断", targetUrl));
        } catch (Exception headEx) {
            // 非拒连/非域名解析失败时，回退轻量 TCP 建连探测（兼容非标准 HTTP/拒 HEAD 上游）
            if (!isDefinitiveConnectFailure(headEx) && tryTcpConnect(uri)) {
                long latencyMs = Math.max(1L, (System.nanoTime() - startNanos) / 1_000_000L);
                return ApiResponse.success(probeResponse(true, null, latencyMs, null, targetUrl));
            }
            long latencyMs = Math.max(1L, (System.nanoTime() - startNanos) / 1_000_000L);
            return ApiResponse.success(probeResponse(false, null, latencyMs,
                    describeProbeError(headEx), targetUrl));
        }
    }

    private SimulatedServerWebExchange buildBypassTestExchange(TestBypassRequest request) {
        String rawUrl = request != null && request.url() != null ? request.url().trim() : "/";
        String method = request != null && request.method() != null && !request.method().isBlank()
                ? request.method().trim().toUpperCase(Locale.ROOT) : "GET";

        String pathWithQuery = rawUrl.isEmpty() ? "/" : rawUrl;
        String extractedHost = null;
        if (rawUrl.startsWith("http://") || rawUrl.startsWith("https://")) {
            try {
                java.net.URI uri = java.net.URI.create(rawUrl);
                extractedHost = uri.getHost();
                if (extractedHost != null && uri.getPort() > 0) {
                    extractedHost = extractedHost + ":" + uri.getPort();
                }
                String rawPath = uri.getRawPath();
                String rawQuery = uri.getRawQuery();
                pathWithQuery = (rawPath == null || rawPath.isEmpty() ? "/" : rawPath)
                        + (rawQuery != null && !rawQuery.isEmpty() ? "?" + rawQuery : "");
            } catch (IllegalArgumentException ignored) {
                // 保持原始 pathWithQuery
            }
        }

        Map<String, String> headers = new LinkedHashMap<>();
        if (request != null && request.headers() != null) {
            headers.putAll(request.headers());
        }
        boolean hasHostHeader = headers.keySet().stream().anyMatch(k -> "Host".equalsIgnoreCase(k));
        if (request != null && request.host() != null && !request.host().isBlank()) {
            headers.keySet().removeIf(k -> "Host".equalsIgnoreCase(k));
            headers.put("Host", request.host().trim());
        } else if (!hasHostHeader && extractedHost != null && !extractedHost.isBlank()) {
            headers.put("Host", extractedHost);
        }

        if (request != null && request.cookies() != null && !request.cookies().isEmpty()) {
            StringBuilder cookieSb = new StringBuilder();
            String existingCookieKey = headers.keySet().stream()
                    .filter(k -> "Cookie".equalsIgnoreCase(k)).findFirst().orElse(null);
            if (existingCookieKey != null && headers.get(existingCookieKey) != null
                    && !headers.get(existingCookieKey).isBlank()) {
                cookieSb.append(headers.get(existingCookieKey).trim());
                headers.remove(existingCookieKey);
            }
            for (Map.Entry<String, String> e : request.cookies().entrySet()) {
                if (e.getKey() == null || e.getKey().isBlank()) {
                    continue;
                }
                if (cookieSb.length() > 0) {
                    cookieSb.append("; ");
                }
                cookieSb.append(e.getKey().trim()).append('=')
                        .append(e.getValue() == null ? "" : e.getValue());
            }
            if (cookieSb.length() > 0) {
                headers.put("Cookie", cookieSb.toString());
            }
        }

        Map<String, String> query = request != null && request.query() != null ? request.query() : Map.of();
        String clientIp = request != null ? request.client_ip() : null;
        return SimulatedServerWebExchange.create(pathWithQuery, method, headers, query, clientIp);
    }

    private String resolveProbeTargetUrl(UpstreamProbeRequest request) {
        if (request == null) {
            return null;
        }
        if (request.upstream_url() != null && !request.upstream_url().isBlank()) {
            return request.upstream_url().trim();
        }
        Long routeId = parseLong(request.route_id());
        if (routeId != null) {
            Route route = routeService.getById(routeId);
            if (route != null && route.getUpstreamUrl() != null && !route.getUpstreamUrl().isBlank()) {
                return route.getUpstreamUrl().trim();
            }
        }
        return null;
    }

    private static Map<String, Object> probeResponse(boolean reachable, Integer statusCode,
                                                     long latencyMs, String error, String upstreamUrl) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("reachable", reachable);
        data.put("status_code", statusCode);
        data.put("latency_ms", latencyMs);
        data.put("error", error);
        data.put("upstream_url", upstreamUrl);
        return data;
    }

    private static boolean isDefinitiveConnectFailure(Throwable ex) {
        for (Throwable cur = ex; cur != null; cur = cur.getCause()) {
            if (cur instanceof java.net.ConnectException
                    || cur instanceof java.net.UnknownHostException
                    || cur instanceof java.nio.channels.UnresolvedAddressException) {
                return true;
            }
        }
        return false;
    }

    private static boolean tryTcpConnect(java.net.URI uri) {
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            return false;
        }
        int port = uri.getPort();
        if (port <= 0) {
            port = "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
        }
        try (java.net.Socket socket = new java.net.Socket()) {
            socket.connect(new java.net.InetSocketAddress(host, port), (int) PROBE_TIMEOUT.toMillis());
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    private static String describeProbeError(Throwable ex) {
        for (Throwable cur = ex; cur != null; cur = cur.getCause()) {
            if (cur instanceof java.net.ConnectException) {
                String msg = cur.getMessage();
                return (msg == null || msg.isBlank()) ? "Connection refused" : msg;
            }
        }
        for (Throwable cur = ex; cur != null; cur = cur.getCause()) {
            String msg = cur.getMessage();
            if (msg != null && !msg.isBlank()) {
                return msg;
            }
        }
        return ex.getClass().getSimpleName();
    }

    /** Package-private setter for unit tests injecting a custom SSRF guard. */
    void setUpstreamPolicyGuard(UpstreamPolicyGuard upstreamPolicyGuard) {
        this.upstreamPolicyGuard = upstreamPolicyGuard;
    }

    @Schema(description = "插件放行规则在线测试请求体")
    public record TestBypassRequest(
            @Schema(description = "待测试的放行规则列表（BypassRule JSON 结构）") List<Map<String, Object>> rules,
            @Schema(description = "测试请求 URL 或路径（支持完整 http(s):// URL 或 /path?k=v）", example = "https://api.example.com/health?probe=1") String url,
            @Schema(description = "HTTP 方法（默认 GET）", example = "GET") String method,
            @Schema(description = "可选，显式覆盖 Host 头", example = "api.example.com") String host,
            @Schema(description = "可选，模拟请求头") Map<String, String> headers,
            @Schema(description = "可选，模拟查询参数") Map<String, String> query,
            @Schema(description = "可选，模拟 Cookie 键值对") Map<String, String> cookies,
            @Schema(description = "可选，模拟客户端来源 IP", example = "10.0.1.5") String client_ip
    ) {}

    @Schema(description = "上游服务连通性探测请求体（upstream_url 与 route_id 二选一）")
    public record UpstreamProbeRequest(
            @Schema(description = "待探测的上游地址", example = "http://user-service:8080") String upstream_url,
            @Schema(description = "可选，按路由 ID 查找其 upstream_url 进行探测", example = "2133463966228357122") String route_id
    ) {}

    /**
     * 路由模拟请求体（S13-B4 起全部可选）：path/method/headers/query 为模拟请求
     * 四要素；remote_address 驱动 RemoteAddr 类谓词与条件；candidate 为未保存草稿
     * （route_id 指向已发布路由时继承其 upstream_url；parent_route_id 只回显）。
     */
    @Schema(description = "路由匹配模拟请求体（所有字段均为可选）")
    public record RouteSimulateRequest(
            @Schema(description = "模拟请求路径", example = "/api/users/1") String path,
            @Schema(description = "HTTP 方法（默认 GET）", example = "GET") String method,
            @Schema(description = "模拟请求头（如 Host、X-Env）", example = "{\"Host\":\"api.example.com\"}") Map<String, String> headers,
            @Schema(description = "模拟查询参数", example = "{\"version\":\"v2\"}") Map<String, String> query,
            @Schema(description = "模拟客户端来源 IP（驱动 RemoteAddr 谓词）", example = "127.0.0.1") String remote_address,
            @Schema(description = "可选，参与模拟仲裁的未保存草稿路由") CandidateDto candidate
    ) {
        @Schema(description = "未保存候选草稿路由")
        public record CandidateDto(
                @Schema(description = "可选，已有路由 ID", example = "2133463966228357122") String route_id,
                @Schema(description = "草稿路由名称", example = "canary_user") String route_name,
                @Schema(description = "路由类型：DISPATCH / BACKEND", example = "BACKEND") String route_type,
                @Schema(description = "路径模式", example = "/api/users/**") String path,
                @Schema(description = "SCG 谓词定义列表", example = "[\"Header=X-Canary,true\"]") java.util.List<String> predicates,
                @Schema(description = "SCG 过滤器定义列表", example = "[\"StripPrefix=1\"]") java.util.List<String> filters,
                @Schema(description = "排序优先级", example = "5") Integer order,
                @Schema(description = "父级分发路由 ID") String parent_route_id,
                @Schema(description = "上游服务地址", example = "http://user-canary:8080") String upstream_url
        ) {}
    }
}
