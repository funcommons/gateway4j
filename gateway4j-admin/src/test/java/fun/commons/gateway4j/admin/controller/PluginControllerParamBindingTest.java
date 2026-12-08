package fun.commons.gateway4j.admin.controller;

import fun.commons.gateway4j.admin.service.BuiltinPluginTypeService;
import fun.commons.gateway4j.admin.service.PluginService;
import fun.commons.gateway4j.admin.service.PluginUploadService;
import fun.commons.gateway4j.admin.service.SharedChainService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * P4f-2 T 步（RED）：GET /v1/plugins 查询参数 snake_case 绑定回归钉。
 *
 * <p>缺陷（契约 §4.5 P4e 行）：全站调用方/契约发 snake_case（plugin_type/page_size），
 * PluginController listPlugins 的 @RequestParam 形参为 camelCase（pluginType/pageSize）
 * 且无显式 name=，Spring 按形参名绑定 → snake_case 实参绑不上 → null → Service 过滤静默失效
 * （三类型查询返回同一页，total 恒 32 首页掺杂）。</p>
 *
 * <p>既有 PluginControllerTest 为 @InjectMocks 直调 controller 方法，绕过 HTTP 绑定层，抓不到本缺陷；
 * 本测试走 standalone MockMvc 真实经过 RequestParam 绑定，再以 Mockito verify 捕获 Service 实参。
 * 修复方向：@RequestParam 显式 name="plugin_type"（page_size 同理）。</p>
 *
 * <p>S23-B4a 增补：行模型去相位后的<b>入参兼容钉</b>——GET /v1/plugins 与
 * GET /v1/plugins/global 不再声明 plugin_phase 参数、PUT /v1/plugins/global/sort 的
 * body 只认 plugin_ids；旧客户端多带的 query 参数 / JSON 属性必须被静默忽略仍回 200
 * （Spring 默认行为，不写显式「忽略」分支）。</p>
 */
class PluginControllerParamBindingTest {

