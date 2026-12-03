package fun.commons.gateway4j.admin.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import fun.commons.gateway4j.admin.service.ConfigSyncStatusService;
import fun.commons.gateway4j.admin.service.ImportSnapshotService;
import fun.commons.gateway4j.admin.service.RouteBatchService;
import fun.commons.gateway4j.admin.service.RouteBindingService;
import fun.commons.gateway4j.admin.service.RouteCanvasApplyService;
import fun.commons.gateway4j.admin.service.RouteCanvasService;
import fun.commons.gateway4j.admin.service.RouteEnvironmentDiffService;
import fun.commons.gateway4j.admin.service.RouteService;
import fun.commons.gateway4j.admin.service.RouteTransferService;
import fun.commons.gateway4j.admin.service.RouteVersionService;
import fun.commons.gateway4j.admin.service.ScgDiagnoseService;
import fun.commons.gateway4j.admin.service.ShadowCheckService;
import fun.commons.gateway4j.admin.service.UpstreamHealthProbe;
import fun.commons.gateway4j.admin.web.AdminGlobalExceptionHandler;
import fun.commons.gateway4j.common.model.Route;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * S16-B3-3 T 步（RED）：sortOrder 下限口径统一为 {@code @Min(0)}。
 *
 * <p>现状（不一致）：POST /v1/routes 的 {@code RouteCreateRequest.sortOrder}
 * 是 {@code @Min(1)}，而 PATCH 的 {@code RouteUpdateRequest} 与 batch 都已放宽为
 * {@code @Min(0)}（注释原话：「SCG order 缺省 0、batch 缺省即 0、种子路由也有 0」）。
 * 排序语义侧 0 确实合法：引擎 {@code DynamicRouteLocator} 排序 null 归 0、
 * sort_order 升序（0 排最前），列表 {@code orderByAsc(sortOrder)} 同口径——
 * POST 拒 0 只是历史遗留的不对称。</p>
 *
 * <p>契约（本文件倒逼）：POST 0 通过；POST/PATCH -1 拒收 → Bean Validation 异常经
 * {@code AdminGlobalExceptionHandler}（D9）转 {@code 10100 PARAM_ERROR} + 字段级
 * errors（信封 {@code errors[]}：field=sort_order、code=OUT_OF_RANGE）——注意 body
 * 校验失败是 10100 + errors[]，10102 是路径/参数<b>类型</b>绑定失败（sync-status
 * 用例口径），两者不同门。</p>
 *
 * <p>写法照 {@link PluginControllerParamBindingTest}（standalone MockMvc 真绑定）；
 * 消息转换器显式配 SNAKE_CASE ObjectMapper 复刻容器全局策略（否则 {@code sort_order}
 * 绑不上 record、校验形同虚设）。字段级清单断言跟随 AdminGlobalExceptionHandlerTest
 * 口径（信封单数键 {@code error[]}，{@code ApiResponse.fail(code, List<ApiError>)}）。</p>
 */
class RouteControllerSortOrderValidationTest {

    private RouteService routeService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        routeService = mock(RouteService.class);
        RouteController controller = new RouteController(routeService,
                mock(RouteCanvasService.class), mock(RouteCanvasApplyService.class),
                mock(RouteBindingService.class), mock(RouteTransferService.class),
                mock(ImportSnapshotService.class), mock(RouteEnvironmentDiffService.class),
                mock(RouteVersionService.class), mock(ConfigSyncStatusService.class),
                mock(RouteBatchService.class), mock(ScgDiagnoseService.class),
                mock(ShadowCheckService.class), mock(UpstreamHealthProbe.class),
                null);
        ObjectMapper snakeCase = new ObjectMapper()
                .setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE);
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new AdminGlobalExceptionHandler())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(snakeCase))
                .build();
    }

    private String body(String sortOrderJson) {
        return "{\"route_name\":\"s16_order\",\"route_type\":\"BACKEND\","
                + "\"path\":\"/s16\",\"upstream_url\":\"http://s16:8080\","
                + "\"sort_order\":" + sortOrderJson + "}";
    }

    /** POST sortOrder=0 通过（RED 期 @Min(1) → 10100 拒收，本用例红）。 */
    @Test
    void createRouteAcceptsSortOrderZero() throws Exception {
        whenCreateSucceeds();

        mockMvc.perform(post("/v1/routes")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("0")))
                .andExpect(status().isOk());

        ArgumentCaptor<Route> captor = ArgumentCaptor.forClass(Route.class);
        // 无 bindings/pluginIds 时 toBindings 返回 null —— any() 才匹配 null（anyList 不匹配）
        verify(routeService).createRouteWithBindings(captor.capture(), any(), any());
        assertEquals(0, captor.getValue().getSortOrder(), "sortOrder=0 必须原样落库");
    }

    /** POST sortOrder=-1 仍拒收（下限放宽到 0，负数照拒）：10100 + sort_order/OUT_OF_RANGE。
     *  字段级清单在信封 {@code error[]}（ApiResponse.fail(code, List&lt;ApiError&gt;) 单数键）。 */
    @Test
    void createRouteRejectsNegativeSortOrderWithFieldError() throws Exception {
        mockMvc.perform(post("/v1/routes")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("-1")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value(10100))
                .andExpect(jsonPath("$.error[0].field").value("sort_order"))
                .andExpect(jsonPath("$.error[0].code").value("OUT_OF_RANGE"))
                .andExpect(jsonPath("$.error[0].message").value("排序值最小为 0"));
    }

    /** PATCH sortOrder=-1 同口径拒收（PATCH 早已是 @Min(0)，负数仍拒——本例防回归钉）。 */
    @Test
    void patchRouteRejectsNegativeSortOrderWithFieldError() throws Exception {
        mockMvc.perform(patch("/v1/routes/1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sort_order\":-1}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value(10100))
                .andExpect(jsonPath("$.error[0].field").value("sort_order"))
                .andExpect(jsonPath("$.error[0].code").value("OUT_OF_RANGE"));
    }

    private void whenCreateSucceeds() {
        org.mockito.Mockito.when(routeService.createRouteWithBindings(any(Route.class),
                any(), any())).thenAnswer(inv -> inv.getArgument(0, Route.class));
    }
}
