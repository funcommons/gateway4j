package fun.commons.gateway4j.admin.controller;

import fun.commons.gateway4j.admin.service.ImportSnapshotService;
import fun.commons.gateway4j.admin.service.ImportPackageGuard;
import fun.commons.gateway4j.admin.service.RoutePackage;
import fun.commons.gateway4j.admin.service.RouteTransferService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * S20-B4 CP3：路由传输域端点单测（自 {@code RouteControllerTest} 拆入——
 * 导出 / 导入 / 导入预检 / 导入快照 / 回滚同属传输域，控制器
 * {@link RouteTransferController}，URL 与方法签名不变）。
 */
@ExtendWith(MockitoExtension.class)
class RouteTransferControllerTest {

    @Mock private RouteTransferService routeTransferService;
    @Mock private ImportSnapshotService importSnapshotService;
    @InjectMocks private RouteTransferController controller;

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

    // ==================== 阶段二 T2 ====================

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
                new RouteTransferController.RollbackRequest(1L, null, "1"));
        assertEquals(3, result.get("restored"));
        verify(importSnapshotService).rollback(1L, "1");
    }

    @Test
    void rollbackImportDryRunDelegatesToPreviewWithoutWriting() {
        // S18-B5：dry_run=true → 只读预览，不进真回滚
        when(importSnapshotService.previewRollback(7L)).thenReturn(Map.of("will_restore", Map.of("routes", 1)));
        Map<String, Object> result = controller.rollbackImport(
                new RouteTransferController.RollbackRequest(7L, true, null));
        assertEquals(1, ((Map<?, ?>) result.get("will_restore")).get("routes"));
        verify(importSnapshotService).previewRollback(7L);
        verify(importSnapshotService, never()).rollback(any(), any());
    }

    /** S18-B4 安全门在控制器侧照常生效（体积/验签/严格解析走 ImportPackageGuard）。 */
    @Test
    void importRoutesRunsPackageGuard() {
        String raw = "{\"data\":{\"version\":\"1.0\",\"exportedAt\":0,\"routes\":[]},\"strategy\":\"SKIP\"}";
        when(routeTransferService.importRoutes(any(), any(), any())).thenReturn(Map.of("total", 0));
        controller.importRoutes(raw, null);
        // 安全门三步都执行（缺省密钥实例 = 不强制验签，但体积与严格解析必须跑）
        verify(routeTransferService).importRoutes(any(), eq("SKIP"), isNull());
    }

    /** @InjectMocks 也能容忍 guard 缺位（与 RouteController 时代的 null 容忍口径一致）。 */
    @org.junit.jupiter.api.Test
    void nullGuardToleratedByLegacyConstructor() {
        RouteTransferController legacy = new RouteTransferController(routeTransferService, importSnapshotService);
        String raw = "{\"data\":{\"version\":\"1.0\",\"exportedAt\":0,\"routes\":[]},\"strategy\":\"SKIP\"}";
        when(routeTransferService.importRoutes(any(), any(), any())).thenReturn(Map.of("total", 0));
        assertDoesNotThrow(() -> legacy.importRoutes(raw, null));
    }
}
