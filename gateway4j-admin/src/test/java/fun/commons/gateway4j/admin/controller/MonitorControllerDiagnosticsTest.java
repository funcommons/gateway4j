package fun.commons.gateway4j.admin.controller;

import com.sun.net.httpserver.HttpServer;
import fun.commons.framework4j.web.ApiResponse;
import fun.commons.gateway4j.admin.service.MonitorTimeseriesService;
import fun.commons.gateway4j.admin.service.RouteService;
import fun.commons.gateway4j.admin.service.RouteSimulateService;
import fun.commons.gateway4j.admin.service.RouteTrafficSummaryService;
import fun.commons.gateway4j.admin.service.TopologyChainService;
import fun.commons.gateway4j.admin.service.UpstreamHealthProbe;
import fun.commons.gateway4j.admin.service.UpstreamPolicyGuard;
import fun.commons.gateway4j.common.mapper.PluginMapper;
import fun.commons.gateway4j.common.mapper.RouteConditionMapper;
import fun.commons.gateway4j.common.mapper.RoutePluginBindingMapper;
import fun.commons.gateway4j.common.model.Route;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.net.InetSocketAddress;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link MonitorController#testBypass} and {@link MonitorController#upstreamProbe}.
 */
@ExtendWith(MockitoExtension.class)
class MonitorControllerDiagnosticsTest {

    @Mock private RouteService routeService;
    @Mock private RouteConditionMapper conditionMapper;
    @Mock private MonitorTimeseriesService timeseriesService;
    @Mock private RouteSimulateService routeSimulateService;
    @Mock private RouteTrafficSummaryService trafficSummaryService;
    @Mock private UpstreamHealthProbe upstreamHealthProbe;
    @Mock private PluginMapper pluginMapper;
    @Mock private RoutePluginBindingMapper bindingMapper;

    private MonitorController controller;

    @BeforeEach
    void setUp() {
        TopologyChainService topologyChainService = new TopologyChainService(pluginMapper, bindingMapper);
        controller = new MonitorController(routeService, conditionMapper, timeseriesService,
                routeSimulateService, trafficSummaryService, upstreamHealthProbe, topologyChainService);
        controller.setUpstreamPolicyGuard(new UpstreamPolicyGuard());
    }

    @Test
    @SuppressWarnings("unchecked")
    void testBypassEvaluatesRulesWithFullUrlCookiesHeadersAndClientIp() {
        List<Map<String, Object>> rules = List.of(
                Map.of(
                        "name", "禁用规则",
                        "enabled", false,
                        "conditions", List.of(Map.of("type", "URL", "operator", "PREFIX", "value", "/api/"))
                ),
                Map.of(
                        "name", "内网放行",
                        "enabled", true,
                        "target", "pay.example.com",
                        "logic", "AND",
                        "conditions", List.of(
                                Map.of("type", "URL", "operator", "PREFIX", "value", "/api/pay/"),
                                Map.of("type", "METHOD", "operator", "IN", "value", "POST"),
                                Map.of("type", "QUERY", "key", "mode", "operator", "EQ", "value", "fast"),
                                Map.of("type", "COOKIE", "key", "bypass_token", "operator", "EQ", "value", "ok"),
                                Map.of("type", "CLIENT_IP", "operator", "CIDR", "value", "10.0.0.0/8")
                        )
                )
        );

        MonitorController.TestBypassRequest req = new MonitorController.TestBypassRequest(
                rules,
                "https://pay.example.com/api/pay/callback?mode=fast",
                "POST",
                null,
                Map.of("X-Sign", "sig123"),
                Map.of(),
                Map.of("bypass_token", "ok"),
                "10.20.30.40"
        );

        ApiResponse<Map<String, Object>> resp = controller.testBypass(req);
        assertTrue(resp.isSuccess());
        Map<String, Object> data = resp.getData();
        assertEquals(true, data.get("matched"));
        assertEquals("内网放行", data.get("matched_rule"));

        List<Map<String, Object>> results = (List<Map<String, Object>>) data.get("results");
        assertEquals(2, results.size());
        assertEquals(0, results.get(0).get("index"));
        assertEquals(false, results.get(0).get("enabled"));
        assertEquals(false, results.get(0).get("matched"));
        assertEquals(1, results.get(1).get("index"));
        assertEquals("内网放行", results.get(1).get("name"));
        assertEquals(true, results.get(1).get("enabled"));
        assertEquals(true, results.get(1).get("matched"));
    }

    @Test
    void upstreamProbeSucceedsAgainstLocalHttpServerAndRouteIdLookup() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.start();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/health";

            // 1. Direct upstream_url
            ApiResponse<Map<String, Object>> direct = controller.upstreamProbe(
                    new MonitorController.UpstreamProbeRequest(url, null));
            assertTrue(direct.isSuccess());
            assertEquals(true, direct.getData().get("reachable"));
            assertEquals(200, direct.getData().get("status_code"));
            assertTrue(((Long) direct.getData().get("latency_ms")) >= 1L);
            assertNull(direct.getData().get("error"));
            assertEquals(url, direct.getData().get("upstream_url"));

            // 2. Lookup by route_id
            when(routeService.getById(88L)).thenReturn(Route.builder().id(88L).upstreamUrl(url).build());
            ApiResponse<Map<String, Object>> byRoute = controller.upstreamProbe(
                    new MonitorController.UpstreamProbeRequest(null, "88"));
            assertTrue(byRoute.isSuccess());
            assertEquals(true, byRoute.getData().get("reachable"));
            assertEquals(200, byRoute.getData().get("status_code"));
            assertEquals(url, byRoute.getData().get("upstream_url"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void upstreamProbeBlocksSsrfMetadataAddress() {
        ApiResponse<Map<String, Object>> resp = controller.upstreamProbe(
                new MonitorController.UpstreamProbeRequest("http://169.254.169.254/latest/meta-data/", null));
        assertTrue(resp.isSuccess());
        assertEquals(false, resp.getData().get("reachable"));
        assertNull(resp.getData().get("status_code"));
        assertNotNull(resp.getData().get("error"));
        assertTrue(String.valueOf(resp.getData().get("error")).contains("安全策略"));
    }

    @Test
    void upstreamProbeReturnsErrorWhenTargetMissing() {
        ApiResponse<Map<String, Object>> resp = controller.upstreamProbe(
                new MonitorController.UpstreamProbeRequest(null, null));
        assertTrue(resp.isSuccess());
        assertEquals(false, resp.getData().get("reachable"));
        assertNull(resp.getData().get("upstream_url"));
        assertNotNull(resp.getData().get("error"));
    }
}
