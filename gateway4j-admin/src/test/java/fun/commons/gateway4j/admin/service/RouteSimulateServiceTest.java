package fun.commons.gateway4j.admin.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import fun.commons.gateway4j.common.mapper.RouteConditionMapper;
import fun.commons.gateway4j.common.mapper.RoutePluginBindingMapper;
import fun.commons.gateway4j.common.model.Plugin;
import fun.commons.gateway4j.common.model.Route;
import fun.commons.gateway4j.common.model.RouteCondition;
import fun.commons.gateway4j.common.model.RoutePluginBinding;
import fun.commons.gateway4j.engine.route.filter.ScgRouteFilterSupport;
import fun.commons.gateway4j.engine.route.matcher.RoutePathMatcher;
import fun.commons.gateway4j.engine.route.predicate.ScgRoutePredicateSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

/**
 * 路由模拟单测：匹配语义与数据面 DynamicRouteLocator 同源（仅 PUBLISHED、
 * PathPattern、DISPATCH 优先排序、条件 priority 升序首个命中）。S13-B4 起逐谓词
 * 真值表/转发预览/候选草稿用真实引擎 SCG 工厂（不 mock）。
 */
@ExtendWith(MockitoExtension.class)
class RouteSimulateServiceTest {

    @Mock private RouteService routeService;
    @Mock private RouteConditionMapper conditionMapper;
    @Mock private RoutePluginBindingMapper bindingMapper;
    @Mock private PluginService pluginService;
    @Mock private SharedChainService sharedChainService;
    @Mock private RouteScgService routeScgService;

    /** SCG 部分用真实支持类（与引擎装配同一份语义），禁 mock。 */
    private final ScgRoutePredicateSupport predicateSupport = new ScgRoutePredicateSupport();
    private final ScgRouteFilterSupport filterSupport = new ScgRouteFilterSupport();

    private RouteSimulateService service;

    @BeforeEach
    void setUp() {
        service = new RouteSimulateService(routeService, conditionMapper, bindingMapper, pluginService,
                routeScgService, predicateSupport, filterSupport, new BuiltinPluginTypeRegistry(),
                sharedChainService);
        lenient().when(sharedChainService.listPlacements()).thenReturn(List.of());
        lenient().when(bindingMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of());
        lenient().when(routeService.getById(any())).thenReturn(null);
        lenient().when(routeScgService.loadDefinitionsByRoute(any())).thenReturn(Map.of());
    }

    /** 共享段位置（route_id IS NULL）。 */
    private static RoutePluginBinding sharedPosition(long id, long pluginId, int sortOrder, String bindingConfig) {
        return RoutePluginBinding.builder().id(id).routeId(null).pluginId(pluginId)
                .sortOrder(sortOrder).bindingConfig(bindingConfig).build();
    }

    private void publish(Route... routes) {
        when(routeService.listRoutes(eq(null), eq("PUBLISHED"), eq(null))).thenReturn(List.of(routes));
    }

