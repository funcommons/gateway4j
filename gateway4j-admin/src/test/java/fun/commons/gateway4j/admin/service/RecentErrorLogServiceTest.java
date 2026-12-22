package fun.commons.gateway4j.admin.service;

import fun.commons.framework4j.redis.manager.MultiRedisManager;
import fun.commons.framework4j.tracelog.store.TraceLogStore;
import fun.commons.gateway4j.common.logging.RecentErrorLogAppender;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.ListOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link RecentErrorLogService}:
 * DEF-11 (exact / gateway4j- prefix app filter) and DEF-13 (logstash JSON format parsing).
 */
@ExtendWith(MockitoExtension.class)
class RecentErrorLogServiceTest {

    @Mock private ObjectProvider<MultiRedisManager> redisManagers;
    @Mock private ObjectProvider<TraceLogStore> traceLogStoreProvider;
    @Mock private MultiRedisManager multiRedisManager;
    @Mock private StringRedisTemplate stringRedisTemplate;
    @Mock private ListOperations<String, String> listOps;
    @Mock private TraceLogStore traceLogStore;

    private RecentErrorLogService service;

    @BeforeEach
    void setUp() {
        service = new RecentErrorLogService(redisManagers, traceLogStoreProvider, "gateway4j-admin");
        lenient().when(redisManagers.getIfAvailable()).thenReturn(multiRedisManager);
        lenient().when(multiRedisManager.getStringRedisTemplate("default")).thenReturn(stringRedisTemplate);
        lenient().when(stringRedisTemplate.opsForList()).thenReturn(listOps);
        lenient().when(traceLogStoreProvider.getIfAvailable()).thenReturn(traceLogStore);
    }

    @Test
    void listRecentErrorsAppFilterDoesNotMatchSubstring() {
        String adminErr = """
                {"ts":1797564000000,"tsIso":"2026-12-21T10:00:00+08:00","level":"ERROR","app":"gateway4j-admin","message":"admin fail"}
                """;
        String gatewayErr = """
                {"ts":1797564001000,"tsIso":"2026-12-21T10:00:01+08:00","level":"ERROR","app":"gateway4j-gateway","message":"gateway fail"}
                """;
        when(listOps.range(eq(RecentErrorLogAppender.REDIS_RECENT_ERRORS_KEY), eq(0L), anyLong()))
                .thenReturn(List.of(adminErr, gatewayErr));

        List<Map<String, Object>> gatewayOnly = service.listRecentErrors("ERROR", "gateway", null, 50);
        assertEquals(1, gatewayOnly.size());
        assertEquals("gateway4j-gateway", gatewayOnly.get(0).get("app"));
        assertEquals("gateway fail", gatewayOnly.get(0).get("message"));

        List<Map<String, Object>> adminOnly = service.listRecentErrors("ERROR", "admin", null, 50);
        assertEquals(1, adminOnly.size());
        assertEquals("gateway4j-admin", adminOnly.get(0).get("app"));
        assertEquals("admin fail", adminOnly.get(0).get("message"));

        List<Map<String, Object>> exactGateway = service.listRecentErrors("ERROR", "gateway4j-gateway", null, 50);
        assertEquals(1, exactGateway.size());
        assertEquals("gateway4j-gateway", exactGateway.get(0).get("app"));
    }

    @Test
    void queryTraceLogsParsesLogstashJsonFormat() {
        String iso = "2026-12-21T10:15:30.123+08:00";
        long expectedEpoch = OffsetDateTime.parse(iso).toInstant().toEpochMilli();
        String logstashAdmin = """
                {
                  "@timestamp": "2026-12-21T10:15:30.123+08:00",
                  "level": "INFO",
                  "logger_name": "fun.commons.gateway4j.admin.RouteController",
                  "thread_name": "http-nio-8081-exec-1",
                  "traceId": "trace-abc-123",
                  "LOG_FILE": "/var/log/gateway4j-admin.log",
                  "message": "route published"
                }
                """;
        String logstashGateway = """
                {
                  "@timestamp": "2026-12-21T10:15:31.000+08:00",
                  "level": "WARN",
                  "logger_name": "fun.commons.gateway4j.engine.FilterChain",
                  "thread_name": "reactor-http-nio-2",
                  "trace_id": "trace-abc-123",
                  "LOG_FILE": "logs/gateway4j-gateway.log",
                  "message": "slow upstream"
                }
                """;
        when(traceLogStore.rangeTraceLogs("trace-abc-123"))
                .thenReturn(List.of(logstashAdmin, logstashGateway));

        List<Map<String, Object>> rows = service.queryTraceLogs("trace-abc-123", "ALL", null);
        assertEquals(2, rows.size());

        Map<String, Object> first = rows.get(0);
        assertEquals(expectedEpoch, first.get("ts"));
        assertEquals(iso, first.get("ts_iso"));
        assertEquals("fun.commons.gateway4j.admin.RouteController", first.get("logger"));
        assertEquals("http-nio-8081-exec-1", first.get("thread"));
        assertEquals("gateway4j-admin", first.get("app"));
        assertEquals("trace-abc-123", first.get("trace_id"));

        Map<String, Object> second = rows.get(1);
        assertEquals("fun.commons.gateway4j.engine.FilterChain", second.get("logger"));
        assertEquals("reactor-http-nio-2", second.get("thread"));
        assertEquals("gateway4j-gateway", second.get("app"));
        assertEquals("trace-abc-123", second.get("trace_id"));
    }
}
