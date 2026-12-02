package fun.commons.gateway4j.admin.controller;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fasterxml.jackson.databind.ObjectMapper;
import fun.commons.gateway4j.admin.service.MetricsSnapshotReader;
import fun.commons.gateway4j.admin.service.MonitorTimeseriesService;
import fun.commons.gateway4j.admin.service.RouteSimulateService;
import fun.commons.gateway4j.admin.service.RouteService;
import fun.commons.gateway4j.admin.service.RouteTrafficSummaryService;
import fun.commons.gateway4j.admin.service.TopologyChainService;
import fun.commons.gateway4j.admin.service.UpstreamHealthProbe;
import fun.commons.gateway4j.common.mapper.PluginMapper;
import fun.commons.gateway4j.common.mapper.RouteConditionMapper;
import fun.commons.gateway4j.common.mapper.RoutePluginBindingMapper;
import fun.commons.gateway4j.common.model.Plugin;
import fun.commons.gateway4j.common.model.Route;
import fun.commons.gateway4j.common.model.RouteCondition;
import fun.commons.gateway4j.common.model.RoutePluginBinding;
import fun.commons.framework4j.redis.manager.MultiRedisManager;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class MonitorControllerTest {

    private static final String METRICS_KEY = MetricsSnapshotReader.METRICS_SNAPSHOT_KEY;

    @Mock private RouteService routeService;
    @Mock private RouteConditionMapper conditionMapper;
    @Mock private MultiRedisManager multiRedisManager;
    @Mock private StringRedisTemplate stringRedisTemplate;
    @Mock private HashOperations<String, Object, Object> hashOperations;
    @Mock private org.springframework.beans.factory.ObjectProvider<MultiRedisManager> redisManagerProvider;
    @Mock private RouteSimulateService routeSimulateService;
    @Mock private RouteTrafficSummaryService trafficSummaryService;
    @Mock private PluginMapper pluginMapper;
    @Mock private RoutePluginBindingMapper bindingMapper;

    private SimpleMeterRegistry meterRegistry;
    private MonitorController controller;

    @BeforeEach
    void setUp() {
        // 纯单测无 MyBatis-Plus 启动流程：手动注册 Plugin/RoutePluginBinding 的 TableInfo，
        // 否则 TopologyChainService 内 LambdaQueryWrapper 解析实体 lambda 时报
        // "can not find lambda cache for this entity"（同 RouteDecisionTreeServiceTest 先例）。
        if (TableInfoHelper.getTableInfo(Plugin.class) == null) {
            TableInfoHelper.initTableInfo(
                    new MapperBuilderAssistant(new MybatisConfiguration(), ""), Plugin.class);
        }
        if (TableInfoHelper.getTableInfo(RoutePluginBinding.class) == null) {
            TableInfoHelper.initTableInfo(
                    new MapperBuilderAssistant(new MybatisConfiguration(), ""), RoutePluginBinding.class);
        }
        meterRegistry = new SimpleMeterRegistry();
        MetricsSnapshotReader snapshotReader = new MetricsSnapshotReader(multiRedisManager, new ObjectMapper());
        // prometheus-url 留空 = 未配置 → 时序端点恒走 snapshot 回退路径
        MonitorTimeseriesService timeseriesService = new MonitorTimeseriesService(
                routeService, meterRegistry, snapshotReader, new ObjectMapper(), "");
        UpstreamHealthProbe healthProbe = new UpstreamHealthProbe(routeService, redisManagerProvider);
        TopologyChainService topologyChainService = new TopologyChainService(pluginMapper, bindingMapper);
        controller = new MonitorController(routeService, conditionMapper, timeseriesService,
                routeSimulateService, trafficSummaryService, healthProbe, topologyChainService);
        lenient().when(redisManagerProvider.getIfAvailable()).thenReturn(multiRedisManager);
        lenient().when(multiRedisManager.getStringRedisTemplate("default")).thenReturn(stringRedisTemplate);
        lenient().when(stringRedisTemplate.opsForHash()).thenReturn(hashOperations);
    }

    @Test
    void listRouteStatusAll() {
        Route route = Route.builder().id(1L).routeName("r1").routeType("BACKEND").path("/api/a").build();
        when(routeService.listRoutes(null, null, null)).thenReturn(List.of(route));
        List<Map<String, Object>> result = controller.listRouteStatus(null);
        assertEquals(1, result.size());
        assertEquals("1", result.get(0).get("route_id"));
        assertEquals("HEALTHY", result.get(0).get("status"));
    }

    @Test
    void listRouteStatusById() {
        Route route = Route.builder().id(1L).routeName("r1").build();
        when(routeService.getById(1L)).thenReturn(route);
        List<Map<String, Object>> result = controller.listRouteStatus("1");
        assertEquals(1, result.size());
    }

    @Test
    void routeMetrics() {
        Route route = Route.builder().id(1L).path("/api/a").build();
        when(routeService.getById(1L)).thenReturn(route);
        Map<String, Object> result = controller.routeMetrics(1L, "1h", "1m");
        assertEquals("1", result.get("route_id"));
        assertTrue(((List<?>) result.get("data_points")).size() > 0);
        assertTrue(result.containsKey("granularity"));
    }

    @Test
    void getTopology() {
        Route r1 = Route.builder().id(1L).routeName("dispatch").routeType("DISPATCH").build();
        Route r2 = Route.builder().id(2L).routeName("backend").routeType("BACKEND").build();
        when(routeService.listRoutes(null, null, null)).thenReturn(List.of(r1, r2));
        when(conditionMapper.selectList(null)).thenReturn(List.of(
                RouteCondition.builder().routeId(1L).targetRouteId(2L)
                        .conditionType("HEADER").operator("EQ").conditionKey("X-V").build()));

        Map<String, Object> result = controller.getTopology();
        List<?> nodes = (List<?>) result.get("nodes");
        List<?> edges = (List<?>) result.get("edges");
        assertEquals(2, nodes.size());
        assertEquals(1, edges.size());
        Map<?, ?> edge = (Map<?, ?>) edges.get(0);
        assertEquals("1", edge.get("source_id"));
        assertEquals("2", edge.get("target_id"));
    }

    /**
     * S17-U3 S-10：拓扑节点下发 {@code route_status}（路由生命周期 DRAFT/PUBLISHED/
     * OFFLINE）——前端据此给草稿节点降饱和 + 「草稿」角标。既有 {@code status} 是流量
     * 健康位（HEALTHY/ERROR），两者并存语义不同，不得混用。
     */
    @Test
    void topologyNodesCarryRouteLifecycleStatus() {
        Route draft = Route.builder().id(1L).routeName("draft").routeType("BACKEND")
                .path("/d/**").status("DRAFT").build();
        Route published = Route.builder().id(2L).routeName("pub").routeType("BACKEND")
                .path("/p/**").status("PUBLISHED").build();
        when(routeService.listRoutes(null, null, null)).thenReturn(List.of(draft, published));
        when(conditionMapper.selectList(null)).thenReturn(List.of());

        Map<String, Object> result = controller.getTopology();
        List<?> nodes = (List<?>) result.get("nodes");
        assertEquals(2, nodes.size());
        Map<?, ?> draftNode = (Map<?, ?>) nodes.get(0);
        assertEquals("DRAFT", draftNode.get("route_status"), "生命周期状态必须单独下发");
        assertEquals("HEALTHY", draftNode.get("status"), "流量健康位口径不变（无流量 → HEALTHY）");
        assertEquals("PUBLISHED", ((Map<?, ?>) nodes.get(1)).get("route_status"));
    }

    /** 快照存在（数据面 9300 写入）→ buildStatus 的 total_requests > 0，即使本地注册表为空。 */
    @Test
    void redisSnapshotFeedsRouteStatusWhenLocalRegistryEmpty() {
        Route route = Route.builder().id(1L).routeName("r1").routeType("BACKEND").path("/api/a").build();
        when(routeService.listRoutes(null, null, null)).thenReturn(List.of(route));
        when(hashOperations.get(METRICS_KEY, "/api/a")).thenReturn(
                "{\"total\":3,\"errors\":1,\"latency_ms_sum\":150.0,\"latency_count\":2,\"updated_at\":1}");

        List<Map<String, Object>> result = controller.listRouteStatus(null);

        assertEquals(3L, result.get(0).get("total_requests"));
        assertEquals(1L, result.get(0).get("error_count"));
        assertEquals(1.0 / 3.0, (double) result.get(0).get("error_rate"), 1e-9);
    }

    // ==================== S13-B5：降级显式标记（degraded 键恒在） ====================

    /** 快照 Redis 读失败 → 路由状态行 degraded=true + reason（行数据照常返回，不 500）。 */
    @Test
    void routeStatusRowMarksDegradedOnSnapshotFailure() {
        Route route = Route.builder().id(1L).routeName("r1").routeType("BACKEND").path("/api/a").build();
        when(routeService.listRoutes(null, null, null)).thenReturn(List.of(route));
        when(hashOperations.get(METRICS_KEY, "/api/a"))
                .thenThrow(new RedisConnectionFailureException("conn refused"));

        List<Map<String, Object>> result = assertDoesNotThrow(() -> controller.listRouteStatus(null));

        assertEquals(Boolean.TRUE, result.get(0).get("degraded"));
        assertNotNull(result.get(0).get("degraded_reason"));
        assertFalse(((String) result.get(0).get("degraded_reason")).contains("Exception"),
                "reason 不带内部异常类名");
    }

    /** 快照读成功 + 上游健康读成功 → 行 degraded=false（键恒在）。 */
    @Test
    void routeStatusRowNotDegradedWhenAllSourcesHealthy() {
        Route route = Route.builder().id(1L).routeName("r1").routeType("BACKEND").path("/api/a").build();
        when(routeService.listRoutes(null, null, null)).thenReturn(List.of(route));
        when(hashOperations.get(METRICS_KEY, "/api/a")).thenReturn("{\"total\":1,\"errors\":0}");
        when(hashOperations.entries(UpstreamHealthProbe.HEALTH_KEY)).thenReturn(Map.of());

        Map<String, Object> row = controller.listRouteStatus(null).get(0);

        assertEquals(Boolean.FALSE, row.get("degraded"));
        assertFalse(row.containsKey("degraded_reason"));
    }

    /** 拓扑：快照读失败 → degraded=true + reason；节点/边照常返回（保留部分数据）。 */
    @Test
    void topologyMarksDegradedOnSnapshotFailure() {
        Route r1 = Route.builder().id(1L).routeName("dispatch").routeType("DISPATCH").build();
        Route r2 = Route.builder().id(2L).routeName("backend").routeType("BACKEND").build();
        when(routeService.listRoutes(null, null, null)).thenReturn(List.of(r1, r2));
        when(conditionMapper.selectList(null)).thenReturn(List.of());
        when(hashOperations.get(any(), any())).thenThrow(new RedisConnectionFailureException("down"));

        Map<String, Object> result = assertDoesNotThrow(() -> controller.getTopology());

        assertEquals(2, ((List<?>) result.get("nodes")).size(), "降级不丢节点");
        assertEquals(Boolean.TRUE, result.get("degraded"));
        assertNotNull(result.get("degraded_reason"));
    }

    /** 路由详情指标（/routes/{id}/metrics）：快照读失败 → degraded=true + reason。 */
    @Test
    void routeMetricsMarksDegradedOnSnapshotFailure() {
        Route route = Route.builder().id(1L).path("/api/a").build();
        when(routeService.getById(1L)).thenReturn(route);
        when(hashOperations.get(METRICS_KEY, "/api/a"))
                .thenThrow(new RedisConnectionFailureException("down"));

        Map<String, Object> result = controller.routeMetrics(1L, "1h", "1m");

        assertEquals(Boolean.TRUE, result.get("degraded"));
        assertNotNull(result.get("degraded_reason"));
        assertTrue(((List<?>) result.get("data_points")).size() > 0);
    }

    /** 本地注册表数值仍生效（单测/数据面内场景）：快照缺失时用本地 Counter 求和。 */
    @Test
    void localMeterRegistryValuesStillTakeEffect() {
        Route route = Route.builder().id(1L).routeName("r1").routeType("BACKEND").path("/api/a").build();
        when(routeService.listRoutes(null, null, null)).thenReturn(List.of(route));
        Counter.builder("gateway4j.requests.total").tag("method", "GET").tag("path", "/api/a")
                .register(meterRegistry).increment(3);

        List<Map<String, Object>> result = controller.listRouteStatus(null);

        assertEquals(3L, result.get(0).get("total_requests"));
        assertEquals(0L, result.get(0).get("error_count"));
        assertEquals("HEALTHY", result.get(0).get("status"));
    }

    /** Redis 拒连 → 快照分量按 0 降级，接口不抛异常；本地注册表路径继续生效。 */
    @Test
    void redisFailureFallsBackToZeroWithoutThrowing() {
        Route route = Route.builder().id(1L).routeName("r1").routeType("BACKEND").path("/api/a").build();
        when(routeService.listRoutes(null, null, null)).thenReturn(List.of(route));
        when(hashOperations.get(METRICS_KEY, "/api/a"))
                .thenThrow(new RedisConnectionFailureException("conn refused"));

        List<Map<String, Object>> result = assertDoesNotThrow(() -> controller.listRouteStatus(null));

        assertEquals(0L, result.get(0).get("total_requests"));
        assertEquals(0L, result.get(0).get("error_count"));
    }

    /** P0-2：data_points.timestamp 必须是 ISO-8601 字符串（裸 epoch 毫秒会被 Long→String 契约变成 "1793..."，前端 new Date() 得 Invalid Date）。 */
    @Test
    void routeMetricsTimestampsAreIso8601Strings() {
        Route route = Route.builder().id(1L).path("/api/a").build();
        when(routeService.getById(1L)).thenReturn(route);

        Map<String, Object> result = controller.routeMetrics(1L, "1h", "1m");

        List<?> points = (List<?>) result.get("data_points");
        assertTrue(points.size() > 0);
        for (Object p : points) {
            Map<?, ?> dp = (Map<?, ?>) p;
            Object ts = dp.get("timestamp");
            assertInstanceOf(String.class, ts, "timestamp 必须是 ISO-8601 字符串");
            assertDoesNotThrow(() -> Instant.parse((String) ts), "timestamp 必须可被 Instant.parse 解析");
        }
    }

    /** avg_latency：本地无数据时用 Redis 快照的 分子/分母（latency_ms_sum / latency_count）。 */
    @Test
    void routeMetricsAvgLatencyUsesSnapshotWhenLocalEmpty() {
        Route route = Route.builder().id(1L).path("/api/a").build();
        when(routeService.getById(1L)).thenReturn(route);
        when(hashOperations.get(METRICS_KEY, "/api/a")).thenReturn(
                "{\"total\":2,\"errors\":0,\"latency_ms_sum\":300.0,\"latency_count\":2,\"updated_at\":1}");

        Map<String, Object> result = controller.routeMetrics(1L, "1h", "1m");

        List<?> points = (List<?>) result.get("data_points");
        for (Object p : points) {
            Map<?, ?> dp = (Map<?, ?>) p;
            assertEquals(150.0, (double) dp.get("avg_latency_ms"), 1e-9);
            assertEquals(0.0, (double) dp.get("p50_latency_ms"), 1e-9);
        }
    }

    // ==================== P1-1：active_connections 不再硬编码 0 ====================

    /** 快照含 active 字段（H1 新契约）→ buildStatus 读真实在途数。 */
    @Test
    void activeConnectionsReadFromSnapshotActiveField() {
        Route route = Route.builder().id(1L).routeName("r1").routeType("BACKEND").path("/api/a").build();
        when(routeService.listRoutes(null, null, null)).thenReturn(List.of(route));
        when(hashOperations.get(METRICS_KEY, "/api/a")).thenReturn(
                "{\"total\":3,\"errors\":0,\"latency_ms_sum\":0,\"latency_count\":0,\"active\":7,\"updated_at\":1}");

        List<Map<String, Object>> result = controller.listRouteStatus(null);

        assertEquals(7L, result.get(0).get("active_connections"));
    }

    /** 旧版快照缺 active 字段 → 回退 0（向后兼容 H1 上线前的现值格式）。 */
    @Test
    void activeConnectionsFallBackToZeroWhenSnapshotLacksField() {
        Route route = Route.builder().id(1L).routeName("r1").routeType("BACKEND").path("/api/a").build();
        when(routeService.listRoutes(null, null, null)).thenReturn(List.of(route));
        when(hashOperations.get(METRICS_KEY, "/api/a")).thenReturn(
                "{\"total\":3,\"errors\":0,\"latency_ms_sum\":0,\"latency_count\":0,\"updated_at\":1}");

        List<Map<String, Object>> result = controller.listRouteStatus(null);

        assertEquals(0L, result.get(0).get("active_connections"));
    }

    // ==================== P1-6：timeseries 端点（未配 Prometheus → snapshot 回退） ====================

    /** 未配置 prometheus-url → source=snapshot，形状与契约一致（8 字段 data_points）。 */
    @Test
    void timeseriesFallsBackToSnapshotWhenPrometheusNotConfigured() {
        Route route = Route.builder().id(1L).path("/api/a").build();
        when(routeService.getById(1L)).thenReturn(route);

        Map<String, Object> result = controller.timeseries(1L, "1h", "1m");

        assertEquals("snapshot", result.get("source"));
        List<?> points = (List<?>) result.get("data_points");
        assertTrue(points.size() > 0);
        Map<?, ?> dp = (Map<?, ?>) points.get(0);
        assertEquals(Set.of("timestamp", "total_requests", "error_count", "error_rate",
                        "avg_latency_ms", "p50_latency_ms", "p95_latency_ms", "p99_latency_ms"),
                dp.keySet(), "data_points 字段集须与契约一致");
    }

    // ==================== P2-6：upstream 健康态扩展 + 路由模拟 ====================

    /** P2-6：HASH 有健康值 → 行内 upstream 字段透出；无 → null。 */
    @Test
    void listRouteStatusIncludesUpstreamHealth() {
        Route probed = Route.builder().id(1L).routeName("r1").routeType("BACKEND").path("/api/a").build();
        Route unprobed = Route.builder().id(2L).routeName("r2").routeType("BACKEND").path("/api/b").build();
        when(routeService.listRoutes(null, null, null)).thenReturn(List.of(probed, unprobed));
        when(hashOperations.entries(UpstreamHealthProbe.HEALTH_KEY)).thenReturn(Map.of(
                "1", "{\"reachable\":true,\"latency_ms\":12,\"checked_at\":1}"));

        List<Map<String, Object>> result = controller.listRouteStatus(null);

        assertEquals(true, ((Map<?, ?>) result.get(0).get("upstream")).get("reachable"));
        assertNull(result.get(1).get("upstream"));
    }

    /** P2-6：上游探测读失败（Redis 拒连）→ upstream=null，不影响状态行输出。 */
    @Test
    void listRouteStatusUpstreamNullWhenHealthReadFails() {
        Route route = Route.builder().id(1L).routeName("r1").routeType("BACKEND").path("/api/a").build();
        when(routeService.listRoutes(null, null, null)).thenReturn(List.of(route));
        when(hashOperations.entries(UpstreamHealthProbe.HEALTH_KEY))
                .thenThrow(new RedisConnectionFailureException("conn refused"));
        when(hashOperations.get(METRICS_KEY, "/api/a"))
                .thenThrow(new RedisConnectionFailureException("conn refused"));

        List<Map<String, Object>> result = assertDoesNotThrow(() -> controller.listRouteStatus(null));

        assertEquals(1, result.size());
        assertNull(result.get(0).get("upstream"));
    }

    /** P2-6：POST /v1/monitor/route-simulate 委托 RouteSimulateService（S13-B4 起带 remote_address/candidate）。 */
    @Test
    void routeSimulateDelegatesToService() {
        Map<String, Object> simulated = Map.of("matched", true, "route", Map.of("route_name", "r1"));
        when(routeSimulateService.simulate("/api/a", "GET",
                Map.of("X-V", "v2"), Map.of(), null, null)).thenReturn(simulated);

        Map<String, Object> result = controller.routeSimulate(
                new MonitorController.RouteSimulateRequest("/api/a", "GET",
                        Map.of("X-V", "v2"), Map.of(), null, null));

        assertEquals(true, result.get("matched"));
    }

    /** S13-B4：candidate 嵌套体映射到服务的 Candidate（route_id/parent_route_id 安全转 Long）。 */
    @Test
    void routeSimulateMapsCandidateDto() {
        Map<String, Object> simulated = Map.of("matched", false);
        when(routeSimulateService.simulate(eq(null), eq(null), eq(null), eq(null), eq("10.0.0.1"),
                eq(new RouteSimulateService.Candidate(5L, "draft", "BACKEND", "/x/**",
                        List.of("Host=a"), List.of("StripPrefix=1"), 3, "9", null))))
                .thenReturn(simulated);

        Map<String, Object> result = controller.routeSimulate(
                new MonitorController.RouteSimulateRequest(null, null, null, null, "10.0.0.1",
                        new MonitorController.RouteSimulateRequest.CandidateDto(
                                "5", "draft", "BACKEND", "/x/**",
                                List.of("Host=a"), List.of("StripPrefix=1"), 3, "9", null)));

        assertEquals(false, result.get("matched"));
    }

    // ==================== S14-B2：拓扑接口补插件链（global_chain + route_plugins） ====================

    private static Plugin plugin(long id, String name, String phase, String scope, String status, int sortOrder) {
        return Plugin.builder().id(id).pluginName(name).pluginPhase(phase)
                .scope(scope).status(status).sortOrder(sortOrder).build();
    }

    private static RoutePluginBinding binding(long id, long routeId, long pluginId, int sortOrder) {
        return RoutePluginBinding.builder().id(id).routeId(routeId).pluginId(pluginId).sortOrder(sortOrder).build();
    }

    /** ① 有链：GLOBAL/PRE 两条 + GLOBAL/POST 一条 + DISABLED 一条（不计）+ ROUTE 作用域一条（不进全局链）。 */
    @Test
    void topologyGlobalChainOnlyEnabledGlobalPluginsSortedBySortOrder() {
        Route r1 = Route.builder().id(1L).routeName("dispatch").routeType("DISPATCH").build();
        Route r2 = Route.builder().id(2L).routeName("backend").routeType("BACKEND").build();
        when(routeService.listRoutes(null, null, null)).thenReturn(List.of(r1, r2));
        when(conditionMapper.selectList(null)).thenReturn(List.of());
        when(pluginMapper.selectList(any())).thenReturn(List.of(
                plugin(30L, "post-one", "POST", "GLOBAL", "ENABLED", 1),
                plugin(12L, "pre-b", "PRE", "GLOBAL", "ENABLED", 2),
                plugin(11L, "pre-a", "PRE", "GLOBAL", "ENABLED", 1),
                plugin(13L, "pre-disabled", "PRE", "GLOBAL", "DISABLED", 0),
                plugin(14L, "route-scope", "PRE", "ROUTE", "ENABLED", 0)));
        when(bindingMapper.selectList(any())).thenReturn(List.of());

        Map<String, Object> result = controller.getTopology();

        Map<?, ?> globalChain = (Map<?, ?>) result.get("global_chain");
        assertEquals(List.of("pre-a", "pre-b"), globalChain.get("pre"), "只算 ENABLED 且按 sort_order 升序");
        assertEquals(List.of("post-one"), globalChain.get("post"));
        assertEquals(Boolean.FALSE, result.get("plugins_degraded"));
        assertFalse(result.containsKey("degraded_reason"));
        for (Object n : (List<?>) result.get("nodes")) {
            Map<?, ?> node = (Map<?, ?>) n;
            assertEquals(Map.of("pre", List.of(), "post", List.of()),
                    node.get("route_plugins"), "无绑定路由 route_plugins 键恒在且为空数组");
        }
    }

    /** ① 补充：同 sort_order 时按 id 升序稳定排序。 */
    @Test
    void topologyGlobalChainTieBreaksById() {
        Route r1 = Route.builder().id(1L).routeName("r1").routeType("BACKEND").build();
        when(routeService.listRoutes(null, null, null)).thenReturn(List.of(r1));
        when(conditionMapper.selectList(null)).thenReturn(List.of());
        when(pluginMapper.selectList(any())).thenReturn(List.of(
                plugin(21L, "second", "PRE", "GLOBAL", "ENABLED", 1),
                plugin(20L, "first", "PRE", "GLOBAL", "ENABLED", 1)));
        when(bindingMapper.selectList(any())).thenReturn(List.of());

        Map<?, ?> globalChain = (Map<?, ?>) controller.getTopology().get("global_chain");

        assertEquals(List.of("first", "second"), globalChain.get("pre"));
    }

    /** ② route_plugins：按 binding sort_order；phase 取插件行（POST 插件 binding sort=0 也进 post）；底层 DISABLED 不计；无绑定路由空数组。 */
    @Test
    void topologyRoutePluginsFollowBindingsWithPluginPhase() {
        Route r1 = Route.builder().id(1L).routeName("r1").routeType("BACKEND").build();
        Route r2 = Route.builder().id(2L).routeName("r2").routeType("BACKEND").build();
        when(routeService.listRoutes(null, null, null)).thenReturn(List.of(r1, r2));
        when(conditionMapper.selectList(null)).thenReturn(List.of());
        when(pluginMapper.selectList(any())).thenReturn(List.of(
                plugin(100L, "pre-plug", "PRE", "ROUTE", "ENABLED", 0),
                plugin(101L, "post-plug", "POST", "ROUTE", "ENABLED", 0),
                plugin(102L, "disabled-plug", "PRE", "ROUTE", "DISABLED", 0)));
        when(bindingMapper.selectList(any())).thenReturn(List.of(
                binding(1L, 1L, 101L, 0),
                binding(2L, 1L, 100L, 1),
                binding(3L, 1L, 102L, 2)));

        Map<String, Object> result = controller.getTopology();

        List<?> nodes = (List<?>) result.get("nodes");
        Map<?, ?> node1 = (Map<?, ?>) nodes.get(0);
        Map<?, ?> chain1 = (Map<?, ?>) node1.get("route_plugins");
        assertEquals(List.of("pre-plug"), chain1.get("pre"));
        assertEquals(List.of("post-plug"), chain1.get("post"), "phase 来自插件行，不是 binding 顺序决定归属");
        Map<?, ?> node2 = (Map<?, ?>) nodes.get(1);
        assertEquals(Map.of("pre", List.of(), "post", List.of()), node2.get("route_plugins"),
                "无绑定路由 route_plugins 为 {pre:[],post:[]}");
    }

    /** ③ 降级：插件查询抛异常 → global_chain=null + plugins_degraded=true，nodes/edges 照常，节点 route_plugins 空数组，既有 degraded 不受影响。 */
    @Test
    void topologyPluginChainDegradedWhenPluginReadFails() {
        Route r1 = Route.builder().id(1L).routeName("dispatch").routeType("DISPATCH").build();
        Route r2 = Route.builder().id(2L).routeName("backend").routeType("BACKEND").build();
        when(routeService.listRoutes(null, null, null)).thenReturn(List.of(r1, r2));
        when(conditionMapper.selectList(null)).thenReturn(List.of(
                RouteCondition.builder().routeId(1L).targetRouteId(2L)
                        .conditionType("HEADER").operator("EQ").conditionKey("X-V").build()));
        when(pluginMapper.selectList(any())).thenThrow(new RuntimeException("db down"));

        Map<String, Object> result = assertDoesNotThrow(() -> controller.getTopology());

        assertNull(result.get("global_chain"), "降级时 global_chain 为 null");
        assertEquals(Boolean.TRUE, result.get("plugins_degraded"));
        assertEquals(2, ((List<?>) result.get("nodes")).size(), "插件链降级不丢节点");
        assertEquals(1, ((List<?>) result.get("edges")).size(), "插件链降级不丢边");
        assertEquals(Boolean.FALSE, result.get("degraded"), "既有 degraded 是指标降级语义，不受插件链影响");
        assertFalse(result.containsKey("degraded_reason"));
        for (Object n : (List<?>) result.get("nodes")) {
            assertEquals(Map.of("pre", List.of(), "post", List.of()), ((Map<?, ?>) n).get("route_plugins"));
        }
    }
}
