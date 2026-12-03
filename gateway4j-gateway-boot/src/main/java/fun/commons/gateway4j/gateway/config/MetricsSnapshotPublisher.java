package fun.commons.gateway4j.gateway.config;

import fun.commons.gateway4j.common.util.JsonUtils;
import fun.commons.gateway4j.engine.metrics.InFlightRequestTracker;
import fun.commons.framework4j.redis.manager.MultiRedisManager;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Publishes this JVM's route metrics into Redis so the admin console (a
 * separate JVM) can render the monitor dashboard.
 *
 * <p>Cross-JVM gap: MetricsPlugin increments meters on the data plane's
 * MeterRegistry (gateway-boot, port 9300), while admin's MonitorController
 * aggregates on its own JVM's registry (admin-boot, port 9301) — and traffic
 * only ever flows through 9300, so the dashboard read a permanent zero. This
 * publisher scans the local registry every 5s and mirrors per-path aggregates
 * into Redis for the admin side to merge into its sums.</p>
 *
 * <p>Cross-agent contract (verbatim, do not rename): Redis HASH key
 * {@code gateway4j:metrics:routes}, field = {@code <path>#<instanceId>} where
 * {@code <path>} is the meter {@code path} tag verbatim (the same value
 * MonitorController matches against normalizePath(route.getPath())) and
 * {@code <instanceId>} is {@link DataPlaneInstanceId#resolve} (S19-B4：多实例
 * 部署每实例写自己的 field，后写不得覆盖他实例——修前整键 HASH putAll 后写覆盖，
 * 双实例监控失真). value = compact JSON
 * {@code {"total":N,"errors":N,"errors_5xx":N,"latency_ms_sum":F,"latency_count":N,"active":N,"updated_at":epoch_ms}}
 * (total/errors/errors_5xx/latency_count/active integers, latency_ms_sum fractional
 * millis). {@code errors} stays the FULL error sum (4xx+5xx+unknown) so old
 * consumers keep working; {@code errors_5xx} (S17-B1 patch) is the sum of the
 * {@code requests.errors} counters whose {@code status} tag starts with "5" —
 * the admin snapshot branch derives its c4xx/c5xx split from it (old snapshots
 * without the key degrade to c5xx=0 on the reader side). {@code active} is the
 * in-flight request count for that path (P1-1), read live from the
 * {@link InFlightRequestTracker} — it is always present (0 when no requests are
 * in flight or no tracker is wired), <b>single-instance 口径</b>（admin 侧合并为
 * 各实例之和的集群近似；单实例精确值见 gateway 的 {@code gateway4j_in_flight}
 * gauge，S19-B5）。Every publish cycle ends with {@code EXPIRE 60}; 多实例共存时
 * key 级 EXPIRE 被存活实例续期，已死实例的陈旧 field 由 admin 读侧按
 * {@code updated_at} 新鲜窗口（60s）跳过——HASH field 无独立 TTL，这是唯一
 * 死实例剔除手段.</p>
 *
 * <p><b>老实例混跑兼容（注释口径，不另实现）</b>：不写 per-instance field 的旧版本
 * 数据面仍写裸 {@code path} field；admin 读侧把无 {@code #} 的 field 当作
 * {@code legacy} 实例一并合并求和，滚动升级窗口内的混跑集群合计依然正确。</p>
 *
 * <p>Meter selection mirrors MonitorController#sumByPath exactly: meter name
 * {@code endsWith} "requests.total" / "requests.errors" / "request.latency",
 * grouped by the {@code path} tag — so plugin rows with a custom
 * {@code metrics_prefix} are all swept in and same-path values from multiple
 * prefixes sum (correct semantics). Entirely fail-open: any Redis error is
 * rate-limited-logged and swallowed; the scheduled loop never exits and the
 * forwarding pipeline never depends on this side channel.</p>
 */
public class MetricsSnapshotPublisher {

    private static final Logger log = LoggerFactory.getLogger(MetricsSnapshotPublisher.class);

    /** Cross-agent contract key (admin side reads it) — keep verbatim. */
    public static final String METRICS_SNAPSHOT_KEY = "gateway4j:metrics:routes";

    /**
     * field 分隔符：{@code <path>#<instanceId>}（S19-B4）。path 归一化（URL 片段）
     * 不含 {@code #}，实例标识由 {@link DataPlaneInstanceId#sanitize} 保证不含
     * {@code #}，按最后一个 {@code #} 切分无双义。admin 读侧
     * {@code MetricsSnapshotReader} 同口径解析——勿单方面修改。
     */
    public static final String FIELD_SEPARATOR = "#";

    /** Data-plane death → snapshot gone within this TTL. */
    static final long TTL_SECONDS = 60L;
    /** Redis failure WARN is rate-limited to one line per this window. */
    private static final long WARN_INTERVAL_MS = 60_000L;

    // Same endsWith matching as MonitorController.sumByPath (no leading dot on purpose).
    static final String TOTAL_SUFFIX = "requests.total";
    static final String ERRORS_SUFFIX = "requests.errors";
    static final String LATENCY_SUFFIX = "request.latency";

    private final MultiRedisManager redisManager;
    private final MeterRegistry meterRegistry;
    private final InFlightRequestTracker inFlightTracker;
    /** 发布时的实例标识来源（每次发布解析一次，支持 local.server.port 就绪后变准）。 */
    private final org.springframework.core.env.Environment environment;

    private volatile long lastWarnAtMs = 0L;

    public MetricsSnapshotPublisher(MultiRedisManager redisManager, MeterRegistry meterRegistry) {
        this(redisManager, meterRegistry, null, null);
    }

    public MetricsSnapshotPublisher(MultiRedisManager redisManager, MeterRegistry meterRegistry,
                                    InFlightRequestTracker inFlightTracker) {
        this(redisManager, meterRegistry, inFlightTracker, null);
    }

    public MetricsSnapshotPublisher(MultiRedisManager redisManager, MeterRegistry meterRegistry,
                                    InFlightRequestTracker inFlightTracker,
                                    org.springframework.core.env.Environment environment) {
        this.redisManager = redisManager;
        this.meterRegistry = meterRegistry;
        this.inFlightTracker = inFlightTracker;
        this.environment = environment;
    }

    /**
     * 5s cadence (tunable via {@code gateway4j.metrics.snapshot-interval-ms}):
     * local meters → per-path aggregates → Redis HASH + EXPIRE 60.
     */
    @Scheduled(fixedDelayString = "${gateway4j.metrics.snapshot-interval-ms:5000}", initialDelay = 10_000)
    public void publishSnapshot() {
        try {
            String instanceId = DataPlaneInstanceId.resolve(environment);
            Map<String, String> snapshot = collectSnapshot(meterRegistry, System.currentTimeMillis());
            if (snapshot.isEmpty()) {
                // no local data (metrics plugin absent/disabled) → don't create the key;
                // any previous hash ages out via its own EXPIRE
                return;
            }
            Map<String, String> fields = new LinkedHashMap<>();
            snapshot.forEach((path, json) -> fields.put(path + FIELD_SEPARATOR + instanceId, json));
            StringRedisTemplate template = redisManager.getStringRedisTemplate();
            template.opsForHash().putAll(METRICS_SNAPSHOT_KEY, fields);
            template.expire(METRICS_SNAPSHOT_KEY, TTL_SECONDS, TimeUnit.SECONDS);
        } catch (Exception e) {
            warnRateLimited("Failed to publish metrics snapshot to Redis (fail-open): {}", e.getMessage());
        }
    }

    private void warnRateLimited(String format, Object arg) {
        long now = System.currentTimeMillis();
        long last = lastWarnAtMs;
        if (now - last >= WARN_INTERVAL_MS) {
            lastWarnAtMs = now;
            log.warn(format, arg);
        }
    }

    /**
     * Pure aggregator (unit-testable): scan the local registry, group by the
     * {@code path} tag — total/errors/latency_count sum as integers,
     * latency_ms_sum as (possibly fractional) millis; {@code active} is the
     * live in-flight count from the tracker (always emitted; 0 without one).
     */
    Map<String, String> collectSnapshot(MeterRegistry registry, long nowEpochMs) {
        // path → [total, errors, latency_count, errors_5xx]
        Map<String, long[]> integers = new LinkedHashMap<>();
        Map<String, Double> latencyMsSum = new LinkedHashMap<>();
        for (Meter meter : registry.getMeters()) {
            String path = meter.getId().getTag("path");
            if (path == null) {
                continue;
            }
            String name = meter.getId().getName();
            if (name.endsWith(TOTAL_SUFFIX) && meter instanceof Counter counter) {
                integers.computeIfAbsent(path, p -> new long[4])[0] += (long) counter.count();
            } else if (name.endsWith(ERRORS_SUFFIX) && meter instanceof Counter counter) {
                integers.computeIfAbsent(path, p -> new long[4])[1] += (long) counter.count();
                // S17-B1 补丁：按 status 标签拆出 5xx 份额（admin 快照分支据此分桶
                // c4xx/c5xx；此前快照只有合计，502 在大盘上被全记成 c4xx）。
                String status = meter.getId().getTag("status");
                if (status != null && status.startsWith("5")) {
                    integers.computeIfAbsent(path, p -> new long[4])[3] += (long) counter.count();
                }
            } else if (name.endsWith(LATENCY_SUFFIX) && meter instanceof Timer timer) {
                integers.computeIfAbsent(path, p -> new long[4])[2] += timer.count();
                latencyMsSum.merge(path, timer.totalTime(TimeUnit.MILLISECONDS), Double::sum);
            }
        }
        Map<String, String> snapshot = new LinkedHashMap<>();
        for (Map.Entry<String, long[]> e : integers.entrySet()) {
            Map<String, Object> value = new LinkedHashMap<>();
            value.put("total", e.getValue()[0]);
            value.put("errors", e.getValue()[1]);
            value.put("errors_5xx", e.getValue()[3]);
            value.put("latency_ms_sum", latencyMsSum.getOrDefault(e.getKey(), 0d));
            value.put("latency_count", e.getValue()[2]);
            value.put("active", inFlightTracker == null ? 0L : inFlightTracker.activeFor(e.getKey()));
            value.put("updated_at", nowEpochMs);
            snapshot.put(e.getKey(), JsonUtils.toCompactJson(value));
        }
        return snapshot;
    }
}
