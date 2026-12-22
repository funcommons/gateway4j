package fun.commons.gateway4j.admin.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import fun.commons.gateway4j.common.mapper.RouteConditionMapper;
import fun.commons.gateway4j.common.mapper.RoutePluginBindingMapper;
import fun.commons.gateway4j.common.model.Plugin;
import fun.commons.gateway4j.common.model.Route;
import fun.commons.gateway4j.common.model.RouteCondition;
import fun.commons.gateway4j.common.model.RoutePluginBinding;
import fun.commons.gateway4j.engine.route.filter.ScgRouteFilterSupport;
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
 * Full Dry-Run Trace unit tests for {@link RouteSimulateService}:
 * verifies {@code matched_chain}, {@code url_transform}, and {@code plugin_trace}.
 */
@ExtendWith(MockitoExtension.class)
class RouteSimulateDryRunTraceTest {

    @Mock private RouteService routeService;
    @Mock private RouteConditionMapper conditionMapper;
    @Mock private RoutePluginBindingMapper bindingMapper;
    @Mock private PluginService pluginService;
    @Mock private SharedChainService sharedChainService;
    @Mock private RouteScgService routeScgService;

    private RouteSimulateService service;

    @BeforeEach
    void setUp() {
        service = new RouteSimulateService(routeService, conditionMapper, bindingMapper, pluginService,
                routeScgService, new ScgRoutePredicateSupport(), new ScgRouteFilterSupport(),
                new BuiltinPluginTypeRegistry(), sharedChainService);
        lenient().when(sharedChainService.listPlacements()).thenReturn(List.of());
        lenient().when(bindingMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of());
        lenient().when(routeService.getById(any())).thenReturn(null);
        lenient().when(routeScgService.loadDefinitionsByRoute(any())).thenReturn(Map.of());
    }

