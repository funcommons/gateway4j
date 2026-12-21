package fun.commons.gateway4j.admin.service;

import fun.commons.gateway4j.common.mapper.PluginMapper;
import fun.commons.gateway4j.common.mapper.RouteConditionMapper;
import fun.commons.gateway4j.common.mapper.RouteMapper;
import fun.commons.gateway4j.common.mapper.RoutePluginBindingMapper;
import fun.commons.gateway4j.common.model.Plugin;
import fun.commons.gateway4j.common.model.Route;
import fun.commons.gateway4j.common.model.RouteCondition;
import fun.commons.gateway4j.common.model.RoutePluginBinding;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class TopologyDiagnosticsServiceTest {

    @Mock private RouteMapper routeMapper;
    @Mock private RouteConditionMapper conditionMapper;
    @Mock private RoutePluginBindingMapper bindingMapper;
    @Mock private PluginMapper pluginMapper;

    private TopologyDiagnosticsService service;

    @BeforeEach
    void setUp() {
        service = new TopologyDiagnosticsService(routeMapper, conditionMapper, bindingMapper, pluginMapper);
    }

    @Test
    void cleanTopologyReturnsZeroDiagnostics() {
        Route domain = Route.builder().id(1L).routeName("root").routeType("DISPATCH")
                .host("api.example.com").path("/api/**").status("PUBLISHED").sortOrder(1).environment("default").build();
        Route specific = Route.builder().id(2L).parentRouteId(1L).routeName("users").routeType("BACKEND")
                .path("/api/users/**").upstreamUrl("http://users:8080").status("PUBLISHED").sortOrder(1).environment("default").build();
        Route fallback = Route.builder().id(3L).parentRouteId(1L).routeName("fallback").routeType("BACKEND")
                .path("/api/**").upstreamUrl("http://fallback:8080").status("PUBLISHED").sortOrder(10).environment("default").build();

        RouteCondition cond = RouteCondition.builder().id(10L).routeId(1L).targetRouteId(2L)
                .conditionType("PATH").operator("PREFIX").conditionValue("/api/users").build();

        String goodDingtalkConfig = """
                {
                  "loginServer": "https://gw.example.com",
                  "corpId": "ding123456",
                  "appKey": "dingappkey",
                  "appSecret": "dingappsecret-real-value",
                  "jwtSecret": "prod-super-strong-jwt-secret-key-2026",
                  "stateSecret": "prod-super-strong-state-secret-key-2026",
                  "bypassRules": [
                    {
                      "name": "健康检查",
                      "enabled": true,
                      "logic": "AND",
                      "conditions": [{"type": "URL", "operator": "PREFIX", "value": "/health"}]
                    }
                  ]
                }
                """;
        Plugin dingtalk = Plugin.builder().id(-20L).pluginId("dingtalk").pluginName("钉钉认证插件")
                .status("ENABLED").config(goodDingtalkConfig).build();
        RoutePluginBinding binding = RoutePluginBinding.builder().id(100L).routeId(null).pluginId(-20L).bindingConfig("{}").build();

        when(routeMapper.selectList(null)).thenReturn(List.of(domain, specific, fallback));
        when(conditionMapper.selectList(null)).thenReturn(List.of(cond));
        when(bindingMapper.selectList(null)).thenReturn(List.of(binding));
        when(pluginMapper.selectList(null)).thenReturn(List.of(dingtalk));

        TopologyDiagnosticsService.DiagnosticsResult res = service.diagnose();

        assertEquals(0, res.total());
        assertTrue(res.global().isEmpty());
        assertTrue(res.byRoute().isEmpty());
    }

    @Test
    void detectsDraftOrOfflineTargetOnPublishedRouteOnly() {
        Route pubDispatch = Route.builder().id(1L).routeName("pub_gw").routeType("DISPATCH")
                .path("/api/**").status("PUBLISHED").environment("default").build();
        Route draftTarget = Route.builder().id(2L).routeName("draft_svc").routeType("BACKEND")
                .path("/api/draft/**").status("DRAFT").environment("default").build();
        Route offlineTarget = Route.builder().id(3L).routeName("offline_svc").routeType("BACKEND")
                .path("/api/off/**").status("OFFLINE").environment("default").build();
        Route draftDispatch = Route.builder().id(4L).routeName("draft_gw").routeType("DISPATCH")
                .path("/dev/**").status("DRAFT").environment("default").build();

        RouteCondition c1 = RouteCondition.builder().id(11L).routeId(1L).targetRouteId(2L).build();
        RouteCondition c2 = RouteCondition.builder().id(12L).routeId(1L).targetRouteId(3L).build();
        // DRAFT 源路由指向 DRAFT 目标不应告警
        RouteCondition c3 = RouteCondition.builder().id(13L).routeId(4L).targetRouteId(2L).build();

        when(routeMapper.selectList(null)).thenReturn(List.of(pubDispatch, draftTarget, offlineTarget, draftDispatch));
        when(conditionMapper.selectList(null)).thenReturn(List.of(c1, c2, c3));
        when(bindingMapper.selectList(null)).thenReturn(List.of());
        when(pluginMapper.selectList(null)).thenReturn(List.of());

        TopologyDiagnosticsService.DiagnosticsResult res = service.diagnose();

        assertEquals(2, res.total());
        assertEquals(2, res.byRoute().get("1").size());
        assertNull(res.byRoute().get("4"));
        assertTrue(res.byRoute().get("1").stream().allMatch(i ->
                TopologyDiagnosticsService.CODE_DRAFT_OR_OFFLINE_TARGET.equals(i.code())
                        && TopologyDiagnosticsService.SEVERITY_ERROR.equals(i.severity())));
    }

    @Test
    void detectsDingTalkIncompleteConfigForGlobalAndRouteBindings() {
        Route r1 = Route.builder().id(10L).routeName("app_route").routeType("BACKEND")
                .path("/app/**").status("PUBLISHED").environment("default").build();

        Plugin enabledDingtalk = Plugin.builder().id(-20L).pluginId("dingtalk").pluginName("钉钉认证插件")
                .status("ENABLED")
                .config("{\"corpId\":\"c1\",\"appKey\":\"k1\",\"appSecret\":\"s1\"}")
                .build();
        Plugin disabledDingtalk = Plugin.builder().id(-21L).pluginId("dingtalk").pluginName("停用钉钉")
                .status("DISABLED").config("{}").build();

        // 全局绑定缺 loginServer + 缺密钥 → ERROR
        RoutePluginBinding globalBinding = RoutePluginBinding.builder()
                .id(1L).routeId(null).pluginId(-20L).bindingConfig("{}").build();
        // 路由绑定补了 loginServer 但使用弱 jwtSecret → WARN
        RoutePluginBinding routeBinding = RoutePluginBinding.builder()
                .id(2L).routeId(10L).pluginId(-20L)
                .bindingConfig("{\"loginServer\":\"https://gw.example.com\",\"jwtSecret\":\"changeme\",\"stateSecret\":\"prod-strong-state-secret-1234567890\"}")
                .build();
        // 已停用插件不告警
        RoutePluginBinding disabledBinding = RoutePluginBinding.builder()
                .id(3L).routeId(null).pluginId(-21L).bindingConfig("{}").build();

        when(routeMapper.selectList(null)).thenReturn(List.of(r1));
        when(conditionMapper.selectList(null)).thenReturn(List.of());
        when(bindingMapper.selectList(null)).thenReturn(List.of(globalBinding, routeBinding, disabledBinding));
        when(pluginMapper.selectList(null)).thenReturn(List.of(enabledDingtalk, disabledDingtalk));

        TopologyDiagnosticsService.DiagnosticsResult res = service.diagnose();

        assertEquals(2, res.total());
        assertEquals(1, res.global().size());
        assertEquals(TopologyDiagnosticsService.CODE_DINGTALK_INCOMPLETE_CONFIG, res.global().get(0).code());
        assertEquals(TopologyDiagnosticsService.SEVERITY_ERROR, res.global().get(0).severity());
        assertTrue(res.global().get(0).detail().contains("loginServer"));

        assertEquals(1, res.byRoute().get("10").size());
        assertEquals(TopologyDiagnosticsService.CODE_DINGTALK_INCOMPLETE_CONFIG, res.byRoute().get("10").get(0).code());
        assertEquals(TopologyDiagnosticsService.SEVERITY_WARN, res.byRoute().get("10").get(0).severity());
        assertTrue(res.byRoute().get("10").get(0).detail().contains("jwtSecret"));
    }

    @Test
    void detectsOverlyBroadBypassRulesAcrossPrefixAntAndRegex() {
        Route r1 = Route.builder().id(10L).routeName("r1").routeType("BACKEND")
                .path("/api/**").status("PUBLISHED").environment("default").build();

        String badBypassConfig = """
                {
                  "bypassRules": [
                    {
                      "name": "误配前缀根路径",
                      "enabled": true,
                      "logic": "AND",
                      "conditions": [{"type": "URL", "operator": "PREFIX", "value": "/"}]
                    },
                    {
                      "name": "误配ANT全通配",
                      "enabled": true,
                      "logic": "AND",
                      "conditions": [{"type": "URL", "operator": "ANT", "value": "/**"}]
                    },
                    {
                      "name": "误配REGEX全匹配",
                      "enabled": true,
                      "logic": "AND",
                      "conditions": [{"type": "URL", "operator": "REGEX", "value": ".*"}]
                    },
                    {
                      "name": "带方法限定的不误报",
                      "enabled": true,
                      "logic": "AND",
                      "conditions": [
                        {"type": "URL", "operator": "PREFIX", "value": "/"},
                        {"type": "METHOD", "operator": "IN", "value": "OPTIONS"}
                      ]
                    },
                    {
                      "name": "已停用规则不误报",
                      "enabled": false,
                      "logic": "AND",
                      "conditions": [{"type": "URL", "operator": "PREFIX", "value": "/"}]
                    }
                  ]
                }
                """;
        Plugin security = Plugin.builder().id(-1L).pluginId("security").pluginName("安全插件")
                .status("ENABLED").config("{}").build();
        RoutePluginBinding binding = RoutePluginBinding.builder()
                .id(5L).routeId(10L).pluginId(-1L).bindingConfig(badBypassConfig).build();

        when(routeMapper.selectList(null)).thenReturn(List.of(r1));
        when(conditionMapper.selectList(null)).thenReturn(List.of());
        when(bindingMapper.selectList(null)).thenReturn(List.of(binding));
        when(pluginMapper.selectList(null)).thenReturn(List.of(security));

        TopologyDiagnosticsService.DiagnosticsResult res = service.diagnose();

        assertEquals(3, res.total());
        assertEquals(3, res.byRoute().get("10").size());
        assertTrue(res.byRoute().get("10").stream().allMatch(i ->
                TopologyDiagnosticsService.CODE_OVERLY_BROAD_BYPASS.equals(i.code())
                        && TopologyDiagnosticsService.SEVERITY_ERROR.equals(i.severity())
                        && "-1".equals(i.pluginId())));
    }

    @Test
    void detectsPathShadowingAmongPublishedSiblings() {
        Route broader = Route.builder().id(10L).parentRouteId(1L).routeName("api_all").routeType("BACKEND")
                .host("api.example.com").path("/api/**").status("PUBLISHED").sortOrder(1).environment("default").build();
        Route narrower = Route.builder().id(11L).parentRouteId(1L).routeName("api_users").routeType("BACKEND")
                .host("api.example.com").path("/api/users/**").status("PUBLISHED").sortOrder(10).environment("default").build();
        // 不同域名不遮蔽
        Route otherHost = Route.builder().id(12L).parentRouteId(1L).routeName("other_users").routeType("BACKEND")
                .host("other.example.com").path("/api/users/**").status("PUBLISHED").sortOrder(10).environment("default").build();
        // DRAFT 不参与遮蔽
        Route draftNarrow = Route.builder().id(13L).parentRouteId(1L).routeName("draft_users").routeType("BACKEND")
                .host("api.example.com").path("/api/orders/**").status("DRAFT").sortOrder(10).environment("default").build();

        when(routeMapper.selectList(null)).thenReturn(List.of(broader, narrower, otherHost, draftNarrow));
        when(conditionMapper.selectList(null)).thenReturn(List.of());
        when(bindingMapper.selectList(null)).thenReturn(List.of());
        when(pluginMapper.selectList(null)).thenReturn(List.of());

        TopologyDiagnosticsService.DiagnosticsResult res = service.diagnose();

        assertEquals(1, res.total());
        assertEquals(1, res.byRoute().get("11").size());
        assertNull(res.byRoute().get("12"));
        assertNull(res.byRoute().get("13"));
        TopologyDiagnosticsService.DiagnosticItem item = res.byRoute().get("11").get(0);
        assertEquals(TopologyDiagnosticsService.CODE_PATH_SHADOWING, item.code());
        assertEquals(TopologyDiagnosticsService.SEVERITY_WARN, item.severity());
        assertEquals("11", item.routeId());
    }
}
