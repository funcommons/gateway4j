package fun.commons.gateway4j.gateway.config;

import fun.commons.gateway4j.engine.config.event.ConfigLoadedEvent;
import fun.commons.gateway4j.engine.config.sync.ConfigSyncService;
import fun.commons.gateway4j.engine.metrics.InFlightRequestTracker;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;

/**
 * S19-B5：数据面自观测 gauge——把原本只在内存/Redis 里可见的两个运维水位导出到
 * {@code /actuator/prometheus}（deploy/prometheus.yml 抓取，docs/operations/alerts 告警）：
 *
 * <ul>
 *   <li>{@code gateway4j.in_flight} → Prometheus {@code gateway4j_in_flight}：
 *       {@link InFlightRequestTracker} 全桶在途合计。影子回放请求在 tracker 层已被
 *       豁免（PluginExecutionFilter），不计入。<b>单实例口径</b>——每实例导出自己的
 *       序列，聚合告警写 {@code sum(gateway4j_in_flight)}（docs/operations/alerts 的
 *       GatewayInFlightBacklog 用 max by(instance) 逐实例判）。</li>
 *   <li>{@code gateway4j.config.sync.watermark.seconds} → Prometheus
 *       {@code gateway4j_config_sync_watermark_seconds}：now − 最近一次成功<b>同步
 *       检查</b>的秒数。票面给了「时间戳」与「水位年龄」两种形态，取<b>水位年龄</b>：
 *       直接可告警（{@code > 120} 即 stale），不需要 {@code time() − epoch} 与符号
 *       处理；尚无检查记录的实例导出 {@code -1}（告警表达式 {@code > 120} 天然不触发
 *       ——死进程由 GatewayInstanceDown 覆盖，假活由本告警覆盖）。</li>
 * </ul>
 *
 * <p><b>S19-B5 打回②的语义修正</b>：「成功同步检查」≠「成功装载」。引擎 60s 指纹轮询
 * 只在指纹变化时才 reload，空闲网关若以「最近装载」为锚，水位年龄单调增长、健康网关
 * 会被 GatewayConfigWatermarkStale 常态误报（实播实测 112→472）。现锚定
 * {@link ConfigSyncService#getLastSuccessfulSyncCheckAtMs()}——60s 轮询成功（无论是否
 * reload）、推送处理成功、启动首载种子检查、装载完成均刷新；DB 读失败（轮询抛异常）
 * 不刷新 → gauge 继续增长，正是告警想抓的形态。>120s = 连续两次轮询未成功（写侧
 * Redis 心跳 TTL 同为 120s）。</p>
 *
 * <p>命名口径与 MetricsPlugin 一致（micrometer 点号 → Prometheus 下划线）；构造期
 * 注册、gauge 引用恒稳，无泄漏面。</p>
 */
public class GatewayObservabilityMetrics {

    private static final Logger log = LoggerFactory.getLogger(GatewayObservabilityMetrics.class);

    /** Prometheus 序列名 {@code gateway4j_in_flight}（微米表名 {@code gateway4j.in_flight}）。 */
    static final String IN_FLIGHT_METRIC = "gateway4j.in_flight";

    /** Prometheus 序列名 {@code gateway4j_config_sync_watermark_seconds}。 */
    static final String WATERMARK_METRIC = "gateway4j.config.sync.watermark.seconds";

    /** 尚未完成任何同步检查时的水位值（告警表达式 {@code > 120} 不触发）。 */
    static final double WATERMARK_NEVER_LOADED = -1d;

    private final InFlightRequestTracker inFlightTracker;
    private final ConfigSyncService configSyncService;
    /** 最近一次成功装载配置的墙钟毫秒（0 = 尚未装载；装载必然跟随一次成功检查，作 max 兜底）。 */
    private volatile long lastLoadedAtMs = 0L;

    public GatewayObservabilityMetrics(MeterRegistry meterRegistry, InFlightRequestTracker inFlightTracker,
                                       ConfigSyncService configSyncService) {
        this.inFlightTracker = inFlightTracker;
        this.configSyncService = configSyncService;
        Gauge.builder(IN_FLIGHT_METRIC, inFlightTracker, t -> (double) t.totalInFlight())
                .description("In-flight (currently executing) request count, all route buckets summed")
                .register(meterRegistry);
        Gauge.builder(WATERMARK_METRIC, this, m -> m.watermarkSeconds())
                .description("Seconds since the last successful config sync check "
                        + "(poll/push/load; negative = never checked)")
                .register(meterRegistry);
        log.info("Observability gauges registered: {} (per-instance in-flight), {} "
                        + "(seconds since last successful config sync check)",
                IN_FLIGHT_METRIC, WATERMARK_METRIC);
    }

    /** 装载完成也刷新（兜底锚；所有现存装载路径之前都伴随一次成功的 checkVersion）。 */
    @EventListener
    public void onConfigLoaded(ConfigLoadedEvent event) {
        lastLoadedAtMs = System.currentTimeMillis();
    }

    /** gauge 取值：水位年龄秒数（无任何检查记录 = {@link #WATERMARK_NEVER_LOADED}）。 */
    double watermarkSeconds() {
        long lastSyncCheckAtMs = configSyncService.getLastSuccessfulSyncCheckAtMs();
        long lastLoadAtMs = lastLoadedAtMs;
        long anchor = Math.max(lastSyncCheckAtMs, lastLoadAtMs);
        return anchor == 0L ? WATERMARK_NEVER_LOADED
                : (System.currentTimeMillis() - anchor) / 1000d;
    }

    /** 测试/诊断：当前在途合计（透传 tracker）。 */
    long inFlight() {
        return inFlightTracker == null ? 0L : inFlightTracker.totalInFlight();
    }
}