    private PluginService pluginService;
    private PluginUploadService pluginUploadService;
    private SharedChainService sharedChainService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        pluginService = mock(PluginService.class);
        pluginUploadService = mock(PluginUploadService.class);
        sharedChainService = mock(SharedChainService.class);
        PluginController controller = new PluginController(pluginService,
                mock(BuiltinPluginTypeService.class), pluginUploadService, sharedChainService);
        // 生产环境 Jackson 全局 snake_case 命名（framework4j 契约：plugin_ids 等下划线
        // 请求体绑定 camelCase record 组件）+ 忽略未知属性（Boot 缺省）——standalone
        // MockMvc 必须换上同一形态的 converter，否则 body 走 camelCase 缺省绑不上
        com.fasterxml.jackson.databind.ObjectMapper snakeCaseMapper =
                new com.fasterxml.jackson.databind.ObjectMapper()
                        .setPropertyNamingStrategy(
                                com.fasterxml.jackson.databind.PropertyNamingStrategies.SNAKE_CASE)
                        .configure(com.fasterxml.jackson.databind.DeserializationFeature
                                .FAIL_ON_UNKNOWN_PROPERTIES, false);
        org.springframework.http.converter.json.MappingJackson2HttpMessageConverter converter =
                new org.springframework.http.converter.json.MappingJackson2HttpMessageConverter(
                        snakeCaseMapper);
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setMessageConverters(converter)
                .build();
    }

    @Test
    void listPluginsBindsSnakeCasePluginType() throws Exception {
        mockMvc.perform(get("/v1/plugins").param("plugin_type", "BUILTIN"))
                .andExpect(status().isOk());

        // 修复前：Controller 绑 camelCase pluginType → 收到 null → verify 失败（RED）
        verify(pluginService).listPlugins(1, 20, "BUILTIN", null, null, null);
    }

    @Test
    void listPluginsBindsSnakeCasePageSize() throws Exception {
        mockMvc.perform(get("/v1/plugins").param("page_size", "50"))
                .andExpect(status().isOk());

        // 修复前：page_size 绑不上 → 恒落默认 20 → verify 失败（RED）
        verify(pluginService).listPlugins(1, 50, null, null, null, null);
    }

    /**
     * S23-B4a 入参兼容钉：旧客户端仍带 plugin_phase=PRE → 参数不再声明（行模型去相位），
     * Spring 忽略未知 query 参数 → 仍 200，且不影响其余过滤（plugin_type 照常到达）。
     */
    @Test
    void legacyPluginPhaseQueryParamIsIgnoredStillOk() throws Exception {
        mockMvc.perform(get("/v1/plugins")
                        .param("plugin_phase", "PRE")
                        .param("plugin_type", "JAR"))
                .andExpect(status().isOk());

        verify(pluginService).listPlugins(1, 20, "JAR", null, null, null);
    }

    /**
     * S23-B4a 入参兼容钉：GET /v1/plugins/global 带 plugin_phase → 仍 200（已废弃端点；
     * S24-B2b 起别名透传 global-chain 的 chain，由 SharedChainService.listChain 承担）。
     */
    @Test
    void legacyGlobalEndpointPluginPhaseParamIsIgnoredStillOk() throws Exception {
        mockMvc.perform(get("/v1/plugins/global").param("plugin_phase", "PRE"))
                .andExpect(status().isOk());

        verify(sharedChainService).listChain();
    }

    /** S23-B4a 入参兼容钉：PUT /v1/plugins/global/sort body 里多带的 plugin_phase 被忽略，
     * plugin_ids 照常到达（snake_case 绑定）。S24-B2b：委托 SharedChainService.sortByPluginIds。 */
    @Test
    void globalSortBodyIgnoresLegacyPluginPhaseAndBindsPluginIds() throws Exception {
        mockMvc.perform(put("/v1/plugins/global/sort")
                        .contentType("application/json")
                        .content("{\"plugin_phase\":\"PRE\",\"plugin_ids\":[\"5\",\"3\"]}"))
                .andExpect(status().isOk());

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Long>> captor = ArgumentCaptor.forClass(List.class);
        verify(sharedChainService).sortByPluginIds(captor.capture());
        assertEquals(List.of(5L, 3L), captor.getValue(), "plugin_ids 照常绑定（snake_case 透传）");
    }

    @Test
    void listPluginsWithoutParamsKeepsDefaults() throws Exception {
        mockMvc.perform(get("/v1/plugins"))
                .andExpect(status().isOk());

        // 防回归：不传参数 → (1, 20, null…) 默认语义不变（本用例修复前后均应绿）
        verify(pluginService).listPlugins(1, 20, null, null, null, null);
    }

    /**
     * S24-B2a 入参兼容钉：GET /v1/plugins?scope=GLOBAL 旧参数被 Spring 忽略（参数不再
     * 声明）→ 仍 200，且 service 收不到任何 scope 过滤（第 4 参已换 placement）。
     */
    @Test
    void legacyScopeQueryParamIsIgnoredStillOk() throws Exception {
        mockMvc.perform(get("/v1/plugins")
                        .param("plugin_type", "JAR")
                        .param("scope", "GLOBAL"))
                .andExpect(status().isOk());

        verify(pluginService).listPlugins(1, 20, "JAR", null, null, null);
    }

    /** S24-B2a：placement=SHARED 新参数照常绑定（第 4 参）。 */
    @Test
    void listPluginsBindsPlacementFilter() throws Exception {
        mockMvc.perform(get("/v1/plugins")
                        .param("plugin_type", "BUILTIN")
                        .param("placement", "SHARED"))
                .andExpect(status().isOk());

        verify(pluginService).listPlugins(1, 20, "BUILTIN", "SHARED", null, null);
    }

    /** Jackson 默认忽略未知 JSON 属性的契约钉：创建 body 带 plugin_phase 仍 200 创建成功
     * （Ticket §3「不要显式写忽略分支」——用 MockMvc 把这一点钉住）。 */
    @Test
    void createPluginBodyWithLegacyPluginPhaseStillBinds() throws Exception {
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .post("/v1/plugins")
                        .contentType("application/json")
                        .content("{\"plugin_name\":\"n\",\"plugin_id\":\"n-id\",\"plugin_type\":\"JAR\","
                                + "\"plugin_phase\":\"PRE\"}"))
                .andExpect(status().isOk());

        ArgumentCaptor<fun.commons.gateway4j.common.model.Plugin> captor =
                ArgumentCaptor.forClass(fun.commons.gateway4j.common.model.Plugin.class);
        verify(pluginService).createPlugin(captor.capture(), org.mockito.ArgumentMatchers.isNull(),
                org.mockito.ArgumentMatchers.isNull());
        fun.commons.gateway4j.common.model.Plugin saved = captor.getValue();
        assertEquals("n-id", saved.getPluginId());
        assertEquals("JAR", saved.getPluginType());
        // plugin_phase / scope / sort_order 在实体与请求 record 上均已无字段（编译期保证）；
        // 此处只钉旧属性不破坏其余字段的绑定
    }

    /**
     * S24-B2a 入参兼容钉：PATCH body 只带 scope / sort_order（旧客户端形态）→ 这些属性
     * 被忽略后 record 全 null → 10100「至少提供一个字段」。容器内该 ApiException 由
     * framework4j GlobalExceptionHandler 转 HTTP 200 + 信封；本 standalone MockMvc
     * 无 advice → 异常裸穿，解包断言 10100（红 = 200 放行）。
     */
    @Test
    void patchBodyWithOnlyLegacyScopeAndSortOrderIsRejected() {
        try {
            mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                            .patch("/v1/plugins/1")
                            .contentType("application/json")
                            .content("{\"scope\":\"ROUTE\",\"sort_order\":3}"))
                    .andExpect(status().isInternalServerError());
            org.junit.jupiter.api.Assertions.fail("旧形态 PATCH body（只带 scope/sort_order）必须被拒收");
        } catch (Exception expected) {
            fun.commons.framework4j.web.ApiException cause = (fun.commons.framework4j.web.ApiException)
                    org.assertj.core.api.Assertions.assertThat(expected.getCause())
                            .isInstanceOf(fun.commons.framework4j.web.ApiException.class)
                            .actual();
            org.junit.jupiter.api.Assertions.assertEquals(10100, cause.getCode(),
                    "至少一个字段校验 → PARAM_ERROR(10100)");
            org.junit.jupiter.api.Assertions.assertTrue(cause.getMessage().contains("至少提供一个字段"),
                    cause.getMessage());
        }
    }

    /**
     * S23-B4a 入参兼容钉（第 4 钉 / 契约表 upload 行）：JAR 上传 multipart 里旧客户端
     * 多带的 plugin_phase / scope 表单字段被 Spring 忽略 → 仍 200，其余字段照常绑定
     * （uploadJar 新签名无相位 / 作用域参数，编译期保证不会落库）。
     */
    @Test
    void uploadJarMultipartWithLegacyPluginPhasePartIsIgnoredStillOk() throws Exception {
        org.springframework.mock.web.MockMultipartFile file =
                new org.springframework.mock.web.MockMultipartFile(
                        "file", "plugin.jar", "application/java-archive", new byte[]{1, 2, 3});
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .multipart("/v1/plugins/upload-jar")
                        .file(file)
                        .param("plugin_name", "n")
                        .param("plugin_id", "n-id3")
                        .param("plugin_phase", "PRE")
                        .param("scope", "ROUTE"))
                .andExpect(status().isOk());

        ArgumentCaptor<org.springframework.web.multipart.MultipartFile> fileCaptor =
                ArgumentCaptor.forClass(org.springframework.web.multipart.MultipartFile.class);
        verify(pluginUploadService).uploadJar(fileCaptor.capture(),
                org.mockito.ArgumentMatchers.eq("n"),
                org.mockito.ArgumentMatchers.eq("n-id3"),
                org.mockito.ArgumentMatchers.isNull(),
                org.mockito.ArgumentMatchers.isNull());
        assertEquals("plugin.jar", fileCaptor.getValue().getOriginalFilename(),
                "file part 照常到达（多带的 plugin_phase / scope 表单字段不破坏绑定）");
    }
}
