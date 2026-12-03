package fun.commons.gateway4j.admin.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import fun.commons.framework4j.redis.manager.MultiRedisManager;
import fun.commons.gateway4j.admin.mapper.ConfigPushLogMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ConfigSyncStatusServiceTest {

    private static final String SYNC_KEY = ConfigSyncStatusService.CONFIG_SYNC_KEY;
    private static final long NOW = System.currentTimeMillis();

    @Mock private MultiRedisManager multiRedisManager;
    @Mock private StringRedisTemplate stringRedisTemplate;
    @Mock private HashOperations<String, Object, Object> hashOperations;
    @Mock private ConfigPushLogMapper pushLogMapper;

    private ConfigSyncStatusService service;

    @BeforeEach
    void setUp() {
        service = new ConfigSyncStatusService(multiRedisManager, pushLogMapper, new ObjectMapper());
        lenient().when(multiRedisManager.getStringRedisTemplate("default")).thenReturn(stringRedisTemplate);
        lenient().when(stringRedisTemplate.opsForHash()).thenReturn(hashOperations);
    }

    private static Map<Object, Object> fields(Object... pairs) {
        Map<Object, Object> out = new HashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            out.put(pairs[i], pairs[i + 1]);
        }
        return out;
    }

    private static String json(String instance, long version, String fingerprint, long updatedAt) {
        return "{\"version\":" + version + ",\"fingerprint\":\"" + fingerprint
                + "\",\"updated_at\":" + updatedAt + ",\"instance\":\"" + instance + "\"}";
    }

    /** key 契约逐字固定：gateway4j:config:sync（与数据面写入侧约定）。 */
    @Test
    void redisKeyContractStaysVerbatim() {
        assertEquals("gateway4j:config:sync", SYNC_KEY);
        assertEquals(120_000L, ConfigSyncStatusService.FRESH_WINDOW_MS);
    }

    /** S19-B4：两实例水位并存且版本追平 → available=true + in_sync=true（全部实例口径）+ instance_count=2。 */
    @Test
    @SuppressWarnings("unchecked")
    void allInstancesInSyncWhenVersionsMatch() {
        when(hashOperations.entries(SYNC_KEY)).thenReturn(fields(
                "it-a", json("it-a", 12, "abc123", NOW),
                "it-b", json("it-b", 12, "abc123", NOW)));
        when(pushLogMapper.selectMaxGlobalConfigVersion()).thenReturn(12L);

        var result = service.readSyncStatus();

        assertEquals(true, result.get("available"));
        assertEquals(12L, result.get("db_version"));
        assertEquals(true, result.get("in_sync"), "两实例都追平 → 全部实例 in_sync");
        assertEquals(2, result.get("instance_count"));
        assertFalse(result.containsKey("instances_out_of_sync"), "全部同步时不点名");
        List<Map<String, Object>> instances = (List<Map<String, Object>>) result.get("instances");
        assertEquals(2, instances.size());
        assertEquals("it-a", instances.get(0).get("instance"));
        assertEquals("it-b", instances.get(1).get("instance"));
        // 每实例行附 in_sync
        assertEquals(true, instances.get(0).get("in_sync"));
        assertEquals(true, instances.get(1).get("in_sync"));
        // 兼容字段 gateway = updated_at 最新的实例视图（四键形状不变）
        Map<String, Object> gateway = (Map<String, Object>) result.get("gateway");
        assertEquals(12L, ((Number) gateway.get("version")).longValue());
        assertEquals("abc123", gateway.get("fingerprint"));
        assertEquals(NOW, ((Number) gateway.get("updated_at")).longValue());
        assertThat(instances.stream().map(i -> String.valueOf(i.get("instance")))
                .anyMatch(name -> name.equals(gateway.get("instance")))).isTrue();
    }

    /** S19-B4 核心：任一实例掉队 → in_sync=false 且 instances_out_of_sync 点名。 */
    @Test
    @SuppressWarnings("unchecked")
    void oneDriftedInstanceBreaksGlobalSyncAndIsNamed() {
        when(hashOperations.entries(SYNC_KEY)).thenReturn(fields(
                "it-a", json("it-a", 10, "old", NOW),
                "it-b", json("it-b", 11, "new", NOW)));
        when(pushLogMapper.selectMaxGlobalConfigVersion()).thenReturn(11L);

        var result = service.readSyncStatus();

        assertEquals(true, result.get("available"));
        assertEquals(false, result.get("in_sync"), "it-a 掉队 → 全局不是 in_sync");
        assertEquals(List.of("it-a"), result.get("instances_out_of_sync"));
        List<Map<String, Object>> instances = (List<Map<String, Object>>) result.get("instances");
        assertEquals(false, instances.get(0).get("in_sync"));
        assertEquals(true, instances.get(1).get("in_sync"));
    }

    /**
     * S19-B4 内容漂移：version 追平但某实例 fingerprint 与集群共识不一致
     * （DB 行编辑可以不 bump config_version）→ 判掉队并点名（共识 = 多数派指纹，
     * 两实例并列取字典序最小「fp-1」，漂移方 "fp-drifted" 被点名）。
     */
    @Test
    void fingerprintDriftAtSameVersionIsNamed() {
        when(hashOperations.entries(SYNC_KEY)).thenReturn(fields(
                "it-a", json("it-a", 12, "fp-drifted", NOW),
                "it-b", json("it-b", 12, "fp-1", NOW)));
        when(pushLogMapper.selectMaxGlobalConfigVersion()).thenReturn(12L);

        var result = service.readSyncStatus();

        assertEquals(true, result.get("available"));
        assertEquals(false, result.get("in_sync"), "内容漂移 → 全局不是 in_sync");
        assertEquals(List.of("it-a"), result.get("instances_out_of_sync"));
    }

    /** 死实例剔除：updated_at 超 120s 新鲜窗口的 field 不并入判定（HASH field 无独立 TTL）。 */
    @Test
    void staleInstanceFieldsAreExcluded() {
        when(hashOperations.entries(SYNC_KEY)).thenReturn(fields(
                "it-alive", json("it-alive", 12, "fp", NOW),
                "it-dead", json("it-dead", 3, "stale", NOW - ConfigSyncStatusService.FRESH_WINDOW_MS - 1)));
        when(pushLogMapper.selectMaxGlobalConfigVersion()).thenReturn(12L);

        var result = service.readSyncStatus();

        assertEquals(1, result.get("instance_count"), "死实例不计入");
        assertEquals(true, result.get("in_sync"));
        assertFalse(result.containsKey("instances_out_of_sync"));
    }

    /** 版本落后（DB 更新、网关未 reload）→ in_sync=false（发布未生效确认）。 */
    @Test
    void versionMismatchReportsNotInSync() {
        when(hashOperations.entries(SYNC_KEY)).thenReturn(fields(
                "gw-1", json("gw-1", 10, "old", NOW)));
        when(pushLogMapper.selectMaxGlobalConfigVersion()).thenReturn(11L);

        var result = service.readSyncStatus();

        assertEquals(true, result.get("available"));
        assertEquals(11L, result.get("db_version"));
        assertEquals(false, result.get("in_sync"));
        assertEquals(List.of("gw-1"), result.get("instances_out_of_sync"));
    }

    /** H1 未上线 / TTL 过期 → 无新鲜实例 → available=false、gateway=null、in_sync=false，绝不 500。 */
    @Test
    void missingKeyReportsUnavailable() {
        when(hashOperations.entries(SYNC_KEY)).thenReturn(Map.of());
        when(pushLogMapper.selectMaxGlobalConfigVersion()).thenReturn(7L);

        var result = assertDoesNotThrow(() -> service.readSyncStatus());

        assertEquals(false, result.get("available"));
        assertNull(result.get("gateway"));
        assertEquals(7L, result.get("db_version"));
        assertEquals(false, result.get("in_sync"));
        assertEquals(0, result.get("instance_count"));
    }

    /** Redis 拒连 → available=false，不抛异常。 */
    @Test
    void redisFailureReportsUnavailableWithoutThrowing() {
        when(hashOperations.entries(SYNC_KEY)).thenThrow(new RedisConnectionFailureException("conn refused"));
        when(pushLogMapper.selectMaxGlobalConfigVersion()).thenReturn(3L);

        var result = assertDoesNotThrow(() -> service.readSyncStatus());

        assertEquals(false, result.get("available"));
        assertEquals(false, result.get("in_sync"));
    }

    /** 坏 JSON → available=false。 */
    @Test
    void malformedWatermarkReportsUnavailable() {
        when(hashOperations.entries(SYNC_KEY)).thenReturn(fields("gw-1", "not-json{"));

        var result = service.readSyncStatus();

        assertEquals(false, result.get("available"));
    }

    /** DB 查询失败 → db_version 按 0 降级，接口不抛。 */
    @Test
    void dbFailureDegradesToZero() {
        when(hashOperations.entries(SYNC_KEY)).thenReturn(fields(
                "gw-1", json("gw-1", 5, "x", NOW)));
        when(pushLogMapper.selectMaxGlobalConfigVersion()).thenThrow(new RuntimeException("db down"));

        var result = assertDoesNotThrow(() -> service.readSyncStatus());

        assertEquals(0L, result.get("db_version"));
        assertEquals(true, result.get("available"));
        assertEquals(false, result.get("in_sync"));
    }

    // ==================== S13-B5：降级显式标记（degraded 键恒在） ====================

    /** 成功路径 → degraded=false，不带 reason。 */
    @Test
    void successPathIsNotDegraded() {
        when(hashOperations.entries(SYNC_KEY)).thenReturn(fields(
                "gw-1", json("gw-1", 12, "a", NOW)));
        when(pushLogMapper.selectMaxGlobalConfigVersion()).thenReturn(12L);

        var result = service.readSyncStatus();

        assertEquals(false, result.get("degraded"));
        assertFalse(result.containsKey("degraded_reason"));
    }

    /** key 缺失（水位未知）= 真实事实，不算降级 → degraded=false。 */
    @Test
    void missingKeyIsNotDegraded() {
        when(hashOperations.entries(SYNC_KEY)).thenReturn(Map.of());
        when(pushLogMapper.selectMaxGlobalConfigVersion()).thenReturn(1L);

        var result = service.readSyncStatus();

        assertEquals(false, result.get("available"));
        assertEquals(false, result.get("degraded"));
    }

    /** Redis 读失败 → degraded=true + 中文 reason（不含异常类名）。 */
    @Test
    void redisFailureMarksDegraded() {
        when(hashOperations.entries(SYNC_KEY)).thenThrow(new RedisConnectionFailureException("conn refused"));
        when(pushLogMapper.selectMaxGlobalConfigVersion()).thenReturn(3L);

        var result = service.readSyncStatus();

        assertEquals(true, result.get("degraded"));
        String reason = (String) result.get("degraded_reason");
        assertNotNull(reason);
        assertFalse(reason.contains("Exception"), "reason 不带内部异常类名: " + reason);
    }

    /** DB 查询失败 → degraded=true + reason（available 仍 true：水位在）。 */
    @Test
    void dbFailureMarksDegraded() {
        when(hashOperations.entries(SYNC_KEY)).thenReturn(fields(
                "gw-1", json("gw-1", 5, "x", NOW)));
        when(pushLogMapper.selectMaxGlobalConfigVersion()).thenThrow(new RuntimeException("db down"));

        var result = service.readSyncStatus();

        assertEquals(true, result.get("degraded"));
        assertNotNull(result.get("degraded_reason"));
        assertEquals(true, result.get("available"));
    }
}