    @Test
    @SuppressWarnings("unchecked")
    void fullDryRunTraceWithHierarchyUrlTransformAndPluginBypass() {
        // Hierarchy: domain (1) -> dispatch path (2) -> backend service (3)
        Route domain = Route.builder().id(1L).routeName("api-domain").routeType("DISPATCH")
                .host("api.example.com").path("/never-direct/**").sortOrder(10).build();
        Route pathDispatch = Route.builder().id(2L).routeName("orders-dispatch").routeType("DISPATCH")
                .parentRouteId(1L).host("api.example.com").path("/api/orders/**").sortOrder(0).build();
        Route serviceBackend = Route.builder().id(3L).routeName("orders-svc").routeType("BACKEND")
                .parentRouteId(2L).path("/internal-orders/**").upstreamUrl("http://orders-svc:8080")
                .sortOrder(5).build();

        when(routeService.listRoutes(eq(null), eq("PUBLISHED"), eq(null)))
                .thenReturn(List.of(domain, pathDispatch, serviceBackend));
        when(routeService.listRoutes(eq(null), eq(null), eq(null)))
                .thenReturn(List.of(domain, pathDispatch, serviceBackend));
        when(conditionMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(
                RouteCondition.builder().routeId(2L).targetRouteId(3L)
                        .conditionType("HEADER").operator("EQ").conditionKey("X-Env")
                        .conditionValue("canary").priority(0).build()));

        // Filters along matched chain: StripPrefix=1 then PrefixPath=/v2
        when(routeScgService.loadDefinitionsByRoute(any())).thenReturn(Map.of(
                3L, new RouteScgService.ScgDefinitions(List.of(),
                        List.of("StripPrefix=1", "PrefixPath=/v2", "AddRequestHeader=X-Trace,1"))
        ));

        // Shared plugins: auth (has bypass rule matching /api/orders/health) & cors (overridden by route)
        String authCfg = """
                {
                  "bypassRules": [
                    {
                      "name": "健康检查放行",
                      "enabled": true,
                      "target": "api.example.com",
                      "logic": "AND",
                      "conditions": [
                        {"type": "URL", "operator": "PREFIX", "value": "/api/orders/health"},
                        {"type": "METHOD", "operator": "IN", "value": "GET"}
                      ]
                    }
                  ]
                }
                """;
        Plugin authPlugin = Plugin.builder().id(101L).pluginId("jwt-auth").pluginName("JWT 鉴权")
                .pluginType("BUILTIN").status("ENABLED").config(authCfg).build();
        Plugin corsPlugin = Plugin.builder().id(102L).pluginId("cors").pluginName("CORS 跨域")
                .pluginType("BUILTIN").status("ENABLED").config("{}").build();
        Plugin rateLimitPlugin = Plugin.builder().id(103L).pluginId("rate-limit").pluginName("限流")
                .pluginType("BUILTIN").status("ENABLED").config("{}").build();

        when(sharedChainService.listPlacements()).thenReturn(List.of(
                new SharedChainService.SharedPlacement(
                        RoutePluginBinding.builder().id(10L).routeId(null).pluginId(101L).sortOrder(1).bindingConfig("{}").build(),
                        authPlugin),
                new SharedChainService.SharedPlacement(
                        RoutePluginBinding.builder().id(11L).routeId(null).pluginId(102L).sortOrder(2).bindingConfig("{}").build(),
                        corsPlugin)
        ));

        // Route 3 overrides corsPlugin (102) and adds rateLimitPlugin (103)
        RoutePluginBinding overrideCors = RoutePluginBinding.builder().id(20L).routeId(3L).pluginId(102L)
                .sortOrder(1).bindingConfig("{}").build();
        RoutePluginBinding addRateLimit = RoutePluginBinding.builder().id(21L).routeId(3L).pluginId(103L)
                .sortOrder(2).bindingConfig("{}").build();
        when(bindingMapper.selectList(any(LambdaQueryWrapper.class)))
                .thenReturn(List.of(overrideCors, addRateLimit)) // cached for bindingRoute (3L)
                .thenReturn(List.of())                           // domain (1L)
                .thenReturn(List.of());                          // pathDispatch (2L)
        when(pluginService.getById(102L)).thenReturn(corsPlugin);
        when(pluginService.getById(103L)).thenReturn(rateLimitPlugin);

        Map<String, Object> result = service.simulate(
                "/api/orders/health", "GET",
                Map.of("Host", "api.example.com", "X-Env", "canary"),
                Map.of("detail", "1"));

        assertEquals(true, result.get("matched"));

        // 1. matched_chain: gateway -> api-domain (1) -> orders-dispatch (2) -> orders-svc (3)
        List<Map<String, Object>> chain = (List<Map<String, Object>>) result.get("matched_chain");
        assertNotNull(chain);
        assertEquals(4, chain.size());
        assertEquals("gateway", chain.get(0).get("id"));
        assertEquals("GATEWAY", chain.get(0).get("route_type"));
        assertEquals("1", chain.get(1).get("id"));
        assertEquals("2", chain.get(2).get("id"));
        assertEquals("3", chain.get(3).get("id"));
        assertEquals("http://orders-svc:8080", chain.get(3).get("upstream_url"));

        // 2. url_transform: /api/orders/health -> StripPrefix=1 -> /orders/health -> PrefixPath=/v2 -> /v2/orders/health
        Map<String, Object> transform = (Map<String, Object>) result.get("url_transform");
        assertNotNull(transform);
        assertEquals("/api/orders/health", transform.get("original_path"));
        assertEquals("/v2/orders/health", transform.get("rewritten_path"));
        assertEquals(List.of("StripPrefix=1", "PrefixPath=/v2"), transform.get("applied_filters"));
        assertEquals("http://orders-svc:8080/v2/orders/health?detail=1", transform.get("final_upstream_url"));

        // 3. plugin_trace: jwt-auth (SHARED, BYPASS), cors (ROUTE overridden on 3, EXECUTE), rate-limit (ROUTE on 3, EXECUTE)
        List<Map<String, Object>> trace = (List<Map<String, Object>>) result.get("plugin_trace");
        assertNotNull(trace);
        assertEquals(3, trace.size());

        assertEquals("jwt-auth", trace.get(0).get("plugin_id"));
        assertEquals("SHARED", trace.get(0).get("scope"));
        assertNull(trace.get(0).get("route_id"));
        assertEquals("BYPASS", trace.get(0).get("decision"));
        assertEquals("健康检查放行", trace.get(0).get("matched_bypass_rule"));

        assertEquals("cors", trace.get(1).get("plugin_id"));
        assertEquals("ROUTE", trace.get(1).get("scope"));
        assertEquals("3", trace.get(1).get("route_id"));
        assertEquals("EXECUTE", trace.get(1).get("decision"));
        assertNull(trace.get(1).get("matched_bypass_rule"));

        assertEquals("rate-limit", trace.get(2).get("plugin_id"));
        assertEquals("ROUTE", trace.get(2).get("scope"));
        assertEquals("3", trace.get(2).get("route_id"));
        assertEquals("EXECUTE", trace.get(2).get("decision"));
        assertNull(trace.get(2).get("matched_bypass_rule"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void twoHopNestedDispatchResolvesFullChainAndAccumulatesStripPrefix() {
        // 2-hop nested DISPATCH: * (10, DISPATCH) -> /sina/** (20, DISPATCH, StripPrefix=1) -> https://www.sina.com.cn (30, BACKEND)
        Route wildcardDomain = Route.builder().id(10L).routeName("*").routeType("DISPATCH")
                .host("*").path("/**").sortOrder(0).build();
        Route sinaPathDispatch = Route.builder().id(20L).routeName("/sina/**").routeType("DISPATCH")
                .parentRouteId(10L).path("/sina/**").sortOrder(10).build();
        Route sinaBackend = Route.builder().id(30L).routeName("https://www.sina.com.cn").routeType("BACKEND")
                .parentRouteId(20L).path("/sina-upstream/**").upstreamUrl("https://www.sina.com.cn")
                .sortOrder(20).build();

        when(routeService.listRoutes(eq(null), eq("PUBLISHED"), eq(null)))
                .thenReturn(List.of(wildcardDomain, sinaPathDispatch, sinaBackend));
        when(routeService.listRoutes(eq(null), eq(null), eq(null)))
                .thenReturn(List.of(wildcardDomain, sinaPathDispatch, sinaBackend));

        // Hop 1: * -> /sina/** (PATH CONTAINS /sina)
        // Hop 2: /sina/** -> https://www.sina.com.cn (PATH CONTAINS /sina)
        when(conditionMapper.selectList(any(LambdaQueryWrapper.class)))
                .thenReturn(List.of(RouteCondition.builder().routeId(10L).targetRouteId(20L)
                        .conditionType("PATH").operator("CONTAINS").conditionValue("/sina").priority(0).build()))
                .thenReturn(List.of(RouteCondition.builder().routeId(20L).targetRouteId(30L)
                        .conditionType("PATH").operator("CONTAINS").conditionValue("/sina").priority(0).build()));

        // StripPrefix=1 attached on intermediate DISPATCH route (20L)
        when(routeScgService.loadDefinitionsByRoute(any())).thenReturn(Map.of(
                20L, new RouteScgService.ScgDefinitions(List.of(), List.of("StripPrefix=1"))
        ));

        Map<String, Object> result = service.simulate("/sina/news/tech", "GET", Map.of(), Map.of());

        assertEquals(true, result.get("matched"));

        // matched_chain: Gateway -> * -> /sina/** -> https://www.sina.com.cn
        List<Map<String, Object>> chain = (List<Map<String, Object>>) result.get("matched_chain");
        assertNotNull(chain);
        assertEquals(4, chain.size());
        assertEquals("gateway", chain.get(0).get("id"));
        assertEquals("10", chain.get(1).get("id"));
        assertEquals("*", chain.get(1).get("route_name"));
        assertEquals("20", chain.get(2).get("id"));
        assertEquals("/sina/**", chain.get(2).get("route_name"));
        assertEquals("30", chain.get(3).get("id"));
        assertEquals("https://www.sina.com.cn", chain.get(3).get("upstream_url"));

        // dispatch.resolved_target points to terminal backend (30)
        Map<String, Object> dispatch = (Map<String, Object>) result.get("dispatch");
        assertNotNull(dispatch);
        Map<String, Object> resolvedTarget = (Map<String, Object>) dispatch.get("resolved_target");
        assertNotNull(resolvedTarget);
        assertEquals("30", resolvedTarget.get("id"));
        assertEquals("BACKEND", resolvedTarget.get("route_type"));
        assertEquals("https://www.sina.com.cn", resolvedTarget.get("upstream_url"));

        // url_transform accumulates StripPrefix=1 along full chain and uses terminal backend upstreamUrl
        Map<String, Object> transform = (Map<String, Object>) result.get("url_transform");
        assertNotNull(transform);
        assertEquals("/sina/news/tech", transform.get("original_path"));
        assertEquals("/news/tech", transform.get("rewritten_path"));
        assertEquals(List.of("StripPrefix=1"), transform.get("applied_filters"));
        assertEquals("https://www.sina.com.cn/news/tech", transform.get("final_upstream_url"));
    }

    @Test
    void applyPathFilterSupportsRewritePathAndSetPath() {
        assertEquals("/v2/users/42",
                RouteSimulateService.applyPathFilter("/api/v1/users/42", "RewritePath=/api/v1/(?<seg>.*), /v2/$\\{seg}"));
        assertEquals("/custom/fixed",
                RouteSimulateService.applyPathFilter("/anything/here", "SetPath=/custom/fixed"));
        assertEquals("/",
                RouteSimulateService.applyPathFilter("/only", "StripPrefix=2"));
        assertNull(RouteSimulateService.applyPathFilter("/api/a", "AddRequestHeader=X-A,1"));
    }
}
