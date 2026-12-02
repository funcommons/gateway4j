package fun.commons.gateway4j.gateway.config;

import fun.commons.framework4j.redis.manager.MultiRedisManager;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class MetricsSnapshotPublisherTest {

    private static final String KEY = MetricsSnapshotPublisher.METRICS_SNAPSHOT_KEY;

    @Mock private MultiRedisManager redisManager;
    @Mock private StringRedisTemplate stringRedisTemplate;
    @Mock private HashOperations<String, Object, Object> hashOperations;

    private SimpleMeterRegistry meterRegistry;

    @BeforeEach
    void setUp() {
        meterRegistry = new SimpleMeterRegistry();
        lenient().when(redisManager.getStringRedisTemplate()).thenReturn(stringRedisTemplate);
        lenient().when(stringRedisTemplate.opsForHash()).thenReturn(hashOperations);
    }

    @Test
    void redisKeyContractStaysVerbatim() {
        assertEquals("gateway4j:metrics:routes", MetricsSnapshotPublisher.METRICS_SNAPSHOT_KEY);
    }

    @Test
    void aggregatesPerPathAcrossPrefixesAndExpiresKey() {
        String path = "/e2e/mtest/**";

        // default prefix
        Counter.builder("gateway4j.requests.total").tag("method", "GET").tag("path", path)
                .register(meterRegistry).increment(3);
        // custom metrics_prefix row → same path tag, values must sum into the same field
        Counter.builder("custom.requests.total").tag("method", "GET").tag("path", path)
                .register(meterRegistry).increment(2);
        Counter.builder("gateway4j.requests.errors").tag("method", "GET").tag("path", path)
                .tag("status", "502").register(meterRegistry).increment();
        Timer latency = Timer.builder("gateway4j.request.latency")
                .tag("method", "GET").tag("path", path).tag("status", "200")
                .register(meterRegistry);
        latency.record(Duration.ofMillis(100));
        latency.record(Duration.ofMillis(50));

        new MetricsSnapshotPublisher(redisManager, meterRegistry).publishSnapshot();

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> captor = ArgumentCaptor.forClass(Map.class);
        verify(hashOperations).putAll(eq(KEY), captor.capture());
        // 每轮写完 EXPIRE 60 —— 数据面挂掉后陈旧快照 60s 内自行失效
        verify(stringRedisTemplate).expire(KEY, 60L, TimeUnit.SECONDS);

        Map<String, Object> fields = captor.getValue();
        assertEquals(1, fields.size());
        assertEquals(path, fields.keySet().iterator().next());

        Map<?, ?> value = fun.commons.gateway4j.common.util.JsonUtils
                .parseObject((String) fields.get(path), Map.class);
        assertEquals(5L, asLong(value.get("total")));          // 3 (default prefix) + 2 (custom prefix)
        assertEquals(1L, asLong(value.get("errors")));
        assertEquals(1L, asLong(value.get("errors_5xx")), "唯一错误计数 status=502 → errors_5xx=1");
        assertEquals(150.0, asDouble(value.get("latency_ms_sum")));
        assertEquals(2L, asLong(value.get("latency_count")));
        assertNotNull(value.get("updated_at"));
        // P1-1: active is always part of the contract (0 without a tracker)
        assertEquals(0L, asLong(value.get("active")));

        // contract field order for the admin side: total, errors, errors_5xx,
        // latency_ms_sum, latency_count, active, updated_at
        assertIterableEquals(
                java.util.List.of("total", "errors", "errors_5xx", "latency_ms_sum",
                        "latency_count", "active", "updated_at"),
                ((java.util.LinkedHashMap<?, ?>) value).keySet());
    }

    /**
     * S17-B1 补丁：快照带 5xx 拆分——errors 仍是全部错误合计（老消费方兼容），
     * 新增 errors_5xx = requests.errors 计数器中 status 标签 5 前缀的 count 之和。
     * 此前快照只有合计，admin 快照分支把 502 全记 c4xx（大盘 5xx 恒 0）。
     */
    @Test
    void snapshotCarries5xxErrorSplitAlongsideTotalErrors() {
        String path = "/e2e/s5xx/**";
        Counter.builder("gateway4j.requests.errors").tag("method", "GET").tag("path", path)
                .tag("status", "502").register(meterRegistry).increment(2);
        Counter.builder("gateway4j.requests.errors").tag("method", "GET").tag("path", path)
                .tag("status", "504").register(meterRegistry).increment();
        Counter.builder("gateway4j.requests.errors").tag("method", "GET").tag("path", path)
                .tag("status", "404").register(meterRegistry).increment();
        Counter.builder("gateway4j.requests.errors").tag("method", "GET").tag("path", path)
                .tag("status", "unknown").register(meterRegistry).increment();

        new MetricsSnapshotPublisher(redisManager, meterRegistry).publishSnapshot();

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> captor = ArgumentCaptor.forClass(Map.class);
        verify(hashOperations).putAll(eq(KEY), captor.capture());
        Map<?, ?> value = fun.commons.gateway4j.common.util.JsonUtils
                .parseObject((String) captor.getValue().get(path), Map.class);
        assertEquals(5L, asLong(value.get("errors")), "errors 口径不变：全部错误合计（502×2+504+404+unknown）");
        assertEquals(3L, asLong(value.get("errors_5xx")), "502×2 + 504×1 → 5xx 拆分=3；404/unknown 不计");
    }

    @Test
    void activeFieldMirrorsInFlightTrackerLiveCounts() {
        fun.commons.gateway4j.engine.metrics.InFlightRequestTracker tracker =
                new fun.commons.gateway4j.engine.metrics.InFlightRequestTracker();
        String path = "/e2e/active/**";
        Counter.builder("gateway4j.requests.total").tag("method", "GET").tag("path", path)
                .register(meterRegistry).increment();

        tracker.increment(path);
        tracker.increment(path);
        new MetricsSnapshotPublisher(redisManager, meterRegistry, tracker).publishSnapshot();

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> captor = ArgumentCaptor.forClass(Map.class);
        verify(hashOperations).putAll(eq(KEY), captor.capture());
        Map<?, ?> value = fun.commons.gateway4j.common.util.JsonUtils
                .parseObject((String) captor.getValue().get(path), Map.class);
        assertEquals(2L, asLong(value.get("active")), "active must reflect live in-flight count");

        tracker.decrement(path);
        new MetricsSnapshotPublisher(redisManager, meterRegistry, tracker).publishSnapshot();
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> captor2 = ArgumentCaptor.forClass(Map.class);
        verify(hashOperations, times(2)).putAll(eq(KEY), captor2.capture());
        Map<?, ?> after = fun.commons.gateway4j.common.util.JsonUtils
                .parseObject((String) captor2.getValue().get(path), Map.class);
        assertEquals(1L, asLong(after.get("active")));
    }

    @Test
    void aggregatesDistinctPathsIntoDistinctFields() {
        Counter.builder("gateway4j.requests.total").tag("method", "GET").tag("path", "/api/a")
                .register(meterRegistry).increment();
        Counter.builder("gateway4j.requests.total").tag("method", "GET").tag("path", "/api/b")
                .register(meterRegistry).increment(7);

        new MetricsSnapshotPublisher(redisManager, meterRegistry).publishSnapshot();

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> captor = ArgumentCaptor.forClass(Map.class);
        verify(hashOperations).putAll(eq(KEY), captor.capture());
        Map<String, Object> fields = captor.getValue();
        assertEquals(2, fields.size());
        assertEquals(1L, asLong(((Map<?, ?>) fun.commons.gateway4j.common.util.JsonUtils
                .parseObject((String) fields.get("/api/a"), Map.class)).get("total")));
        assertEquals(7L, asLong(((Map<?, ?>) fun.commons.gateway4j.common.util.JsonUtils
                .parseObject((String) fields.get("/api/b"), Map.class)).get("total")));
    }

    /** Jackson parses small JSON integers as Integer, large as Long — compare via Number. */
    private static long asLong(Object v) {
        return ((Number) v).longValue();
    }

    private static double asDouble(Object v) {
        return ((Number) v).doubleValue();
    }

    @Test
    void ignoresMetersWithoutPathTagAndUnrelatedNames() {
        // no path tag → not indexable, must be skipped
        Counter.builder("gateway4j.requests.total").tag("method", "GET").register(meterRegistry).increment();
        // unrelated meter names (jvm/http server metrics share the registry)
        meterRegistry.counter("jvm.memory.used");
        Counter.builder("gateway4j.other").tag("path", "/api/a").register(meterRegistry).increment();

        new MetricsSnapshotPublisher(redisManager, meterRegistry).publishSnapshot();

        verify(hashOperations, never()).putAll(any(), any());
        verify(stringRedisTemplate, never()).expire(any(String.class), anyLong(), any(TimeUnit.class));
    }

    @Test
    void redisFailureIsSwallowedAndScheduledLoopKeepsRunning() {
        Counter.builder("gateway4j.requests.total").tag("method", "GET").tag("path", "/api/a")
                .register(meterRegistry).increment();
        doThrow(new RedisConnectionFailureException("Connection refused"))
                .when(hashOperations).putAll(eq(KEY), any());

        MetricsSnapshotPublisher publisher = new MetricsSnapshotPublisher(redisManager, meterRegistry);
        // 调度永不退出：本周期失败 + 下一周期（WARN 限频窗口内）都不允许抛出
        assertDoesNotThrow(publisher::publishSnapshot);
        assertDoesNotThrow(publisher::publishSnapshot);
        verify(hashOperations, times(2)).putAll(eq(KEY), any());
    }
}
