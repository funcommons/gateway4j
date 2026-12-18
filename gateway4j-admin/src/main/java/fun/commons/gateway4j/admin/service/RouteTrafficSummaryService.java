package fun.commons.gateway4j.admin.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import fun.commons.gateway4j.common.model.Route;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

/**
 * 路由流量聚合（UI v2 列表页，见 docs/archive/ui-v2/实施契约.md §4 S2）：
 * 全量路由一次产出行级 hits_24h/qps/avg/p95/errors/状态码分布 + 上游健康。
 *
 * <p>P3 待办：30-60s 缓存（framework4j-cache）。</p>
 *
 * <p><b>source=prometheus</b>：可用性由 {@link MonitorTimeseriesService#isPrometheusConfigured()}
 * 与配置的 {@code gateway4j.monitor.prometheus-url} 共同判定。可用时对
 * {@code /api/v1/query} 发 <b>5 条全路由级瞬时查询</b>（不是逐路由 N 次），按
 * normalized path（数字段 → {@code {id}}，与 MetricsPlugin/MonitorTimeseriesService
 * 同款归一）内存 join：
 * <ol>
 * <li>hits_24h：{@code sum by (path) (increase(gateway4j_requests_total[24h]))}</li>
 * <li>qps：{@code sum by (path) (rate(gateway4j_requests_total[5m]))}</li>
 * <li>avg_latency_ms：{@code sum(rate(latency_seconds_sum[5m])) / sum(rate(latency_seconds_count[5m]))}
 *     （秒 → ms）</li>
 * <li>p95_latency_ms：直取客户端分位 gauge {@code max by (path)
 *     (gateway4j_request_latency_seconds{quantile="0.95"})} —— MetricsPlugin 的 Timer 走
 *     {@code publishPercentiles}，是客户端分位而非 histogram bucket，
 *     {@code histogram_quantile()} 不适用；quantile 序列缺失 → p95=null 且
 *     {@code quantile_fallback=true}（不退化 avg）；</li>
 * <li>status_codes：按 (path, status) 分桶 24h 增量 —— 见 {@link #PROM_STATUS_CODES}
 *     的指标选择说明（requests_total 无 status 标签，用 POST Timer count）。</li>
 * </ol></p>
 *
 * <p><b>归桶铁律</b>：status 标签 2 前缀 → {@code c2xx}；5 前缀 → {@code c5xx}；
 * 其余（4xx/3xx/非数字等未知值）一律归 {@code c4xx}（未知按错误保守记 4xx）。
 * errors 口径 = c4xx + c5xx，即除 2xx 外全部计入。</p>
 *
 * <p><b>source=snapshot</b>（降级铁律：单条查询失败 → warn → 该序列按空数据降级、
 * 其余照常；全部 5 条都失败 → 整表回退快照；全程不抛、绝不 500）：逐路由读
 * {@link MetricsSnapshotReader} 跨 JVM 快照（内部零抛，失败返回全 0 → 自然构成
 * 「数值 0 的基础行」）。快照是累计值：qps=0、p95=null、quantile_fallback=false
 * （该标志仅 Prometheus 模式使用）、avg=latency_ms_sum/latency_count。状态码拆分
 * （S17-B1 补丁）：c5xx = 快照 {@code errors_5xx}（旧版数据面缺字段 → 0），
 * c4xx = errors − errors_5xx（不为负）、c2xx = total − errors；errors 行口径不变
 * （4xx+5xx 合计）——此前快照只有合计，502 在大盘上被全记成 c4xx（D-1 残留）。</p>
 *
 * <p>上游健康来自 {@link UpstreamHealthProbe#readAll()}（单 URL 探测，90s TTL，
 * 内部零抛）——按 route_id 取，未命中时 upstream=null 不报错（单上游端点语义，
 * 不存在多实例池）。route_id 用 String.valueOf（超大 Long 防 JS 精度丢失）；
 * 行内 "path" 为归一化 path；qps/avg 为 double，hits_24h/errors 为 long。</p>
 */
