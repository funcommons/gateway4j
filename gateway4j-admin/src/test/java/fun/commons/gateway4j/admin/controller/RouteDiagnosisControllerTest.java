package fun.commons.gateway4j.admin.controller;

import fun.commons.gateway4j.admin.service.RouteService;
import fun.commons.gateway4j.admin.service.ScgDiagnoseService;
import fun.commons.gateway4j.admin.service.ShadowCheckService;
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
 * S20-B4 CP3：路由诊断域端点单测（自 {@code RouteControllerTest} 拆入——
 * scg-capabilities / scg-validate / scg-shadow-check（S13-B3）同属诊断域，
 * 控制器 {@link RouteDiagnosisController}，URL 与方法签名不变；
 * upstream-probe 见 {@link RouteUpstreamProbeControllerTest} 同迁）。
 */
@ExtendWith(MockitoExtension.class)
class RouteDiagnosisControllerTest {

    @Mock private RouteService routeService;
    @Mock private ScgDiagnoseService scgDiagnoseService;
    @Mock private ShadowCheckService shadowCheckService;
    @InjectMocks private RouteDiagnosisController controller;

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

        RouteDiagnosisController.ScgValidateRequest request =
                new RouteDiagnosisController.ScgValidateRequest(List.of("Method=GET"), List.of("Retry=x"));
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

        RouteDiagnosisController.ScgShadowCheckRequest request =
                new RouteDiagnosisController.ScgShadowCheckRequest(1L, "/api/user/**", "BACKEND", 2, "prod", 3L);
        var response = controller.scgShadowCheck(request);
        assertTrue(response.isSuccess());
        assertEquals(warnings, response.getData().get("warnings"));
        verify(shadowCheckService).check(1L, "/api/user/**", "BACKEND", 2, "prod", 3L);
    }
}
