package fun.commons.gateway4j.admin.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import fun.commons.framework4j.redis.manager.MultiRedisManager;
import fun.commons.gateway4j.admin.mapper.ConfigPushLogMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 发布生效确认（P1-3 admin 侧）：读数据面 reload 后写的同步水位，比对 DB 全局版本。
 *
 * <p>跨 agent 契约：engine（H1）每次 reload 成功后 SET
 * {@code gateway4j:config:sync} = JSON
 * {@code {"version":N,"fingerprint":"...","updated_at":<epoch ms>,"instance":"..."}}，
 * TTL 120s（120s 内无 reload 视为水位过期）。</p>
 *
 * <p>DB 侧版本取 {@link ConfigPushLogMapper#selectMaxGlobalConfigVersion()}
 * （GREATEST(max gw_route.config_version, max gw_plugin.config_version)）。
 * {@code in_sync = (gateway.version == db_version)}：网关已加载版本追平 DB 即认为发布已生效。</p>
 *
 * <p>Redis key 不存在 / 拒连 / 坏 JSON → {@code available=false} + gateway=null，
 * 绝不抛异常（风格对齐 PluginRuntimeStatusService：管理面静默降级，前端显示
 * 「网关水位未知」而不是报错）。db_version 查询失败同样降级为 0，不 500。</p>
 */
@Service
public class ConfigSyncStatusService {

    private static final Logger log = LoggerFactory.getLogger(ConfigSyncStatusService.class);

    /** engine reload 后写的同步水位 key（与 gateway4j-engine 写入侧约定，勿单方面修改）。 */
    public static final String CONFIG_SYNC_KEY = "gateway4j:config:sync";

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
     * 发布生效状态。
     *
     * <p>S13-B5：{@code degraded}/{@code degraded_reason} 键恒在——「数据源读失败」
     * （Redis 拒连/坏 JSON、DB 版本查询失败）显式置 true；key 缺失/TTL 过期是
     * 「水位未知」的真实事实（available=false 已表达），不算降级。</p>
     *
     * @return {@code {"available":boolean, "degraded":boolean, "degraded_reason"?,
     *         "gateway":{...}|null, "db_version":N, "in_sync":boolean}}
     *         available=false 表示网关水位未知（key 缺失/TTL 过期/Redis 失败/坏 JSON）
     */
    public Map<String, Object> readSyncStatus() {
        Map<String, Object> result = new LinkedHashMap<>();
        WatermarkResult gateway = readGatewayWatermark();
        DbVersionResult dbVersion = resolveDbVersion();

        boolean degraded = gateway.degraded() || dbVersion.degraded();
        result.put("available", gateway.watermark() != null);
        result.put("gateway", gateway.watermark());
        result.put("db_version", dbVersion.version());
        // 网关水位未知（available=false）时 in_sync 恒为 false：宁报未同步，不误报已生效
        result.put("in_sync", gateway.watermark() != null
                && longValue(gateway.watermark().get("version"), Long.MIN_VALUE) == dbVersion.version());
        result.put("degraded", degraded);
        if (degraded) {
            String reason = gateway.degraded() && dbVersion.degraded()
                    ? gateway.reason() + "；" + dbVersion.reason()
                    : gateway.degraded() ? gateway.reason() : dbVersion.reason();
            result.put("degraded_reason", reason);
        }
        return result;
    }

    /** 水位读取结果：watermark（null=未知）+ 是否降级 + 原因。 */
    private record WatermarkResult(Map<String, Object> watermark, boolean degraded, String reason) {}

    /** DB 版本读取结果：version + 是否降级 + 原因。 */
    private record DbVersionResult(long version, boolean degraded, String reason) {}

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

    /** 读 engine 写入的水位并归一为契约 Map；任何失败返回 null（available=false 路径），绝不抛出。 */
    @SuppressWarnings("unchecked")
    private WatermarkResult readGatewayWatermark() {
        try {
            StringRedisTemplate template = multiRedisManager.getStringRedisTemplate("default");
            String raw = template.opsForValue().get(CONFIG_SYNC_KEY);
            if (raw == null || raw.isBlank()) {
                // TTL 过期 / engine 尚未写入 / H1 未上线 → 水位未知（真实事实，非降级）
                return new WatermarkResult(null, false, null);
            }
            JsonNode node = objectMapper.readTree(raw);
            if (node == null || !node.isObject()) {
                log.warn("[配置同步水位] key={} 内容非 JSON 对象，按水位未知处理", CONFIG_SYNC_KEY);
                return new WatermarkResult(null, true, "网关水位内容非 JSON 对象，按水位未知处理");
            }
            return new WatermarkResult(objectMapper.convertValue(node, Map.class), false, null);
        } catch (Exception e) {
            // Redis 连接失败 / 数据源缺失等一律降级为水位未知，绝不 500；S13-B5：显式标记
            log.warn("[配置同步水位] 读取失败，按水位未知处理: {}", e.getMessage());
            return new WatermarkResult(null, true, "网关水位读取失败（Redis 不可用），按水位未知处理");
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