@Service
public class RouteTrafficSummaryService {

    private static final Logger log = LoggerFactory.getLogger(RouteTrafficSummaryService.class);

    /** Prometheus 瞬时查询条数（hits/qps/avg/p95/status_codes）；全败才回退快照。 */
    private static final int QUERY_COUNT = 5;

    /** 专用查询池线程命名序号。 */
    private static final AtomicInteger QUERY_THREAD_SEQ = new AtomicInteger();

    /**
     * 5 条瞬时查询专用有界池：固定 5 线程 = 单次聚合的查询条数，daemon 线程、命名
     * {@code gateway4j-traffic-query-N}，纯 JDK 实现、与 Spring 生命��期无关。
     *
     * <p>无需 @PreDestroy 关闭的理由：static 随 JVM 存活（Service 为单例，生命周期
     * 等同容器）；daemon 线程不阻止 JVM 退出；任务定长有界（单条 worst ≈ 7s，
     * 见 {@link #prometheusRows}），newFixedThreadPool 为无界队列不会拒绝任务，
     * 不存在线程/任务泄漏面。</p>
     */
    private static final ExecutorService QUERY_POOL = Executors.newFixedThreadPool(
            QUERY_COUNT,
            r -> {
                Thread thread = new Thread(
                        r, "gateway4j-traffic-query-" + QUERY_THREAD_SEQ.incrementAndGet());
                thread.setDaemon(true);
                return thread;
            });

    /** 24h 命中量：窗口增量计数（值本身就是命中数，非速率）。 */
    static final String PROM_HITS_24H = "sum by (path) (increase(gateway4j_requests_total[24h]))";

    /** 近实时 QPS（5m 窗口速率，值即每秒请求数）。 */
    static final String PROM_QPS = "sum by (path) (rate(gateway4j_requests_total[5m]))";

    /** avg 延迟（秒）= sum 的 5m 速率 / count 的 5m 速率，与 qps 同窗口口径。 */
    static final String PROM_AVG = "sum by (path) (rate(gateway4j_request_latency_seconds_sum[5m]))"
            + " / sum by (path) (rate(gateway4j_request_latency_seconds_count[5m]))";

    /** p95 直取客户端分位 gauge（Timer publishPercentiles 发布，禁止 histogram_quantile）。 */
    static final String PROM_P95 = "max by (path) (gateway4j_request_latency_seconds{quantile=\"0.95\"})";

    /**
     * 状态码分布：全量请求按 (path, status) 的 24h 增量计数。
     *
     * <p>为何用 {@code gateway4j_request_latency_seconds_count} 而非
     * {@code gateway4j_requests_total}：后者是 PRE 阶段 Counter，只有 method/path
     * 标签（见 MetricsPlugin），是全库唯一无 status 维度的全量指标；唯一同时携带
     * status 且覆盖全部请求的是 POST 阶段 Timer 的 count（每个请求都会 record）。</p>
     */
    static final String PROM_STATUS_CODES =
            "sum by (path, status) (increase(gateway4j_request_latency_seconds_count[24h]))";

    private final RouteService routeService;
    private final MonitorTimeseriesService timeseriesService;
    private final UpstreamHealthProbe upstreamHealthProbe;
    private final MetricsSnapshotReader snapshotReader;
    private final ObjectMapper objectMapper;
    private final String prometheusUrl;
    private final RestClient prometheusClient;

