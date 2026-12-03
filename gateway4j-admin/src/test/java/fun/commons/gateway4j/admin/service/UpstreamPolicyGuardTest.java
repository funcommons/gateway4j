package fun.commons.gateway4j.admin.service;

import fun.commons.gateway4j.common.exception.BusinessException;
import fun.commons.gateway4j.admin.controller.RouteBulkController;
import fun.commons.gateway4j.common.mapper.PluginMapper;
import fun.commons.gateway4j.common.mapper.RouteConditionMapper;
import fun.commons.gateway4j.common.mapper.RouteFilterMapper;
import fun.commons.gateway4j.common.mapper.RouteMapper;
import fun.commons.gateway4j.common.mapper.RoutePluginBindingMapper;
import fun.commons.gateway4j.common.mapper.RoutePredicateMapper;
import fun.commons.gateway4j.common.model.Route;
import fun.commons.gateway4j.engine.route.validator.RouteValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.context.ApplicationEventPublisher;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * S18-B2 管理面写路径守卫（docs/ui-v2/实施契约.md §16.1 S18-B2 管理面部分）：
 * upstream_url 为 link-local/云元数据地址（169.254.169.254）时，写路径全部
 * 10611（OUTBOUND_BLOCKED）拒收——创建 / 批量 / PATCH / 导入（包结构校验同入口）/
 * 发布；S20-B2 同义异码收口：原先写路径借 10100（PARAM_ERROR）自造文案，与回放侧
 * 10611 同一语义两种码，统一到 10611（10100 回归纯入参校验语义）。调试回放
 * 对目标路由 upstream 的拦截在 DebugReplayServiceTest 钉。私网/回环（10.x、
 * 127.0.0.1）放行；下线路径刻意不拦（处置动作不能被守卫挡住）。
 */
class UpstreamPolicyGuardTest {

    private static final String METADATA_UPSTREAM = "http://169.254.169.254/latest/meta-data/";

    @Mock private RouteConditionMapper conditionMapper;
    @Mock private RoutePluginBindingMapper bindingMapper;
    @Mock private PluginMapper pluginMapper;
    @Mock private ApplicationEventPublisher eventPublisher;
    @Mock private RouteMapper routeMapper;
    @Mock private RoutePredicateMapper predicateMapper;
    @Mock private RouteFilterMapper filterMapper;

