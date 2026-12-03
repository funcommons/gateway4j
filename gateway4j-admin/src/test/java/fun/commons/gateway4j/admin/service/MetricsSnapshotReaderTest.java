package fun.commons.gateway4j.admin.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import fun.commons.framework4j.redis.exception.RedisDataSourceException;
import fun.commons.framework4j.redis.manager.MultiRedisManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class MetricsSnapshotReaderTest {

    private static final String KEY = MetricsSnapshotReader.METRICS_SNAPSHOT_KEY;
    private static final String PATH = "/e2e/mtest/**";
    private static final long NOW = System.currentTimeMillis();

    @Mock private MultiRedisManager multiRedisManager;
    @Mock private StringRedisTemplate stringRedisTemplate;
    @Mock private HashOperations<String, Object, Object> hashOperations;

    private MetricsSnapshotReader reader;

    @BeforeEach
    void setUp() {
        reader = new MetricsSnapshotReader(multiRedisManager, new ObjectMapper());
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

    @Test
    void redisKeyContractStaysVerbatim() {
        assertEquals("gateway4j:metrics:routes", MetricsSnapshotReader.METRICS_SNAPSHOT_KEY);
        // S19-B4：field 分隔符与新鲜窗口契约
        assertEquals("#", MetricsSnapshotReader.FIELD_SEPARATOR);
        assertEquals(60_000L, MetricsSnapshotReader.FRESH_WINDOW_MS);
    }

    /** S19-B4：per-instance field 按前缀合并——多实例 hits/errors/active 求和。 */
    @Test
    void mergesPerInstanceFieldsAcrossInstances() {
        when(hashOperations.entries(KEY)).thenReturn(fields(
                PATH + "#it-a",
                "{\"total\":3,\"errors\":1,\"errors_5xx\":1,\"latency_ms_sum\":150.5,\"latency_count\":2,\"active\":1,\"updated_at\":" + NOW + "}",
                PATH + "#it-b",
                "{\"total\":7,\"errors\":2,\"errors_5xx\":2,\"latency_ms_sum\":149.5,\"latency_count\":3,\"active\":2,\"updated_at\":" + NOW + "}",
                "/other/**#it-a", "{\"total\":99,\"updated_at\":" + NOW + "}"));

        MetricsSnapshotReader.MetricsSnapshot snapshot = reader.readByPath(PATH);

        assertEquals(10L, snapshot.total());
        assertEquals(3L, snapshot.errors());
        assertEquals(3L, snapshot.errors5xx());
        assertEquals(300.0, snapshot.latencyMsSum());
        assertEquals(5L, snapshot.latencyCount());
        assertEquals(3L, snapshot.active(), "active 合并口径 = 各实例之和（集群在途近似）");
    }

    /** 老实例混跑兼容：无 # 的 legacy 裸 path field 也并入合并（滚动升级窗口合计正确）。 */
    @Test
    void legacyPlainPathFieldIsMergedAsExtraContributor() {
        when(hashOperations.entries(KEY)).thenReturn(fields(
                PATH + "#it-a",
                "{\"total\":3,\"updated_at\":" + NOW + "}",
                PATH,
                "{\"total\":4,\"errors\":1,\"latency_ms_sum\":100,\"latency_count\":2,\"updated_at\":" + NOW + "}"));

        MetricsSnapshotReader.MetricsSnapshot snapshot = reader.readByPath(PATH);

        assertEquals(7L, snapshot.total());
        assertEquals(1L, snapshot.errors());
    }

    /** 死实例剔除：updated_at 超过 60s 新鲜窗口的 field 不并入（HASH field 无独立 TTL）。 */
    @Test
    void staleInstanceFieldsAreExcludedFromMerge() {
        when(hashOperations.entries(KEY)).thenReturn(fields(
                PATH + "#it-alive",
                "{\"total\":3,\"active\":1,\"updated_at\":" + NOW + "}",
                PATH + "#it-dead",
                "{\"total\":500,\"active\":99,\"updated_at\":" + (NOW - MetricsSnapshotReader.FRESH_WINDOW_MS - 1) + "}"));

        MetricsSnapshotReader.MetricsSnapshot snapshot = reader.readByPath(PATH);

        assertEquals(3L, snapshot.total());
        assertEquals(1L, snapshot.active());
    }

    /** 老格式兼容：updated_at 缺失按新鲜处理（旧版数据面不剔除）。 */
    @Test
    void missingUpdatedAtIsTreatedAsFresh() {
        when(hashOperations.entries(KEY)).thenReturn(fields(
                PATH, "{\"total\":9}"));
        assertEquals(9L, reader.readByPath(PATH).total());
    }

    /** SSE instance_count：新鲜 per-instance field 去重计数，legacy/陈旧不计。 */
    @Test
    void instanceCountCountsDistinctFreshInstances() {
        when(hashOperations.entries(KEY)).thenReturn(fields(
                PATH + "#it-a", "{\"updated_at\":" + NOW + "}",
                PATH + "#it-b", "{\"updated_at\":" + NOW + "}",
                "/x/**#it-b", "{\"updated_at\":" + NOW + "}",
                PATH, "{\"total\":1}", // legacy：不计实例
                "/y/**#it-dead", "{\"updated_at\":1}")); // 陈旧：不计实例

        assertEquals(2, reader.instanceCount());
    }

    @Test
    void instanceCountIsZeroOnRedisFailure() {
        when(hashOperations.entries(KEY)).thenThrow(new RedisConnectionFailureException("conn refused"));
        assertEquals(0, reader.instanceCount());
    }

    @Test
    void missingFieldFallsBackToZero() {
        when(hashOperations.entries(KEY)).thenReturn(Map.of());

        MetricsSnapshotReader.MetricsSnapshot snapshot = reader.readByPath(PATH);

        assertEquals(MetricsSnapshotReader.ZERO, snapshot);
    }

    @Test
    void blankPathShortCircuitsWithoutTouchingRedis() {
        assertEquals(MetricsSnapshotReader.ZERO, reader.readByPath(null));
        assertEquals(MetricsSnapshotReader.ZERO, reader.readByPath("  "));
        verifyNoInteractions(stringRedisTemplate);
    }

    @Test
    void redisFailureFallsBackToZeroInsteadOfThrowing() {
        when(hashOperations.entries(KEY)).thenThrow(new RedisConnectionFailureException("conn refused"));

        assertEquals(MetricsSnapshotReader.ZERO, reader.readByPath(PATH));
    }

    @Test
    void datasourceMissingFallsBackToZeroInsteadOfThrowing() {
        reset(multiRedisManager);
        when(multiRedisManager.getStringRedisTemplate("default"))
                .thenThrow(new RedisDataSourceException("数据源 [default] 不存在"));

        assertEquals(MetricsSnapshotReader.ZERO, reader.readByPath(PATH));
    }

    @Test
    void malformedJsonFallsBackToZero() {
        when(hashOperations.entries(KEY)).thenReturn(fields(PATH, "not-a-json{"));

        assertEquals(MetricsSnapshotReader.ZERO, reader.readByPath(PATH));
    }

    @Test
    void nonObjectJsonFallsBackToZero() {
        when(hashOperations.entries(KEY)).thenReturn(fields(PATH, "[1,2,3]"));

        assertEquals(MetricsSnapshotReader.ZERO, reader.readByPath(PATH));
    }

    @Test
    void missingOptionalFieldsFallBackToZeroComponents() {
        when(hashOperations.entries(KEY)).thenReturn(fields(PATH, "{\"total\":9,\"updated_at\":" + NOW + "}"));

        MetricsSnapshotReader.MetricsSnapshot snapshot = reader.readByPath(PATH);

        assertEquals(9L, snapshot.total());
        assertEquals(0L, snapshot.errors());
        assertEquals(0.0, snapshot.latencyMsSum());
        assertEquals(0L, snapshot.latencyCount());
    }

    /** P1-1：快照含 active 字段（H1 扩展契约）→ 原样读出在途请求数。 */
    @Test
    void readsActiveFieldWhenPresent() {
        when(hashOperations.entries(KEY)).thenReturn(fields(
                PATH, "{\"total\":3,\"errors\":1,\"latency_ms_sum\":150.5,\"latency_count\":2,\"active\":7,\"updated_at\":" + NOW + "}"));

        MetricsSnapshotReader.MetricsSnapshot snapshot = reader.readByPath(PATH);

        assertEquals(7L, snapshot.active());
    }

    /** 旧版快照缺 active 字段 → 回退 0（向后兼容）。 */
    @Test
    void missingActiveFieldFallsBackToZero() {
        when(hashOperations.entries(KEY)).thenReturn(fields(
                PATH, "{\"total\":3,\"errors\":1,\"latency_ms_sum\":150.5,\"latency_count\":2,\"updated_at\":" + NOW + "}"));

        assertEquals(0L, reader.readByPath(PATH).active());
    }

    // ==================== S13-B5：降级显式标记（degraded 不再静默按空） ====================

    /** Redis 读失败 → detailed 结果 degraded=true + 中文 reason（readByPath 仍按 0 降级）。 */
    @Test
    void detailedResultMarksDegradedOnRedisFailure() {
        when(hashOperations.entries(KEY)).thenThrow(new RedisConnectionFailureException("conn refused"));

        MetricsSnapshotReader.SnapshotResult result = reader.readByPathDetailed(PATH);

        assertEquals(MetricsSnapshotReader.ZERO, result.snapshot());
        assertTrue(result.degraded(), "数据源失败必须显式标记 degraded");
        assertNotNull(result.reason());
        assertFalse(result.reason().contains("Exception"), "reason 不带内部异常类名: " + result.reason());
    }

    /** 数据源缺失（字符串模板抛 RedisDataSourceException）→ degraded=true。 */
    @Test
    void detailedResultMarksDegradedOnDatasourceMissing() {
        reset(multiRedisManager);
        when(multiRedisManager.getStringRedisTemplate("default"))
                .thenThrow(new RedisDataSourceException("数据源 [default] 不存在"));

        MetricsSnapshotReader.SnapshotResult result = reader.readByPathDetailed(PATH);

        assertTrue(result.degraded());
        assertNotNull(result.reason());
    }

    /** 内容非 JSON 对象 → degraded=true（数据源坏了，不是「没有数据」）。 */
    @Test
    void detailedResultMarksDegradedOnMalformedJson() {
        when(hashOperations.entries(KEY)).thenReturn(fields(PATH, "[1,2,3]"));

        assertTrue(reader.readByPathDetailed(PATH).degraded());
    }

    /** key/field 不存在（TTL 过期/数据面未写）→ degraded=false：ZERO 是真实事实，不是降级。 */
    @Test
    void detailedResultNotDegradedOnMissingKey() {
        when(hashOperations.entries(KEY)).thenReturn(Map.of());

        MetricsSnapshotReader.SnapshotResult result = reader.readByPathDetailed(PATH);

        assertEquals(MetricsSnapshotReader.ZERO, result.snapshot());
        assertFalse(result.degraded());
        assertNull(result.reason());
    }

    /** 正常读出 → degraded=false。 */
    @Test
    void detailedResultNotDegradedOnSuccess() {
        when(hashOperations.entries(KEY)).thenReturn(fields(
                PATH + "#it-a", "{\"total\":3,\"errors\":1,\"updated_at\":" + NOW + "}"));

        MetricsSnapshotReader.SnapshotResult result = reader.readByPathDetailed(PATH);

        assertEquals(3L, result.snapshot().total());
        assertFalse(result.degraded());
        assertNull(result.reason());
    }
}
