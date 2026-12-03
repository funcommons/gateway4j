package fun.commons.gateway4j.admin.controller;

import fun.commons.framework4j.web.ApiException;
import fun.commons.gateway4j.admin.service.RouteBatchService;
import fun.commons.gateway4j.admin.service.RouteService;
import fun.commons.gateway4j.common.constant.ErrorCode;
import fun.commons.gateway4j.common.exception.BusinessException;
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

/**
 * S20-B4 CP3：路由批量域端点单测（自 {@code RouteControllerTest} 拆入——
 * 批量建路由 S12-7b 与 bulk-publish/offline/delete 同属批量域，控制器
 * {@link RouteBulkController}，URL 与方法签名不变）。
 */
@ExtendWith(MockitoExtension.class)
class RouteBulkControllerTest {

    @Mock private RouteService routeService;
    @Mock private RouteBatchService routeBatchService;
    @InjectMocks private RouteBulkController controller;

    /** S12-7b：批量建路由端点（SCG RouteDefinition 1:1 形态）—— 委托服务并回信封（data.created[]）。 */
    @Test
    void createRoutesBatch() {
        RouteBulkController.BatchCreateResult created = new RouteBulkController.BatchCreateResult(
                List.of(new RouteBulkController.BatchCreatedRoute(
                        1L, "api_gateway_1", "http://user-service:8080", "/api/**", 1, 1)));
        when(routeBatchService.createBatch(any())).thenReturn(created);

        RouteBulkController.BatchCreateRequest request = new RouteBulkController.BatchCreateRequest(
                List.of(new RouteBulkController.BatchRouteRequest(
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
        List<String> declaredMethods = Arrays.stream(RouteBulkController.class.getDeclaredMethods())
                .map(java.lang.reflect.Method::getName)
                .toList();
        assertFalse(declaredMethods.contains("createIngressRoutes"),
                "POST /v1/routes/ingress 已随 S12-7b 删除，方法不得残留");
        List<String> nestedNames = Arrays.stream(RouteBulkController.class.getDeclaredClasses())
                .map(Class::getSimpleName)
                .filter(n -> n.contains("Ingress"))
                .toList();
        assertTrue(nestedNames.isEmpty(), "Ingress 嵌套 record 已随 S12-7b 删除，仍存在：" + nestedNames);
        List<String> serviceNames = Arrays.stream(RouteBulkController.class.getDeclaredFields())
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
        var uriAccessor = RouteBulkController.BatchRouteRequest.class.getDeclaredMethod("uri");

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
        List<String> components = Arrays.stream(RouteBulkController.BatchRouteRequest.class.getRecordComponents())
                .map(java.lang.reflect.RecordComponent::getName)
                .toList();
        assertFalse(components.contains("upstream_url"),
                "batch 请求不得携带 upstream_url（单一真相源 = uri）");
        assertFalse(components.contains("backend"), "batch 请求不得携带 backend 嵌套字段");
        assertFalse(components.contains("rules"), "batch 请求不得保留 K8s rules[] 形态");
        assertFalse(components.contains("pathType"), "batch 请求不得保留 pathType 字段");
    }

    /** P2-4 流程档轻量：bulk-publish 可选 change_description（透传 3 参重载）。 */
    @Test
    void bulkPublishWithChangeDescription() {
        doNothing().when(routeService).publishRoute(7L, "割接窗口发布", "system");

        Map<String, Object> result = controller.bulkPublish(
                new RouteBulkController.BulkIdsRequest(List.of(7L), "割接窗口发布"));

        assertEquals(1, ((List<?>) result.get("succeeded")).size());
        verify(routeService).publishRoute(7L, "割接窗口发布", "system");
    }

    /** 批量部分成功语义（自 RouteControllerTest 拆入；S20-B4 起拒绝项 fixture 对齐 10402）。 */
    @Test
    void bulkPublishPartialSuccess() {
        doNothing().when(routeService).publishRoute(1L, null, "system");
        doThrow(new ApiException(fun.commons.framework4j.api.ApiCode.STATE_CONFLICT,
                "仅 DRAFT/OFFLINE 状态可发布"))
                .when(routeService).publishRoute(2L, null, "system");

        Map<String, Object> result = controller.bulkPublish(
                new RouteBulkController.BulkIdsRequest(List.of(1L, 2L)));

        assertEquals(1, ((List<?>) result.get("succeeded")).size());
        assertEquals(1, ((List<?>) result.get("failed")).size());
        assertEquals("仅 DRAFT/OFFLINE 状态可发布",
                ((Map<?, ?>) ((List<?>) result.get("failed")).get(0)).get("reason"));
    }

    @Test
    void bulkDeleteRequiresIds() {
        // S20-B1 错误码卫生：ids 缺失属纯入参校验 → PARAM_ERROR(10100)，不再借 10605
        ApiException e = assertThrows(ApiException.class,
                () -> controller.bulkDelete(new RouteBulkController.BulkIdsRequest(List.of())));
        assertEquals(10100, e.getCode());
    }

    @Test
    void bulkOffline() {
        doNothing().when(routeService).offlineRoute(5L);
        Map<String, Object> result = controller.bulkOffline(new RouteBulkController.BulkIdsRequest(List.of(5L)));
        assertEquals(1, ((List<?>) result.get("succeeded")).size());
        verify(routeService).offlineRoute(5L);
    }

    /** S20-B4：bulkExecute 只把 BusinessException 记入 failed（ApiException 直接上抛走信封）。 */
    @Test
    void bulkPublishBusinessFailureGoesIntoFailed() {
        doThrow(new BusinessException(ErrorCode.PUBLISHED_ROUTE_IMMUTABLE, "删除被拒（PUBLISHED 状态）"))
                .when(routeService).publishRoute(3L, null, "system");

        Map<String, Object> result = controller.bulkPublish(
                new RouteBulkController.BulkIdsRequest(List.of(3L)));

        assertEquals(1, ((List<?>) result.get("failed")).size());
        assertTrue(((String) ((Map<?, ?>) ((List<?>) result.get("failed")).get(0)).get("reason"))
                .contains("下线"));
    }
}
