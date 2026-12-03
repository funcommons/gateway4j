package fun.commons.gateway4j.admin.service;

import fun.commons.gateway4j.common.model.Route;
import fun.commons.gateway4j.engine.config.event.ConfigChangeEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * P2-7 SSE 推送单测：注册表、metrics 群发、config_changed 挂事件、断连踢除。
 */
@ExtendWith(MockitoExtension.class)
class MonitorStreamServiceTest {

    @Mock private RouteService routeService;
    @Mock private MonitorTimeseriesService timeseriesService;
    @Mock private MetricsSnapshotReader snapshotReader;

    private MonitorStreamService service;

    @BeforeEach
    void setUp() {
        service = new MonitorStreamService(routeService, timeseriesService, snapshotReader);
        lenient().when(routeService.listRoutes(null, null, null)).thenReturn(List.of(
                Route.builder().id(1L).routeName("ok").routeType("BACKEND").path("/ok").build(),
                Route.builder().id(2L).routeName("bad").routeType("BACKEND").path("/bad").build()));
        lenient().when(timeseriesService.pathStatusMetrics("/ok"))
                .thenReturn(new MonitorTimeseriesService.PathMetrics(10, 0, 0.0, 0, false, null));
        lenient().when(timeseriesService.pathStatusMetrics("/bad"))
                .thenReturn(new MonitorTimeseriesService.PathMetrics(10, 5, 0.5, 0, false, null));
        lenient().when(snapshotReader.instanceCount()).thenReturn(1);
    }

    @Test
    void registerAddsSubscriber() {
        service.register(mock(SseEmitter.class));
        assertEquals(1, service.subscriberCount());
    }

    @Test
    void metricsSummaryShapeAndSemantics() {
        // 异常路由口径与 /v1/monitor/routes/status 一致：total>0 且 errorRate>0.05
        Map<String, Object> summary = service.buildMetricsSummary();
        assertEquals(2, summary.get("routes_total"));
        assertEquals(1, summary.get("error_count"));
        assertEquals(20L, summary.get("total_requests"));
        assertNotNull(summary.get("at"));
        // S19-B4：instance_count = 存活数据面实例数（快照 per-instance field 去重）
        assertEquals(1, summary.get("instance_count"));
    }

    /** S19-B4：快照不可用（Redis 失败）→ instance_count=0，不随 degraded 波动出假值。 */
    @Test
    void instanceCountIsZeroWhenSnapshotUnavailable() {
        when(snapshotReader.instanceCount()).thenReturn(0);

        Map<String, Object> summary = service.buildMetricsSummary();

        assertEquals(0, summary.get("instance_count"));
    }

    // ------------------------------------------------------------------
    // S16-B3-1：metrics 摘要带 degraded（键恒在）——快照读失败不再静默推 0，
    // 语义与 REST 端点（§20.9 S13-B5）对齐；恢复后下一拍回到 degraded=false。
    // ------------------------------------------------------------------

    /** 正常态：degraded=false 键恒在，无 reason 键。 */
    @Test
    void metricsSummaryCarriesDegradedFalseWhenAllHealthy() {
        Map<String, Object> summary = service.buildMetricsSummary();
        assertEquals(false, summary.get("degraded"), "键恒在：健康时 degraded=false");
        assertFalse(summary.containsKey("reason"), "健康时不得带 reason 键");
    }

    /** Redis 超时态：任一路由快照读失败 → degraded=true + reason 带出（其余字段照常）。 */
    @Test
    void metricsSummaryMarksDegradedWhenSnapshotReadFails() {
        when(timeseriesService.pathStatusMetrics("/bad"))
                .thenReturn(new MonitorTimeseriesService.PathMetrics(0, 0, 0.0, 0, true,
                        "上游健康态读取失败（Redis 不可用），已按空处理"));

        Map<String, Object> summary = service.buildMetricsSummary();

        assertEquals(true, summary.get("degraded"), "快照读失败 → degraded=true（不再静默推 0）");
        assertInstanceOf(String.class, summary.get("reason"), "degraded=true 必须带字符串 reason");
        // 既有字段不因降级消失（数据照常给，只是打了降级标；降级路由快照按 0 计入）
        assertEquals(2, summary.get("routes_total"));
        assertEquals(10L, summary.get("total_requests"));
    }

    /** 恢复态：上一拍降级、下一拍读成功 → degraded=false 且 reason 键消失。 */
    @Test
    void metricsSummaryRecoversAfterDegradedTickClears() {
        when(timeseriesService.pathStatusMetrics("/bad"))
                .thenReturn(new MonitorTimeseriesService.PathMetrics(0, 0, 0.0, 0, true, "redis_timeout"));

        Map<String, Object> degradedSummary = service.buildMetricsSummary();
        assertEquals(true, degradedSummary.get("degraded"));

        // 下一拍 Redis 恢复（重新打桩为健康快照）
        when(timeseriesService.pathStatusMetrics("/bad"))
                .thenReturn(new MonitorTimeseriesService.PathMetrics(10, 5, 0.5, 0, false, null));
        Map<String, Object> recovered = service.buildMetricsSummary();
        assertEquals(false, recovered.get("degraded"), "恢复后下一事件 degraded=false");
        assertFalse(recovered.containsKey("reason"), "恢复后 reason 键消失");
    }

    @Test
    void broadcastMetricsSendsToAllSubscribers() throws Exception {
        SseEmitter e1 = mock(SseEmitter.class);
        SseEmitter e2 = mock(SseEmitter.class);
        service.register(e1);
        service.register(e2);

        service.broadcastMetrics();

        verify(e1, times(1)).send(any(SseEmitter.SseEventBuilder.class));
        verify(e2, times(1)).send(any(SseEmitter.SseEventBuilder.class));
    }

    @Test
    void sendFailureEvictsSubscriber() throws Exception {
        SseEmitter dead = mock(SseEmitter.class);
        SseEmitter alive = mock(SseEmitter.class);
        doThrow(new IOException("broken pipe")).when(dead)
                .send(any(SseEmitter.SseEventBuilder.class));
        service.register(dead);
        service.register(alive);

        service.broadcastMetrics();

        assertEquals(1, service.subscriberCount(), "断连客户端应被踢除");
    }

    @Test
    void configChangeEventBroadcastsConfigChanged() throws Exception {
        SseEmitter subscriber = mock(SseEmitter.class);
        service.register(subscriber);

        service.onConfigChange(new ConfigChangeEvent(this, "ROUTE", 1L, 0L, "UPDATE"));

        verify(subscriber, times(1)).send(any(SseEmitter.SseEventBuilder.class));
    }

    @Test
    void broadcastWithNoSubscribersIsNoop() {
        assertDoesNotThrow(() -> service.broadcastMetrics());
        assertDoesNotThrow(() -> service.onConfigChange(
                new ConfigChangeEvent(this, "PLUGIN", 1L, 0L, "CREATE")));
    }

    @Test
    void configChangeSendFailureEvictsQuietly() throws Exception {
        SseEmitter dead = mock(SseEmitter.class);
        doThrow(new IOException("broken pipe")).when(dead)
                .send(any(SseEmitter.SseEventBuilder.class));
        service.register(dead);

        assertDoesNotThrow(() -> service.onConfigChange(
                new ConfigChangeEvent(this, "GLOBAL_PLUGIN", 1L, 0L, "ENABLE")));
        assertEquals(0, service.subscriberCount());
    }
}
