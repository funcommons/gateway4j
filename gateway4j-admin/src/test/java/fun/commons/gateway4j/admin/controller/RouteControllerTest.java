package fun.commons.gateway4j.admin.controller;

import fun.commons.framework4j.api.ApiCode;
import fun.commons.framework4j.web.ApiException;
import fun.commons.gateway4j.admin.service.ConfigSyncStatusService;
import fun.commons.gateway4j.admin.service.ImportSnapshotService;
import fun.commons.gateway4j.admin.service.RouteBatchService;
import fun.commons.gateway4j.admin.service.RouteBindingService;
import fun.commons.gateway4j.admin.service.RouteCanvasApplyService;
import fun.commons.gateway4j.admin.service.RouteEnvironmentDiffService;
import fun.commons.gateway4j.admin.service.RouteCanvasService;
import fun.commons.gateway4j.admin.service.RoutePackage;
import fun.commons.gateway4j.admin.service.RouteService;
import fun.commons.gateway4j.admin.service.RouteTransferService;
import fun.commons.gateway4j.admin.service.RouteVersionService;
import fun.commons.gateway4j.admin.service.ScgDiagnoseService;
import fun.commons.gateway4j.admin.service.ShadowCheckService;
import fun.commons.gateway4j.common.constant.ErrorCode;
import fun.commons.gateway4j.common.exception.BusinessException;
import fun.commons.gateway4j.common.exception.CyclicReferenceException;
import fun.commons.gateway4j.common.model.Route;
import fun.commons.gateway4j.common.model.RouteCanvas;
import fun.commons.gateway4j.common.model.RouteCondition;
import fun.commons.gateway4j.common.model.RoutePluginBinding;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class RouteControllerTest {

    @Mock private RouteService routeService;
    @Mock private RouteCanvasService routeCanvasService;
    @Mock private RouteCanvasApplyService routeCanvasApplyService;
    @Mock private RouteBindingService routeBindingService;
    @Mock private RouteTransferService routeTransferService;
    @Mock private ImportSnapshotService importSnapshotService;
    @Mock private RouteEnvironmentDiffService routeEnvironmentDiffService;
    @Mock private RouteVersionService routeVersionService;
    @Mock private ConfigSyncStatusService configSyncStatusService;
    @Mock private RouteBatchService routeBatchService;
    @Mock private ScgDiagnoseService scgDiagnoseService;
    @Mock private ShadowCheckService shadowCheckService;
    @InjectMocks private RouteController controller;

    @Test
    void listRoutes() {
        when(routeService.listRouteTree(null, null, null, null, null)).thenReturn(List.of());
        List<Map<String, Object>> result = controller.listRoutes(null, null, null, null, null);
        assertNotNull(result);
        verify(routeService).listRouteTree(null, null, null, null, null);
    }

    // ==================== S13-B3：SCG 诊断能力 ====================

    /** 列表树节点补 shadow_warnings（attach 委托 ShadowCheckService，逻辑单源）。 */
    @Test
    void listRoutesAttachesShadowWarnings() {
        List<Map<String, Object>> tree = new java.util.ArrayList<>(List.of(new java.util.LinkedHashMap<>()));
        when(routeService.listRouteTree(null, null, null, null, null)).thenReturn(tree);

        controller.listRoutes(null, null, null, null, null);
        verify(shadowCheckService).attachToTree(tree);
    }

    /** 详情回填 shadow_warnings：仅已发布 BACKEND 路由非空，其余由服务给空数组。 */
    @Test
    void getRouteFillsScgDefinitionsAndShadowWarnings() {
        Route route = Route.builder().id(1L).routeName("test").routeType("BACKEND").status("PUBLISHED").build();
        when(routeService.getById(1L)).thenReturn(route);
        List<Map<String, Object>> warnings = List.of(Map.of(
                "route_id", "2", "route_name", "旧路由", "path", "/api/**",
                "route_type", "DISPATCH", "level", "certain", "message", "会先接走"));
        when(shadowCheckService.warningsForRoute(route)).thenReturn(warnings);

        Route result = controller.getRoute(1L);

        assertEquals(warnings, result.getShadowWarnings());
        verify(routeService).fillScgDefinitions(route);
        verify(shadowCheckService).warningsForRoute(route);
    }

    /** scg-capabilities：委托 ScgDiagnoseService 并回 ApiResponse 信封。 */
    @Test
    void scgCapabilitiesDelegatesAndEnvelops() {
        Map<String, Object> capabilities = Map.of(
                "degraded", false,
                "predicates", List.of(Map.of("name", "Host", "supported", true)),
                "filters", List.of(Map.of("name", "CircuitBreaker", "supported", false)));
        when(scgDiagnoseService.capabilities()).thenReturn(capabilities);

        var response = controller.scgCapabilities();
        assertTrue(response.isSuccess());
        assertEquals(capabilities, response.getData());
        verify(scgDiagnoseService).capabilities();
    }

    /** scg-validate：委托 ScgDiagnoseService（入参逐字段映射）。 */
    @Test
    void scgValidateDelegatesAndEnvelops() {
        Map<String, Object> data = Map.of("degraded", false, "results", List.of());
        when(scgDiagnoseService.validate(any(ScgDiagnoseService.ValidateRequest.class))).thenReturn(data);

        RouteController.ScgValidateRequest request =
                new RouteController.ScgValidateRequest(List.of("Method=GET"), List.of("Retry=x"));
        var response = controller.scgValidate(request);
        assertTrue(response.isSuccess());
        assertEquals(data, response.getData());
        org.mockito.ArgumentCaptor<ScgDiagnoseService.ValidateRequest> captor =
                org.mockito.ArgumentCaptor.forClass(ScgDiagnoseService.ValidateRequest.class);
        verify(scgDiagnoseService).validate(captor.capture());
        assertEquals(List.of("Method=GET"), captor.getValue().predicates());
        assertEquals(List.of("Retry=x"), captor.getValue().filters());
    }

    /** scg-shadow-check：委托 ShadowCheckService，出参包 {warnings:[...]} 信封。 */
    @Test
    void scgShadowCheckDelegatesAndWrapsWarnings() {
        List<Map<String, Object>> warnings = List.of(Map.of(
                "route_id", "3", "route_name", "网关入口", "path", "/api/**",
                "route_type", "DISPATCH", "level", "certain", "message", "会先接走"));
        when(shadowCheckService.check(1L, "/api/user/**", "BACKEND", 2, "prod", 3L))
                .thenReturn(warnings);

        RouteController.ScgShadowCheckRequest request =
                new RouteController.ScgShadowCheckRequest(1L, "/api/user/**", "BACKEND", 2, "prod", 3L);
        var response = controller.scgShadowCheck(request);
        assertTrue(response.isSuccess());
        assertEquals(warnings, response.getData().get("warnings"));
        verify(shadowCheckService).check(1L, "/api/user/**", "BACKEND", 2, "prod", 3L);
    }

    @Test
    void listRoutesWithFilters() {
        when(routeService.listRouteTree("BACKEND", "DRAFT", "api", "prod", null)).thenReturn(List.of());
        List<Map<String, Object>> result = controller.listRoutes("BACKEND", "DRAFT", "api", "prod", null);
        verify(routeService).listRouteTree("BACKEND", "DRAFT", "api", "prod", null);
    }

    @Test
    void createRoute() {
        Route route = Route.builder().id(1L).routeName("test").routeType("BACKEND").build();
        when(routeService.createRouteWithBindings(any(Route.class), any(), any())).thenReturn(route);

        RouteController.RouteCreateRequest request = new RouteController.RouteCreateRequest(
                "test", "BACKEND", "/api/users", "http://users:8080",
                null, 0, null, "prod", null, null, null, null);
        Route result = controller.createRoute(request);
        assertNotNull(result);
        verify(routeService).createRouteWithBindings(any(Route.class), isNull(), isNull());
    }

    /** S12-7b：批量建路由端点（SCG RouteDefinition 1:1 形态）—— 委托服务并回信封（data.created[]）。 */
    @Test
    void createRoutesBatch() {
        RouteController.BatchCreateResult created = new RouteController.BatchCreateResult(
                List.of(new RouteController.BatchCreatedRoute(
                        1L, "api_gateway_1", "http://user-service:8080", "/api/**", 1, 1)));
        when(routeBatchService.createBatch(any())).thenReturn(created);

        RouteController.BatchCreateRequest request = new RouteController.BatchCreateRequest(
                List.of(new RouteController.BatchRouteRequest(
                        "api_gateway_1", "http://user-service:8080",
                        List.of("Path=/api/**", "Host=api.example.com"),
                        List.of("AddRequestHeader=X-Foo, bar"),
                        10, null, "default", "", "")));

        var response = controller.createRoutesBatch(request);
        assertNotNull(response);
        assertTrue(response.isSuccess());
        assertEquals(1, response.getData().created().size());
        assertEquals("api_gateway_1", response.getData().created().get(0).routeName());
        assertEquals("/api/**", response.getData().created().get(0).path());
        verify(routeBatchService).createBatch(request);
    }

    /** S12-7b：batch 端点已替代 /ingress —— K8s Ingress 形态端点与方法不复存在。 */
    @Test
    void ingressEndpointRemoved() throws Exception {
        List<String> declaredMethods = Arrays.stream(RouteController.class.getDeclaredMethods())
                .map(java.lang.reflect.Method::getName)
                .toList();
        assertFalse(declaredMethods.contains("createIngressRoutes"),
                "POST /v1/routes/ingress 已随 S12-7b 删除，方法不得残留");
        List<String> nestedNames = Arrays.stream(RouteController.class.getDeclaredClasses())
                .map(Class::getSimpleName)
                .filter(n -> n.contains("Ingress"))
                .toList();
        assertTrue(nestedNames.isEmpty(), "Ingress 嵌套 record 已随 S12-7b 删除，仍存在：" + nestedNames);
        List<String> serviceNames = Arrays.stream(RouteController.class.getDeclaredFields())
                .map(java.lang.reflect.Field::getName)
                .toList();
        assertFalse(serviceNames.contains("routeIngressService"),
                "RouteIngressService 依赖已随 S12-7b 移除");
    }

    /**
     * S12-7b：uri 字段的 Bean Validation 契约 —— 必须是
     * {@code ^https?://\S+$}，且错误文案点明「http:// 或 https:// 开头的完整上游地址」
     * 与格式示例（{@code http://user-service:8080}）。
     */
    @Test
    void batchUriValidationContract() throws Exception {
        // record 组件上的约束注解按 JLS 传播到访问器方法（@Target 含 METHOD）
        var uriAccessor = RouteController.BatchRouteRequest.class.getDeclaredMethod("uri");

        Pattern pattern = uriAccessor.getAnnotation(Pattern.class);
        assertNotNull(pattern, "BatchRouteRequest 必须有 uri 字段并标注 @Pattern");
        assertEquals("^https?://\\S+$", pattern.regexp());
        assertTrue(pattern.message().contains("http://"), pattern.message());
        assertTrue(pattern.message().contains("https://"), pattern.message());
        assertTrue(pattern.message().contains("http://user-service:8080"), pattern.message());

        NotBlank notBlank = uriAccessor.getAnnotation(NotBlank.class);
        assertNotNull(notBlank, "BatchRouteRequest.uri 必须 @NotBlank");
    }

    /** S12-7b：单一真相源 —— batch 请求不接受 upstream_url 字段（上游地址只由 uri 表达）。 */
    @Test
    void batchRequestRejectsUpstreamUrlAsTruthSource() {
        List<String> components = Arrays.stream(RouteController.BatchRouteRequest.class.getRecordComponents())
                .map(java.lang.reflect.RecordComponent::getName)
                .toList();
        assertFalse(components.contains("upstream_url"),
                "batch 请求不得携带 upstream_url（单一真相源 = uri）");
        assertFalse(components.contains("backend"), "batch 请求不得携带 backend 嵌套字段");
        assertFalse(components.contains("rules"), "batch 请求不得保留 K8s rules[] 形态");
        assertFalse(components.contains("pathType"), "batch 请求不得保留 pathType 字段");
    }

    @Test
    void updateRoute() {
        Route existing = Route.builder().id(1L).routeName("old").build();
        when(routeService.getById(1L)).thenReturn(existing);

        RouteController.RouteUpdateRequest request = new RouteController.RouteUpdateRequest(
                "new-name", null, null, null, null, null, "prod", null, null, null, null, null);
        Route result = controller.updateRoute(1L, request);
        verify(routeService).updateRouteWithBindings(any(Route.class), isNull(), isNull());
    }

    /** P2-2 多环境：PATCH 不带 environment → 传给服务的实体 environment 必须为 null（不踩既有环境）。 */
    @Test
    void updateRouteWithoutEnvironmentPassesNullToService() {
        Route existing = Route.builder().id(1L).routeName("old").environment("staging").build();
        when(routeService.getById(1L)).thenReturn(existing);

        RouteController.RouteUpdateRequest request = new RouteController.RouteUpdateRequest(
                "new-name", null, null, null, null, null, null, null, null, null, null, null);
        controller.updateRoute(1L, request);

        org.mockito.ArgumentCaptor<Route> captor = org.mockito.ArgumentCaptor.forClass(Route.class);
        verify(routeService).updateRouteWithBindings(captor.capture(), isNull(), isNull());
        assertNull(captor.getValue().getEnvironment(), "不带 environment 的更新不得注入默认值");
    }

    /** P2-2 多环境：PATCH 携带 environment → 透传给服务（环境迁移）。 */
    @Test
    void updateRouteWithEnvironmentPassesThrough() {
        Route existing = Route.builder().id(1L).routeName("old").environment("default").build();
        when(routeService.getById(1L)).thenReturn(existing);

        RouteController.RouteUpdateRequest request = new RouteController.RouteUpdateRequest(
                "new-name", null, null, null, null, null, null, "staging", null, null, null, null);
        controller.updateRoute(1L, request);

        org.mockito.ArgumentCaptor<Route> captor = org.mockito.ArgumentCaptor.forClass(Route.class);
        verify(routeService).updateRouteWithBindings(captor.capture(), isNull(), isNull());
        assertEquals("staging", captor.getValue().getEnvironment());
    }

    // ==================== P1-5 乐观锁（expected_version） ====================

    /** 缺省放行：expected_version 不携带 → 不校验版本，兼容旧调用。 */
    @Test
    void updateRouteWithoutExpectedVersionSkipsVersionCheck() {
        // getById 若被调用也返回 null → 版本检查跳过，仍继续走更新
        RouteController.RouteUpdateRequest request = new RouteController.RouteUpdateRequest(
                null, "/api/new", null, null, null, null, null, null, null, null, null, null);
        Route result = controller.updateRoute(1L, request);
        verify(routeService).updateRouteWithBindings(any(Route.class), isNull(), isNull());
    }

    /** 匹配放行：expected_version = 当前 config_version → 正常更新。 */
    @Test
    void updateRouteWithMatchingVersionPasses() {
        Route existing = Route.builder().id(1L).routeName("old").configVersion(3L).build();
        when(routeService.getById(1L)).thenReturn(existing);

        RouteController.RouteUpdateRequest request = new RouteController.RouteUpdateRequest(
                "new-name", null, null, null, null, null, null, null, null, null, null, 3L);
        Route result = controller.updateRoute(1L, request);
        verify(routeService).updateRouteWithBindings(any(Route.class), isNull(), isNull());
    }

    /** 不匹配拒绝：expected_version ≠ 当前 config_version → 10402 版本冲突。 */
    @Test
    void updateRouteWithStaleVersionThrows10402() {
        Route existing = Route.builder().id(1L).routeName("old").configVersion(5L).build();
        when(routeService.getById(1L)).thenReturn(existing);

        RouteController.RouteUpdateRequest request = new RouteController.RouteUpdateRequest(
                "new-name", null, null, null, null, null, null, null, null, null, null, 3L);
        BusinessException e = assertThrows(BusinessException.class, () -> controller.updateRoute(1L, request));
        assertEquals(10402, e.getCode());
        assertEquals("路由已被他人修改，请刷新后重试", e.getMessage());
        verify(routeService, never()).updateRouteWithBindings(any(), any(), any());
    }

    /**
     * 缺省 + 无该路由：expected_version 携带但路由不存在 → 版本检查放行（跳过），
     * 由 service 层抛 ROUTE_NOT_FOUND（此处 mock 下不抛，仅验证不 10402、不中断）。
     */
    @Test
    void updateRouteVersionCheckSkippedWhenRouteMissing() {
        when(routeService.getById(1L)).thenReturn(null);
        RouteController.RouteUpdateRequest request = new RouteController.RouteUpdateRequest(
                null, null, null, null, null, null, null, null, null, null, null, 3L);
        assertDoesNotThrow(() -> controller.updateRoute(1L, request));
        verify(routeService).updateRouteWithBindings(any(Route.class), isNull(), isNull());
    }

    @Test
    void deleteRoute() {
        controller.deleteRoute(1L);
        verify(routeService).deleteRoute(1L);
    }

    @Test
    void publishRoute() {
        Route route = Route.builder().id(1L).status("PUBLISHED").build();
        when(routeService.getById(1L)).thenReturn(route);

        Route result = controller.publishRoute(1L, null);
        // S5a 契约：change_description + actor（测试环境无 token 归 system）持久化
        verify(routeService).publishRoute(1L, null, "system");
    }

    /** P2-4 流程档轻量：publish 可选 body change_description 兼容（无 body 亦可）。 */
    @Test
    void publishRouteWithChangeDescription() {
        Route route = Route.builder().id(1L).status("PUBLISHED").build();
        when(routeService.getById(1L)).thenReturn(route);

        Route result = controller.publishRoute(1L,
                new RouteController.PublishRequest("修复 /api/users 前缀遗漏"));
        verify(routeService).publishRoute(1L, "修复 /api/users 前缀遗漏", "system");
        assertNotNull(result);
    }

    // ==================== P2-5 环境间 diff ====================

    @Test
    void environmentDiffDelegatesToService() {
        Map<String, Object> report = Map.of(
                "from", "default", "to", "staging",
                "only_in_from", List.of(), "only_in_to", List.of(), "changed", List.of());
        when(routeEnvironmentDiffService.diff("default", "staging")).thenReturn(report);

        Map<String, Object> result = controller.environmentDiff("default", "staging");
        assertEquals("default", result.get("from"));
        assertEquals("staging", result.get("to"));
        verify(routeEnvironmentDiffService).diff("default", "staging");
    }

    // ==================== T1：PATCH 静默重置 status（既有缺陷回归） ====================

    /**
     * T1 回归：PATCH 只携带 remark 时，传给服务的实体必须把 @Builder.Default 注入的
     * 默认值（status=DRAFT/sort_order=0/tags=""/config_version=0）置 null——
     * 否则 MyBatis-Plus updateById 会把 OFFLINE 路由静默重置为 DRAFT。
     */
    @Test
    void updateRouteOnlyRemarkPatchCarriesNoBuilderDefaults() {
        Route existing = Route.builder().id(1L).routeName("old").status("OFFLINE").build();
        when(routeService.getById(1L)).thenReturn(existing);

        RouteController.RouteUpdateRequest request = new RouteController.RouteUpdateRequest(
                null, null, null, null, null, "只改备注", null, null, null, null, null, null);
        controller.updateRoute(1L, request);

        org.mockito.ArgumentCaptor<Route> captor = org.mockito.ArgumentCaptor.forClass(Route.class);
        verify(routeService).updateRouteWithBindings(captor.capture(), isNull(), isNull());
        Route patch = captor.getValue();
        assertNull(patch.getStatus(), "PATCH 未携带 status → 实体不得带 @Builder.Default 的 DRAFT");
        assertNull(patch.getSortOrder(), "PATCH 未携带 sort_order → 不得带默认 0");
        assertNull(patch.getTags(), "PATCH 未携带 tags → 不得带默认空串");
        assertNull(patch.getConfigVersion(), "PATCH 未携带 config_version → 不得带默认 0");
        assertEquals("只改备注", patch.getRemark());
    }

    /** P2-4 流程档轻量：bulk-publish 可选 change_description（透传 3 参重载）。 */
    @Test
    void bulkPublishWithChangeDescription() {
        doNothing().when(routeService).publishRoute(7L, "割接窗口发布", "system");

        Map<String, Object> result = controller.bulkPublish(
                new RouteController.BulkIdsRequest(List.of(7L), "割接窗口发布"));

        assertEquals(1, ((List<?>) result.get("succeeded")).size());
        verify(routeService).publishRoute(7L, "割接窗口发布", "system");
    }

    @Test
    void offlineRoute() {
        Route route = Route.builder().id(1L).status("OFFLINE").build();
        when(routeService.getById(1L)).thenReturn(route);

        Route result = controller.offlineRoute(1L);
        verify(routeService).offlineRoute(1L, "system");
    }

    @Test
    void validateRouteValid() {
        RouteController.RouteValidateRequest request = new RouteController.RouteValidateRequest(
                null, List.of());
        Map<String, Object> result = controller.validateRoute(request);
        assertEquals(true, result.get("is_valid"));
    }

    @Test
    void validateRouteCyclicReference() {
        doThrow(new CyclicReferenceException("1 -> 2 -> 1")).when(routeService)
                .validateRoute(any(), any());

        RouteCondition cond = RouteCondition.builder()
                .conditionType("HEADER").operator("EQ")
                .conditionKey("X-Test").conditionValue("1")
                .targetRouteId(2L).priority(0).build();

        RouteController.RouteValidateRequest request = new RouteController.RouteValidateRequest(
                1L, List.of(cond));
        Map<String, Object> result = controller.validateRoute(request);
        assertEquals(false, result.get("is_valid"));
        assertEquals("CYCLIC_REFERENCE", ((List<?>) result.get("errors")).isEmpty() ? null :
                ((Map<?, ?>) ((List<?>) result.get("errors")).get(0)).get("error_code"));
    }

    @Test
    void getRouteDetail() {
        // D3：GET /v1/routes/{id} 路由详情
        Route route = Route.builder().id(1L).routeName("test").routeType("BACKEND").build();
        when(routeService.getById(1L)).thenReturn(route);
        Route result = controller.getRoute(1L);
        assertEquals("test", result.getRouteName());
        verify(routeService).getById(1L);
    }

    @Test
    void getRouteDetailNotFound() {
        when(routeService.getById(404L)).thenReturn(null);
        assertThrows(BusinessException.class, () -> controller.getRoute(404L));
    }

    @Test
    void getCanvas() {
        RouteCanvas canvas = RouteCanvas.builder().routeId(1L).canvasData("{\"nodes\":[]}").build();
        when(routeCanvasService.getCanvas(1L)).thenReturn(canvas);
        RouteCanvas result = controller.getCanvas(1L);
        assertEquals(1L, result.getRouteId());
        verify(routeCanvasService).getCanvas(1L);
    }

    @Test
    void saveCanvas() throws Exception {
        // D19：canvas_data 为 JSON 对象 → 序列化后落库
        var node = new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree("{\"nodes\":[],\"edges\":[]}");
        controller.saveCanvas(1L, new RouteController.CanvasRequest(node));
        verify(routeCanvasService).saveCanvas(1L, "{\"nodes\":[],\"edges\":[]}");
    }

    @Test
    void saveCanvasNull() {
        controller.saveCanvas(1L, new RouteController.CanvasRequest(null));
        verify(routeCanvasService).saveCanvas(1L, null);
    }

    @Test
    void addCondition() {
        RouteCondition cond = RouteCondition.builder()
                .conditionType("HEADER").operator("EQ").targetRouteId(2L).build();
        when(routeService.addCondition(eq(1L), any(RouteCondition.class))).thenReturn(cond);
        RouteCondition result = controller.addCondition(1L, cond);
        assertEquals(2L, result.getTargetRouteId());
        verify(routeService).addCondition(eq(1L), any(RouteCondition.class));
    }

    @Test
    void updateCondition() {
        RouteCondition cond = RouteCondition.builder().id(5L).conditionType("PATH").build();
        when(routeService.updateCondition(eq(1L), eq(5L), any(RouteCondition.class))).thenReturn(cond);
        RouteCondition result = controller.updateCondition(1L, 5L, cond);
        assertEquals(5L, result.getId());
        verify(routeService).updateCondition(eq(1L), eq(5L), any(RouteCondition.class));
    }

    @Test
    void deleteCondition() {
        controller.deleteCondition(1L, 5L);
        verify(routeService).deleteCondition(1L, 5L);
    }

    @Test
    void listChildren() {
        when(routeService.listChildren(1L)).thenReturn(List.of());
        List<Route> result = controller.listChildren(1L);
        assertNotNull(result);
        verify(routeService).listChildren(1L);
    }

    @Test
    void sortRoutes() {
        controller.sortRoutes(new RouteController.SortRoutesRequest(List.of(1L, 2L, 3L)));
        verify(routeService).sortRoutes(List.of(1L, 2L, 3L));
    }

    @Test
    void listBindings() {
        when(routeBindingService.listBindings(1L)).thenReturn(List.of());
        List<Map<String, Object>> result = controller.listBindings(1L);
        assertNotNull(result);
        verify(routeBindingService).listBindings(1L);
    }

    @Test
    void bindPlugin() {
        RoutePluginBinding binding = RoutePluginBinding.builder().id(9L).routeId(1L).pluginId(3L).build();
        when(routeBindingService.bindPlugin(1L, 3L, "{}")).thenReturn(binding);
        RoutePluginBinding result = controller.bindPlugin(1L, new RouteController.BindPluginRequest(3L, "{}"));
        assertEquals(9L, result.getId());
        verify(routeBindingService).bindPlugin(1L, 3L, "{}");
    }

    @Test
    void updateBinding() {
        RoutePluginBinding binding = RoutePluginBinding.builder().id(9L).sortOrder(2).build();
        when(routeBindingService.updateBinding(1L, 9L, "{}", 2)).thenReturn(binding);
        RoutePluginBinding result = controller.updateBinding(1L, 9L,
                new RouteController.UpdateBindingRequest("{}", 2));
        assertEquals(2, result.getSortOrder());
        verify(routeBindingService).updateBinding(1L, 9L, "{}", 2);
    }

    @Test
    void unbindPlugin() {
        controller.unbindPlugin(1L, 9L);
        verify(routeBindingService).unbindPlugin(1L, 9L);
    }

    @Test
    void sortRoutePlugins() {
        controller.sortRoutePlugins(1L, new RouteController.SortBindingsRequest("PRE", List.of(9L, 8L)));
        verify(routeBindingService).sortBindings(1L, "PRE", List.of(9L, 8L));
    }

    @Test
    void getPluginChain() {
        when(routeBindingService.getPluginChain(1L)).thenReturn(Map.of("route_id", "1"));
        Map<String, Object> result = controller.getPluginChain(1L);
        assertEquals("1", result.get("route_id"));
        verify(routeBindingService).getPluginChain(1L);
    }

    @Test
    void exportRoutes() {
        RoutePackage pkg = new RoutePackage("1.0", 0L, List.of());
        when(routeTransferService.exportRoutes(null, null, null)).thenReturn(pkg);
        RoutePackage result = controller.exportRoutes(null, null, null);
        assertEquals("1.0", result.version());
        verify(routeTransferService).exportRoutes(null, null, null);
    }

    @Test
    void importRoutes() {
        // S18-B4：入参改为原始 body（安全门：体积/验签/严格解析后转交既有服务）
        RoutePackage pkg = new RoutePackage("1.0", 0L, List.of());
        when(routeTransferService.importRoutes(pkg, "SKIP", null)).thenReturn(Map.of("total", 0));
        // exportedAt:0 让严格解析出的 RoutePackage 与桩对象 record-equal
        String raw = "{\"data\":{\"version\":\"1.0\",\"exportedAt\":0,\"routes\":[]},\"strategy\":\"SKIP\"}";
        Map<String, Object> result = controller.importRoutes(raw, null);
        assertEquals(0, result.get("total"));
        verify(routeTransferService).importRoutes(pkg, "SKIP", null);
    }

    @Test
    void validateImport() {
        // S18-B4：入参改为原始 body（安全门后 parsePackage 再进预检）
        RoutePackage pkg = new RoutePackage("1.0", 0L, List.of());
        when(routeTransferService.validateImport(pkg, null)).thenReturn(Map.of("is_valid", true));
        Map<String, Object> result = controller.validateImport(
                "{\"version\":\"1.0\",\"exportedAt\":0,\"routes\":[]}", null, null);
        assertEquals(true, result.get("is_valid"));
        verify(routeTransferService).validateImport(pkg, null);
    }

    // ==================== 阶段二 ====================

    @Test
    void applyCanvas() {
        // T1：画布应用到路由树
        RouteCanvasApplyService.CanvasApplyRequest request =
                new RouteCanvasApplyService.CanvasApplyRequest(List.of(), List.of(), true, null);
        when(routeCanvasApplyService.applyCanvas(1L, request))
                .thenReturn(Map.of("dry_run", true, "to_create", List.of()));

        Map<String, Object> result = controller.applyCanvas(1L, request);
        assertEquals(Boolean.TRUE, result.get("dry_run"));
        verify(routeCanvasApplyService).applyCanvas(1L, request);
    }

    @Test
    void duplicateRoute() {
        // T3：路由复制
        Route copy = Route.builder().id(9L).routeName("test_copy").routeType("BACKEND")
                .status("DRAFT").build();
        when(routeService.duplicateRoute(1L)).thenReturn(copy);

        Route result = controller.duplicateRoute(1L);
        assertEquals("test_copy", result.getRouteName());
        assertEquals("DRAFT", result.getStatus());
        verify(routeService).duplicateRoute(1L);
    }

    @Test
    void bulkPublishPartialSuccess() {
        // T3：批量发布（逐条执行、失败不中断）；2 参构造缺省 description → 透传 null
        doNothing().when(routeService).publishRoute(1L, null, "system");
        doThrow(new BusinessException(ErrorCode.CONFIG_SYNC_FAILED, "仅 DRAFT/OFFLINE 状态可发布"))
                .when(routeService).publishRoute(2L, null, "system");

        Map<String, Object> result = controller.bulkPublish(new RouteController.BulkIdsRequest(List.of(1L, 2L)));

        assertEquals(1, ((List<?>) result.get("succeeded")).size());
        assertEquals(1, ((List<?>) result.get("failed")).size());
        assertEquals("配置同步失败: 仅 DRAFT/OFFLINE 状态可发布",
                ((Map<?, ?>) ((List<?>) result.get("failed")).get(0)).get("reason"));
    }

    @Test
    void bulkDeleteRequiresIds() {
        // S20-B1 错误码卫生：ids 缺失属纯入参校验 → PARAM_ERROR(10100)，不再借 10605
        fun.commons.framework4j.web.ApiException e = assertThrows(
                fun.commons.framework4j.web.ApiException.class,
                () -> controller.bulkDelete(new RouteController.BulkIdsRequest(List.of())));
        assertEquals(10100, e.getCode());
    }

    @Test
    void bulkOffline() {
        doNothing().when(routeService).offlineRoute(5L);
        Map<String, Object> result = controller.bulkOffline(new RouteController.BulkIdsRequest(List.of(5L)));
        assertEquals(1, ((List<?>) result.get("succeeded")).size());
        verify(routeService).offlineRoute(5L);
    }

    @Test
    void createImportSnapshot() {
        // T2：导入快照
        when(importSnapshotService.createSnapshot())
                .thenReturn(Map.of("snapshot_id", 1L, "route_count", 3));
        Map<String, Object> result = controller.createImportSnapshot();
        assertEquals(3, result.get("route_count"));
        verify(importSnapshotService).createSnapshot();
    }

    @Test
    void rollbackImport() {
        // T2 + S18-B5：真回滚须带 confirm_snapshot_id（服务层再强校验一次）
        when(importSnapshotService.rollback(1L, "1")).thenReturn(Map.of("restored", 3));
        Map<String, Object> result = controller.rollbackImport(
                new RouteController.RollbackRequest(1L, null, "1"));
        assertEquals(3, result.get("restored"));
        verify(importSnapshotService).rollback(1L, "1");
    }

    @Test
    void rollbackImportDryRunDelegatesToPreviewWithoutWriting() {
        // S18-B5：dry_run=true → 只读预览，不进真回滚
        when(importSnapshotService.previewRollback(7L)).thenReturn(Map.of("will_restore", Map.of("routes", 1)));
        Map<String, Object> result = controller.rollbackImport(
                new RouteController.RollbackRequest(7L, true, null));
        assertEquals(1, ((Map<?, ?>) result.get("will_restore")).get("routes"));
        verify(importSnapshotService).previewRollback(7L);
        verify(importSnapshotService, never()).rollback(any(), any());
    }

    // ==================== S13-B1：详情可见 + PATCH 可改（SCG 谓词/过滤器/metadata） ====================

    /**
     * S13-B1：详情 GET /v1/routes/{id} 的 Route 实体带出 predicates/filters——
     * 控制器在 getById 后必须调用装载填充（真实填充语义在 RouteServiceTest 钉）。
     */
    @Test
    void getRouteFillsPredicatesAndFilters() {
        Route route = Route.builder().id(1L).routeName("test").routeType("BACKEND").build();
        when(routeService.getById(1L)).thenReturn(route);

        controller.getRoute(1L);

        verify(routeService).fillScgDefinitions(route);
    }

    /** PATCH 携带 predicates：Path= 抽取落 path（唯一真相源）、剩余谓词传服务层整体替换。 */
    @Test
    void patchWithPredicatesExtractsPathAsTruthSource() {
        RouteController.RouteUpdateRequest request = new RouteController.RouteUpdateRequest(
                null, null, null, null, null, null, null, null, null, null, null, null,
                List.of("Path=/api/**", "Host=api.example.com"), null, null);

        controller.updateRoute(1L, request);

        org.mockito.ArgumentCaptor<Route> captor = org.mockito.ArgumentCaptor.forClass(Route.class);
        verify(routeService).updateRouteWithBindings(captor.capture(), isNull(), isNull());
        Route patch = captor.getValue();
        assertEquals("/api/**", patch.getPath(), "Path= 抽取结果写回 gw_route.path");
        assertEquals(List.of("Host=api.example.com"), patch.getPredicates(),
                "剩余谓词（不含 Path=）传服务层整体替换");
        assertNull(patch.getFilters(), "未携带 filters = 不改既有值");
        assertNull(patch.getMetadata(), "未携带 metadata = 不改既有值");
    }

    /** PATCH 携带 predicates 但无 Path= → path 传 null（服务层显式清除既有 path）。 */
    @Test
    void patchPredicatesWithoutPathPredicateCarriesNullPath() {
        RouteController.RouteUpdateRequest request = new RouteController.RouteUpdateRequest(
                null, null, null, null, null, null, null, null, null, null, null, null,
                List.of("Host=api.example.com"), null, null);

        controller.updateRoute(1L, request);

        org.mockito.ArgumentCaptor<Route> captor = org.mockito.ArgumentCaptor.forClass(Route.class);
        verify(routeService).updateRouteWithBindings(captor.capture(), isNull(), isNull());
        assertNull(captor.getValue().getPath(), "无 Path= 时抽取结果为 null → 显式清除");
        assertEquals(List.of("Host=api.example.com"), captor.getValue().getPredicates());
    }

    /** PATCH 携带 predicates=[] → 谓词整体替换为空（删旧插零行）且 path 清除。 */
    @Test
    void patchEmptyPredicatesListCarriesEmptyListAndNullPath() {
        RouteController.RouteUpdateRequest request = new RouteController.RouteUpdateRequest(
                null, null, null, null, null, null, null, null, null, null, null, null,
                List.of(), null, null);

        controller.updateRoute(1L, request);

        org.mockito.ArgumentCaptor<Route> captor = org.mockito.ArgumentCaptor.forClass(Route.class);
        verify(routeService).updateRouteWithBindings(captor.capture(), isNull(), isNull());
        assertNull(captor.getValue().getPath());
        assertEquals(List.of(), captor.getValue().getPredicates());
    }

    // ==================== S13-B2：DISPATCH 去 path 护栏 ====================

    /**
     * S13-B2 护栏：PATCH 若会让一条 DISPATCH 路由的 path 变成 null（去掉 Path= 谓词），
     * 拒收 10100——分发路由没有路径时永远无法命中。BACKEND 允许无 Path（下一用例）。
     */
    @Test
    void patchRemovingPathFromDispatchRouteRejected10100() {
        Route dispatch = Route.builder().id(1L).routeName("dispatch").routeType("DISPATCH")
                .path("/api/**").build();
        when(routeService.getById(1L)).thenReturn(dispatch);

        RouteController.RouteUpdateRequest request = new RouteController.RouteUpdateRequest(
                null, null, null, null, null, null, null, null, null, null, null, null,
                List.of("Host=api.example.com"), null, null);

        ApiException ex = assertThrows(ApiException.class, () -> controller.updateRoute(1L, request));
        assertEquals(ApiCode.PARAM_ERROR.getCode(), ex.getCode());
        assertTrue(ex.getMessage().contains("分发路由"), ex.getMessage());
        verify(routeService, never()).updateRouteWithBindings(any(), any(), any());
    }

    /** DISPATCH 携带 predicates=[]（全清谓词，path 亦变 null）同样拒收。 */
    @Test
    void patchClearingAllPredicatesOnDispatchRouteRejected10100() {
        Route dispatch = Route.builder().id(1L).routeName("dispatch").routeType("DISPATCH")
                .path("/api/**").build();
        when(routeService.getById(1L)).thenReturn(dispatch);

        RouteController.RouteUpdateRequest request = new RouteController.RouteUpdateRequest(
                null, null, null, null, null, null, null, null, null, null, null, null,
                List.of(), null, null);

        ApiException ex = assertThrows(ApiException.class, () -> controller.updateRoute(1L, request));
        assertEquals(ApiCode.PARAM_ERROR.getCode(), ex.getCode());
        verify(routeService, never()).updateRouteWithBindings(any(), any(), any());
    }

    /** DISPATCH 携带带 Path= 的 predicates（path 有归属）→ 放行。 */
    @Test
    void patchDispatchWithPathPredicateAllowed() {
        Route dispatch = Route.builder().id(1L).routeName("dispatch").routeType("DISPATCH")
                .path("/api/**").build();
        when(routeService.getById(1L)).thenReturn(dispatch);

        RouteController.RouteUpdateRequest request = new RouteController.RouteUpdateRequest(
                null, null, null, null, null, null, null, null, null, null, null, null,
                List.of("Path=/api/**", "Host=api.example.com"), null, null);

        controller.updateRoute(1L, request);
        verify(routeService).updateRouteWithBindings(any(Route.class), isNull(), isNull());
    }

    /** BACKEND 无 Path=（path 落 null）→ 允许（SCG 原生语义：不限路径，靠 Host 等谓词命中）。 */
    @Test
    void patchRemovingPathFromBackendRouteAllowed() {
        Route backend = Route.builder().id(1L).routeName("api").routeType("BACKEND")
                .path("/api/**").build();
        when(routeService.getById(1L)).thenReturn(backend);

        RouteController.RouteUpdateRequest request = new RouteController.RouteUpdateRequest(
                null, null, null, null, null, null, null, null, null, null, null, null,
                List.of("Host=api.example.com"), null, null);

        controller.updateRoute(1L, request);

        org.mockito.ArgumentCaptor<Route> captor = org.mockito.ArgumentCaptor.forClass(Route.class);
        verify(routeService).updateRouteWithBindings(captor.capture(), isNull(), isNull());
        assertNull(captor.getValue().getPath(), "BACKEND 允许无 Path=（path 显式清除）");
    }

    /** path 与 Path= 同时携带且不一致 → 10100，文案说清「路径请只通过 Path= 谓词表达」。 */
    @Test
    void patchPathConflictingWithPathPredicateRejected10100() {
        RouteController.RouteUpdateRequest request = new RouteController.RouteUpdateRequest(
                null, "/other/**", null, null, null, null, null, null, null, null, null, null,
                List.of("Path=/api/**"), null, null);

        ApiException ex = assertThrows(ApiException.class, () -> controller.updateRoute(1L, request));
        assertEquals(ApiCode.PARAM_ERROR.getCode(), ex.getCode());
        assertTrue(ex.getMessage().contains("Path="), ex.getMessage());
        assertTrue(ex.getMessage().contains("路径请只通过"), ex.getMessage());
        verify(routeService, never()).updateRouteWithBindings(any(), any(), any());
    }

    /** 只带 path 不带 predicates → 维持现状（只改 path，谓词不动）。 */
    @Test
    void patchOnlyPathDoesNotTouchPredicates() {
        RouteController.RouteUpdateRequest request = new RouteController.RouteUpdateRequest(
                null, "/new/**", null, null, null, null, null, null, null, null, null, null,
                null, null, null);

        controller.updateRoute(1L, request);

        org.mockito.ArgumentCaptor<Route> captor = org.mockito.ArgumentCaptor.forClass(Route.class);
        verify(routeService).updateRouteWithBindings(captor.capture(), isNull(), isNull());
        assertEquals("/new/**", captor.getValue().getPath());
        assertNull(captor.getValue().getPredicates(), "未携带 predicates = 谓词不动");
        assertNull(captor.getValue().getFilters());
    }

    /** PATCH filters：去空白、丢空串与 null，与 batch 同口径。 */
    @Test
    void patchFiltersCarriedSanitizedAndTrimmed() {
        RouteController.RouteUpdateRequest request = new RouteController.RouteUpdateRequest(
                null, null, null, null, null, null, null, null, null, null, null, null,
                null, java.util.Arrays.asList("  StripPrefix=1  ", "  ", null, "AddRequestHeader=X-Foo, bar"),
                null);

        controller.updateRoute(1L, request);

        org.mockito.ArgumentCaptor<Route> captor = org.mockito.ArgumentCaptor.forClass(Route.class);
        verify(routeService).updateRouteWithBindings(captor.capture(), isNull(), isNull());
        assertEquals(List.of("StripPrefix=1", "AddRequestHeader=X-Foo, bar"), captor.getValue().getFilters());
        assertNull(captor.getValue().getPredicates());
    }

    /** PATCH filters 定义串超长（>500，DDL VARCHAR(500)）→ 10100。 */
    @Test
    void patchOverlongFilterRejected10100() {
        String tooLong = "Header=x," + "a".repeat(500);
        RouteController.RouteUpdateRequest request = new RouteController.RouteUpdateRequest(
                null, null, null, null, null, null, null, null, null, null, null, null,
                null, List.of(tooLong), null);

        ApiException ex = assertThrows(ApiException.class, () -> controller.updateRoute(1L, request));
        assertEquals(ApiCode.PARAM_ERROR.getCode(), ex.getCode());
        assertTrue(ex.getMessage().contains("超长"), ex.getMessage());
        verify(routeService, never()).updateRouteWithBindings(any(), any(), any());
    }

    /** PATCH metadata：JSON 对象 → 紧凑 JSON 字符串落 Route.metadata。 */
    @Test
    void patchMetadataObjectAcceptedAsCompactJson() throws Exception {
        com.fasterxml.jackson.databind.JsonNode metadata =
                new com.fasterxml.jackson.databind.ObjectMapper().readTree("{\"k\":\"v\",\"n\":1}");
        RouteController.RouteUpdateRequest request = new RouteController.RouteUpdateRequest(
                null, null, null, null, null, null, null, null, null, null, null, null,
                null, null, metadata);

        controller.updateRoute(1L, request);

        org.mockito.ArgumentCaptor<Route> captor = org.mockito.ArgumentCaptor.forClass(Route.class);
        verify(routeService).updateRouteWithBindings(captor.capture(), isNull(), isNull());
        assertEquals("{\"k\":\"v\",\"n\":1}", captor.getValue().getMetadata());
    }

    /** PATCH metadata：内容为 JSON object 的 JSON 字符串同样接受（紧凑落库）。 */
    @Test
    void patchMetadataJsonStringOfObjectAccepted() throws Exception {
        com.fasterxml.jackson.databind.JsonNode metadata =
                new com.fasterxml.jackson.databind.ObjectMapper().readTree("\"{\\\"k\\\":\\\"v\\\"}\"");
        RouteController.RouteUpdateRequest request = new RouteController.RouteUpdateRequest(
                null, null, null, null, null, null, null, null, null, null, null, null,
                null, null, metadata);

        controller.updateRoute(1L, request);

        org.mockito.ArgumentCaptor<Route> captor = org.mockito.ArgumentCaptor.forClass(Route.class);
        verify(routeService).updateRouteWithBindings(captor.capture(), isNull(), isNull());
        assertEquals("{\"k\":\"v\"}", captor.getValue().getMetadata());
    }

    /** PATCH metadata：非 JSON object（数组/数字/非 JSON 文本）→ 10100。 */
    @Test
    void patchMetadataNonObjectRejected10100() throws Exception {
        com.fasterxml.jackson.databind.ObjectMapper om = new com.fasterxml.jackson.databind.ObjectMapper();
        for (com.fasterxml.jackson.databind.JsonNode bad : List.of(
                om.readTree("[1,2]"), om.readTree("42"), om.readTree("\"not-json\""))) {
            RouteController.RouteUpdateRequest request = new RouteController.RouteUpdateRequest(
                    null, null, null, null, null, null, null, null, null, null, null, null,
                    null, null, bad);
            ApiException ex = assertThrows(ApiException.class, () -> controller.updateRoute(1L, request),
                    "非法 metadata 必须拒收：" + bad);
            assertEquals(ApiCode.PARAM_ERROR.getCode(), ex.getCode());
            assertTrue(ex.getMessage().contains("JSON 对象"), ex.getMessage());
        }
        verify(routeService, never()).updateRouteWithBindings(any(), any(), any());
    }

    /** PATCH metadata：JSON null = 未携带 → 不改既有值（传给服务层的实体 metadata 保持 null）。 */
    @Test
    void patchMetadataAbsentLeavesExistingUntouched() {
        RouteController.RouteUpdateRequest request = new RouteController.RouteUpdateRequest(
                null, null, null, null, null, null, null, null, null, null, null, null,
                null, null, null);

        controller.updateRoute(1L, request);

        org.mockito.ArgumentCaptor<Route> captor = org.mockito.ArgumentCaptor.forClass(Route.class);
        verify(routeService).updateRouteWithBindings(captor.capture(), isNull(), isNull());
        assertNull(captor.getValue().getMetadata(), "未携带 metadata → 服务层不动既有值");
    }

    /** sortOrder 的 @Min(1) 放宽为 @Min(0)（SCG order 缺省 0、batch 缺省即 0、种子路由也有 0）。 */
    @Test
    void patchSortOrderZeroAcceptedWithinBeanValidation() {
        jakarta.validation.Validator validator =
                jakarta.validation.Validation.buildDefaultValidatorFactory().getValidator();

        RouteController.RouteUpdateRequest zero = new RouteController.RouteUpdateRequest(
                null, null, null, null, 0, null, null, null, null, null, null, null,
                null, null, null);
        var violations = validator.validate(zero);
        assertTrue(violations.isEmpty(),
                "sortOrder=0 须合法（SCG order 缺省 0），违规: " + violations);

        RouteController.RouteUpdateRequest negative = new RouteController.RouteUpdateRequest(
                null, null, null, null, -1, null, null, null, null, null, null, null,
                null, null, null);
        var negatives = validator.validate(negative);
        assertEquals(1, negatives.size());
        assertEquals("sortOrder", negatives.iterator().next().getPropertyPath().toString());
        assertEquals("排序值最小为 0", negatives.iterator().next().getMessage(), "Bean Validation 文案同步");
    }
}