    public RouteTrafficSummaryService(RouteService routeService,
                                      MonitorTimeseriesService timeseriesService,
                                      UpstreamHealthProbe upstreamHealthProbe,
                                      MetricsSnapshotReader snapshotReader,
                                      ObjectMapper objectMapper,
                                      @Value("${gateway4j.monitor.prometheus-url:}") String prometheusUrl) {
        this.routeService = routeService;
        this.timeseriesService = timeseriesService;
        this.upstreamHealthProbe = upstreamHealthProbe;
        this.snapshotReader = snapshotReader;
        this.objectMapper = objectMapper;
        this.prometheusUrl = prometheusUrl == null ? "" : prometheusUrl.trim();
        this.prometheusClient = buildPrometheusClient();
    }

    /**
     * 聚合主入口。行序按 hits_24h 降序（原型「按命中量排序」），并列按 route_id 升序。
     * 除「查路由列表本身」外的任何外部依赖异常都在此吞掉降级，绝不向上抛。
     *
     * <p>S13-B5：行数据是 Map，降级标记落在<b>行级</b>（{@code degraded}/{@code degraded_reason}
     * 键，非降级行也带 {@code degraded:false}）——数据源失败（快照读失败/上游健康读失败/
     * Prometheus 部分序列失败）不再静默按空/0。</p>
     */
    public List<Map<String, Object>> summary() {
        List<Route> routes = routeService.listRoutes(null, null, null);
        // 一次性读全上游健康态（HASH entries，内部零抛；S13-B5：读失败显式标记，不再静默按空）
        UpstreamHealthProbe.HealthSnapshot upstreamHealth = upstreamHealthProbe.readAllDetailed();

        List<Map<String, Object>> rows;
        if (timeseriesService.isPrometheusConfigured() && !prometheusUrl.isEmpty()) {
            try {
                rows = prometheusRows(routes, upstreamHealth);
            } catch (Exception e) {
                // 任何 Prometheus 异常（拒连/超时/非 200/查询错误）→ 整表回退快照，绝不 500
                log.warn("[路由流量聚合] Prometheus 查询失败（url={}），整表回退快照: {}",
                        prometheusUrl, e.getMessage());
                rows = snapshotRows(routes, upstreamHealth);
            }
        } else {
            rows = snapshotRows(routes, upstreamHealth);
        }
        aggregateDispatchRows(routes, rows);
        return rows;
    }

