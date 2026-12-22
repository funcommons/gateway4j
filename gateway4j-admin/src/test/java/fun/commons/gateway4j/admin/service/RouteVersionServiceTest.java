package fun.commons.gateway4j.admin.service;

import fun.commons.gateway4j.admin.mapper.RouteVersionMapper;
import fun.commons.gateway4j.admin.model.RouteVersion;
import fun.commons.gateway4j.common.constant.ErrorCode;
import fun.commons.gateway4j.common.exception.BusinessException;
import fun.commons.gateway4j.common.mapper.PluginMapper;
import fun.commons.gateway4j.common.mapper.RouteConditionMapper;
import fun.commons.gateway4j.common.mapper.RouteMapper;
import fun.commons.gateway4j.common.mapper.RoutePluginBindingMapper;
import fun.commons.gateway4j.common.model.Plugin;
import fun.commons.gateway4j.common.model.Route;
import fun.commons.gateway4j.common.model.RouteCondition;
import fun.commons.gateway4j.common.model.RoutePluginBinding;
import fun.commons.gateway4j.common.util.JsonUtils;
import fun.commons.gateway4j.engine.config.event.ConfigChangeEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class RouteVersionServiceTest {

    @Mock private RouteVersionMapper routeVersionMapper;
    @Mock private RouteMapper routeMapper;
    @Mock private RouteConditionMapper conditionMapper;
    @Mock private RoutePluginBindingMapper bindingMapper;
    @Mock private PluginMapper pluginMapper;
    @Mock private RouteScgService routeScgService;
    @Mock private ApplicationEventPublisher eventPublisher;

    private RouteVersionService service;

    @BeforeEach
    void setUp() {
        service = new RouteVersionService(
                routeVersionMapper, routeMapper, conditionMapper,
                bindingMapper, pluginMapper, routeScgService, eventPublisher);
    }

    @Test
    void publishDiffFirstPublishMarksIsFirstPublishTrueAndListsAddedFields() {
        Route route = Route.builder()
                .id(100L)
                .routeName("user_api")
                .routeType("BACKEND")
                .host("api.example.com")
                .path("/api/users/**")
                .upstreamUrl("http://user-svc:8080")
                .status("DRAFT")
                .sortOrder(5)
                .configVersion(0L)
                .environment("default")
                .metadata("{}")
                .build();

        Plugin dingtalk = Plugin.builder()
                .id(-20L)
                .pluginId("dingtalk")
                .pluginName("钉钉认证插件")
                .status("ENABLED")
                .config("{}")
                .build();

        String bindingCfg = """
                {
                  "bypassRules": [
                    {
                      "name": "放行健康检查",
                      "enabled": true,
                      "logic": "AND",
                      "conditions": [{"type": "URL", "operator": "PREFIX", "value": "/api/users/health"}]
                    }
                  ]
                }
                """;
        RoutePluginBinding binding = RoutePluginBinding.builder()
                .id(1L).routeId(100L).pluginId(-20L).sortOrder(0).bindingConfig(bindingCfg).build();

        when(routeMapper.selectById(100L)).thenReturn(route);
        when(routeScgService.loadDefinitionsByRoute(List.of(100L)))
                .thenReturn(Map.of(100L, new RouteScgService.ScgDefinitions(
                        List.of("Method=GET,POST"),
                        List.of("StripPrefix=1"))));
        when(conditionMapper.selectList(any())).thenReturn(List.of());
        when(bindingMapper.selectList(any())).thenReturn(List.of(binding));
        when(pluginMapper.selectBatchIds(List.of(-20L))).thenReturn(List.of(dingtalk));
        when(routeVersionMapper.selectList(any())).thenReturn(List.of());

        RouteVersionService.PublishDiffResult result = service.publishDiff(100L);

        assertTrue(result.isFirstPublish());
        assertEquals(0, result.currentVersion());
        Map<String, RouteVersionService.DiffItem> byField = result.changes().stream()
                .collect(java.util.stream.Collectors.toMap(RouteVersionService.DiffItem::field, x -> x));

        assertEquals("域名", byField.get("host").label());
        assertEquals("ADDED", byField.get("host").type());
        assertEquals("api.example.com", byField.get("host").after());

        assertEquals("路径", byField.get("path").label());
        assertEquals("上游地址", byField.get("upstream_url").label());
        assertEquals("准入条件", byField.get("predicates").label());
        assertEquals("过滤器", byField.get("filters").label());
        assertEquals("插件: 钉钉认证插件", byField.get("plugin:-20").label());
        assertEquals("ADDED", byField.get("plugin:-20").type());
        assertEquals("放行规则: 钉钉认证插件", byField.get("plugin_bypass:-20").label());
        assertEquals("ADDED", byField.get("plugin_bypass:-20").type());
        assertTrue(byField.get("plugin_bypass:-20").after().contains("放行健康检查"));
    }

    @Test
    void publishDiffAgainstPreviousPublishedSnapshotDetectsChanges() {
        Route current = Route.builder()
                .id(100L)
                .routeName("user_api")
                .routeType("BACKEND")
                .host("api.example.com")
                .path("/api/v2/users/**")
                .upstreamUrl("http://user-v2:8080")
                .status("OFFLINE")
                .sortOrder(5)
                .configVersion(3L)
                .environment("default")
                .metadata("{}")
                .build();

        String oldBypass = """
                {"bypassRules":[{"name":"健康检查","enabled":true,"logic":"AND","conditions":[{"type":"URL","operator":"PREFIX","value":"/health"}]}]}
                """;
        String newBypass = """
                {"bypassRules":[{"name":"健康检查","enabled":true,"logic":"AND","conditions":[{"type":"URL","operator":"PREFIX","value":"/health"}]},{"name":"公开文档","enabled":true,"logic":"AND","conditions":[{"type":"URL","operator":"PREFIX","value":"/docs"}]}]}
                """;

        RouteVersionService.RouteSnapshot prevSnapshot = new RouteVersionService.RouteSnapshot(
                "user_api", "BACKEND", "api.example.com", "/api/users/**", "http://user-v1:8080",
                null, 5, null, "", "default", "{}",
                List.of("Method=GET"),
                List.of(),
                List.of(),
                List.of(
                        new RouteVersionService.BindingSnapshot(-20L, "dingtalk", "钉钉认证插件", 0, oldBypass, oldBypass),
                        new RouteVersionService.BindingSnapshot(-21L, "watermark", "安全水印插件", 1, "{}", "{}")
                )
        );
        RouteVersion prevVersion = RouteVersion.builder()
                .id(9L).routeId(100L).configVersion(2L).changeType("PUBLISH")
                .snapshotData(JsonUtils.toJson(prevSnapshot))
                .publishedAt(OffsetDateTime.now().minusHours(1))
                .build();

        Plugin dingtalk = Plugin.builder().id(-20L).pluginId("dingtalk").pluginName("钉钉认证插件").config("{}").build();
        RoutePluginBinding newBinding = RoutePluginBinding.builder()
                .id(1L).routeId(100L).pluginId(-20L).sortOrder(0).bindingConfig(newBypass).build();

        when(routeMapper.selectById(100L)).thenReturn(current);
        when(routeScgService.loadDefinitionsByRoute(List.of(100L)))
                .thenReturn(Map.of(100L, new RouteScgService.ScgDefinitions(
                        List.of("Method=GET"),
                        List.of("StripPrefix=1"))));
        when(conditionMapper.selectList(any())).thenReturn(List.of());
        when(bindingMapper.selectList(any())).thenReturn(List.of(newBinding));
        when(pluginMapper.selectBatchIds(List.of(-20L))).thenReturn(List.of(dingtalk));
        when(routeVersionMapper.selectList(any())).thenReturn(List.of(prevVersion));

        RouteVersionService.PublishDiffResult result = service.publishDiff(100L);

        assertFalse(result.isFirstPublish());
        assertEquals(3, result.currentVersion());
        Map<String, RouteVersionService.DiffItem> byField = result.changes().stream()
                .collect(java.util.stream.Collectors.toMap(RouteVersionService.DiffItem::field, x -> x));

        // 未变更字段不应出现
        assertFalse(byField.containsKey("route_name"));
        assertFalse(byField.containsKey("host"));
        assertFalse(byField.containsKey("predicates"));

        // 变更字段精确匹配
        assertEquals("CHANGED", byField.get("path").type());
        assertEquals("/api/users/**", byField.get("path").before());
        assertEquals("/api/v2/users/**", byField.get("path").after());

        assertEquals("CHANGED", byField.get("upstream_url").type());
        assertEquals("http://user-v1:8080", byField.get("upstream_url").before());
        assertEquals("http://user-v2:8080", byField.get("upstream_url").after());

        assertEquals("ADDED", byField.get("filters").type());
        assertEquals("StripPrefix=1", byField.get("filters").after());

        assertEquals("CHANGED", byField.get("plugin_bypass:-20").type());
        assertEquals("放行规则: 钉钉认证插件", byField.get("plugin_bypass:-20").label());

        assertEquals("REMOVED", byField.get("plugin:-21").type());
        assertEquals("插件: 安全水印插件", byField.get("plugin:-21").label());
    }

    @Test
    void publishDiffThrowsWhenRouteNotFound() {
        when(routeMapper.selectById(999L)).thenReturn(null);
        BusinessException ex = assertThrows(BusinessException.class, () -> service.publishDiff(999L));
        assertEquals(ErrorCode.ROUTE_NOT_FOUND, ex.getErrorCode());
    }

    @Test
    void listVersionsReturnsFormattedItems() {
        Route route = Route.builder().id(100L).routeName("r1").build();
        RouteVersion v2 = RouteVersion.builder()
                .id(20L).routeId(100L).configVersion(2L).changeType("PUBLISH")
                .snapshotData("{\"routeName\":\"r1\"}").changeDescription("发布 v2").actor("admin")
                .publishedAt(OffsetDateTime.now()).build();
        when(routeMapper.selectById(100L)).thenReturn(route);
        when(routeVersionMapper.selectList(any())).thenReturn(List.of(v2));

        List<Map<String, Object>> versions = service.listVersions(100L, 10);
        assertEquals(1, versions.size());
        assertEquals("20", versions.get(0).get("id"));
        assertEquals("100", versions.get(0).get("route_id"));
        assertEquals("2", versions.get(0).get("config_version"));
        assertEquals("PUBLISH", versions.get(0).get("change_type"));
        assertEquals("admin", versions.get(0).get("actor"));
    }

    @Test
    void rollbackToVersionRestoresRouteAndPublishesEvent() {
        Route current = Route.builder()
                .id(100L).routeName("user_api").routeType("BACKEND")
                .path("/api/v2/**").upstreamUrl("http://v2:8080")
                .status("PUBLISHED").configVersion(4L).environment("default").metadata("{}")
                .build();

        RouteVersionService.RouteSnapshot targetSnapshot = new RouteVersionService.RouteSnapshot(
                "user_api", "BACKEND", "api.example.com", "/api/v1/**", "http://v1:8080",
                null, 2, "稳定版", "prod", "default", "{}",
                List.of("Method=GET"),
                List.of("StripPrefix=1"),
                List.of(new RouteVersionService.ConditionSnapshot("PATH", "PREFIX", null, "/api/v1", 200L, 0)),
                List.of(new RouteVersionService.BindingSnapshot(-20L, "dingtalk", "钉钉认证插件", 0, "{}", "{}"))
        );
        RouteVersion targetRow = RouteVersion.builder()
                .id(5L).routeId(100L).configVersion(2L).changeType("PUBLISH")
                .snapshotData(JsonUtils.toJson(targetSnapshot))
                .build();

        when(routeMapper.selectById(100L)).thenReturn(current);
        when(routeVersionMapper.selectList(any())).thenReturn(List.of(targetRow));
        when(routeScgService.loadDefinitionsByRoute(List.of(100L)))
                .thenReturn(Map.of(100L, new RouteScgService.ScgDefinitions(List.of("Method=GET"), List.of("StripPrefix=1"))));
        when(conditionMapper.selectList(any())).thenReturn(List.of());
        when(bindingMapper.selectList(any())).thenReturn(List.of());

        Route rolled = service.rollbackToVersion(100L, 2L, "ops");

        assertEquals("/api/v1/**", rolled.getPath());
        assertEquals("http://v1:8080", rolled.getUpstreamUrl());
        assertEquals("PUBLISHED", rolled.getStatus());
        assertEquals(5L, rolled.getConfigVersion());
        verify(routeMapper).updateById(current);
        verify(routeScgService).replacePredicates(100L, List.of("Method=GET"));
        verify(routeScgService).replaceFilters(100L, List.of("StripPrefix=1"));
        verify(conditionMapper).delete(any());
        verify(conditionMapper).insert(any(RouteCondition.class));
        verify(bindingMapper).delete(any());
        verify(bindingMapper).insert(any(RoutePluginBinding.class));

        ArgumentCaptor<RouteVersion> verCaptor = ArgumentCaptor.forClass(RouteVersion.class);
        verify(routeVersionMapper).insert(verCaptor.capture());
        assertEquals("ROLLBACK", verCaptor.getValue().getChangeType());
        assertEquals(5L, verCaptor.getValue().getConfigVersion());
        assertEquals("ops", verCaptor.getValue().getActor());

        verify(eventPublisher).publishEvent(any(ConfigChangeEvent.class));
    }

    @Test
    void rollbackThrowsWhenVersionNotFound() {
        when(routeMapper.selectById(100L)).thenReturn(Route.builder().id(100L).build());
        when(routeVersionMapper.selectList(any())).thenReturn(List.of());

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.rollbackToVersion(100L, 99L, "admin"));
        assertEquals(ErrorCode.ROUTE_VERSION_NOT_FOUND, ex.getErrorCode());
    }

    @Test
    void deleteByRouteIdRemovesVersionRows() {
        service.deleteByRouteId(100L);
        verify(routeVersionMapper).delete(any());
        service.deleteByRouteId(null);
        verifyNoMoreInteractions(routeVersionMapper);
    }
}
