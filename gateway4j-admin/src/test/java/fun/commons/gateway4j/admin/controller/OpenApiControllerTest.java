package fun.commons.gateway4j.admin.controller;

import fun.commons.gateway4j.admin.service.RoutePackage;
import fun.commons.gateway4j.admin.service.RouteService;
import fun.commons.gateway4j.admin.service.RouteTransferService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class OpenApiControllerTest {

    @Mock private RouteTransferService routeTransferService;
    @Mock private RouteService routeService;
    @InjectMocks private OpenApiController controller;

    @Test
    void exportRoutes() {
        RoutePackage pkg = new RoutePackage("1.0", 0L, List.of());
        when(routeTransferService.exportRoutes(null, "PUBLISHED")).thenReturn(pkg);
        RoutePackage result = controller.exportRoutes(null, "PUBLISHED");
        assertEquals("1.0", result.version());
        verify(routeTransferService).exportRoutes(null, "PUBLISHED");
    }

    @Test
    void importRoutes() {
        // S18-B4：入参改为原始 body（安全门：体积/验签/严格解析后转交既有服务）
        String raw = "{\"data\":{\"version\":\"1.0\",\"exportedAt\":0,\"routes\":[]},\"strategy\":\"OVERWRITE\"}";
        RoutePackage pkg = new RoutePackage("1.0", 0L, List.of());
        when(routeTransferService.importRoutes(pkg, "OVERWRITE")).thenReturn(Map.of("total", 0, "created", 0));
        Map<String, Object> result = controller.importRoutes(raw, null);
        assertEquals(0, result.get("total"));
        verify(routeTransferService).importRoutes(pkg, "OVERWRITE");
    }

    @Test
    void validateImport() {
        // S18-B4：入参改为原始 body（安全门后 parsePackage 再进预检）
        String raw = "{\"version\":\"1.0\",\"exportedAt\":0,\"routes\":[]}";
        RoutePackage pkg = new RoutePackage("1.0", 0L, List.of());
        when(routeTransferService.validateImport(pkg)).thenReturn(Map.of("is_valid", true));
        Map<String, Object> result = controller.validateImport(raw, null);
        assertEquals(true, result.get("is_valid"));
    }

    @Test
    void publishRoute() {
        Map<String, Object> result = controller.publishRoute(1L);
        assertEquals("PUBLISHED", result.get("status"));
        verify(routeService).publishRoute(1L);
    }

    @Test
    void offlineRoute() {
        Map<String, Object> result = controller.offlineRoute(1L);
        assertEquals("OFFLINE", result.get("status"));
        verify(routeService).offlineRoute(1L);
    }
}