    /**
     * S17-B3（S-2）分发流量归因：DISPATCH 行的 {@code hits_24h}/{@code errors} 与
     * {@code status_codes}（c2xx/c4xx/c5xx）改为其全部后代（子路由，含多级嵌套分发）
     * 对应值之和，行加 {@code aggregated:true}——分发路由自身不转发（引擎按解析后的
     * 子路由 pattern 计量），此前分发行恒 0，大盘上「命中的分发树」不可见。子路由行
     * 自身不变；无子路由的分发与全部 BACKEND 行恒 {@code aggregated:false}（值不动）。
     *
     * <p><b>不聚合的字段</b>：qps/avg_latency_ms/p95 留分发行原值/原 null——速率与
     * 分位对「和」没有意义（P95(S1+S2) ≠ S1+S2），细分看子路由行。</p>
     *
     * <p>两阶段实现：先按 routes 树自底向上算出每个分发路由的后代合计（递归只读
     * 未改写前的行值，visited 防环兜底坏数据），再统一写回——避免嵌套分发被父级
     * 二次累加。聚合后有行值变化 → 按 hits_24h 降序重排（与既有行序口径一致）。</p>
     */
    private void aggregateDispatchRows(List<Route> routes, List<Map<String, Object>> rows) {
        Map<String, Map<String, Object>> rowById = new HashMap<>();
        for (Map<String, Object> row : rows) {
            Object routeId = row.get("route_id");
            if (routeId != null) {
                rowById.putIfAbsent(String.valueOf(routeId), row);
            }
        }
        Map<Long, List<Long>> childrenByParent = new HashMap<>();
        for (Route route : routes) {
            if (route.getParentRouteId() != null && route.getId() != null) {
                childrenByParent.computeIfAbsent(route.getParentRouteId(), k -> new ArrayList<>()).add(route.getId());
            }
        }
        // R2-N2：真两阶段聚合 —— 第一阶段只读原始 row 值算完所有 DISPATCH 节点的后代合计，
        // 第二阶段统一写回，彻底消除循环内边读边写导致的顺序依赖与吞没/双算。
        Map<Long, long[]> computed = new HashMap<>();
        for (Route route : routes) {
            if (!"DISPATCH".equals(route.getRouteType()) || route.getId() == null) {
                continue;
            }
            Map<String, Object> row = rowById.get(String.valueOf(route.getId()));
            if (row == null) {
                continue;
            }
            long[] totals = new long[5];
            if (sumDescendants(route.getId(), childrenByParent, rowById, new java.util.HashSet<>(), totals)) {
                computed.put(route.getId(), totals);
            }
        }
        boolean changed = false;
        for (Route route : routes) {
            if (!"DISPATCH".equals(route.getRouteType()) || route.getId() == null) {
                continue;
            }
            Map<String, Object> row = rowById.get(String.valueOf(route.getId()));
            if (row == null) {
                continue;
            }
            long[] totals = computed.get(route.getId());
            if (totals == null) {
                // 无子路由的分发：无可归因后代 → 恒 aggregated:false
                row.put("aggregated", Boolean.FALSE);
                continue;
            }
            long ownHits = longValue(row.get("hits_24h"));
            long ownErrors = longValue(row.get("errors"));
            // 四层模型下 RULE（DISPATCH）节点自身持有流量，其下 SERVICE 节点 path=NULL 命中为 0：
            // 绝不可用后代 0 覆盖 RULE 自身命中，保留自身值且标 aggregated:false（由其计入 KPI）。
            if (totals[0] == 0 && totals[1] == 0 && (ownHits > 0 || ownErrors > 0)) {
                row.put("aggregated", Boolean.FALSE);
                continue;
            }
            long mergedHits = ownHits + totals[0];
            long mergedErrors = ownErrors + totals[1];
            row.put("hits_24h", mergedHits);
            row.put("errors", mergedErrors);
            if (row.get("status_codes") instanceof Map<?, ?> distribution) {
                @SuppressWarnings("unchecked")
                Map<String, Object> codes = (Map<String, Object>) distribution;
                codes.put("c2xx", longValue(codes.get("c2xx")) + totals[2]);
                codes.put("c4xx", longValue(codes.get("c4xx")) + totals[3]);
                codes.put("c5xx", longValue(codes.get("c5xx")) + totals[4]);
            }
            row.put("aggregated", Boolean.TRUE);
            changed = true;
        }
        for (Map<String, Object> row : rows) {
            row.putIfAbsent("aggregated", Boolean.FALSE);
        }
        if (changed) {
            rows.sort(this::byHitsDesc);
        }
    }

    /**
     * 递归累加后代行值（hits/errors/c2xx/c4xx/c5xx）。返回是否有任何后代行；
     * {@code visited} 防环（脏数据 parent 成环时不死循环）。只读不改——写回由
     * 调用方在全部合计算完后统一进行，嵌套分发因此不会被双重累加。
     */
    private boolean sumDescendants(Long routeId, Map<Long, List<Long>> childrenByParent,
                                   Map<String, Map<String, Object>> rowById,
                                   Set<Long> visited, long... totals) {
        if (!visited.add(routeId)) {
            return false;
        }
        boolean any = false;
        for (Long child : childrenByParent.getOrDefault(routeId, List.of())) {
            Map<String, Object> childRow = rowById.get(String.valueOf(child));
            if (childRow != null) {
                totals[0] += longValue(childRow.get("hits_24h"));
                totals[1] += longValue(childRow.get("errors"));
                if (childRow.get("status_codes") instanceof Map<?, ?> codes) {
                    totals[2] += longValue(codes.get("c2xx"));
                    totals[3] += longValue(codes.get("c4xx"));
                    totals[4] += longValue(codes.get("c5xx"));
                }
                any = true;
            }
            if (sumDescendants(child, childrenByParent, rowById, visited, totals)) {
                any = true;
            }
        }
        return any;
    }

