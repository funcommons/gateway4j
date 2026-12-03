package fun.commons.gateway4j.admin.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import fun.commons.framework4j.redis.manager.MultiRedisManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * 路由指标跨 JVM 快照读取（管理面只读）。
 *
 * <p>跨 agent 契约：gateway 数据面（gateway4j-gateway-boot）的
 * MetricsSnapshotPublisher 每 5s 把本 JVM MeterRegistry 按 {@code path} tag
 * 聚合后的指标写入 Redis HASH，key = {@link #METRICS_SNAPSHOT_KEY}，
 * field = {@code <path>#<instanceId>}（S19-B4：多实例各写各的 field，后写不覆盖
 * 他实例；instanceId 来自数据面 {@code gateway4j.instance-id} 覆盖或
 * {@code host:<local.server.port>}），value = JSON
 * {"total":N,"errors":N,"errors_5xx":N,"latency_ms_sum":F,"latency_count":N,"active":N,"updated_at":epoch_ms}，
 * 每轮写完 EXPIRE 60。{@code active} 字段为 H1 扩展（在途请求数，构建 Gauge），
 * {@code errors_5xx} 为 S17-B1 扩展（requests.errors 中 status 标签 5 前缀的份额，
 * admin 快照分支据此拆 c4xx/c5xx）；读取侧对旧格式缺字段一律回退 0。</p>
 *
 * <p><b>S19-B4 合并口径（多实例）</b>：读整 HASH，把所有「path 段匹配」的 field
 * （含无 {@code #} 的裸 path field）合并：</p>
 * <ul>
 *   <li>total / errors / errors_5xx / latency_count / latency_ms_sum /
 *       <b>active</b> 全部跨实例求和——active 求和是「集群在途」近似（各实例
 *       采样时刻略有先后）；单实例精确在途见数据面 {@code gateway4j_in_flight}
 *       gauge（S19-B5）。</li>
 *   <li>avg 延迟由消费方按 Σlatency_ms_sum / Σlatency_count 计算，合并后口径
 *       不变（RouteTrafficSummaryService / MonitorTimeseriesService 均如此）。</li>
 *   <li>新鲜窗口 {@link #FRESH_WINDOW_MS}=60s（= 写侧 EXPIRE）：HASH field 没有独立
 *       TTL，而 key 级 EXPIRE 被存活实例续期，死实例的陈旧 field 只能靠
 *       {@code updated_at} 剔除——超过 60s 未续写的 field 视为死实例数据，不并入。
 *       {@code updated_at} 缺失（老格式）按新鲜处理（向后兼容）。</li>
 *   <li><b>老实例混跑兼容</b>：不写 per-instance field 的旧版本数据面仍写裸
 *       {@code path} field；本读侧把无 {@code #} 的 field 当作 {@code legacy}
 *       实例一并合并求和，滚动升级窗口内的混跑集群合计依然正确（注释口径，
 *       不另做双格式双写）。</li>
 * </ul>
 *
 * <p>本类只补本地注册表的空缺：管理台 JVM 没有流量经过，本地 MeterRegistry
 * 恒为空，真实指标都在数据面 JVM。key 不存在 / 无匹配 field / Redis 拒连 /
 * 坏 JSON 一律返回 {@link #ZERO}，绝不抛异常（监控接口静默降级为 0）。</p>
 */
@Service
public class MetricsSnapshotReader {

    private static final Logger log = LoggerFactory.getLogger(MetricsSnapshotReader.class);

    /** gateway 数据面写入的指标快照 key（与 MetricsSnapshotPublisher 约定，勿单方面修改）。 */
    public static final String METRICS_SNAPSHOT_KEY = "gateway4j:metrics:routes";

    /**
     * field 分隔符：{@code <path>#<instanceId>}（S19-B4，与数据面
     * MetricsSnapshotPublisher.FIELD_SEPARATOR 逐字对齐——两模块不共享常量，
     * 修改必须两侧同步）。
     */
    public static final String FIELD_SEPARATOR = "#";

    /**
     * 新鲜窗口（毫秒）：超过该时长未续写的 field 视为死实例数据不并入合并。
     * 与写侧 EXPIRE 60s 同源。
     */
    public static final long FRESH_WINDOW_MS = 60_000L;

    /** 全 0 快照（快照不可用时的降级值）。 */
    public static final MetricsSnapshot ZERO = new MetricsSnapshot(0L, 0L, 0L, 0d, 0L, 0L);

    private final MultiRedisManager multiRedisManager;
    private final ObjectMapper objectMapper;

    public MetricsSnapshotReader(MultiRedisManager multiRedisManager, ObjectMapper objectMapper) {
        this.multiRedisManager = multiRedisManager;
        this.objectMapper = objectMapper;
    }

    /**
     * 读取指定 path 的指标快照分量（多实例合并）；任何失败（key/field 不存在、
     * Redis 拒连、坏 JSON）都返回 {@link #ZERO}，绝不抛出。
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
     * （TTL 过期/尚未打流量）→ <b>不算降级</b>（degraded=false，ZERO 快照是真实事实）。
     * 死实例的陈旧 field（{@code updated_at} 超过 {@link #FRESH_WINDOW_MS}）按不存在
     * 处理，同样不算降级。</p>
     */
    public SnapshotResult readByPathDetailed(String path) {
        if (path == null || path.isBlank()) {
            return new SnapshotResult(ZERO, false, null);
        }
        try {
            StringRedisTemplate template = multiRedisManager.getStringRedisTemplate("default");
            Map<Object, Object> entries = template.opsForHash().entries(METRICS_SNAPSHOT_KEY);
            return mergeFields(path, entries);
        } catch (Exception e) {
            // Redis 连接失败 / 数据源缺失等一律按 0 处理，绝不 500；显式标记降级
            log.warn("[指标快照] 读取失败（key={} field={}），按 0 处理: {}",
                    METRICS_SNAPSHOT_KEY, path, e.getMessage());
            return new SnapshotResult(ZERO, true, "指标快照读取失败（Redis 不可用），已按 0 处理");
        }
    }

    /**
     * S19-B4：当前快照里的存活实例数（SSE {@code metrics} 事件的
     * {@code instance_count}）。按 field 的 {@code #} 后缀去重、新鲜窗口内才计入；
     * 无 {@code #} 的 legacy field 不计。任何失败返回 0（fail-open，绝不抛出）。
     */
    public int instanceCount() {
        try {
            StringRedisTemplate template = multiRedisManager.getStringRedisTemplate("default");
            Map<Object, Object> entries = template.opsForHash().entries(METRICS_SNAPSHOT_KEY);
            Set<String> instances = new HashSet<>();
            long now = System.currentTimeMillis();
            for (Map.Entry<Object, Object> entry : entries.entrySet()) {
                String field = String.valueOf(entry.getKey());
                int sep = field.lastIndexOf(FIELD_SEPARATOR);
                if (sep <= 0 || sep == field.length() - 1) {
                    continue; // legacy 裸 path field 无实例后缀，不计
                }
                JsonNode node = readNode(entry.getValue());
                if (node == null || !isFresh(node, now)) {
                    continue;
                }
                instances.add(field.substring(sep + 1));
            }
            return instances.size();
        } catch (Exception e) {
            log.warn("[指标快照] 实例数读取失败，按 0 处理: {}", e.getMessage());
            return 0;
        }
    }

    /** 合并同 path 的全部实例 field（含 legacy 裸 path field）；口径见类注释。 */
    private SnapshotResult mergeFields(String path, Map<Object, Object> entries) {
        long now = System.currentTimeMillis();
        long total = 0;
        long errors = 0;
        long errors5xx = 0;
        double latencyMsSum = 0;
        long latencyCount = 0;
        long active = 0;
        for (Map.Entry<Object, Object> entry : entries.entrySet()) {
            String field = String.valueOf(entry.getKey());
            if (!matchesPath(field, path)) {
                continue;
            }
            // 空白/非字符串值 = 该 field 本就没写有效数据（既有口径：非降级，按 0）
            if (!(entry.getValue() instanceof String json) || json.isBlank()) {
                continue;
            }
            JsonNode node;
            try {
                node = objectMapper.readTree(json);
            } catch (Exception parseFailure) {
                node = null;
            }
            if (node == null || !node.isObject()) {
                log.warn("[指标快照] key={} field={} 内容非 JSON 对象，按 0 处理",
                        METRICS_SNAPSHOT_KEY, field);
                return new SnapshotResult(ZERO, true, "指标快照内容非 JSON 对象，已按 0 处理");
            }
            if (!isFresh(node, now)) {
                continue; // 死实例陈旧 field：按不存在处理（非降级）
            }
            total += node.path("total").asLong(0L);
            errors += node.path("errors").asLong(0L);
            errors5xx += node.path("errors_5xx").asLong(0L);
            latencyMsSum += node.path("latency_ms_sum").asDouble(0d);
            latencyCount += node.path("latency_count").asLong(0L);
            active += node.path("active").asLong(0L);
        }
        return new SnapshotResult(new MetricsSnapshot(total, errors, errors5xx, latencyMsSum,
                latencyCount, active), false, null);
    }

    /** field 是否命中 path：{@code <path>#<instanceId>} 或 legacy 裸 path field。 */
    private static boolean matchesPath(String field, String path) {
        int sep = field.lastIndexOf(FIELD_SEPARATOR);
        if (sep < 0) {
            return field.equals(path); // legacy：旧版本数据面写的裸 path field
        }
        return field.substring(0, sep).equals(path);
    }

    private JsonNode readNode(Object raw) {
        if (!(raw instanceof String json) || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readTree(json);
        } catch (Exception e) {
            return null;
        }
    }


    /** updated_at 缺失（老格式）按新鲜处理；超窗 = 死实例数据。 */
    private static boolean isFresh(JsonNode node, long now) {
        JsonNode updatedAt = node.path("updated_at");
        if (updatedAt.isMissingNode() || !updatedAt.canConvertToLong()) {
            return true;
        }
        return now - updatedAt.asLong() <= FRESH_WINDOW_MS;
    }

    /** 快照读取结果：分量 + 是否降级 + 降级原因（中文一句话，degraded=false 时 reason 为 null）。 */
    public record SnapshotResult(MetricsSnapshot snapshot, boolean degraded, String reason) {}


    /**
     * 快照分量（只读值对象，多实例合并后的合计值）。total/errors/errors_5xx/
     * latency_count/active 为整数，latency_ms_sum 为毫秒（可带小数）。active =
     * 各实例在途数之和（集群口径）；errors_5xx = 错误里 status 5 前缀的份额
     * （S17-B1 补丁）——旧版数据面可能缺字段，读取一律回退 0。
     */
    public record MetricsSnapshot(long total, long errors, long errors5xx, double latencyMsSum,
                                  long latencyCount, long active) {
    }
}
