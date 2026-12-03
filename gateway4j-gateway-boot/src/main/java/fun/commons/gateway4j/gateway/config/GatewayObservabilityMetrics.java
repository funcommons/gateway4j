package fun.commons.gateway4j.gateway.config;

import fun.commons.gateway4j.engine.config.event.ConfigLoadedEvent;
import fun.commons.gateway4j.engine.metrics.InFlightRequestTracker;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;

/**
 * S19-B5：数据面自观测 gauge——把原本只在内存/Redis 里可见的两个运维水位导出到
 * {@code /actuator/prometheus}（deploy/prometheus.yml 抓取，docs/alerts 告警）：
 *
 * <ul>
 *   <li>{@code gateway4j.in_flight} → Prometheus {@code gateway4j_in_flight}：
 *       {@link InFlightRequestTracker} 全桶在途合计。影子回放请求在 tracker 层已被
 *       豁免（PluginExecutionFilter），不计入。<b>单实例口径</b>——每实例导出自己的
 *       序列，聚合告警写 {@code sum(gateway4j_in_flight)}（docs/alerts 的
 *       GatewayInFlightBacklog 用 max by(instance) 逐实例判）。</li>
 *   <li>{@code gateway4j.config.sync.watermark.seconds} → Prometheus
 *       {@code gateway4j_config_sync_watermark_seconds}：now − 最近一次成功装载配置
 *       （ConfigLoadedEvent）的秒数。票面给了「时间戳」与「水位年龄」两种形态，取
 *       <b>水位年龄</b>：直接可告警（{@code > 120} 即 stale），不需要
 *       {@code time() − epoch} 与符号处理；尚无装载记水的实例导出 {@code -1}
 *       （告警表达式 {@code > 120} 天然不触发——死进程由 GatewayInstanceDown 覆盖，
 *       假活由 Redis 心跳断流触发的本告警覆盖）。</li>
 * </ul>
 *
 * <p>命名口径与 MetricsPlugin 一致（micrometer 点号 → Prometheus 下划线）；构造期
 * 注册、事件只更新内部 {@code volatile} 时间戳——gauge 引用恒稳，无泄漏面。</p>
 */
public class GatewayObservabilityMetrics {

    private static final Logger log = LoggerFactory.getLogger(GatewayObservabilityMetrics.class);

    /** Prometheus 序列名 {@code gateway4j_in_flight}（微米表名 {@code gateway4j.in_flight}）。 */
    static final String IN_FLIGHT_METRIC = "gateway4j.in_flight";

    /** Prometheus 序列名 {@code gateway4j_config_sync_watermark_seconds}。 */
    static final String WATERMARK_METRIC = "gateway4j.config.sync.watermark.seconds";

    /** 尚未完成首次配置装载时的水位值（告警表达式 {@code > 120} 不触发）。 */
    static final double WATERMARK_NEVER_LOADED = -1d;

    private final InFlightRequestTracker inFlightTracker;
    /** 最近一次成功装载配置的墙钟毫秒（0 = 尚未装载）。 */
    private volatile long lastLoadedAtMs = 0L;

    public GatewayObservabilityMetrics(MeterRegistry meterRegistry, InFlightRequestTracker inFlightTracker) {
        this.inFlightTracker = inFlightTracker;
        Gauge.builder(IN_FLIGHT_METRIC, inFlightTracker, t -> (double) t.totalInFlight())
                .description("In-flight (currently executing) request count, all route buckets summed")
                .register(meterRegistry);
        Gauge.builder(WATERMARK_METRIC, this, m -> m.watermarkSeconds())
                .description("Seconds since the last successful config load (negative = never loaded)")
                .register(meterRegistry);
        log.info("Observability gauges registered: {} (per-instance in-flight), {} (seconds since last config load)",
                IN_FLIGHT_METRIC, WATERMARK_METRIC);
    }

    /** 配置装载成功（启动首载 / 推送触发 / 30s 轮询触发）→ 刷新水位。 */
    @EventListener
    public void onConfigLoaded(ConfigLoadedEvent event) {
        lastLoadedAtMs = System.currentTimeMillis();
    }

    /** gauge 取值：水位年龄秒数（未装载过 = {@link #WATERMARK_NEVER_LOADED}）。 */
    double watermarkSeconds() {
        long loadedAt = lastLoadedAtMs;
        return loadedAt == 0L ? WATERMARK_NEVER_LOADED
                : (System.currentTimeMillis() - loadedAt) / 1000d;
    }

    /** 测试/诊断：当前在途合计（透传 tracker）。 */
    long inFlight() {
        return inFlightTracker == null ? 0L : inFlightTracker.totalInFlight();
    }
}
