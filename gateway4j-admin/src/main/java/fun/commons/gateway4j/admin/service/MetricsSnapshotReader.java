package fun.commons.gateway4j.admin.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import fun.commons.framework4j.redis.manager.MultiRedisManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

/**
 * 路由指标跨 JVM 快照读取（管理面只读）。
 *
 * <p>跨 agent 契约：gateway 数据面（gateway4j-gateway-boot）的
 * MetricsSnapshotPublisher 每 5s 把本 JVM MeterRegistry 按 {@code path} tag
 * 聚合后的指标写入 Redis HASH，key = {@link #METRICS_SNAPSHOT_KEY}，
 * field = meter 的 path tag 原文，value = JSON
 * {"total":N,"errors":N,"errors_5xx":N,"latency_ms_sum":F,"latency_count":N,"active":N,"updated_at":epoch_ms}，
 * 每轮写完 EXPIRE 60。{@code active} 字段为 H1 扩展（在途请求数，构建 Gauge），
 * {@code errors_5xx} 为 S17-B1 扩展（requests.errors 中 status 标签 5 前缀的份额，
 * admin 快照分支据此拆 c4xx/c5xx）；读取侧对旧格式缺字段一律回退 0。</p>
 *
 * <p>本类只补本地注册表的空缺：管理台 JVM 没有流量经过，本地 MeterRegistry
 * 恒为空，真实指标都在数据面 JVM。key 不存在 / field 不存在 / Redis 拒连 /
 * 坏 JSON 一律返回 {@link #ZERO}，绝不抛异常（监控接口静默降级为 0）。</p>
 */
@Service
public class MetricsSnapshotReader {

    private static final Logger log = LoggerFactory.getLogger(MetricsSnapshotReader.class);

    /** gateway 数据面写入的指标快照 key（与 MetricsSnapshotPublisher 约定，勿单方面修改）。 */
    public static final String METRICS_SNAPSHOT_KEY = "gateway4j:metrics:routes";

    /** 全 0 快照（快照不可用时的降级值）。 */
    public static final MetricsSnapshot ZERO = new MetricsSnapshot(0L, 0L, 0L, 0d, 0L, 0L);

    private final MultiRedisManager multiRedisManager;
    private final ObjectMapper objectMapper;

    public MetricsSnapshotReader(MultiRedisManager multiRedisManager, ObjectMapper objectMapper) {
        this.multiRedisManager = multiRedisManager;
        this.objectMapper = objectMapper;
    }

    /**
     * 读取指定 path 的指标快照分量；任何失败（key/field 不存在、Redis 拒连、坏 JSON）
     * 都返回 {@link #ZERO}，绝不抛出。
     */
    public MetricsSnapshot readByPath(String path) {
        return readByPathDetailed(path).snapshot();
    }

    /**
     * 同 {@link #readByPath}，但把「读数据源失败」显式带出（S13-B5 契约：监控接口降级
     * 要标 {@code degraded:true}，不再静默按空）。
     *
     * <p>口径：<b>真失败</b>（Redis 拒连/数据源缺失/内容非 JSON 对象）→ degraded=true +
     * 中文一句话 reason（不含内部异常类名）；key/field 不存在、空白值 = 数据面本就没写
     * （TTL 过期/尚未打流量）→ <b>不算降级</b>（degraded=false，ZERO 快照是真实事实）。</p>
     */
    public SnapshotResult readByPathDetailed(String path) {
        if (path == null || path.isBlank()) {
            return new SnapshotResult(ZERO, false, null);
        }
        try {
            StringRedisTemplate template = multiRedisManager.getStringRedisTemplate("default");
            Object raw = template.opsForHash().get(METRICS_SNAPSHOT_KEY, path);
            if (!(raw instanceof String json) || json.isBlank()) {
                // TTL 过期 / 数据面尚未写入 / field 不存在 → 无快照，按 0 处理（非降级）
                return new SnapshotResult(ZERO, false, null);
            }
            JsonNode node = objectMapper.readTree(json);
            if (node == null || !node.isObject()) {
                log.warn("[指标快照] key={} field={} 内容非 JSON 对象，按 0 处理", METRICS_SNAPSHOT_KEY, path);
                return new SnapshotResult(ZERO, true, "指标快照内容非 JSON 对象，已按 0 处理");
            }
            return new SnapshotResult(new MetricsSnapshot(
                    node.path("total").asLong(0L),
                    node.path("errors").asLong(0L),
                    node.path("errors_5xx").asLong(0L),
                    node.path("latency_ms_sum").asDouble(0d),
                    node.path("latency_count").asLong(0L),
                    node.path("active").asLong(0L)), false, null);
        } catch (Exception e) {
            // Redis 连接失败 / 数据源缺失等一律按 0 处理，绝不 500；显式标记降级
            log.warn("[指标快照] 读取失败（key={} field={}），按 0 处理: {}",
                    METRICS_SNAPSHOT_KEY, path, e.getMessage());
            return new SnapshotResult(ZERO, true, "指标快照读取失败（Redis 不可用），已按 0 处理");
        }
    }

    /** 快照读取结果：分量 + 是否降级 + 降级原因（中文一句话，degraded=false 时 reason 为 null）。 */
    public record SnapshotResult(MetricsSnapshot snapshot, boolean degraded, String reason) {}


    /**
     * 快照分量（只读值对象）。total/errors/errors_5xx/latency_count/active 为整数，
     * latency_ms_sum 为毫秒（可带小数）。active = 在途请求数、errors_5xx = 错误里
     * status 5 前缀的份额（S17-B1 补丁）——两者旧版数据面可能缺字段，读取一律回退 0。
     */
    public record MetricsSnapshot(long total, long errors, long errors5xx, double latencyMsSum,
                                  long latencyCount, long active) {
    }
}