    /** spy 包装：桩掉 ServiceImpl 的 getById/save/updateById（真库层不进单测）。 */
    private RouteService routeService;
    private RouteBatchService batchService;
    private RouteTransferService transferService;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        UpstreamPolicyGuard policy = new UpstreamPolicyGuard(
                new fun.commons.gateway4j.common.security.OutboundAddressGuard());
        RouteService real = new RouteService(conditionMapper, bindingMapper, new RouteValidator(),
                null, eventPublisher, null, null, null, policy);
        routeService = spy(real);
        batchService = spy(new RouteBatchService(routeMapper, predicateMapper, filterMapper,
                eventPublisher, policy));
        transferService = new RouteTransferService(routeService, conditionMapper, bindingMapper,
                pluginMapper, null, new RouteValidator(), policy);
    }

    // ---------------- 创建 ----------------

    @Test
    void createRouteWithMetadataUpstreamIsRejected() {
        Route route = Route.builder().routeName("policy_route").routeType("BACKEND")
                .path("/policy/**").upstreamUrl(METADATA_UPSTREAM).build();

        BusinessException e = assertThrows(BusinessException.class, () ->
                routeService.createRouteWithBindings(route, null, null));
        assertEquals(10611, e.getCode());
        assertTrue(e.getMessage().contains("目标地址被安全策略禁止"), e.getMessage());
        verify(routeService, never()).save(any(Route.class));
    }

    @Test
    void createRouteWithLoopbackUpstreamIsNotPolicyBlocked() {
        Route route = Route.builder().routeName("policy_route").routeType("BACKEND")
                .path("/policy/**").upstreamUrl("http://127.0.0.1:9300/health").build();
        Exception thrown = catchException(() -> routeService.createRouteWithBindings(route, null, null));
        assertFalse(thrown instanceof BusinessException && thrown.getMessage().contains("安全策略"),
                "回环上游不得被安全策略拒绝: " + thrown);
    }

    // ---------------- PATCH ----------------

    @Test
    void patchRouteToMetadataUpstreamIsRejected() {
        doReturn(Route.builder().id(31L).routeName("existing").routeType("BACKEND")
                .status("DRAFT").upstreamUrl("http://127.0.0.1:9300").build())
                .when(routeService).getById(31L);

        Route patch = new Route();
        patch.setId(31L);
        patch.setUpstreamUrl(METADATA_UPSTREAM);

        BusinessException e = assertThrows(BusinessException.class, () ->
                routeService.updateRouteWithBindings(patch, null, null));
        assertEquals(10611, e.getCode());
        verify(routeService, never()).updateById(any(Route.class));
    }

    // ---------------- 发布 ----------------

    @Test
    void publishRouteWithMetadataUpstreamIsRejected() {
        // 存量被污染路由（绕过写路径直插库）发布即拒——写路径 + 发布闸双保险
        doReturn(Route.builder().id(41L).routeName("legacy_bad").routeType("BACKEND")
                .status("DRAFT").upstreamUrl(METADATA_UPSTREAM).build())
                .when(routeService).getById(41L);

        BusinessException e = assertThrows(BusinessException.class, () ->
                routeService.publishRoute(41L, null, "tester"));
        assertEquals(10611, e.getCode());
        verify(routeService, never()).updateById(any(Route.class));
    }

    @Test
    void offlineRouteWithMetadataUpstreamIsAllowedForRemediation() {
        // 下线是处置动作：被污染路由必须能下线（守卫刻意不拦下线路径）
        doReturn(Route.builder().id(42L).routeName("legacy_bad").routeType("BACKEND")
                .status("PUBLISHED").upstreamUrl(METADATA_UPSTREAM)
                .configVersion(3L).build()).when(routeService).getById(42L);
        doReturn(true).when(routeService).updateById(any(Route.class));

        Exception thrown = catchException(() -> routeService.offlineRoute(42L, "tester"));
        assertFalse(thrown instanceof BusinessException, "下线不得被安全策略拦截: " + thrown);
        verify(routeService).updateById(any(Route.class));
    }

    // ---------------- 批量 ----------------

    @Test
    void batchCreateWithMetadataUpstreamIsRejected() {
        RouteBulkController.BatchCreateRequest request = new RouteBulkController.BatchCreateRequest(
                List.of(new RouteBulkController.BatchRouteRequest("policy_route", METADATA_UPSTREAM,
                        List.of("Path=/policy/**"), null, null, null, null, null, null)));
        BusinessException e = assertThrows(BusinessException.class, () -> batchService.createBatch(request));
        assertEquals(10611, e.getCode());
    }

    @Test
    void batchCreateWithLoopbackUpstreamIsNotPolicyBlocked() {
        RouteBulkController.BatchCreateRequest request = new RouteBulkController.BatchCreateRequest(
                List.of(new RouteBulkController.BatchRouteRequest("policy_route", "http://127.0.0.1:9300",
                        List.of("Path=/policy/**"), null, null, null, null, null, null)));
        Exception thrown = catchException(() -> batchService.createBatch(request));
        assertFalse(thrown instanceof BusinessException && thrown.getMessage().contains("安全策略"),
                "回环上游不得被安全策略拒绝: " + thrown);
    }

    // ---------------- 导入 ----------------

    @Test
    void importPackageWithMetadataUpstreamIsRejected() {
        RoutePackage.RouteNode node = new RoutePackage.RouteNode(
                "bad_route", "BACKEND", "/bad/**", METADATA_UPSTREAM, 0, null,
                null, null, null, null, null, null);
        RoutePackage pkg = new RoutePackage("1.0", null, List.of(node), null);
        BusinessException e = assertThrows(BusinessException.class, () ->
                transferService.checkPackageStructure(pkg));
        assertEquals(10611, e.getCode());
        assertTrue(e.getMessage().contains("安全策略"), e.getMessage());
    }

    private Exception catchException(Runnable runnable) {
        try {
            runnable.run();
            return null;
        } catch (Exception e) {
            return e;
        }
    }
}