    /** 行值统一按 Number 读（snapshot/prometheus 两分支都落整型，防御性兜 0）。 */
    private static long longValue(Object value) {
        return value instanceof Number number ? number.longValue() : 0L;
    }

    /** 行级降级标记：degraded=true 时写 reason（多因以「；」连接），false 时只带键不带 reason。 */
    private static void markDegraded(Map<String, Object> row, boolean degraded, String reason) {
        row.put("degraded", degraded);
        if (degraded) {
            row.put("degraded_reason", reason);
        }
    }

    /** 上游健康 + 行内快照两路降级原因的合并（null 段跳过；全空返回 null）。 */
    private static String joinReasons(String left, String right) {
        if (left == null) {
            return right;
        }
        return right == null ? left : left + "；" + right;
    }

    // ==================== source=prometheus ====================

    /**
     * 5 条全路由级瞬时查询<b>并行发射</b> + 内存按 normalized path join 组行（一次循环
     * 发齐，查询次数与路由数无关）。
     *
     * <p><b>为何并行</b>：单条查询 worst ≈ connect 2s + read 5s = 7s，串行 5 条最坏
     * 35s，超过前端 axios 30s 超时（半健康态直接请求失败）；并行后整表 worst ≈ 单条
     * 最坏 7s。必须先发齐 5 个 future 再逐个 join（发一条等一条会退化回串行）。</p>
     *
     * <p><b>线程安全</b>：RestClient（每次请求独立连接）/ObjectMapper/SLF4J 均可并发；
     * 每个 future 各自返回私有 Map，join 后由主线程汇总；唯一共享可变容器 {@code failed}
     * 用并发安全集合收集（worker 线程 add、join 后主线程读 size）。</p>
     *
     * <p>容错分层（语义不变）：单条查询失败（拒连/超时/非 200/查询错误/坏响应）→
     * warn → 该序列按空数据处理，其余序列照常（source 仍为 prometheus）；<b>全部 5 条</b>
     * 都失败才抛出 → 由 {@link #summary()} 整表回退快照。</p>
     */
    private List<Map<String, Object>> prometheusRows(List<Route> routes,
                                                     UpstreamHealthProbe.HealthSnapshot upstreamHealth)
            throws Exception {
        Set<String> failed = ConcurrentHashMap.newKeySet();
        CompletableFuture<Map<String, Double>> hits =
                submitQuery(PROM_HITS_24H, "hits_24h", failed, this::extractInstant);
        CompletableFuture<Map<String, Double>> qps =
                submitQuery(PROM_QPS, "qps", failed, this::extractInstant);
        CompletableFuture<Map<String, Double>> avg =
                submitQuery(PROM_AVG, "avg_latency_ms", failed, this::extractInstant);
        CompletableFuture<Map<String, Double>> p95 =
                submitQuery(PROM_P95, "p95_latency_ms", failed, this::extractInstant);
        CompletableFuture<Map<String, Map<String, Double>>> status =
                submitQuery(PROM_STATUS_CODES, "status_codes", failed, this::extractStatusSeries);
        // 全部提交后才阻塞 join；join 不抛业务异常（tryQuery 已在 worker 线程内降级为空 Map）
        Map<String, Double> hitsByPath = hits.join();
        Map<String, Double> qpsByPath = qps.join();
        Map<String, Double> avgByPath = avg.join();
        Map<String, Double> p95ByPath = p95.join();
        Map<String, Map<String, Double>> statusByPath = status.join();
        if (failed.size() == QUERY_COUNT) {
            throw new IllegalStateException("Prometheus 全部查询失败，整表回退快照");
        }
        // S13-B5：部分序列失败（1..4 条）= 行数据不完整 → 显式标记，不再静默按空
        String partialReason = failed.isEmpty() ? null
                : "Prometheus " + failed.size() + "/" + QUERY_COUNT + " 条序列查询失败，相关字段按空计";
        String rowReason = joinReasons(partialReason, upstreamHealth.degraded() ? upstreamHealth.reason() : null);

        List<Map<String, Object>> rows = new ArrayList<>();
        for (Route route : routes) {
            String normalized = normalizePath(route.getPath());
            Double avgSec = avgByPath.get(normalized);
            Double p95Sec = p95ByPath.get(normalized);

            long[] codes = bucketStatus(statusByPath.getOrDefault(normalized, Map.of()));
            Map<String, Object> distribution = new LinkedHashMap<>();
            distribution.put("c2xx", codes[0]);
            distribution.put("c4xx", codes[1]);
            distribution.put("c5xx", codes[2]);

            Map<String, Object> row = new LinkedHashMap<>();
            row.put("route_id", String.valueOf(route.getId()));
            row.put("route_name", route.getRouteName());
            row.put("route_type", route.getRouteType());
            row.put("path", normalized);
            row.put("status", route.getStatus());
            row.put("hits_24h", Math.round(hitsByPath.getOrDefault(normalized, 0d)));
            row.put("qps", round3(qpsByPath.getOrDefault(normalized, 0d)));
            row.put("avg_latency_ms", avgSec != null ? round3(avgSec * 1000d) : 0d);
            row.put("p95_latency_ms", p95Sec != null ? round3(p95Sec * 1000d) : null);
            row.put("errors", codes[1] + codes[2]);
            row.put("status_codes", distribution);
            // 探测未覆盖（非 PUBLISHED BACKEND）/HASH 过期 → null，不报错（同 /routes/status 口径）
            row.put("upstream", upstreamHealth.data().get(String.valueOf(route.getId())));
            row.put("source", "prometheus");
            row.put("quantile_fallback", p95Sec == null);
            markDegraded(row, partialReason != null || upstreamHealth.degraded(), rowReason);
            rows.add(row);
        }
        rows.sort(this::byHitsDesc);
        return rows;
    }

