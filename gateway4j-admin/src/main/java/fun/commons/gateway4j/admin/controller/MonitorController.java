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
import fun.commons.gateway4j.common.model.Route;
import fun.commons.gateway4j.common.model.RouteCondition;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequestMapping("/v1/monitor")
@RequiresToken("BEARER")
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

    @GetMapping("/routes/status")
    public List<Map<String, Object>> listRouteStatus(@RequestParam(name = "route_id", required = false) String routeId) {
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
     * 路由流量聚合（v2 列表页聚合，见 docs/ui-v2/实施契约.md §4 S2）：
     * 近 24h hits/qps/p95/errors/状态码分布 + sparkline + 单上游健康，
     * Prometheus 优先、快照兜底，任何外部依赖异常不抛不 500。
     */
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
    @GetMapping("/routes/{id}/metrics")
    public Map<String, Object> routeMetrics(@PathVariable Long id,
                                            @RequestParam(name = "time_range", defaultValue = "1h") String timeRange,
                                            @RequestParam(defaultValue = "1m") String granularity) {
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
    @GetMapping("/timeseries")
    public Map<String, Object> timeseries(@RequestParam Long routeId,
                                          @RequestParam(defaultValue = "1h") String timeRange,
                                          @RequestParam(defaultValue = "1m") String granularity) {
        return timeseriesService.timeseries(routeId, timeRange, granularity);
    }

    /**
     * 网关级聚合时序（P4b-2a，docs/ui-v2/实施契约.md §4 P4 表）：6 条 range query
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
    @GetMapping("/gateway/timeseries")
    public ApiResponse<Map<String, Object>> gatewayTimeseries(
            @RequestParam(name = "time_range", defaultValue = "1h") String timeRange,
            @RequestParam(name = "granularity", defaultValue = "1m") String granularity) {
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
    @GetMapping("/error-logs")
    public ApiResponse<List<Map<String, Object>>> recentErrorLogs(
            @RequestParam(defaultValue = "ERROR") String level,
            @RequestParam(required = false) String app,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "50") int limit) {
        if (recentErrorLogService == null) {
            return ApiResponse.success(List.of());
        }
        return ApiResponse.success(recentErrorLogService.listRecentErrors(level, app, keyword, limit));
    }

    /** 按 traceId 查询完整链路日志（委托 framework4j-tracelog TraceLogStore）。 */
    @GetMapping("/trace-logs/{traceId}")
    public ApiResponse<List<Map<String, Object>>> traceLogs(
            @PathVariable String traceId,
            @RequestParam(required = false) String level,
            @RequestParam(required = false) String keyword) {
        if (recentErrorLogService == null) {
            return ApiResponse.success(List.of());
        }
        return ApiResponse.success(recentErrorLogService.queryTraceLogs(traceId, level, keyword));
    }

    /**
     * 路由模拟请求体（S13-B4 起全部可选）：path/method/headers/query 为模拟请求
     * 四要素；remote_address 驱动 RemoteAddr 类谓词与条件；candidate 为未保存草稿
     * （route_id 指向已发布路由时继承其 upstream_url；parent_route_id 只回显）。
     */
    public record RouteSimulateRequest(
            String path,
            String method,
            Map<String, String> headers,
            Map<String, String> query,
            String remote_address,
            CandidateDto candidate
    ) {
        /** 嵌套草稿（键名 snake_case 直通 JSON）。 */
        public record CandidateDto(
                String route_id,
                String route_name,
                String route_type,
                String path,
                java.util.List<String> predicates,
                java.util.List<String> filters,
                Integer order,
                String parent_route_id,
                String upstream_url
        ) {}
    }
}
