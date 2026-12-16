package fun.commons.gateway4j.admin.service;

import fun.commons.framework4j.redis.manager.MultiRedisManager;
import fun.commons.gateway4j.common.model.Route;
import fun.commons.gateway4j.common.security.OutboundAddressGuard;
import fun.commons.gateway4j.common.util.JsonUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 上游主动探测（P2-6 第一阶）：每 30s 对全部 PUBLISHED BACKEND 路由的
 * {@code upstream_url} 发 HEAD（5s 超时；失败 GET 兜底一次——不少实现不支持 HEAD），
 * 结果写 Redis HASH {@code gateway4j:upstream:health}：
 * <pre>
 * key   = gateway4j:upstream:health
 * field = route_id
 * value = {"reachable":bool,"latency_ms":N,"checked_at":epoch_ms}
 * TTL   = 90s（key 级，探测停摆后自动过期，避免僵尸健康态）
 * </pre>
 *
 * <p><b>可达口径</b>：HEAD 应答 2xx/3xx = 可达；HEAD 应答非 2xx/3xx（405/501/5xx 等——
 * 不少实现不支持 HEAD，HEAD 的状态码不说明实例死活）或 HEAD 抛异常 → <b>GET 兜底一次</b>，
 * 以 GET 的应答为准：status &lt; 500 可达（含 3xx/4xx——只要服务在应答即视为可达；4xx 多为
 * 鉴权/路径语义，不代表实例宕机），连接拒绝/超时/5xx = 不可达。</p>
 *
 * <p><b>容错</b>：调度级异常一律吞掉 + 限频日志（同因 60s 内只记一次），绝不影响
 * 管理面主流程；探测整体失败时 HASH 自然过期，前端读到 upstream=null。</p>
 *
 * <p><b>S18-B2 出站守卫</b>：探测目标先过 {@link OutboundAddressGuard}（CIDR 黑名单，
 * 缺省 link-local + 云元数据段，私网/回环不拦）——按需 {@link #probe(String)} 与定时
 * {@link #probeOne} 共用这一个入口，命中黑名单不发任何网络请求，判不可达并带
 * 「安全策略」文案。</p>
 */
@Slf4j
@Service
public class UpstreamHealthProbe {

    /** Redis HASH key（/v1/monitor/routes/status 的 upstream 字段同源读取）。 */
    public static final String HEALTH_KEY = "gateway4j:upstream:health";

    /** 单次探测超时（HEAD 与兜底 GET 各自计时）。 */
    static final Duration TIMEOUT = Duration.ofSeconds(5);

    /** HASH key TTL：略大于探测间隔，停摆后快速失效。 */
    static final Duration TTL = Duration.ofSeconds(90);

    /** 同因异常日志限频窗口。 */
    static final long ERROR_LOG_INTERVAL_MS = 60_000;

    private final RouteService routeService;
    private final ObjectProvider<MultiRedisManager> redisManagers;
    private final HttpClient httpClient;
    /** S18-B2 出站地址守卫：探测目标先过 CIDR 黑名单（link-local/云元数据）再发请求。 */
    private final OutboundAddressGuard guard;
    private volatile long lastErrorLogAt = 0L;

    /** Spring 装配入口：守卫 bean 由 {@code SecurityGuardConfiguration} 提供。 */
    @org.springframework.beans.factory.annotation.Autowired
    public UpstreamHealthProbe(RouteService routeService,
                               ObjectProvider<MultiRedisManager> redisManagers,
                               OutboundAddressGuard guard) {
        this.routeService = routeService;
        this.redisManagers = redisManagers;
        this.guard = guard == null ? new OutboundAddressGuard() : guard;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(TIMEOUT)
                // 3xx 不跟随：既把重定向目标视为可达，也避免探测被引到外网
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    /** 便捷构造（既有测试/手工装配口径）：缺省黑名单守卫。 */
    public UpstreamHealthProbe(RouteService routeService,
                               ObjectProvider<MultiRedisManager> redisManagers) {
        this(routeService, redisManagers, new OutboundAddressGuard());
    }

    /** 测试注入点：给定预构建 HttpClient（守卫用缺省黑名单）。 */
    UpstreamHealthProbe(RouteService routeService,
                        ObjectProvider<MultiRedisManager> redisManagers,
                        HttpClient httpClient) {
        this.routeService = routeService;
        this.redisManagers = redisManagers;
        this.guard = new OutboundAddressGuard();
        this.httpClient = httpClient;
    }

    /**
     * 每 30s 一轮（fixedDelay：上一轮结束后再计时，慢轮不堆积）。
     * initialDelay 15s：错开启动期 Flyway/缓存预热高峰。
     */
    @Scheduled(fixedDelay = 30_000, initialDelay = 15_000)
    public void probeAll() {
        try {
            MultiRedisManager redis = redisManagers.getIfAvailable();
            if (redis == null) {
                return;
            }
            List<Route> routes = routeService.listRoutes("BACKEND", "PUBLISHED", null);
            StringRedisTemplate template = redis.getStringRedisTemplate("default");
            java.util.Set<String> activeIds = new java.util.HashSet<>();
            if (routes != null) {
                for (Route route : routes) {
                    if (route.getId() != null) {
                        activeIds.add(String.valueOf(route.getId()));
                    }
                    try {
                        probeOne(template, route);
                    } catch (Exception e) {
                        logThrottled("单路由探测失败（route_id={}，吞掉继续）: {}",
                                route.getId(), e.getMessage());
                    }
                }
            }
            pruneStaleFields(template, activeIds);
        } catch (Exception e) {
            logThrottled("上游探测调度异常（吞掉，不影响主流程）: {}", e.getMessage());
        }
    }

    /** 单路由探测 + 写 HASH。package-private 便于单测。 */
    void probeOne(StringRedisTemplate template, Route route) {
        String url = route.getUpstreamUrl();
        if (url == null || url.isBlank()) {
            return;
        }
        ProbeResult result = probe(url);
        writeHealth(template, String.valueOf(route.getId()), result.reachable(), result.latencyMs());
    }

    /**
     * S15-B3：对单个 URL 做一次同步探测（按需探测端点与定时探测 {@link #probeOne}
     * 共用同一段逻辑，HEAD→GET 兜底口径与 5s 超时完全同源）。<b>只探测不写 Redis</b>
     * ——健康 HASH 快照仍由定时探测独占，本方法无任何副作用。
     *
     * <p>口径：HEAD 2xx/3xx 直接判可达（method=HEAD）；HEAD 非 2xx/3xx（405/501/5xx
     * 等——不少实现不支持 HEAD）或 HEAD 抛异常 → GET 兜底一次，以 GET 的应答为准
     * （status &lt; 500 可达，method=GET）；连接拒绝/超时/5xx = 不可达，error 带出
     * 底层原因（如 {@code Connection refused} / {@code Request timed out}）。</p>
     */
    public ProbeResult probe(String url) {
        // S18-B2：先过出站守卫再发任何请求——link-local/云元数据地址按需探测与定时
        // probeOne 都从这里拦截，reachable=false + error 带安全策略文案。
        if (guard.blocked(url)) {
            log.warn("[上游探测] 目标地址被安全策略禁止（link-local/元数据地址）: {}",
                    url == null ? "" : url.trim());
            return new ProbeResult(false, null, 1L, "NONE",
                    System.currentTimeMillis(),
                    "目标地址被安全策略禁止（link-local/元数据地址）");
        }
        long startNanos = System.nanoTime();
        try {
            HttpRequest head = HttpRequest.newBuilder(URI.create(url.trim()))
                    .method("HEAD", HttpRequest.BodyPublishers.noBody())
                    .timeout(TIMEOUT)
                    .build();
            int status = httpClient.send(head, HttpResponse.BodyHandlers.discarding()).statusCode();
            if (status >= 200 && status < 400) {
                return result(startNanos, true, status, "HEAD", null);
            }
        } catch (IOException | RuntimeException headFailed) {
            // IO/断连类失败也值得 GET 兜底一次（既有语义）
        } catch (InterruptedException interrupted) {
            // 恢复中断标志后仍走 GET 兜底；GET 侧 send 会立即再中断 → 不可达（与原吞中断同果）
            Thread.currentThread().interrupt();
        }
        return probeByGet(url, startNanos);
    }

    /** GET 兜底：以 GET 的应答为准（status &lt; 500 可达，同既有口径）；再失败 = 不可达。 */
    private ProbeResult probeByGet(String url, long startNanos) {
        try {
            HttpRequest get = HttpRequest.newBuilder(URI.create(url.trim()))
                    .GET()
                    .timeout(TIMEOUT)
                    .build();
            HttpResponse<Void> response =
                    httpClient.send(get, HttpResponse.BodyHandlers.discarding());
            int status = response.statusCode();
            boolean reachable = status < 500;
            return result(startNanos, reachable, status, "GET",
                    reachable ? null : "上游应答 " + status + "（5xx 视为不可达）");
        } catch (Exception getFailed) {
            return result(startNanos, false, null, "GET", describe(getFailed));
        }
    }

    /**
     * 不可达原因文案：连接拒绝类（{@link java.net.ConnectException}）无论有无 message
     * 都归一为「Connection refused」（macOS JDK 的拒连异常 message 为 null，但语义即拒连）；
     * 其余取异常链上第一条非空 message（超时为 {@code Request timed out}），全空回落类名。
     */
    private static String describe(Throwable failed) {
        for (Throwable cur = failed; cur != null; cur = cur.getCause()) {
            if (cur instanceof java.net.ConnectException) {
                String message = cur.getMessage();
                return message == null || message.isBlank() ? "Connection refused" : message;
            }
        }
        for (Throwable cur = failed; cur != null; cur = cur.getCause()) {
            String message = cur.getMessage();
            if (message != null && !message.isBlank()) {
                return message;
            }
        }
        return failed.getClass().getSimpleName();
    }

    /** 汇总探测结果：latency 覆盖 HEAD+兜底 GET 全程（毫秒，&lt;1ms 记 1——契约要求 &gt;0）。 */
    private static ProbeResult result(long startNanos, boolean reachable, Integer statusCode,
                                      String method, String error) {
        long latencyMs = Math.max(1L, (System.nanoTime() - startNanos) / 1_000_000L);
        return new ProbeResult(reachable, statusCode, latencyMs, method,
                System.currentTimeMillis(), error);
    }

    /**
     * S15-B3 单次探测结果（定时探测与按需端点共用；定时快照仍只落
     * reachable/latency_ms/checked_at 三个字段，形状零变化）。
     *
     * @param reachable  可达与否（HEAD 2xx/3xx，或兜底 GET status &lt; 500）
     * @param statusCode 最终决定结果的那次应答的状态码；连接拒绝/超时（无应答）为 null
     * @param latencyMs  HEAD+兜底 GET 全程耗时（毫秒，恒 &gt; 0）
     * @param method     决定结果的探测方法：HEAD（一锤定音）或 GET（兜底）
     * @param checkedAt  探测完成时刻（epoch ms）
     * @param error      不可达原因（连接拒绝/超时的底层消息、5xx 说明）；可达为 null
     */
    public record ProbeResult(boolean reachable, Integer statusCode, long latencyMs,
                              String method, long checkedAt, String error) {}

    private void writeHealth(StringRedisTemplate template, String routeId,
                             boolean reachable, long latencyMs) {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("reachable", reachable);
        value.put("latency_ms", latencyMs);
        value.put("checked_at", System.currentTimeMillis());
        template.opsForHash().put(HEALTH_KEY, routeId, JsonUtils.toCompactJson(value));
        template.expire(HEALTH_KEY, TTL);
    }

    /** 删除单个路由的上游健康快照 field（删路由时调用，容错不抛）。 */
    public void evictRoute(Long routeId) {
        if (routeId == null) {
            return;
        }
        try {
            MultiRedisManager redis = redisManagers.getIfAvailable();
            if (redis == null) {
                return;
            }
            redis.getStringRedisTemplate("default")
                    .opsForHash().delete(HEALTH_KEY, String.valueOf(routeId));
        } catch (Exception e) {
            logThrottled("清理已删路由上游健康态失败（route_id={}，吞掉继续）: {}", routeId, e.getMessage());
        }
    }

    /** 清理 HASH 中已不在当前 PUBLISHED BACKEND 集合里的陈旧 field（防历史残留跨重启堆积）。 */
    private void pruneStaleFields(StringRedisTemplate template, java.util.Set<String> activeIds) {
        try {
            java.util.Set<Object> existing = template.opsForHash().keys(HEALTH_KEY);
            if (existing == null || existing.isEmpty()) {
                return;
            }
            List<Object> stale = new java.util.ArrayList<>();
            for (Object key : existing) {
                if (key != null && !activeIds.contains(String.valueOf(key))) {
                    stale.add(key);
                }
            }
            if (!stale.isEmpty()) {
                template.opsForHash().delete(HEALTH_KEY, stale.toArray());
            }
        } catch (Exception e) {
            logThrottled("清理陈旧上游健康态失败（吞掉继续）: {}", e.getMessage());
        }
    }

    /** 异常限频日志：同因 60s 内只记一次 WARN。 */
    private void logThrottled(String pattern, Object... args) {
        long now = System.currentTimeMillis();
        if (now - lastErrorLogAt >= ERROR_LOG_INTERVAL_MS) {
            lastErrorLogAt = now;
            log.warn(pattern, args);
        }
    }

    /**
     * 读取全部健康态（route_id → {reachable,latency_ms,checked_at}）。
     * key 不存在/Redis 拒连/坏 JSON 一律返回空 Map，绝不抛（监控接口静默降级 null）。
     */
    public Map<String, Map<String, Object>> readAll() {
        return readAllDetailed().data();
    }

    /**
     * 同 {@link #readAll}，但把「读数据源失败」显式带出（S13-B5 契约：降级要标
     * {@code degraded:true}，不再静默按空）。key 不存在（探测还没跑过/已过期）不算降级；
     * Redis 拒连/数据源缺失等异常才算（degraded=true + 中文一句话）。
     */
    public HealthSnapshot readAllDetailed() {
        try {
            MultiRedisManager redis = redisManagers.getIfAvailable();
            if (redis == null) {
                return new HealthSnapshot(Map.of(), true, "上游健康探测数据源未装配（Redis 不可用）");
            }
            Map<Object, Object> entries = redis.getStringRedisTemplate("default")
                    .opsForHash().entries(HEALTH_KEY);
            Map<String, Map<String, Object>> result = new LinkedHashMap<>();
            for (Map.Entry<Object, Object> entry : entries.entrySet()) {
                if (!(entry.getValue() instanceof String json) || json.isBlank()) {
                    continue;
                }
                try {
                    Map<String, Object> parsed = JsonUtils.parseObject(json, Map.class);
                    if (parsed != null) {
                        result.put(String.valueOf(entry.getKey()), parsed);
                    }
                } catch (Exception badRow) {
                    log.warn("[上游探测] 健康值解析失败（field={}）: {}",
                            entry.getKey(), badRow.getMessage());
                }
            }
            return new HealthSnapshot(result, false, null);
        } catch (Exception e) {
            log.warn("[上游探测] 健康态读取失败（Redis 不可达？），按空处理: {}", e.getMessage());
            return new HealthSnapshot(Map.of(), true, "上游健康态读取失败（Redis 不可用），已按空处理");
        }
    }

    /** 健康态读取结果：数据 + 是否降级 + 降级原因（degraded=false 时 reason 为 null）。 */
    public record HealthSnapshot(Map<String, Map<String, Object>> data, boolean degraded, String reason) {}
}
