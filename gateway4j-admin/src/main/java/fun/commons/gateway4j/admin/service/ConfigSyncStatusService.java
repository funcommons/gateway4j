package fun.commons.gateway4j.admin.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import fun.commons.framework4j.redis.manager.MultiRedisManager;
import fun.commons.gateway4j.admin.mapper.ConfigPushLogMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 发布生效确认（P1-3 admin 侧）：读数据面 reload 后写的同步水位，比对 DB 全局版本。
 *
 * <p>跨 agent 契约：gateway 数据面每次 reload 成功（+30s 心跳）后把水位写进
 * {@code gateway4j:config:sync}——<b>S19-B4 起为 HASH，field = instanceId</b>
 * （{@code gateway4j.instance-id} 覆盖或 {@code host:<local.server.port>}），
 * field value = JSON
 * {@code {"version":N,"fingerprint":"...","updated_at":<epoch ms>,"instance":"..."}}，
 * key TTL 120s（120s 内无任何实例续写 → 整键消失）。</p>
 *
 * <p><b>S19-B4 多实例口径</b>：修前单 STRING key 后写覆盖，多实例只能看到最后一个
 * 实例的水位。现读侧取<b>全部新鲜实例</b>（{@code updated_at} 在
 * {@link #FRESH_WINDOW_MS}=120s 内——HASH field 无独立 TTL，死实例的 field 靠
 * updated_at 剔除；缺失按新鲜处理向后兼容）：</p>
 * <ul>
 *   <li>{@code in_sync}（语义升级）= 存在新鲜实例 <b>且全部实例</b>都
 *       「{@code version == db_version} 且 fingerprint 与集群共识一致」（共识 =
 *       出现次数最多的指纹，并列取字典序最小保证确定性）。version 判「发布追平」，
 *       fingerprint 判「内容一致」（DB 行更新可以不 bump config_version 却改
 *       fingerprint，这正是 engine 30s 轮询比对 fingerprint 的原因）；任一实例掉队
 *       即 false（单实例部署行为与修前一致）；</li>
 *   <li>{@code instances}：每个新鲜实例一行
 *       {@code {instance, version, fingerprint, updated_at, in_sync}}（按 instance 名排序）；</li>
 *   <li>{@code instances_out_of_sync}：掉队实例名清单（点名），全部同步时键缺省；</li>
 *   <li>{@code instance_count}：新鲜实例数；</li>
 *   <li>{@code gateway}（兼容字段，前端 usePublishSync 消费）：{@code updated_at}
 *       最新的那个实例的水位视图，形状与修前一致。</li>
 * </ul>
 *
 * <p>DB 侧版本取 {@link ConfigPushLogMapper#selectMaxGlobalConfigVersion()}
 * （GREATEST(max gw_route.config_version, max gw_plugin.config_version)）。</p>
 *
 * <p>Redis key 不存在 / 无新鲜实例 / 拒连 / 坏 JSON → {@code available=false} +
 * gateway=null，绝不抛异常（风格对齐 PluginRuntimeStatusService：管理面静默降级，
 * 前端显示「网关水位未知」而不是报错）。db_version 查询失败同样降级为 0，不 500。
 * <b>老实例混跑兼容（注释口径）</b>：不写 HASH 的旧版本实例仍写 STRING key，
 * HGETALL 对 STRING key 抛 WRONGTYPE → 落入「读取失败」降级（degraded=true），
 * 旧 key 在其 120s TTL 过后消失，集群即恢复——滚动升级窗口内的短暂降级，不另做
 * 双读兼容。</p>
 */
@Service
public class ConfigSyncStatusService {

    private static final Logger log = LoggerFactory.getLogger(ConfigSyncStatusService.class);

    /** engine reload 后写的同步水位 key（与 gateway4j 数据面写入侧约定，勿单方面修改）。 */
    public static final String CONFIG_SYNC_KEY = "gateway4j:config:sync";

    /**
     * 新鲜窗口（毫秒）：{@code updated_at} 超过它 = 死实例 field，不并入判定。
     * 与写入侧 TTL 120s / 30s 心跳同源（心跳断流即视为死亡）。
     */
    public static final long FRESH_WINDOW_MS = 120_000L;

    private final MultiRedisManager multiRedisManager;
    private final ConfigPushLogMapper pushLogMapper;
    private final ObjectMapper objectMapper;

    public ConfigSyncStatusService(MultiRedisManager multiRedisManager,
                                   ConfigPushLogMapper pushLogMapper,
                                   ObjectMapper objectMapper) {
        this.multiRedisManager = multiRedisManager;
        this.pushLogMapper = pushLogMapper;
        this.objectMapper = objectMapper;
    }

    /**
     * 发布生效状态（多实例口径）。
     *
     * <p>S13-B5：{@code degraded}/{@code degraded_reason} 键恒在——「数据源读失败」
     * （Redis 拒连/坏 JSON、DB 版本查询失败）显式置 true；key 缺失/无新鲜实例是
     * 「水位未知」的真实事实（available=false 已表达），不算降级。</p>
     *
     * @return {@code {"available":boolean, "degraded":boolean, "degraded_reason"?,
     *         "gateway":{...}|null, "db_version":N, "in_sync":boolean,
     *         "instance_count":N, "instances":[...], "instances_out_of_sync":[...]?}}
     *         available=false 表示网关水位未知（key 缺失/TTL 过期/Redis 失败/坏 JSON）
     */
    public Map<String, Object> readSyncStatus() {
        Map<String, Object> result = new LinkedHashMap<>();
        WatermarkResult gateway = readGatewayWatermarks();
        DbVersionResult dbVersion = resolveDbVersion();

        List<Map<String, Object>> instances = gateway.instances();
        boolean available = !instances.isEmpty();
        // 基准 fingerprint = 集群共识（出现次数最多的指纹；并列取字典序最小者，保证
        // 确定性）——同一 DB 装载出的实例指纹必然一致，少数派 = 内容漂移/落后
        // （version 相同也判掉队；真正的发布追赶场景由 version 比对点名）
        String consensusFingerprint = consensusFingerprint(instances);
        // 每实例行附 in_sync（version 追平 DB 且 fingerprint 与共识一致）——点名用
        for (Map<String, Object> instance : instances) {
            instance.put("in_sync",
                    longValue(instance.get("version"), Long.MIN_VALUE) == dbVersion.version()
                            && matchesFingerprint(instance.get("fingerprint"), consensusFingerprint));
        }
        // in_sync = 全部新鲜实例都追平（任一掉队即 false；水位未知恒 false——
        // 宁报未同步，不误报已生效）
        boolean inSync = available && instances.stream().allMatch(i ->
                Boolean.TRUE.equals(i.get("in_sync")));
        List<String> outOfSync = instances.stream()
                .filter(i -> !Boolean.TRUE.equals(i.get("in_sync")))
                .map(i -> String.valueOf(i.get("instance")))
                .sorted()
                .toList();

        boolean degraded = gateway.degraded() || dbVersion.degraded();
        result.put("available", available);
        // 兼容字段：updated_at 最新的实例视图（单实例 = 修前行为不变）
        result.put("gateway", latestInstance(instances));
        result.put("db_version", dbVersion.version());
        result.put("in_sync", inSync);
        result.put("instance_count", instances.size());
        result.put("instances", instances);
        if (!outOfSync.isEmpty()) {
            result.put("instances_out_of_sync", outOfSync);
        }
        result.put("degraded", degraded);
        if (degraded) {
            String reason = gateway.degraded() && dbVersion.degraded()
                    ? gateway.reason() + "；" + dbVersion.reason()
                    : gateway.degraded() ? gateway.reason() : dbVersion.reason();
            result.put("degraded_reason", reason);
        }
        return result;
    }

    /** 水位读取结果：多实例水位行 + 是否降级 + 原因（instances 空表 = 水位未知）。 */
    private record WatermarkResult(List<Map<String, Object>> instances, boolean degraded, String reason) {}

    /** DB 版本读取结果：version + 是否降级 + 原因。 */
    private record DbVersionResult(long version, boolean degraded, String reason) {}

    /** updated_at 最新的实例（兼容字段 gateway 的取值）；空表返回 null。 */
    private static Map<String, Object> latestInstance(List<Map<String, Object>> instances) {
        return instances.stream()
                .max(Comparator.comparingLong(i -> longValue(i.get("updated_at"), 0L)))
                .orElse(null);
    }

    /**
     * 集群共识 fingerprint：出现次数最多者；并列（如两实例各持一值）取字典序最小，
     * 保证点名确定性。admin 没有独立的内容指纹 oracle（指纹由数据面按 DB 行算出），
     * 「多数派」是多实例下唯一可判定的漂移锚点；正常集群全部一致，少数派即漂移。
     */
    private static String consensusFingerprint(List<Map<String, Object>> instances) {
        Map<String, Long> counts = new java.util.HashMap<>();
        for (Map<String, Object> instance : instances) {
            counts.merge(normalizedFingerprint(instance.get("fingerprint")), 1L, Long::sum);
        }
        return counts.entrySet().stream()
                .min(Comparator.<Map.Entry<String, Long>>comparingLong(e -> -e.getValue())
                        .thenComparing(Map.Entry::getKey))
                .map(Map.Entry::getKey)
                .orElse("");
    }

    /** fingerprint 归一（null/缺失 → 空串，旧格式兼容），字符串比较用。 */
    private static String normalizedFingerprint(Object fingerprint) {
        return fingerprint == null ? "" : String.valueOf(fingerprint);
    }

    /** fingerprint 一致判定（双方先归一）。 */
    private static boolean matchesFingerprint(Object fingerprint, String reference) {
        return normalizedFingerprint(fingerprint).equals(reference == null ? "" : reference);
    }

    private static long longValue(Object raw, long fallback) {
        if (raw instanceof Number n) {
            return n.longValue();
        }
        try {
            return raw != null ? Long.parseLong(String.valueOf(raw)) : fallback;
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    /** 读全部实例水位并归一；任何失败返回空表 + degraded=true（available=false 路径），绝不抛出。 */
    private WatermarkResult readGatewayWatermarks() {
        try {
            StringRedisTemplate template = multiRedisManager.getStringRedisTemplate("default");
            Map<Object, Object> entries = template.opsForHash().entries(CONFIG_SYNC_KEY);
            if (entries.isEmpty()) {
                // TTL 过期 / 数据面尚未写入 / H1 未上线 → 水位未知（真实事实，非降级）
                return new WatermarkResult(List.of(), false, null);
            }
            long now = System.currentTimeMillis();
            List<Map<String, Object>> instances = new ArrayList<>();
            for (Map.Entry<Object, Object> entry : entries.entrySet()) {
                JsonNode node = parseNode(entry.getValue());
                if (node == null) {
                    // 单个 field 坏 JSON：跳过不拖垮整表，但显式降级（数据不可信）
                    log.warn("[配置同步水位] key={} field={} 内容非 JSON 对象，该实例按水位未知处理",
                            CONFIG_SYNC_KEY, entry.getKey());
                    return new WatermarkResult(List.of(), true,
                            "网关水位内容非 JSON 对象，按水位未知处理");
                }
                JsonNode updatedAt = node.path("updated_at");
                if (updatedAt.canConvertToLong() && now - updatedAt.asLong() > FRESH_WINDOW_MS) {
                    continue; // 死实例：心跳断流超过 TTL 窗口，按水位未知剔除
                }
                Map<String, Object> watermark = objectMapper.convertValue(node, Map.class);
                instances.add(watermark);
            }
            instances.sort(Comparator.comparing(i -> String.valueOf(i.get("instance"))));
            return new WatermarkResult(instances, false, null);
        } catch (Exception e) {
            // Redis 连接失败 / 数据源缺失 / STRING key（老实例混跑 WRONGTYPE）等一律
            // 降级为水位未知，绝不 500；S13-B5：显式标记
            log.warn("[配置同步水位] 读取失败，按水位未知处理: {}", e.getMessage());
            return new WatermarkResult(List.of(), true, "网关水位读取失败（Redis 不可用），按水位未知处理");
        }
    }

    private JsonNode parseNode(Object raw) {
        if (!(raw instanceof String json) || json.isBlank()) {
            return null;
        }
        try {
            JsonNode node = objectMapper.readTree(json);
            return node != null && node.isObject() ? node : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** DB 全局最大 config_version；查询失败按 0 记并 warn（与通知器口径一致）+ 显式标记降级。 */
    private DbVersionResult resolveDbVersion() {
        try {
            Long max = pushLogMapper.selectMaxGlobalConfigVersion();
            return new DbVersionResult(max != null ? max : 0L, false, null);
        } catch (Exception e) {
            log.warn("[配置同步水位] 查询 DB 全局 config_version 失败，按 0 记: {}", e.getMessage());
            return new DbVersionResult(0L, true, "DB 全局版本查询失败，按 0 记");
        }
    }
}