    /** 库存路由的路由级 SCG 定义串（gw_route_predicate / gw_route_filter 行序）。 */
    private void definitions(long routeId, List<String> predicates, List<String> filters) {
        when(routeScgService.loadDefinitionsByRoute(any())).thenReturn(Map.of(routeId,
                new RouteScgService.ScgDefinitions(predicates, filters)));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> preview(Map<String, Object> result) {
        return (Map<String, Object>) result.get("forward_preview");
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> predicateItems(Map<String, Object> result, int index) {
        return (List<Map<String, Object>>) ((Map<?, ?>) ((List<?>) result.get("evaluated")).get(index))
                .get("predicates");
    }

    private static RouteSimulateService.Candidate candidate(Long routeId, String routeType, String path,
                                                            String upstreamUrl, List<String> predicates,
                                                            List<String> filters, Integer order) {
        return new RouteSimulateService.Candidate(routeId, "draft", routeType, path,
                predicates, filters, order, null, upstreamUrl);
    }

    @Test
    void backendRouteWildcardHit() {
        publish(Route.builder().id(1L).routeName("user-api").routeType("BACKEND")
                .path("/api/user/**").upstreamUrl("http://user-svc:8080").sortOrder(0).build());

        Map<String, Object> result = service.simulate("/api/user/1/detail", "GET", Map.of(), Map.of());

        assertEquals(true, result.get("matched"));
        @SuppressWarnings("unchecked")
        Map<String, Object> route = (Map<String, Object>) result.get("route");
        assertEquals("user-api", route.get("route_name"));
        assertEquals("BACKEND", route.get("route_type"));
        assertEquals("http://user-svc:8080", route.get("upstream_url"));
        assertFalse(((List<?>) result.get("evaluated")).isEmpty());
    }

    @Test
    void draftRouteNeverMatches() {
        // 未发布的路由不参与（listRoutes status=PUBLISHED 过滤由 SQL 语义承担，此处空表）
        publish();

        Map<String, Object> result = service.simulate("/api/user/1", "GET", Map.of(), Map.of());

        assertEquals(false, result.get("matched"));
        assertNull(result.get("route"));
        // S23-B4b：plugins = 单链有序列表（三段桶键移除）；无匹配路由 → 只有全局段
        assertInstanceOf(List.class, result.get("plugins"), "plugins 必须是单链有序列表");
    }

    @Test
    void dispatchWinsOverBackendOnSamePath() {
        // DISPATCH 排序在前（order=-1e6+sort），同 path 下先命中（与 engine 一致）
        Route dispatch = Route.builder().id(10L).routeName("dispatch").routeType("DISPATCH")
                .path("/api/user/**").sortOrder(0).build();
        Route backend = Route.builder().id(11L).routeName("legacy").routeType("BACKEND")
                .path("/api/user/**").sortOrder(0).build();
        publish(dispatch, backend);
        when(conditionMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(
                RouteCondition.builder().routeId(10L).targetRouteId(11L)
                        .conditionType("HEADER").operator("EQ").conditionKey("X-Version")
                        .conditionValue("v2").priority(0).build()));

        Map<String, Object> result = service.simulate("/api/user/1", "GET",
                Map.of("X-Version", "v2"), Map.of());

        assertEquals(true, result.get("matched"));
        @SuppressWarnings("unchecked")
        Map<String, Object> route = (Map<String, Object>) result.get("route");
        assertEquals("dispatch", route.get("route_name"));

        @SuppressWarnings("unchecked")
        Map<String, Object> dispatchTrace = (Map<String, Object>) result.get("dispatch");
        assertEquals("11", ((Map<?, ?>) dispatchTrace.get("resolved_target")).get("id"));

        List<?> evaluated = (List<?>) result.get("evaluated");
        assertEquals(2, evaluated.size());
        assertEquals(true, ((Map<?, ?>) evaluated.get(0)).get("matched"));
        assertEquals("dispatch", ((Map<?, ?>) evaluated.get(0)).get("route_name"));
        assertEquals("legacy", ((Map<?, ?>) evaluated.get(1)).get("route_name"));
        assertEquals(false, ((Map<?, ?>) evaluated.get(1)).get("matched"));
    }

    @Test
    void dispatchConditionMissLeavesTargetUnresolved() {
        Route dispatch = Route.builder().id(10L).routeName("dispatch").routeType("DISPATCH")
                .path("/api/user/**").sortOrder(0).build();
        Route backend = Route.builder().id(11L).routeName("v2").routeType("BACKEND")
                .path("/api/user/**").sortOrder(0).build();
        publish(dispatch, backend);
        when(conditionMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(
                RouteCondition.builder().routeId(10L).targetRouteId(11L)
                        .conditionType("HEADER").operator("EQ").conditionKey("X-Version")
                        .conditionValue("v2").priority(0).build()));

        Map<String, Object> result = service.simulate("/api/user/1", "GET", Map.of(), Map.of());

        @SuppressWarnings("unchecked")
        Map<String, Object> dispatchTrace = (Map<String, Object>) result.get("dispatch");
        assertNull(dispatchTrace.get("resolved_target"));
        List<?> conditions = (List<?>) dispatchTrace.get("conditions");
        assertEquals(false, ((Map<?, ?>) conditions.get(0)).get("matched"));
    }

    /**
     * S17-U2 S-5：分支目标是草稿 → target_route_name 取自<b>全量路由表</b>（含草稿，
     * 前端预览显「payment_service」而不是「—」）；target_resolvable 仍按已发布表判定
     * = false（与 S17-B2 的真实错误一致：实际转发会 502/50202）。
     */
    @Test
    void draftTargetNameResolvedFromFullTableButNotResolvable() {
        Route dispatch = Route.builder().id(10L).routeName("dispatch").routeType("DISPATCH")
                .path("/api/**").sortOrder(0).build();
        Route backend = Route.builder().id(11L).routeName("mobile").routeType("BACKEND")
                .path("/api/**").sortOrder(0).build();
        when(routeService.listRoutes(eq(null), eq("PUBLISHED"), eq(null)))
                .thenReturn(List.of(dispatch, backend));
        // 全量路由表（含草稿）——名字来源
        when(routeService.listRoutes(eq(null), eq(null), eq(null)))
                .thenReturn(List.of(dispatch, backend,
                        Route.builder().id(12L).routeName("payment_service").routeType("BACKEND")
                                .path("/api/pay/**").upstreamUrl("http://pay-svc:8080")
                                .status("DRAFT").sortOrder(0).build()));
        when(conditionMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(
                RouteCondition.builder().routeId(10L).targetRouteId(12L)
                        .conditionType("HEADER").operator("EQ").conditionKey("X-Version")
                        .conditionValue("v1").priority(0).build()));

        Map<String, Object> result = service.simulate("/api/pay/3", "GET",
                Map.of("X-Version", "v1"), Map.of());

        @SuppressWarnings("unchecked")
        Map<String, Object> dispatchTrace = (Map<String, Object>) result.get("dispatch");
        assertNull(dispatchTrace.get("resolved_target"), "草稿目标不可解析 → 无 resolved_target");
        List<?> conditions = (List<?>) dispatchTrace.get("conditions");
        Map<?, ?> first = (Map<?, ?>) conditions.get(0);
        assertEquals(true, first.get("matched"), "条件本身命中");
        assertEquals("payment_service", first.get("target_route_name"),
                "目标名必须取自全量路由表（草稿也有名字）");
        assertEquals(Boolean.FALSE, first.get("target_resolvable"), "可解析性仍按已发布表判定");
        assertTrue(String.valueOf(first.get("reason")).contains("502"),
                "reason 应与 S17-B2 真实错误同口径（实际会 502/50202）");
    }

    @Test
    void bodyAndGroovyConditionsAreSkippedNotExecuted() {
        Route dispatch = Route.builder().id(10L).routeName("dispatch").routeType("DISPATCH")
                .path("/api/**").sortOrder(0).build();
        Route backend = Route.builder().id(11L).routeName("v2").routeType("BACKEND")
                .path("/api/**").sortOrder(0).build();
        publish(dispatch, backend);
        when(conditionMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(
                RouteCondition.builder().routeId(10L).targetRouteId(11L)
                        .conditionType("BODY").operator("EQ").conditionKey("$.channel")
                        .conditionValue("app").priority(0).build(),
                RouteCondition.builder().routeId(10L).targetRouteId(11L)
                        .conditionType("GROOVY").operator("EQ").conditionKey("")
                        .conditionValue("true").priority(1).build()));

        Map<String, Object> result = service.simulate("/api/x", "POST", Map.of(), Map.of());

        @SuppressWarnings("unchecked")
        Map<String, Object> dispatchTrace = (Map<String, Object>) result.get("dispatch");
        assertNull(dispatchTrace.get("resolved_target"), "BODY/GROOVY 跳过求值 → 无 resolved_target");
        List<?> conditions = (List<?>) dispatchTrace.get("conditions");
        assertTrue(String.valueOf(((Map<?, ?>) conditions.get(0)).get("reason"))
                .contains("Trace-lite"));
    }

    @Test
    void weightConditionListedAsCandidateOnly() {
        Route dispatch = Route.builder().id(10L).routeName("dispatch").routeType("DISPATCH")
                .path("/pay/**").sortOrder(0).build();
        Route backend = Route.builder().id(11L).routeName("gray").routeType("BACKEND")
                .path("/pay/**").sortOrder(0).build();
        publish(dispatch, backend);
        when(conditionMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(
                RouteCondition.builder().routeId(10L).targetRouteId(11L)
                        .conditionType("WEIGHT").operator("EQ").conditionKey("20")
                        .priority(0).build()));

        Map<String, Object> result = service.simulate("/pay/now", "GET", Map.of(), Map.of());

        @SuppressWarnings("unchecked")
        Map<String, Object> dispatchTrace = (Map<String, Object>) result.get("dispatch");
        assertNull(dispatchTrace.get("resolved_target"), "WEIGHT 不掷点，Trace-lite 不随机选路");
        List<?> candidates = (List<?>) dispatchTrace.get("weight_candidates");
        assertEquals(1, candidates.size());
        assertEquals("20", ((Map<?, ?>) candidates.get(0)).get("weight"));
    }

    @Test
    void queryConditionEqMatch() {
        Route dispatch = Route.builder().id(10L).routeName("dispatch").routeType("DISPATCH")
                .path("/api/**").sortOrder(0).build();
        Route backend = Route.builder().id(11L).routeName("mobile").routeType("BACKEND")
                .path("/api/**").sortOrder(0).build();
        publish(dispatch, backend);
        when(conditionMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(
                RouteCondition.builder().routeId(10L).targetRouteId(11L)
                        .conditionType("QUERY").operator("EQ").conditionKey("channel")
                        .conditionValue("app").priority(0).build()));

        Map<String, Object> result = service.simulate("/api/x", "GET", Map.of(), Map.of("channel", "app"));

        @SuppressWarnings("unchecked")
        Map<String, Object> dispatchTrace = (Map<String, Object>) result.get("dispatch");
        assertEquals("11", ((Map<?, ?>) dispatchTrace.get("resolved_target")).get("id"));
    }

    @Test
    void exactPathMissReportsReason() {
        // S13-B4 起 BACKEND 缺上游 = 引擎不注册（准入同口径），此处补上游让用例专注 path 判定
        publish(Route.builder().id(1L).routeName("api").routeType("BACKEND")
                .path("/api/user/**").upstreamUrl("http://v:8080").sortOrder(0).build());

        Map<String, Object> result = service.simulate("/other/path", "GET", Map.of(), Map.of());

        assertEquals(false, result.get("matched"));
        List<?> evaluated = (List<?>) result.get("evaluated");
        assertEquals(1, evaluated.size());
        String reason = (String) ((Map<?, ?>) evaluated.get(0)).get("reason");
        assertTrue(reason.contains("path 不匹配"));
    }

    // ===== S10-5：七谓词求值同步（与 engine RouteConditionMatcher 8ff95fd 同语义）=====

    @Test
    void hostConditionWildcardMatchesSubdomainCaseInsensitive() {
        Route dispatch = Route.builder().id(10L).routeName("dispatch").routeType("DISPATCH")
                .path("/api/**").sortOrder(0).build();
        Route backend = Route.builder().id(11L).routeName("v2").routeType("BACKEND")
                .path("/api/**").sortOrder(0).build();
        publish(dispatch, backend);
        when(conditionMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(
                RouteCondition.builder().routeId(10L).targetRouteId(11L)
                        .conditionType("HOST").operator("EQ").conditionKey("")
                        .conditionValue("**.example.com").priority(0).build()));

        // ** 至少一段任意子域；Host 头 trim+lowercase 后整串匹配（键名大小写不敏感查找）
        Map<String, Object> hit = service.simulate("/api/x", "GET",
                Map.of("HOST", "API.Example.COM"), Map.of());
        @SuppressWarnings("unchecked")
        Map<String, Object> hitTrace = (Map<String, Object>) hit.get("dispatch");
        assertEquals("11", ((Map<?, ?>) hitTrace.get("resolved_target")).get("id"));

        // Host 头缺失 → false（engine 不回落 remote address）
        Map<String, Object> miss = service.simulate("/api/x", "GET", Map.of(), Map.of());
        @SuppressWarnings("unchecked")
        Map<String, Object> missTrace = (Map<String, Object>) miss.get("dispatch");
        assertNull(missTrace.get("resolved_target"));
        List<?> conditions = (List<?>) missTrace.get("conditions");
        assertEquals(false, ((Map<?, ?>) conditions.get(0)).get("matched"));
        assertTrue(String.valueOf(((Map<?, ?>) conditions.get(0)).get("reason")).contains("Host 头"));
    }

    @Test
    void hostConditionBareDomainMissesDoubleStarPattern() {
        Route dispatch = Route.builder().id(10L).routeName("dispatch").routeType("DISPATCH")
                .path("/api/**").sortOrder(0).build();
        Route backend = Route.builder().id(11L).routeName("v2").routeType("BACKEND")
                .path("/api/**").sortOrder(0).build();
        publish(dispatch, backend);
        when(conditionMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(
                RouteCondition.builder().routeId(10L).targetRouteId(11L)
                        .conditionType("HOST").operator("EQ").conditionKey("")
                        .conditionValue("**.example.com").priority(0).build()));

        // 裸域 example.com 不命中 **（pattern 要求至少一段子域，与 engine 点号分段口径一致）
        Map<String, Object> result = service.simulate("/api/x", "GET",
                Map.of("Host", "example.com"), Map.of());
        @SuppressWarnings("unchecked")
        Map<String, Object> trace = (Map<String, Object>) result.get("dispatch");
        assertNull(trace.get("resolved_target"));
        List<?> conditions = (List<?>) trace.get("conditions");
        assertEquals(false, ((Map<?, ?>) conditions.get(0)).get("matched"));
    }

    @Test
    void hostConditionExactEqWithoutWildcard() {
        Route dispatch = Route.builder().id(10L).routeName("dispatch").routeType("DISPATCH")
                .path("/api/**").sortOrder(0).build();
        Route backend = Route.builder().id(11L).routeName("v2").routeType("BACKEND")
                .path("/api/**").sortOrder(0).build();
        publish(dispatch, backend);
        when(conditionMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(
                RouteCondition.builder().routeId(10L).targetRouteId(11L)
                        .conditionType("HOST").operator("EQ").conditionKey("")
                        .conditionValue("api.example.com").priority(0).build()));

        // 无通配符走 matchOperator（EQ=精确域名）；Host 实际值 lowercase 后命中小写 pattern
        Map<String, Object> hit = service.simulate("/api/x", "GET",
                Map.of("Host", "API.example.COM"), Map.of());
        @SuppressWarnings("unchecked")
        Map<String, Object> hitTrace = (Map<String, Object>) hit.get("dispatch");
        assertEquals("11", ((Map<?, ?>) hitTrace.get("resolved_target")).get("id"));

        Map<String, Object> miss = service.simulate("/api/x", "GET",
                Map.of("Host", "www.example.com"), Map.of());
        @SuppressWarnings("unchecked")
        Map<String, Object> missTrace = (Map<String, Object>) miss.get("dispatch");
        assertNull(missTrace.get("resolved_target"));
    }

    @Test
    void methodConditionEqCaseInsensitive() {
        Route dispatch = Route.builder().id(10L).routeName("dispatch").routeType("DISPATCH")
                .path("/api/**").sortOrder(0).build();
        Route backend = Route.builder().id(11L).routeName("v2").routeType("BACKEND")
                .path("/api/**").sortOrder(0).build();
        publish(dispatch, backend);
        when(conditionMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(
                RouteCondition.builder().routeId(10L).targetRouteId(11L)
                        .conditionType("METHOD").operator("EQ").conditionKey("")
                        .conditionValue("post").priority(0).build()));

        // expected 统一大写后比较 → post 等价 POST
        Map<String, Object> hit = service.simulate("/api/x", "POST", Map.of(), Map.of());
        @SuppressWarnings("unchecked")
        Map<String, Object> hitTrace = (Map<String, Object>) hit.get("dispatch");
        assertEquals("11", ((Map<?, ?>) hitTrace.get("resolved_target")).get("id"));

        Map<String, Object> miss = service.simulate("/api/x", "GET", Map.of(), Map.of());
        @SuppressWarnings("unchecked")
        Map<String, Object> missTrace = (Map<String, Object>) miss.get("dispatch");
        assertNull(missTrace.get("resolved_target"));
    }

    @Test
    void timeWindowConditionsEvaluateAgainstNow() {
        Route dispatch = Route.builder().id(10L).routeName("dispatch").routeType("DISPATCH")
                .path("/api/**").sortOrder(0).build();
        Route backend = Route.builder().id(11L).routeName("v2").routeType("BACKEND")
                .path("/api/**").sortOrder(0).build();
        publish(dispatch, backend);
        // 条件值取 2000/2999/3000 极值，now 处于宽窗口内，断言与时钟漂移无关
        when(conditionMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(
                RouteCondition.builder().routeId(10L).targetRouteId(11L)
                        .conditionType("AFTER").operator("EQ").conditionKey("")
                        .conditionValue("2000-01-01T08:00:00+08:00").priority(0).build(),
                RouteCondition.builder().routeId(10L).targetRouteId(11L)
                        .conditionType("AFTER").operator("EQ").conditionKey("")
                        .conditionValue("2999-01-01T00:00:00Z").priority(1).build(),
                RouteCondition.builder().routeId(10L).targetRouteId(11L)
                        .conditionType("BEFORE").operator("EQ").conditionKey("")
                        .conditionValue("2999-01-01T00:00:00Z").priority(2).build(),
                RouteCondition.builder().routeId(10L).targetRouteId(11L)
                        .conditionType("BEFORE").operator("EQ").conditionKey("")
                        .conditionValue("2000-01-01T00:00:00Z").priority(3).build(),
                RouteCondition.builder().routeId(10L).targetRouteId(11L)
                        .conditionType("BETWEEN").operator("EQ").conditionKey("")
                        .conditionValue("2000-01-01T00:00:00Z,2999-01-01T00:00:00Z").priority(4).build(),
                RouteCondition.builder().routeId(10L).targetRouteId(11L)
                        .conditionType("BETWEEN").operator("EQ").conditionKey("")
                        .conditionValue("2999-01-01T00:00:00Z,3000-01-01T00:00:00Z").priority(5).build(),
                RouteCondition.builder().routeId(10L).targetRouteId(11L)
                        .conditionType("BETWEEN").operator("EQ").conditionKey("")
                        .conditionValue("2000-01-01T00:00:00Z").priority(6).build()));

        Map<String, Object> result = service.simulate("/api/x", "GET", Map.of(), Map.of());

        @SuppressWarnings("unchecked")
        Map<String, Object> trace = (Map<String, Object>) result.get("dispatch");
        // 首个命中（AFTER 过去阈值，OffsetDateTime 带时区偏移形态）锁定目标
        assertEquals("11", ((Map<?, ?>) trace.get("resolved_target")).get("id"));

        List<?> conditions = (List<?>) trace.get("conditions");
        // [AFTER 过去=真, AFTER 未来=假, BEFORE 未来=真, BEFORE 过去=假,
        //  BETWEEN 含 now=真, BETWEEN start 在未来=假（闭开 [start,end)）, BETWEEN 单段畸形=假]
        List<Boolean> expected = List.of(true, false, true, false, true, false, false);
        for (int i = 0; i < expected.size(); i++) {
            assertEquals(expected.get(i), ((Map<?, ?>) conditions.get(i)).get("matched"),
                    "条件[" + i + "] " + ((Map<?, ?>) conditions.get(i)).get("condition_type")
                            + " value=" + ((Map<?, ?>) conditions.get(i)).get("condition_value"));
        }
    }

    @Test
    void cookieAndRemoteAddrConditionsAreSkippedLikeBodyGroovy() {
        Route dispatch = Route.builder().id(10L).routeName("dispatch").routeType("DISPATCH")
                .path("/api/**").sortOrder(0).build();
        Route backend = Route.builder().id(11L).routeName("v2").routeType("BACKEND")
                .path("/api/**").sortOrder(0).build();
        publish(dispatch, backend);
        when(conditionMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(
                RouteCondition.builder().routeId(10L).targetRouteId(11L)
                        .conditionType("COOKIE").operator("EQ").conditionKey("session")
                        .conditionValue("abc").priority(0).build(),
                RouteCondition.builder().routeId(10L).targetRouteId(11L)
                        .conditionType("REMOTE_ADDR").operator("EQ").conditionKey("")
                        .conditionValue("10.0.0.0/8").priority(1).build()));

        Map<String, Object> result = service.simulate("/api/x", "GET", Map.of(), Map.of());

        @SuppressWarnings("unchecked")
        Map<String, Object> trace = (Map<String, Object>) result.get("dispatch");
        assertNull(trace.get("resolved_target"), "COOKIE/REMOTE_ADDR 跳过求值 → 无 resolved_target");
        List<?> conditions = (List<?>) trace.get("conditions");
        assertEquals(2, conditions.size());
        assertTrue(String.valueOf(((Map<?, ?>) conditions.get(0)).get("reason")).contains("Trace-lite"));
        assertTrue(String.valueOf(((Map<?, ?>) conditions.get(0)).get("reason")).contains("cookie 字段"));
        assertTrue(String.valueOf(((Map<?, ?>) conditions.get(1)).get("reason")).contains("remoteAddress 字段"));
    }

    // ===== S12-2：模拟器与引擎路径语义同步（缺陷①/③）=====

    /** 缺陷①：变量路由在模拟器侧可命中（此前模拟器与引擎口径不一致）。 */
    @Test
    void variableSegmentRouteMatches() {
        publish(Route.builder().id(1L).routeName("v").routeType("BACKEND")
                .path("/foo/{seg}").upstreamUrl("http://v:8080").sortOrder(0).build());

        Map<String, Object> result = service.simulate("/foo/bar", "GET", Map.of(), Map.of());

        assertEquals(true, result.get("matched"));
        @SuppressWarnings("unchecked")
        Map<String, Object> route = (Map<String, Object>) result.get("route");
        assertEquals("v", route.get("route_name"));
    }

    /** 缺陷③：尾斜杠口径 = SCG 默认（route path {@code /api} 命中 request {@code /api/}）。 */
    @Test
    void trailingSlashMatchesScgDefault() {
        publish(Route.builder().id(1L).routeName("api").routeType("BACKEND")
                .path("/api").upstreamUrl("http://v:8080").sortOrder(0).build());

        Map<String, Object> result = service.simulate("/api/", "GET", Map.of(), Map.of());

        assertEquals(true, result.get("matched"));
    }

    /** 缺陷③：{@code /*} 命中带尾斜杠的单段路径（与引擎/注册层同一口径）。 */
    @Test
    void singleWildcardMatchesTrailingSlashPath() {
        publish(Route.builder().id(1L).routeName("api").routeType("BACKEND")
                .path("/api/*").upstreamUrl("http://v:8080").sortOrder(0).build());

        Map<String, Object> result = service.simulate("/api/", "GET", Map.of(), Map.of());

        assertEquals(true, result.get("matched"));
    }

    /**
     * 缺陷②：DISPATCH 父路由（{@code /api/**}）与后置 BACKEND（{@code /api/user/**}）
     * 前缀重叠时，模拟器必须与引擎一致地判给 DISPATCH。
     */
    @Test
    void dispatchParentWinsOverOverlappingBackendRoute() {
        Route dispatch = Route.builder().id(10L).routeName("dispatch").routeType("DISPATCH")
                .path("/api/**").sortOrder(0).build();
        Route legacy = Route.builder().id(11L).routeName("legacy").routeType("BACKEND")
                .path("/api/user/**").upstreamUrl("http://legacy:8080").sortOrder(0).build();
        publish(legacy, dispatch);
        when(conditionMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(
                RouteCondition.builder().routeId(10L).targetRouteId(11L)
                        .conditionType("HEADER").operator("EQ").conditionKey("X-Version")
                        .conditionValue("v2").priority(0).build()));

        Map<String, Object> result = service.simulate("/api/user/1", "GET",
                Map.of("X-Version", "v2"), Map.of());

        assertEquals(true, result.get("matched"));
        @SuppressWarnings("unchecked")
        Map<String, Object> route = (Map<String, Object>) result.get("route");
        assertEquals("dispatch", route.get("route_name"));
    }

    /**
     * 模拟器与引擎逐条一致：同一组 (route.path, request.path)，
     * 模拟器给出的 path 命中判定必须与引擎 {@code RoutePathMatcher} 的判定完全一致。
     */
    @Test
    void simulatorPathVerdictMatchesEngineMatcher() {
        List<String> routePaths = List.of("/foo/{seg}", "/foo/{seg:[0-9]+}", "/api", "/api/*", "/api/**");
        List<String> requestPaths = List.of("/foo/bar", "/foo/123", "/foo/abc",
                "/api", "/api/", "/api/x", "/api/x/y", "/other");

        List<Route> routes = new java.util.ArrayList<>();
        for (int i = 0; i < routePaths.size(); i++) {
            routes.add(Route.builder().id((long) (i + 1)).routeName("r" + i).routeType("BACKEND")
                    .path(routePaths.get(i)).upstreamUrl("http://v:8080").sortOrder(i).build());
        }
        publish(routes.toArray(new Route[0]));

        for (String requestPath : requestPaths) {
            Map<String, Object> result = service.simulate(requestPath, "GET", Map.of(), Map.of());
            List<?> evaluated = (List<?>) result.get("evaluated");
            for (int i = 0; i < routePaths.size(); i++) {
                boolean simulatorHit = Boolean.TRUE.equals(
                        ((Map<?, ?>) evaluated.get(i)).get("path_matched"));

                RoutePathMatcher engineMatcher = new RoutePathMatcher();
                engineMatcher.addRoute((long) (i + 1), routePaths.get(i));
                boolean engineHit = engineMatcher.match(requestPath).isPresent();

                assertEquals(engineHit, simulatorHit,
                        "模拟器与引擎判定不一致：route=" + routePaths.get(i) + " request=" + requestPath);
            }
        }
    }

    // ===== S13-B4：模拟器重写（真值表 / 转发预览 / 候选草稿 / 无 Path 路由）=====

    /** 路由级 Host 谓词：赢与输（引擎同一工厂对模拟 exchange 求值）。 */
    @Test
    void hostPredicateRouteWinsAndLoses() {
        publish(Route.builder().id(5L).routeName("hosted").routeType("BACKEND")
                .path("/api/**").upstreamUrl("http://u:1").sortOrder(0).build());
        definitions(5L, List.of("Host=api.example.com"), List.of());

        Map<String, Object> hit = service.simulate("/api/x", "GET",
                Map.of("Host", "api.example.com"), Map.of());
        assertEquals(true, hit.get("matched"));
        List<Map<String, Object>> hitPreds = predicateItems(hit, 0);
        assertEquals("Path=/api/**", hitPreds.get(0).get("definition"));
        assertEquals(true, hitPreds.get(0).get("matched"));
        assertEquals("Host=api.example.com", hitPreds.get(1).get("definition"));
        assertEquals(true, hitPreds.get(1).get("matched"));

        Map<String, Object> miss = service.simulate("/api/x", "GET",
                Map.of("Host", "other.example.com"), Map.of());
        assertEquals(false, miss.get("matched"));
        assertEquals(false, predicateItems(miss, 0).get(1).get("matched"));
        assertTrue(String.valueOf(((Map<?, ?>) ((List<?>) miss.get("evaluated")).get(0)).get("reason"))
                .contains("谓词未全命中"));
    }

    /** 路由级 Method 谓词：GET 输 / POST 赢。 */
    @Test
    void methodPredicateRouteFiltersByMethod() {
        publish(Route.builder().id(6L).routeName("post-only").routeType("BACKEND")
                .path("/api/**").upstreamUrl("http://u:1").sortOrder(0).build());
        definitions(6L, List.of("Method=POST"), List.of());

        assertEquals(false, service.simulate("/api/x", "GET", Map.of(), Map.of()).get("matched"));
        Map<String, Object> hit = service.simulate("/api/x", "POST", Map.of(), Map.of());
        assertEquals(true, hit.get("matched"));
        assertEquals(true, predicateItems(hit, 0).get(1).get("matched"));
    }

    /** 路由级 Header 谓词：缺头输、值不中输、命中赢。 */
    @Test
    void headerPredicateRouteRequiresHeader() {
        publish(Route.builder().id(7L).routeName("admin-only").routeType("BACKEND")
                .path("/api/**").upstreamUrl("http://u:1").sortOrder(0).build());
        definitions(7L, List.of("Header=X-Role, admin"), List.of());

        assertEquals(false, service.simulate("/api/x", "GET", Map.of(), Map.of()).get("matched"));
        assertEquals(false, service.simulate("/api/x", "GET",
                Map.of("X-Role", "guest"), Map.of()).get("matched"));
        assertEquals(true, service.simulate("/api/x", "GET",
                Map.of("X-Role", "admin"), Map.of()).get("matched"));
    }

    /** 无 Path 路由 + 有效谓词：按纯 SCG 谓词注册（S12-7b2 口径），无 Path= 真值项。 */
    @Test
    void noPathRouteWithPredicateMatches() {
        publish(Route.builder().id(8L).routeName("no-path").routeType("BACKEND")
                .path(null).upstreamUrl("http://v:1").sortOrder(0).build());
        definitions(8L, List.of("Host=vip.example.com"), List.of());

        Map<String, Object> miss = service.simulate("/anything", "GET",
                Map.of("Host", "other.example.com"), Map.of());
        assertEquals(false, miss.get("matched"));
        assertEquals(true, ((Map<?, ?>) ((List<?>) miss.get("evaluated")).get(0)).get("path_matched"),
                "无 path 谓词 → path_matched=true");

        Map<String, Object> hit = service.simulate("/anything", "GET",
                Map.of("Host", "vip.example.com"), Map.of());
        assertEquals(true, hit.get("matched"));
        List<Map<String, Object>> preds = predicateItems(hit, 0);
        assertEquals(1, preds.size(), "无 path 路由没有 Path= 真值项");
        assertEquals("Host=vip.example.com", preds.get(0).get("definition"));
    }

    /** 无 Path 且无有效谓词：registered=false（引擎 WARN 不注册），永不接流量。 */
    @Test
    void noPathRouteWithoutPredicateNotRegistered() {
        publish(Route.builder().id(9L).routeName("bare").routeType("BACKEND")
                .path(null).upstreamUrl("http://v:1").sortOrder(0).build());

        Map<String, Object> result = service.simulate("/anything", "GET", Map.of(), Map.of());
        assertEquals(false, result.get("matched"));
        Map<?, ?> item = (Map<?, ?>) ((List<?>) result.get("evaluated")).get(0);
        assertEquals(false, item.get("registered"));
        assertTrue(String.valueOf(item.get("note")).contains("无 path"));
        assertNull(result.get("forward_preview"));
    }

    /** 未知谓词名：引擎 fail-open 跳过 → 标 INVALID、不参与 AND，路由仍可命中。 */
    @Test
    void unknownPredicateDefinitionSkippedFromAnd() {
        publish(Route.builder().id(10L).routeName("skip-test").routeType("BACKEND")
                .path("/a/**").upstreamUrl("http://u:1").sortOrder(0).build());
        definitions(10L, List.of("Foo=bar", "Host=ok.example.com"), List.of());

        Map<String, Object> result = service.simulate("/a/x", "GET",
                Map.of("Host", "ok.example.com"), Map.of());
        assertEquals(true, result.get("matched"), "坏定义串跳过不参与 AND，其余谓词照常生效");
        List<Map<String, Object>> preds = predicateItems(result, 0);
        assertEquals("Path=/a/**", preds.get(0).get("definition"));
        assertEquals("Foo=bar", preds.get(1).get("definition"));
        assertEquals(false, preds.get(1).get("matched"));
        assertEquals("INVALID", preds.get(1).get("status"));
        assertTrue(String.valueOf(preds.get(1).get("note")).contains("不参与 AND"));
        assertEquals("Host=ok.example.com", preds.get(2).get("definition"));
        assertEquals(true, preds.get(2).get("matched"));
    }

    /** 已知谓词坏参：引擎装恒不匹配谓词（参与 AND）→ 整条路由不可命中。 */
    @Test
    void knownPredicateBadArgsNeverMatches() {
        publish(Route.builder().id(11L).routeName("bad-arg").routeType("BACKEND")
                .path("/a/**").upstreamUrl("http://u:1").sortOrder(0).build());
        definitions(11L, List.of("Header="), List.of());

        Map<String, Object> result = service.simulate("/a/x", "GET", Map.of(), Map.of());
        assertEquals(false, result.get("matched"), "恒不匹配谓词参与 AND → 路由不可命中");
        List<Map<String, Object>> preds = predicateItems(result, 0);
        assertEquals("Header=", preds.get(1).get("definition"));
        assertEquals("INVALID", preds.get(1).get("status"));
        assertTrue(String.valueOf(preds.get(1).get("note")).contains("参与 AND"));
    }

    /** 非法 path pattern：registered=false + Path= 真值项标 INVALID。 */
    @Test
    void invalidPathPatternNotRegistered() {
        publish(Route.builder().id(12L).routeName("bad-path").routeType("BACKEND")
                .path("foo/**/mid").upstreamUrl("http://u:1").sortOrder(0).build());

        Map<String, Object> result = service.simulate("/foo/x", "GET", Map.of(), Map.of());
        assertEquals(false, result.get("matched"));
        Map<?, ?> item = (Map<?, ?>) ((List<?>) result.get("evaluated")).get(0);
        assertEquals(false, item.get("registered"));
        assertTrue(String.valueOf(item.get("note")).contains("非法 path pattern"));
        List<Map<String, Object>> preds = predicateItems(result, 0);
        assertEquals("Path=foo/**/mid", preds.get(0).get("definition"));
        assertEquals("INVALID", preds.get(0).get("status"));
    }

    /** RemoteAddr 谓词由 remote_address 驱动：命中/不命中/缺失。 */
    @Test
    void remoteAddrPredicateDrivenByRemoteAddress() {
        publish(Route.builder().id(13L).routeName("intranet").routeType("BACKEND")
                .path("/ra/**").upstreamUrl("http://u:1").sortOrder(0).build());
        definitions(13L, List.of("RemoteAddr=10.0.0.0/8"), List.of());

        assertEquals(true, service.simulate("/ra/x", "GET", Map.of(), Map.of(),
                "10.0.0.5", null).get("matched"));
        assertEquals(false, service.simulate("/ra/x", "GET", Map.of(), Map.of(),
                "192.168.1.1", null).get("matched"));
        assertEquals(false, service.simulate("/ra/x", "GET", Map.of(), Map.of(), null, null).get("matched"));
    }

    /** 转发预览（StripPrefix）：target = 上游 + 改写后 path + query。 */
    @Test
    void forwardPreviewStripPrefix() {
        publish(Route.builder().id(20L).routeName("user-api").routeType("BACKEND")
                .path("/api/user/**").upstreamUrl("http://user-svc:8080").sortOrder(0).build());
        definitions(20L, List.of(), List.of("StripPrefix=2"));

        Map<String, Object> result = service.simulate("/api/user/1/detail", "GET", Map.of(), Map.of());
        Map<String, Object> preview = preview(result);
        assertEquals("http://user-svc:8080/1/detail", preview.get("target_url"));
        assertNull(preview.get("terminated_by"));
        assertEquals(List.of("StripPrefix=2"), preview.get("applied_filters"));
        assertEquals(List.of(), preview.get("skipped_filters"));
        assertEquals(List.of(), result.get("skipped_filters"));
    }

    /** 转发预览（RewritePath）：正则改写 + query 保留。 */
    @Test
    void forwardPreviewRewritePath() {
        publish(Route.builder().id(21L).routeName("rewrite").routeType("BACKEND")
                .path("/api/**").upstreamUrl("http://r:2").sortOrder(0).build());
        definitions(21L, List.of(), List.of("RewritePath=/api/(?<segment>.*), /${segment}"));

        Map<String, Object> result = service.simulate("/api/x", "GET", Map.of(), Map.of("q", "1"));
        assertEquals("http://r:2/x?q=1", preview(result).get("target_url"));
    }

    /** SetStatus（SCG 4.3.1 真实形态）不终止链：链尾可达、状态后置写入、skipped 不误报。 */
    @Test
    void setStatusAppliesWithoutTerminating() {
        publish(Route.builder().id(22L).routeName("status").routeType("BACKEND")
                .path("/s/**").upstreamUrl("http://s:3").sortOrder(0).build());
        definitions(22L, List.of(), List.of("SetStatus=201", "AddRequestHeader=X-Trace,sim"));

        Map<String, Object> result = service.simulate("/s/x", "GET", Map.of(), Map.of());
        Map<String, Object> preview = preview(result);
        assertEquals("http://s:3/s/x", preview.get("target_url"),
                "无 path 改写过滤器 → path 原样进入转发地址");
        assertNull(preview.get("terminated_by"), "SetStatus 调 chain.filter → 不终止（与 RedirectTo 相区别）");
        assertEquals(201, preview.get("status"));
        assertEquals(List.of("SetStatus=201", "AddRequestHeader=X-Trace,sim"), preview.get("applied_filters"));
        assertEquals(List.of(), preview.get("skipped_filters"));
    }

    /** RedirectTo 终止：3xx + Location + setComplete，其后过滤器计入 skipped。 */
    @Test
    void redirectToTerminatesAndSkipsRest() {
        publish(Route.builder().id(23L).routeName("redirect").routeType("BACKEND")
                .path("/r/**").upstreamUrl("http://r:4").sortOrder(0).build());
        definitions(23L, List.of(), List.of("RedirectTo=302, https://example.org", "StripPrefix=1"));

        Map<String, Object> result = service.simulate("/r/x", "GET", Map.of(), Map.of());
        Map<String, Object> preview = preview(result);
        assertNull(preview.get("target_url"), "终止态 target_url=null");
        assertEquals("RedirectTo", preview.get("terminated_by"));
        assertEquals(302, preview.get("status"));
        assertEquals("https://example.org", preview.get("location"));
        assertEquals(List.of("RedirectTo=302, https://example.org"), preview.get("applied_filters"));
        assertEquals(List.of("StripPrefix=1"), preview.get("skipped_filters"));
    }

    /** DISPATCH 赢家不出转发预览（目标由条件决定，已有 dispatch 段）。 */
    @Test
    void dispatchWinnerHasNoForwardPreview() {
        Route dispatch = Route.builder().id(30L).routeName("dispatch").routeType("DISPATCH")
                .path("/d/**").sortOrder(0).build();
        publish(dispatch);
        when(conditionMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of());

        Map<String, Object> result = service.simulate("/d/x", "GET", Map.of(), Map.of());
        assertEquals(true, result.get("matched"));
        assertNull(result.get("forward_preview"));
    }

    // ===== S14-B4：模拟器 plugins 与引擎 compose 同口径 =====
    // ===== S23-B4b：plugins 改单链有序列表（共享段在前、路由段在后），项带 stages =====
    // ===== S24-B3：共享段项带 binding_id / binding_config / effective_config + 顶层
    //       overridden（覆盖规则与 plugin-chain 一致） =====

    /**
     * 单链形状钉：plugins = 有序列表，无 global_pre / route / global_post 桶键、
     * 项无 plugin_phase；顺序 = 执行的外→内序 = 共享段位置在前、路由段位置在后；
     * 项带 stages（内置类型 → 目录口径；JAR / Groovy / GROUP 自定义 → 空数组，
     * 前端不画阶段徽章）。
     */
    @Test
    void pluginsIsSingleChainOrderedListWithStages() {
        publish(Route.builder().id(60L).routeName("api").routeType("BACKEND")
                .path("/api/**").upstreamUrl("http://u:1").sortOrder(0).build());
        // 共享段 2 个位置（mock 给定顺序即 service 输出顺序——listPlacements 的 SQL 排序自保证）
        Plugin logging = Plugin.builder().id(2L).pluginId("logging").pluginName("日志插件")
                .pluginType("BUILTIN").status("ENABLED").config("{}").build();
        Plugin metrics = Plugin.builder().id(3L).pluginId("metrics").pluginName("指标采集插件")
                .pluginType("BUILTIN").status("ENABLED").config("{}").build();
        when(sharedChainService.listPlacements()).thenReturn(List.of(
                new SharedChainService.SharedPlacement(sharedPosition(100L, 2L, 0, "{}"), logging),
                new SharedChainService.SharedPlacement(sharedPosition(101L, 3L, 1, "{}"), metrics)));
        // 路由 60 绑定 2 行：1 内置 + 1 Groovy 自定义
        when(bindingMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(
                RoutePluginBinding.builder().id(1L).routeId(60L).pluginId(400L).sortOrder(0)
                        .bindingConfig("{}").build(),
                RoutePluginBinding.builder().id(2L).routeId(60L).pluginId(401L).sortOrder(1)
                        .bindingConfig("{\"script\":\"x\"}").build()));
        when(pluginService.getById(400L)).thenReturn(Plugin.builder().id(400L).pluginId("jwt")
                .pluginName("JWT插件").pluginType("BUILTIN").status("ENABLED").config("{}").build());
        when(pluginService.getById(401L)).thenReturn(Plugin.builder().id(401L).pluginId("cust_groovy")
                .pluginName("自定义脚本").pluginType("GROOVY").status("ENABLED").config("{}").build());

        Map<String, Object> result = service.simulate("/api/x", "GET", Map.of(), Map.of());

        assertEquals(true, result.get("matched"));
        Object pluginsObj = result.get("plugins");
        assertInstanceOf(List.class, pluginsObj, "plugins 必须是单链有序列表（三段桶键移除）");
        List<?> plugins = (List<?>) pluginsObj;
        assertEquals(4, plugins.size(), "共享段 2 位置 + 绑定 2 行，一条链");
        // 外→内序：共享段行在前（plugin_id = 字符串类型 id），路由绑定行在后
        // （绑定行 plugin_id = 数值主键串，既有口径不动）
        assertEquals("logging", ((Map<?, ?>) plugins.get(0)).get("plugin_id"));
        assertEquals("metrics", ((Map<?, ?>) plugins.get(1)).get("plugin_id"));
        assertEquals("400", ((Map<?, ?>) plugins.get(2)).get("plugin_id"));
        assertEquals("401", ((Map<?, ?>) plugins.get(3)).get("plugin_id"));
        for (Object item : plugins) {
            Map<?, ?> m = (Map<?, ?>) item;
            assertFalse(m.containsKey("plugin_phase"), "项不得再有 plugin_phase: " + m.keySet());
            assertTrue(m.containsKey("stages"), "项缺 stages: " + m.keySet());
        }
        // stages：内置 → 目录口径；自定义（GROOVY）→ 空数组
        assertEquals(List.of("PRE", "POST"), ((Map<?, ?>) plugins.get(0)).get("stages"),
                "logging 是 AROUND → [PRE,POST]");
        assertEquals(List.of("PRE", "POST"), ((Map<?, ?>) plugins.get(1)).get("stages"));
        assertEquals(List.of("PRE"), ((Map<?, ?>) plugins.get(2)).get("stages"));
        assertEquals(List.of(), ((Map<?, ?>) plugins.get(3)).get("stages"),
                "自定义插件无 stages（前端不显示徽章）");
        // 恰等键集钉（S24-B3 更新）：共享段行加 binding_id / binding_config /
        // effective_config，绑定行加 effective_config——一个不少、一个不多
        assertEquals(java.util.Set.of("id", "plugin_name", "plugin_id", "plugin_type",
                        "plugin_status", "sort_order", "binding_id", "binding_config",
                        "effective_config", "stages"),
                ((Map<?, ?>) plugins.get(0)).keySet(), "共享段行键集恰等");
        assertEquals(java.util.Set.of("plugin_id", "plugin_name", "plugin_type", "plugin_status",
                        "sort_order", "binding_config", "effective_config",
                        "bound_route_id", "bound_route_name", "stages"),
                ((Map<?, ?>) plugins.get(2)).keySet(), "绑定行键集恰等");
        // 共享段行既有字段不动 + 新键取值：id / 位置序 sort_order / binding_id /
        // 位置覆盖配置 / 生效配置
        assertEquals("2", ((Map<?, ?>) plugins.get(0)).get("id"), "共享段行既有 id 键（定义行主键串）");
        assertEquals(0, ((Map<?, ?>) plugins.get(0)).get("sort_order"), "共享段行 sort_order = 位置的");
        assertEquals("100", ((Map<?, ?>) plugins.get(0)).get("binding_id"), "binding_id = 共享段位置行主键串");
        assertEquals("{}", ((Map<?, ?>) plugins.get(0)).get("binding_config"));
        assertEquals("{}", ((Map<?, ?>) plugins.get(0)).get("effective_config"));
        // 绑定行既有字段不动 + 生效配置
        assertEquals("{}", ((Map<?, ?>) plugins.get(2)).get("binding_config"));
        assertEquals("{}", ((Map<?, ?>) plugins.get(2)).get("effective_config"));
        assertEquals("60", ((Map<?, ?>) plugins.get(2)).get("bound_route_id"));
        assertEquals("api", ((Map<?, ?>) plugins.get(2)).get("bound_route_name"));
        // 顶层 overridden 键恒在（本例无覆盖 → 空数组）
        assertNotNull(result.get("overridden"), "overridden 键恒在");
        assertTrue(((List<?>) result.get("overridden")).isEmpty());
        // 生效配置合并钉：定义 {"limit":10} ‖ 位置 {"limit":20} → {"limit":20}
        Plugin limited = Plugin.builder().id(4L).pluginId("rate-limiter").pluginName("限流")
                .pluginType("BUILTIN").status("ENABLED").config("{\"limit\":10,\"window\":60}").build();
        when(sharedChainService.listPlacements()).thenReturn(List.of(
                new SharedChainService.SharedPlacement(sharedPosition(102L, 4L, 0, "{\"limit\":20}"), limited)));
        when(bindingMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of());

        Map<String, Object> merged = service.simulate("/api/x", "GET", Map.of(), Map.of());
        List<?> mergedPlugins = (List<?>) merged.get("plugins");
        assertEquals(1, mergedPlugins.size());
        assertEquals("{\"limit\":20,\"window\":60}", ((Map<?, ?>) mergedPlugins.get(0)).get("effective_config"),
                "共享段行 effective_config = 定义 ‖ 位置覆盖（同名键位置覆盖，紧凑 JSON）");
    }

    /**
     * S24-B3 覆盖规则钉（与 plugin-chain 同口径）：匹配路由的路由段里有同名定义 →
     * 共享段项不出现，改列顶层 overridden（含 binding_id / sort_order）；
     * 未被覆盖的共享段项照常进 plugins。
     */
    @Test
    void simulateMovesCoveredSharedItemsToOverridden() {
        publish(Route.builder().id(60L).routeName("api").routeType("BACKEND")
                .path("/api/**").upstreamUrl("http://u:1").sortOrder(0).build());
        Plugin logging = Plugin.builder().id(5L).pluginId("logging").pluginName("日志插件")
                .pluginType("BUILTIN").status("ENABLED").config("{}").build();
        Plugin tracing = Plugin.builder().id(6L).pluginId("tracing").pluginName("追踪")
                .pluginType("BUILTIN").status("ENABLED").config("{}").build();
        // 共享段：logging（会被本路由覆盖）+ tracing（不覆盖）
        when(sharedChainService.listPlacements()).thenReturn(List.of(
                new SharedChainService.SharedPlacement(sharedPosition(100L, 5L, 0, "{}"), logging),
                new SharedChainService.SharedPlacement(sharedPosition(101L, 6L, 1, "{}"), tracing)));
        // 路由 60 的路由段位置：logging 的覆盖位置
        when(bindingMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(
                RoutePluginBinding.builder().id(9L).routeId(60L).pluginId(5L).sortOrder(0)
                        .bindingConfig("{\"level\":\"debug\"}").build()));
        when(pluginService.getById(5L)).thenReturn(logging);

        Map<String, Object> result = service.simulate("/api/x", "GET", Map.of(), Map.of());

        List<?> plugins = (List<?>) result.get("plugins");
        assertEquals(2, plugins.size(), "chain = 共享段 tracing + 路由段 logging（共享段 logging 不出现）");
        assertEquals("tracing", ((Map<?, ?>) plugins.get(0)).get("plugin_id"));
        assertEquals("5", ((Map<?, ?>) plugins.get(1)).get("plugin_id"), "生效位置 = 路由段（配置以路由段为准）");
        assertEquals("{\"level\":\"debug\"}", ((Map<?, ?>) plugins.get(1)).get("binding_config"));

        List<?> overridden = (List<?>) result.get("overridden");
        assertEquals(1, overridden.size(), "被覆盖的共享段位置列进顶层 overridden");
        Map<?, ?> ov = (Map<?, ?>) overridden.get(0);
        assertEquals(java.util.Set.of("plugin_id", "plugin_name", "binding_id", "sort_order"), ov.keySet(),
                "overridden 项恰等键集（同 plugin-chain）");
        assertEquals("5", ov.get("plugin_id"));
        assertEquals("日志插件", ov.get("plugin_name"));
        assertEquals("100", ov.get("binding_id"));
        assertEquals(0, ov.get("sort_order"));
    }

    /** DISPATCH 赢家：覆盖口径取「解析到的目标子路由」的路由段（与绑定段同一路由）。 */
    @Test
    void dispatchCoverageUsesResolvedTargetRoutePositions() {
        Route dispatch = Route.builder().id(50L).routeName("dispatch").routeType("DISPATCH")
                .path("/api/**").sortOrder(0).build();
        Route v1 = Route.builder().id(51L).routeName("v1").routeType("BACKEND")
                .path("/api/**").upstreamUrl("http://v1:1").sortOrder(0).build();
        publish(dispatch, v1);
        when(conditionMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(
                RouteCondition.builder().routeId(50L).targetRouteId(51L)
                        .conditionType("HEADER").operator("EQ").conditionKey("X-Version")
                        .conditionValue("v1").priority(0).build()));
        Plugin logging = Plugin.builder().id(5L).pluginId("logging").pluginName("日志插件")
                .pluginType("BUILTIN").status("ENABLED").config("{}").build();
        // 共享段 logging 在共享段；解析目标 v1 的路由段也有 logging → 覆盖
        when(sharedChainService.listPlacements()).thenReturn(List.of(
                new SharedChainService.SharedPlacement(sharedPosition(100L, 5L, 0, "{}"), logging)));
        when(bindingMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(
                RoutePluginBinding.builder().id(9L).routeId(51L).pluginId(5L).sortOrder(0)
                        .bindingConfig("{}").build()));
        when(pluginService.getById(5L)).thenReturn(logging);

        Map<String, Object> result = service.simulate("/api/x", "GET",
                Map.of("X-Version", "v1"), Map.of());

        List<?> plugins = (List<?>) result.get("plugins");
        assertEquals(1, plugins.size(), "DISPATCH 取目标子路由的路由段 → 共享段 logging 被覆盖不出现");
        assertEquals("5", ((Map<?, ?>) plugins.get(0)).get("plugin_id"));
        assertEquals(1, ((List<?>) result.get("overridden")).size(), "overridden 照常列出被覆盖的共享段位置");
    }

    /**
     * 绑定段排序钉（F 步补强）：绑定查询 wrapper 必须带 {@code ORDER BY sort_order ASC,
     * id ASC}（同 sort_order 时按 binding id 升序兜底 = 稳定的外→内序，拖拽排序只改
     * sort_order 不改 id，兜底键保证同值时顺序确定）。
     */
    @Test
    @SuppressWarnings("unchecked")
    void bindingQueryOrdersBySortOrderThenBindingId() {
        publish(Route.builder().id(62L).routeName("api").routeType("BACKEND")
                .path("/api/**").upstreamUrl("http://u:1").sortOrder(0).build());
        if (com.baomidou.mybatisplus.core.metadata.TableInfoHelper.getTableInfo(RoutePluginBinding.class) == null) {
            com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                    new org.apache.ibatis.builder.MapperBuilderAssistant(
                            new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""),
                    RoutePluginBinding.class);
        }

        service.simulate("/api/x", "GET", Map.of(), Map.of());

        org.mockito.ArgumentCaptor<LambdaQueryWrapper<RoutePluginBinding>> captor =
                org.mockito.ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        org.mockito.Mockito.verify(bindingMapper).selectList(captor.capture());
        String sql = captor.getValue().getSqlSegment() == null ? "" : captor.getValue().getSqlSegment();
        assertTrue(sql.contains("sort_order") && sql.contains("id ASC"),
                "绑定段排序 = sort_order 升序、binding id 升序兜底，实际: " + sql);
        assertFalse(sql.contains("plugin_phase"), "绑定查询不得再按相位过滤/排序，实际: " + sql);
    }

    /** 内置行 plugin_id 不在目录（历史遗留 / 目录未收录）→ stages 空数组，不抛错。 */
    @Test
    void builtinRowWithUnknownTypeIdYieldsEmptyStages() {
        publish(Route.builder().id(61L).routeName("api").routeType("BACKEND")
                .path("/api/**").upstreamUrl("http://u:1").sortOrder(0).build());
        when(sharedChainService.listPlacements()).thenReturn(List.of(
                new SharedChainService.SharedPlacement(sharedPosition(100L, 9L, 0, "{}"),
                        Plugin.builder().id(9L).pluginId("legacy-post").pluginName("遗留行")
                                .pluginType("BUILTIN").status("ENABLED").build())));

        Map<String, Object> result = service.simulate("/api/x", "GET", Map.of(), Map.of());

        List<?> plugins = (List<?>) result.get("plugins");
        assertEquals(1, plugins.size());
        assertEquals(List.of(), ((Map<?, ?>) plugins.get(0)).get("stages"),
                "目录未收录的 plugin_id → stages=[]（同自定义口径）");
    }

    /**
     * DISPATCH 赢家：引擎 compose 只装「解析到的目标子路由」的绑定
     * （DispatchRoutingFilter 把 ROUTE_ID_KEY 置为解析目标 id，PluginExecutionFilter
     * 据此取路由绑定；未解析出目标 → 引擎 404，插件链不执行）。因此单链的绑定段
     * 只含解析目标的绑定、不含未命中的其他条件目标。
     * S24-B2a：「GLOBAL 作用域行排除」删除——行 = 定义后任何绑定都是合法路由段位置，
     * 定义在共享段 + 路由段并存时两段各列一条（执行不双跑由引擎覆盖规则保证）。
     */
    @Test
    void dispatchWinnerRoutePluginsOnlyResolvedTarget() {
        Route dispatch = Route.builder().id(50L).routeName("dispatch").routeType("DISPATCH")
                .path("/api/**").sortOrder(0).build();
        Route v1 = Route.builder().id(51L).routeName("v1").routeType("BACKEND")
                .path("/api/**").upstreamUrl("http://v1:1").sortOrder(0).build();
        Route v2 = Route.builder().id(52L).routeName("v2").routeType("BACKEND")
                .path("/api/**").upstreamUrl("http://v2:1").sortOrder(0).build();
        publish(dispatch, v1, v2);
        when(conditionMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(
                RouteCondition.builder().routeId(50L).targetRouteId(51L)
                        .conditionType("HEADER").operator("EQ").conditionKey("X-Version")
                        .conditionValue("v1").priority(0).build(),
                RouteCondition.builder().routeId(50L).targetRouteId(52L)
                        .conditionType("HEADER").operator("EQ").conditionKey("X-Version")
                        .conditionValue("v2").priority(1).build()));

        // 解析目标 v2 的绑定：2 条（引擎只取解析目标；旧口径会对 matched/51/52 各取一次 → 条目翻倍）
        when(bindingMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(
                RoutePluginBinding.builder().id(2L).routeId(52L).pluginId(200L).sortOrder(0).build(),
                RoutePluginBinding.builder().id(3L).routeId(52L).pluginId(300L).sortOrder(1).build()));
        when(pluginService.getById(200L)).thenReturn(Plugin.builder().id(200L).pluginName("b")
                .status("ENABLED").build());
        when(pluginService.getById(300L)).thenReturn(Plugin.builder().id(300L).pluginName("logging")
                .status("ENABLED").build());

        Map<String, Object> result = service.simulate("/api/x", "GET",
                Map.of("X-Version", "v2"), Map.of());

        assertEquals(true, result.get("matched"));
        @SuppressWarnings("unchecked")
        Map<String, Object> dispatchTrace = (Map<String, Object>) result.get("dispatch");
        assertEquals("52", ((Map<?, ?>) dispatchTrace.get("resolved_target")).get("id"));

        List<?> plugins = (List<?>) result.get("plugins");
        assertEquals(2, plugins.size(),
                "DISPATCH 赢家：绑定段只含解析目标子路由（v2）的绑定，不含未命中的 v1；"
                        + "任何绑定都是合法路由段位置（无作用域排除）");
        assertEquals("200", ((Map<?, ?>) plugins.get(0)).get("plugin_id"));
        assertEquals("300", ((Map<?, ?>) plugins.get(1)).get("plugin_id"), "共享段定义的路由段位置照常列出");
    }

    /**
     * DISPATCH 赢家但无目标解析（引擎 404、插件链不执行）：绑定段为空，
     * plugins 只剩全局段（列表形态）。
     */
    @Test
    void dispatchWinnerWithoutResolvedTargetHasEmptyRoutePlugins() {
        Route dispatch = Route.builder().id(55L).routeName("dispatch").routeType("DISPATCH")
                .path("/api/**").sortOrder(0).build();
        publish(dispatch);
        when(conditionMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of());

        Map<String, Object> result = service.simulate("/api/x", "GET", Map.of(), Map.of());

        assertEquals(true, result.get("matched"));
        List<?> plugins = (List<?>) result.get("plugins");
        assertEquals(List.of(), plugins, "引擎 404 前插件链不执行 → 无全局行也无路由绑定可列");
    }

    /** BACKEND 赢家：绑定段含自身全部活绑定（S24：绑定即路由段位置，无作用域排除）。 */
    @Test
    void backendWinnerRoutePluginsListAllActiveBindings() {
        publish(Route.builder().id(60L).routeName("api").routeType("BACKEND")
                .path("/api/**").upstreamUrl("http://u:1").sortOrder(0).build());
        // 路由 60 的绑定：2 条 → 全部列出（共享段定义并存的覆盖折叠由 B3 的 overridden 收口）
        when(bindingMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(
                RoutePluginBinding.builder().id(1L).routeId(60L).pluginId(400L).sortOrder(0).build(),
                RoutePluginBinding.builder().id(2L).routeId(60L).pluginId(500L).sortOrder(1).build()));
        when(pluginService.getById(400L)).thenReturn(Plugin.builder().id(400L).pluginName("jwt")
                .status("ENABLED").build());
        when(pluginService.getById(500L)).thenReturn(Plugin.builder().id(500L).pluginName("logging")
                .status("ENABLED").build());

        Map<String, Object> result = service.simulate("/api/x", "GET", Map.of(), Map.of());

        assertEquals(true, result.get("matched"));
        List<?> plugins = (List<?>) result.get("plugins");
        assertEquals(2, plugins.size(), "绑定段两条活绑定照常列出");
        assertEquals("400", ((Map<?, ?>) plugins.get(0)).get("plugin_id"));
        assertEquals("500", ((Map<?, ?>) plugins.get(1)).get("plugin_id"));
    }

    /** REMOTE_ADDR DISPATCH 条件：有 remote_address 现场求值（engine matcher）。 */
    @Test
    void remoteAddrDispatchConditionEvaluates() {
        Route dispatch = Route.builder().id(31L).routeName("dispatch").routeType("DISPATCH")
                .path("/api/**").sortOrder(0).build();
        Route backend = Route.builder().id(11L).routeName("v2").routeType("BACKEND")
                .path("/api/**").upstreamUrl("http://v:1").sortOrder(0).build();
        publish(dispatch, backend);
        when(conditionMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(
                RouteCondition.builder().routeId(31L).targetRouteId(11L)
                        .conditionType("REMOTE_ADDR").operator("EQ").conditionKey("")
                        .conditionValue("10.0.0.0/8").priority(0).build()));

        Map<String, Object> hit = service.simulate("/api/x", "GET", Map.of(), Map.of(), "10.0.0.5", null);
        assertEquals("11", ((Map<?, ?>) ((Map<?, ?>) hit.get("dispatch")).get("resolved_target")).get("id"));

        Map<String, Object> miss = service.simulate("/api/x", "GET", Map.of(), Map.of(), "192.168.1.1", null);
        assertNull(((Map<?, ?>) miss.get("dispatch")).get("resolved_target"));
    }

    /** 候选草稿赢：candidate 标记、plugins.route=[]、StripPrefix 转发预览可用。 */
    @Test
    void candidateDraftWinsWithForwardPreview() {
        publish();

        Map<String, Object> result = service.simulate("/draft/x", "GET",
                Map.of("Host", "d.example.com"), Map.of(), null,
                candidate(null, "BACKEND", "/draft/**", "http://d:1",
                        List.of("Host=d.example.com"), List.of("StripPrefix=1"), 0));

        assertEquals(true, result.get("matched"));
        Map<?, ?> route = (Map<?, ?>) result.get("route");
        assertEquals(true, route.get("candidate"));
        assertEquals("draft", route.get("route_name"));
        assertNull(route.get("id"), "候选无 id → id=null");
        List<?> plugins = (List<?>) result.get("plugins");
        assertEquals(List.of(), plugins, "候选无绑定 → plugins 单链为空（全局也无）");
        Map<?, ?> item = (Map<?, ?>) ((List<?>) result.get("evaluated")).get(0);
        assertEquals(true, item.get("candidate"));
        assertEquals("http://d:1/x", preview(result).get("target_url"));
    }

    /** 候选草稿输：同 order 并列排库存之后（无 id），用户能看到「为什么接不到」。 */
    @Test
    void candidateDraftLosesToPublishedRoute() {
        publish(Route.builder().id(1L).routeName("published").routeType("BACKEND")
                .path("/draft/**").upstreamUrl("http://p:1").sortOrder(0).build());

        Map<String, Object> result = service.simulate("/draft/x", "GET", Map.of(), Map.of(), null,
                candidate(null, "BACKEND", "/draft/**", "http://d:1", List.of(), List.of(), 0));

        assertEquals(true, result.get("matched"));
        assertEquals("published", ((Map<?, ?>) result.get("route")).get("route_name"));
        List<?> evaluated = (List<?>) result.get("evaluated");
        assertEquals(2, evaluated.size());
        Map<?, ?> candidateItem = (Map<?, ?>) evaluated.get(1);
        assertEquals(true, candidateItem.get("candidate"));
        assertEquals(false, candidateItem.get("matched"));
        assertTrue(String.valueOf(candidateItem.get("reason")).contains("更早"));
    }

    /** 候选 DISPATCH：空 dispatch 段（分发子路由不在本票范围），无转发预览。 */
    @Test
    void candidateDispatchRoute() {
        publish();

        Map<String, Object> result = service.simulate("/c/x", "GET", Map.of(), Map.of(), null,
                candidate(null, "DISPATCH", "/c/**", null, List.of(), List.of(), 0));

        assertEquals(true, result.get("matched"));
        Map<?, ?> dispatch = (Map<?, ?>) result.get("dispatch");
        assertEquals(List.of(), dispatch.get("conditions"));
        assertEquals(List.of(), dispatch.get("weight_candidates"));
        assertNull(dispatch.get("resolved_target"));
        assertNull(result.get("forward_preview"));
    }

    /** 候选 BACKEND 无上游：registered=false（engine 不注册），如实提示。 */
    @Test
    void candidateBackendWithoutUpstreamNotRegistered() {
        publish();

        Map<String, Object> result = service.simulate("/x/**", "GET", Map.of(), Map.of(), null,
                candidate(null, "BACKEND", "/x/**", null, List.of(), List.of(), 0));

        assertEquals(false, result.get("matched"));
        Map<?, ?> item = (Map<?, ?>) ((List<?>) result.get("evaluated")).get(0);
        assertEquals(false, item.get("registered"));
        assertTrue(String.valueOf(item.get("note")).contains("upstream"));
        assertNull(result.get("forward_preview"));
    }

    /** 候选带 route_id：继承库存路由的 upstream_url（改草稿场景），order 更小排前 → 候选赢。 */
    @Test
    void candidateWithRouteIdInheritsUpstream() {
        publish(Route.builder().id(40L).routeName("existing").routeType("BACKEND")
                .path("/e/**").upstreamUrl("http://e:9").sortOrder(5).build());

        Map<String, Object> result = service.simulate("/e/x", "POST", Map.of(), Map.of(), null,
                candidate(40L, "BACKEND", "/e/**", null, List.of("Method=POST"), List.of("StripPrefix=1"), 0));

        assertEquals(true, result.get("matched"));
        assertEquals(true, ((Map<?, ?>) result.get("route")).get("candidate"));
        assertEquals("http://e:9/x", preview(result).get("target_url"),
                "候选继承 route_id 指向路由的 upstream_url + 自己的过滤器链");
        assertEquals("POST", ((Map<?, ?>) result.get("request")).get("method"));
    }
}