    // ==================== source=snapshot（降级） ====================

    /**
     * 快照兜底：逐路由读跨 JVM 快照（内部零抛，失败即全 0 基础行）。
     * 快照为累计值，无速率/分位/status 维度，相应字段按 0/null/false 降级。
     * S13-B5：快照读失败（Redis 不可用）行级显式标记，不再静默按 0。
     */
    private List<Map<String, Object>> snapshotRows(List<Route> routes,
                                                   UpstreamHealthProbe.HealthSnapshot upstreamHealth) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Route route : routes) {
            String normalized = normalizePath(route.getPath());
            MetricsSnapshotReader.SnapshotResult snapshotResult = snapshotReader.readByPathDetailed(normalized);
            MetricsSnapshotReader.MetricsSnapshot snapshot = snapshotResult.snapshot();
            double avgMs = snapshot.latencyCount() > 0
                    ? snapshot.latencyMsSum() / snapshot.latencyCount() : 0d;

            // S17-B1 补丁：快照带 errors_5xx（requests.errors 中 status 5 前缀份额）→
            // c5xx 真实落桶；旧版快照缺该字段回退 0 → c4xx=errors 全记（既有兼容口径）。
            // errors 行口径不变（4xx+5xx 合计）；c4xx = errors − errors_5xx 且不为负
            // （防病态快照 errors < errors_5xx 时出现负数桶）。
            long errors = snapshot.errors();
            long c5xx = Math.min(Math.max(0L, snapshot.errors5xx()), errors);
            long c4xx = errors - c5xx;
            long c2xx = Math.max(0L, snapshot.total() - errors);
            Map<String, Object> distribution = new LinkedHashMap<>();
            distribution.put("c2xx", c2xx);
            distribution.put("c4xx", c4xx);
            distribution.put("c5xx", c5xx);

            Map<String, Object> row = new LinkedHashMap<>();
            row.put("route_id", String.valueOf(route.getId()));
            row.put("route_name", route.getRouteName());
            row.put("route_type", route.getRouteType());
            row.put("path", normalized);
            row.put("status", route.getStatus());
            row.put("hits_24h", snapshot.total());
            row.put("qps", 0d);
            row.put("avg_latency_ms", round3(avgMs));
            row.put("p95_latency_ms", null);
            row.put("errors", errors);
            row.put("status_codes", distribution);
            row.put("upstream", upstreamHealth.data().get(String.valueOf(route.getId())));
            row.put("source", "snapshot");
            // quantile_fallback 仅 Prometheus 模式标注 quantile 序列缺失，快照模式恒 false
            row.put("quantile_fallback", Boolean.FALSE);
            markDegraded(row,
                    snapshotResult.degraded() || upstreamHealth.degraded(),
                    joinReasons(snapshotResult.reason(), upstreamHealth.degraded() ? upstreamHealth.reason() : null));
            rows.add(row);
        }
        rows.sort(this::byHitsDesc);
        return rows;
    }

    // ==================== Prometheus 查询与解析 ====================

    /** 独立 RestClient：连接 2s / 读取 5s（与 MonitorTimeseriesService 同款超时口径）。 */
    private static RestClient buildPrometheusClient() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(2000);
        factory.setReadTimeout(5000);
        return RestClient.builder().requestFactory(factory).build();
    }

    /**
     * 单条查询提交到 {@link #QUERY_POOL} 并行执行；降级约定仍在 {@link #tryQuery} 内
     * 完成（worker 线程 catch 一切异常 → 空 Map），故 {@code join()} 永不因业务异常抛出。
     * 失败序列名并发安全地记入 {@code failed}，由调用方在全部 join 后聚合。
     */
    private <K, V> CompletableFuture<Map<K, V>> submitQuery(String query, String name,
                                                            Set<String> failed,
                                                            Function<JsonNode, Map<K, V>> extractor) {
        return CompletableFuture.supplyAsync(() -> tryQuery(query, name, failed, extractor), QUERY_POOL);
    }

    /**
     * 单条查询独立降级（运行于 QUERY_POOL worker 线程）：失败 → warn → 记入 failed
     * （并发安全集合，调用方 join 后读取）并返回空 Map（视为无数据，不拖垮其余序列）。
     * 全部查询都失败时由调用方决定整表回退快照。
     */
    private <K, V> Map<K, V> tryQuery(String query, String name, Set<String> failed,
                                      Function<JsonNode, Map<K, V>> extractor) {
        try {
            return extractor.apply(instantQuery(query));
        } catch (Exception e) {
            failed.add(name);
            log.warn("[路由流量聚合] Prometheus 查询 {} 失败，按无数据处理: {}", name, e.getMessage());
            return Map.of();
        }
    }

    /** instant query：GET {prometheus-url}/api/v1/query?query=...，返回 data.result。 */
    private JsonNode instantQuery(String query) throws Exception {
        URI uri = UriComponentsBuilder.fromHttpUrl(prometheusUrl)
                .path("/api/v1/query")
                .queryParam("query", query)
                .build()
                .encode()
                .toUri();
        ResponseEntity<String> entity = prometheusClient.get().uri(uri).retrieve().toEntity(String.class);
        String body = entity.getBody(); // S20-B3：@Nullable 双调用收敛为单次取值
        if (!entity.getStatusCode().is2xxSuccessful() || body == null || body.isBlank()) {
            throw new IllegalStateException("Prometheus 响应异常: HTTP " + entity.getStatusCode());
        }
        JsonNode root = objectMapper.readTree(body);
        // body 是 "null"/空对象（空响应）→ 视为该查询无数据，返回 NullNode（下游循环零次），
        // 不抛：个别序列缺失不应拖垮整表
        if (root == null) {
            // Jackson readTree(String) 对空入参的 @Nullable 口径：视为无数据
            return com.fasterxml.jackson.databind.node.NullNode.getInstance();
        }
        if (root.isNull() || root.isMissingNode()) {
            return root;
        }
        if (!"success".equals(root.path("status").asText())) {
            throw new IllegalStateException("Prometheus 查询失败: " + root.path("error").asText(""));
        }
        return root.path("data").path("result");
    }

    /** instant vector → path → value（sum/max by (path) 保证每 path 单序列）。 */
    private Map<String, Double> extractInstant(JsonNode result) {
        Map<String, Double> out = new HashMap<>();
        for (JsonNode series : result) {
            String path = series.path("metric").path("path").asText("");
            JsonNode sample = series.path("value");
            if (path.isEmpty() || !sample.isArray() || sample.size() < 2) {
                continue;
            }
            out.put(path, sample.get(1).asDouble(0d));
        }
        return out;
    }

    /** instant vector → path → (status → 增量计数)。status 标签缺失按 "unknown" 归桶。 */
    private Map<String, Map<String, Double>> extractStatusSeries(JsonNode result) {
        Map<String, Map<String, Double>> out = new HashMap<>();
        for (JsonNode series : result) {
            String path = series.path("metric").path("path").asText("");
            String status = series.path("metric").path("status").asText("unknown");
            JsonNode sample = series.path("value");
            if (path.isEmpty() || !sample.isArray() || sample.size() < 2) {
                continue;
            }
            out.computeIfAbsent(path, k -> new LinkedHashMap<>())
                    .put(status, sample.get(1).asDouble(0d));
        }
        return out;
    }

    /**
     * 归桶铁律：2 前缀 → c2xx；5 前缀 → c5xx；其余（4xx/3xx/非数字等未知）一律归
     * c4xx（未知按错误保守记 4xx）。返回 [c2xx, c4xx, c5xx]。
     */
    private long[] bucketStatus(Map<String, Double> statusRates) {
        long c2xx = 0;
        long c4xx = 0;
        long c5xx = 0;
        for (Map.Entry<String, Double> entry : statusRates.entrySet()) {
            long count = Math.round(entry.getValue());
            String status = entry.getKey();
            if (status.startsWith("2")) {
                c2xx += count;
            } else if (status.startsWith("5")) {
                c5xx += count;
            } else {
                c4xx += count;
            }
        }
        return new long[]{c2xx, c4xx, c5xx};
    }

    // ==================== 工具 ====================

    /**
     * 与 MetricsPlugin（数据面）/MonitorTimeseriesService 同款 path 归一：UUID 段与
     * 数字段 → {@code {id}}，超长截断 100。独立副本：测试中 timeseriesService 为
     * Mockito mock 不可调用，且管理台/数据面两侧必须逐字一致。
     */
    static String normalizePath(String path) {
        if (path == null) return "unknown";
        String normalized = path.replaceAll("/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}", "/{id}");
        normalized = normalized.replaceAll("/\\d+", "/{id}");
        if (normalized.length() > 100) {
            normalized = normalized.substring(0, 100);
        }
        return normalized;
    }

    /** hits_24h 降序（并列按 route_id 升序，保证幂等行序）。 */
    private int byHitsDesc(Map<String, Object> left, Map<String, Object> right) {
        long leftHits = ((Number) left.get("hits_24h")).longValue();
        long rightHits = ((Number) right.get("hits_24h")).longValue();
        if (leftHits != rightHits) {
            return leftHits > rightHits ? -1 : 1;
        }
        return String.valueOf(left.get("route_id")).compareTo(String.valueOf(right.get("route_id")));
    }

    private double round3(double v) {
        return Math.round(v * 1000d) / 1000d;
    }
}
