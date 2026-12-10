package fun.commons.gateway4j.admin.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import fun.commons.framework4j.api.ApiCode;
import fun.commons.framework4j.web.ApiException;
import fun.commons.gateway4j.admin.service.UiLayoutService;
import fun.commons.gateway4j.admin.web.AdminGlobalExceptionHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * S27-B1 T 步（RED）：UI 布局三端点的 HTTP 层钉（票面「Controller 测试」段）——
 * 三个方法的信封形状（ApiResponse 6 字段口径，ADR-018 新端点必须信封）、
 * 路径变量 key 校验失败的信封与码（10100 纯入参，校验先于 Service）。
 *
 * <p>写法照 {@link RouteControllerSortOrderValidationTest}（standalone MockMvc +
 * {@link AdminGlobalExceptionHandler} + SNAKE_CASE ObjectMapper 复刻容器全局策略）。</p>
 */
class UiLayoutControllerTest {

    private UiLayoutService uiLayoutService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        uiLayoutService = mock(UiLayoutService.class);
        UiLayoutController controller = new UiLayoutController(uiLayoutService);
        ObjectMapper snakeCase = new ObjectMapper()
                .setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE);
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new AdminGlobalExceptionHandler())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(snakeCase))
                .build();
    }

    /** 服务层记录形状夹具（与 UiLayoutService 记录组装同形，version 已字符串化）。 */
    private static Map<String, Object> record(String layoutJson, String version, String updatedBy) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("layout_key", "route-topology");
        try {
            data.put("layout", new ObjectMapper().readTree(layoutJson));
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        data.put("version", version);
        data.put("updated_by", updatedBy);
        data.put("updated_at", "2026-12-10T10:00:00+08:00");
        return data;
    }

    // ------------------------------------------------------------------
    // 信封形状（GET / PATCH / DELETE）
    // ------------------------------------------------------------------

    @Test
    void getReturnsEnvelopeWithDataShape() throws Exception {
        when(uiLayoutService.get("route-topology")).thenReturn(
                record("{\"v\":1,\"positions\":{\"route:1\":{\"x\":10,\"y\":20}}}", "3", "alice"));

        mockMvc.perform(get("/v1/ui/layouts/route-topology"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.layout_key").value("route-topology"))
                .andExpect(jsonPath("$.data.layout.v").value(1))
                .andExpect(jsonPath("$.data.layout.positions['route:1'].x").value(10))
                .andExpect(jsonPath("$.data.version").value("3"))
                .andExpect(jsonPath("$.data.updated_by").value("alice"))
                .andExpect(jsonPath("$.data.updated_at").value("2026-12-10T10:00:00+08:00"));
    }

    @Test
    void getMissingRecordReturnsDefaultEmptyShapeInEnvelope() throws Exception {
        when(uiLayoutService.get("route-topology")).thenReturn(record(
                "{\"v\":1,\"positions\":{}}", "0", null));

        mockMvc.perform(get("/v1/ui/layouts/route-topology"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.layout.positions").isEmpty())
                .andExpect(jsonPath("$.data.version").value("0"));
    }

    @Test
    void patchDelegatesPositionsNodeToService() throws Exception {
        when(uiLayoutService.patch(eq("route-topology"),
                org.mockito.ArgumentMatchers.any())).thenReturn(
                record("{\"v\":1,\"positions\":{\"route:1\":{\"x\":1,\"y\":2}}}", "1", "alice"));

        mockMvc.perform(patch("/v1/ui/layouts/route-topology")
                        .contentType("application/json")
                        .content("{\"positions\":{\"route:1\":{\"x\":1,\"y\":2}}}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.version").value("1"));

        ArgumentCaptor<com.fasterxml.jackson.databind.JsonNode> captor =
                ArgumentCaptor.forClass(com.fasterxml.jackson.databind.JsonNode.class);
        verify(uiLayoutService).patch(eq("route-topology"), captor.capture());
        assertEquals("{\"route:1\":{\"x\":1,\"y\":2}}",
                captor.getValue().path("positions").toString(),
                "Service 收到完整 body（positions 对象节点原样）");
    }

    @Test
    void deleteDelegatesAndReturnsEmptyRecord() throws Exception {
        when(uiLayoutService.reset("route-topology")).thenReturn(
                record("{\"v\":1,\"positions\":{}}", "0", null));

        mockMvc.perform(delete("/v1/ui/layouts/route-topology"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.version").value("0"))
                .andExpect(jsonPath("$.data.layout.positions").isEmpty());

        verify(uiLayoutService).reset("route-topology");
    }

    // ------------------------------------------------------------------
    // 路径变量 key 校验：失败 → 10100 信封，Service 不被触碰
    // ------------------------------------------------------------------

    @Test
    void invalidKeyIsRejectedWith10100OnAllThreeMethods() throws Exception {
        // 单段、URL 安全的非法键（大写 / 首字符非字母数字 / 点 / 冒号 / 超长 41）
        String[] badKeys = {"Top", "_lead", "-lead", "a.b", "bad:key", "a".repeat(41)};
        for (String bad : badKeys) {
            mockMvc.perform(get("/v1/ui/layouts/" + bad))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.success").value(false))
                    .andExpect(jsonPath("$.code").value(10100))
                    .andExpect(jsonPath("$.data").value(org.hamcrest.Matchers.nullValue()));
            mockMvc.perform(patch("/v1/ui/layouts/" + bad)
                            .contentType("application/json").content("{\"positions\":{}}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(10100));
            mockMvc.perform(delete("/v1/ui/layouts/" + bad))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(10100));
        }
        verifyNoInteractions(uiLayoutService);
    }

    @Test
    void keyBoundariesAreAccepted() throws Exception {
        when(uiLayoutService.get(org.mockito.ArgumentMatchers.anyString()))
                .thenReturn(record("{\"v\":1,\"positions\":{}}", "0", null));

        // 40 字符（上限）与单字符（下限）都要放行
        mockMvc.perform(get("/v1/ui/layouts/" + "a".repeat(40)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));
        mockMvc.perform(get("/v1/ui/layouts/a"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));
    }

    // ------------------------------------------------------------------
    // Service 抛出的校验失败经全局处理器转失败信封（10100，data = null）
    // ------------------------------------------------------------------

    @Test
    void serviceValidationFailureBecomesFailureEnvelope() throws Exception {
        when(uiLayoutService.patch(eq("route-topology"), org.mockito.ArgumentMatchers.any()))
                .thenThrow(new ApiException(ApiCode.PARAM_ERROR, "positions 必须是 JSON 对象"));

        mockMvc.perform(patch("/v1/ui/layouts/route-topology")
                        .contentType("application/json")
                        .content("{\"positions\":[1,2]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value(10100));

        assertTrue(true, "到达此处即代表异常未被裸抛（GlobalExceptionHandler 兜住）");
    }
}
