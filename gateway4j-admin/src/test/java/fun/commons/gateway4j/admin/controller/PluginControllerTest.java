package fun.commons.gateway4j.admin.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import fun.commons.framework4j.web.ApiException;
import fun.commons.gateway4j.admin.service.BuiltinPluginTypeService;
import fun.commons.gateway4j.admin.service.PluginService;
import fun.commons.gateway4j.admin.service.PluginUploadService;
import fun.commons.gateway4j.admin.service.SharedChainService;
import fun.commons.gateway4j.common.model.Plugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockMultipartFile;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PluginControllerTest {

    @Mock private PluginService pluginService;
    @Mock private BuiltinPluginTypeService builtinPluginTypeService;
    @Mock private PluginUploadService pluginUploadService;
    @Mock private SharedChainService sharedChainService;
    @InjectMocks private PluginController controller;

    @Test
    void listPlugins() {
        Page<Plugin> page = new Page<>(1, 20);
        when(pluginService.listPlugins(1, 20, null, null, null, null)).thenReturn(page);

        var result = controller.listPlugins(1, 20, null, null, null, null);
        assertNotNull(result);
        assertEquals(0, result.getCode());
        assertEquals(page, result.getData());
        verify(pluginService).listPlugins(1, 20, null, null, null, null);
    }

    /** S24-B2a：placement 过滤参数原样透传（SHARED / ROUTE / NONE 由 service 翻译成子查询）。 */
    @Test
    void listPluginsPassesPlacementThrough() {
        Page<Plugin> page = new Page<>(1, 20);
        when(pluginService.listPlugins(1, 20, null, "SHARED", null, null)).thenReturn(page);

        controller.listPlugins(1, 20, null, "SHARED", null, null);
        verify(pluginService).listPlugins(1, 20, null, "SHARED", null, null);
    }

    /** S24-B2a：placement 其它值 → 10100（SHARED / ROUTE / NONE 三态白名单）。 */
    @Test
    void listPluginsRejectsUnknownPlacementWith10100() {
        ApiException e = assertThrows(ApiException.class,
                () -> controller.listPlugins(1, 20, null, "GLOBAL", null, null));
        assertEquals(10100, e.getCode());
        assertTrue(e.getMessage().contains("placement"), e.getMessage());
        verify(pluginService, never()).listPlugins(anyInt(), anyInt(), any(), any(), any(), any());
    }

    @Test
    void listPluginsWithKeyword() {
        Page<Plugin> page = new Page<>(1, 20);
        when(pluginService.listPlugins(1, 20, null, null, null, "rate")).thenReturn(page);

        controller.listPlugins(1, 20, null, null, null, "rate");
        verify(pluginService).listPlugins(1, 20, null, null, null, "rate");
    }

    @Test
    void listPluginsPageSizeCappedAt100() {
        Page<Plugin> page = new Page<>(1, 100);
        when(pluginService.listPlugins(1, 100, null, null, null, null)).thenReturn(page);

        controller.listPlugins(1, 200, null, null, null, null);
        verify(pluginService).listPlugins(1, 100, null, null, null, null);
    }

    /** S24-B2a：创建请求无 scope / sort_order（旧客户端多带的 JSON 属性由 Jackson 忽略）。 */
    @Test
    void createPlugin() {
        Plugin plugin = Plugin.builder().id(1L).pluginName("test").pluginId("test-id").build();
        when(pluginService.createPlugin(any(Plugin.class), any(), any())).thenReturn(plugin);

        PluginController.PluginCreateRequest request = new PluginController.PluginCreateRequest(
                "test", "test-id", "BUILTIN", "{}", null, null, null);
        Plugin result = controller.createPlugin(request);
        assertNotNull(result);
    }

    @Test
    void getPluginDetail() {
        // 契约缺口修复：前端 plugins.ts getPlugin(id)（编辑页生产调用）
        Map<String, Object> detail = Map.of(
                "id", "1",
                "plugin_name", "groovy-x",
                "script_content", "def x = 1");
        when(pluginService.getPluginDetail(1L)).thenReturn(detail);

        Map<String, Object> result = controller.getPlugin(1L);
        assertEquals("groovy-x", result.get("plugin_name"));
        assertEquals("def x = 1", result.get("script_content"));
        verify(pluginService).getPluginDetail(1L);
    }

    /**
     * S18-B7 打回：全空 PATCH（camelCase body 不绑全局 snake_case 契约时表现等价于
     * 「一个字段都没带」）此前会一路打到 updateById，全 null 更新在库上崩出
     * 500/10001「系统繁忙」。必须 10100 + 可读文案，且零写库。
     * S24-B2a：sort_order 不再是可更新字段——旧客户端「只带 sort_order」的 PATCH
     * body（其余属性 Jackson 忽略）绑定出的就是全 null record，走同一条 10100 拒绝。
     */
    @Test
    void updatePluginWithNoFieldsIsRejected10100WithoutWrite() {
        PluginController.PluginUpdateRequest request = new PluginController.PluginUpdateRequest(
                null, null, null, null);
        ApiException e = assertThrows(ApiException.class, () -> controller.updatePlugin(1L, request));
        assertEquals(10100, e.getCode());
        assertTrue(e.getMessage().contains("至少提供一个字段"), e.getMessage());
        verify(pluginService, never()).updatePlugin(any(Plugin.class), any());
    }

    @Test
    void updatePlugin() {
        Plugin existing = Plugin.builder().id(1L).pluginName("old").build();
        when(pluginService.getById(1L)).thenReturn(existing);

        PluginController.PluginUpdateRequest request = new PluginController.PluginUpdateRequest(
                "new-name", null, null, null);
        Plugin result = controller.updatePlugin(1L, request);
        verify(pluginService).updatePlugin(any(Plugin.class), eq(null));
    }

    @Test
    void updatePluginPassesScriptContentThrough() {
        // P2-1：PATCH 请求里的 script_content 透传到 service（落 gw_plugin_groovy）
        Plugin existing = Plugin.builder().id(1L).pluginName("g").pluginType("GROOVY").build();
        when(pluginService.getById(1L)).thenReturn(existing);

        PluginController.PluginUpdateRequest request = new PluginController.PluginUpdateRequest(
                null, null, null, "def y = 2");
        controller.updatePlugin(1L, request);
        verify(pluginService).updatePlugin(any(Plugin.class), eq("def y = 2"));
    }

    /**
     * S18-B7 部分更新语义：PATCH 只带 remark 时，未带的字段一律不得写库——
     * new Plugin() 会注入 Lombok @Builder.Default（status=DISABLED、config="{}"、
     * config_version=0），MyBatis-Plus null-skip 挡不住非 null 默认值 → 只改备注会把
     * ENABLED 插件静默翻成 DISABLED。未带字段必须为 null 交给 updateById 跳过
     * （与 RouteController PATCH 同款抵消手法）。S24-B2a：scope / sort_order 已随列删除。
     */
    @Test
    void updatePluginWithOnlyRemarkLeavesEveryOtherFieldUntouched() {
        Plugin existing = Plugin.builder().id(1L).pluginName("g")
                .status("ENABLED").config("{\"k\":1}")
                .configVersion(7L).build();
        when(pluginService.getById(1L)).thenReturn(existing);

        PluginController.PluginUpdateRequest request = new PluginController.PluginUpdateRequest(
                null, null, "只改备注", null);
        controller.updatePlugin(1L, request);

        org.mockito.ArgumentCaptor<Plugin> captor = org.mockito.ArgumentCaptor.forClass(Plugin.class);
        verify(pluginService).updatePlugin(captor.capture(), eq(null));
        Plugin patched = captor.getValue();
        assertEquals(1L, patched.getId());
        assertEquals("只改备注", patched.getRemark(), "携带的 remark 照常更新");
        assertNull(patched.getStatus(), "未带 status 不得写库（不得被 @Builder.Default 翻成 DISABLED）");
        assertNull(patched.getConfig(), "未带 config 不得写库");
        assertNull(patched.getConfigVersion(), "未带 config_version 不得写库");
        assertNull(patched.getPluginName(), "未带 plugin_name 不得写库");
    }

    @Test
    void deletePlugin() {
        controller.deletePlugin(1L);
        verify(pluginService).deletePlugin(1L);
    }

    @Test
    void enablePlugin() {
        Plugin plugin = Plugin.builder().id(1L).status("ENABLED").build();
        when(pluginService.enablePlugin(1L)).thenReturn(plugin);

        Plugin result = controller.enablePlugin(1L);
        assertEquals("ENABLED", result.getStatus());
    }

    @Test
    void disablePlugin() {
        Plugin plugin = Plugin.builder().id(1L).status("DISABLED").build();
        when(pluginService.disablePlugin(1L)).thenReturn(plugin);

        Plugin result = controller.disablePlugin(1L);
        assertEquals("DISABLED", result.getStatus());
    }

    /** S24-B2b：/global（Deprecated 别名）返回 global-chain 的 chain 列表（不再返回 List&lt;Plugin&gt;）。S24-B3 方法改名 listGlobalChainAlias（过渡取数读方法已删）。 */
    @Test
    void listGlobalChainAlias() {
        List<Map<String, Object>> chain = List.of(Map.of("binding_id", "100"));
        when(sharedChainService.listChain()).thenReturn(chain);
        List<Map<String, Object>> result = controller.listGlobalChainAlias();
        assertEquals(chain, result, "别名端点透传 global-chain 的 chain");
        verify(sharedChainService).listChain();
    }

    /** S24-B2b：/global/sort（Deprecated 别名）按行主键找共享段位置重排（委托 SharedChainService）。 */
    @Test
    void sortGlobalPlugins() {
        PluginController.GlobalSortRequest request = new PluginController.GlobalSortRequest(
                List.of(1L, 2L));
        controller.sortGlobalPlugins(request);
        verify(sharedChainService).sortByPluginIds(List.of(1L, 2L));
        verifyNoInteractions(pluginService);
    }

    // ------------------------------------------------------------------
    // S24-B2b：共享段（global-chain）五端点
    // ------------------------------------------------------------------

    /** GET /v1/plugins/global-chain → ApiResponse 信封，data = {chain: [...]}。 */
    @Test
    void listGlobalChainReturnsEnvelopeWithChainItems() {
        List<Map<String, Object>> chain = List.of(Map.of("binding_id", "100"));
        when(sharedChainService.listChain()).thenReturn(chain);

        var result = controller.listGlobalChain();
        assertEquals(0, result.getCode(), "统一 ApiResponse 信封（code=0）");
        assertSame(chain, result.getData().get("chain"), "data.chain = 位置 item 列表");
        verify(sharedChainService).listChain();
    }

    /** POST /v1/plugins/global-chain：body {plugin_id, binding_config?} 透传，data = 新建 item。 */
    @Test
    void placeGlobalDelegatesAndReturnsItem() {
        Map<String, Object> item = Map.of("binding_id", "200");
        when(sharedChainService.placePlugin(5L, "{\"a\":1}")).thenReturn(item);

        var result = controller.placeGlobal(
                new PluginController.GlobalPlaceRequest(5L, "{\"a\":1}"));
        assertEquals(0, result.getCode());
        assertEquals(item, result.getData());
        verify(sharedChainService).placePlugin(5L, "{\"a\":1}");
    }

    /** POST 缺省 binding_config：null 原样透传（缺省 {} 归一在 service）。 */
    @Test
    void placeGlobalPassesNullConfigThrough() {
        Map<String, Object> item = Map.of("binding_id", "201");
        when(sharedChainService.placePlugin(5L, null)).thenReturn(item);

        var result = controller.placeGlobal(new PluginController.GlobalPlaceRequest(5L, null));
        assertEquals(item, result.getData());
        verify(sharedChainService).placePlugin(5L, null);
    }

    /** PUT /v1/plugins/global-chain/{bindingId}：{binding_config?, sort_order?} 透传，data = 更新后 item。 */
    @Test
    void updateGlobalPlacementDelegates() {
        Map<String, Object> item = Map.of("binding_id", "200");
        when(sharedChainService.updatePosition(200L, "{\"a\":1}", 2)).thenReturn(item);

        var result = controller.updateGlobalPlacement(200L,
                new PluginController.GlobalPlacementUpdateRequest("{\"a\":1}", 2));
        assertEquals(0, result.getCode());
        assertEquals(item, result.getData());
        verify(sharedChainService).updatePosition(200L, "{\"a\":1}", 2);
    }

    /** DELETE /v1/plugins/global-chain/{bindingId}：委托移出位置，回空数据信封。 */
    @Test
    void removeGlobalPlacementDelegates() {
        var result = controller.removeGlobalPlacement(200L);
        assertEquals(0, result.getCode());
        verify(sharedChainService).removePosition(200L);
    }

    /** PUT /v1/plugins/global-chain/sort：{binding_ids} 透传，回空数据信封。 */
    @Test
    void sortGlobalChainDelegates() {
        var result = controller.sortGlobalChain(
                new PluginController.SharedChainSortRequest(List.of(3L, 1L)));
        assertEquals(0, result.getCode());
        verify(sharedChainService).sort(List.of(3L, 1L));
    }

    @Test
    void listBuiltinTypes() {
        when(builtinPluginTypeService.listTypes()).thenReturn(List.of(Map.of("plugin_id", "jwt")));
        List<Map<String, Object>> result = controller.listBuiltinTypes();
        assertEquals(1, result.size());
        verify(builtinPluginTypeService).listTypes();
    }

    @Test
    void getBuiltinSchema() {
        when(builtinPluginTypeService.getSchema("jwt")).thenReturn(Map.of("plugin_id", "jwt"));
        Map<String, Object> result = controller.getBuiltinSchema("jwt");
        assertEquals("jwt", result.get("plugin_id"));
        verify(builtinPluginTypeService).getSchema("jwt");
    }

    @Test
    void validateConfig() {
        when(builtinPluginTypeService.validateConfig("jwt", "{}"))
                .thenReturn(Map.of("is_valid", true, "errors", List.of()));
        Map<String, Object> result = controller.validateConfig(
                new PluginController.ValidateConfigRequest("jwt", "{}"));
        assertEquals(true, result.get("is_valid"));
        verify(builtinPluginTypeService).validateConfig("jwt", "{}");
    }

    /** S24-B2a：upload-jar 去 scope 表单参数（旧客户端多带的 multipart 字段由 Spring 忽略）。 */
    @Test
    void uploadJar() {
        MockMultipartFile file = new MockMultipartFile("file", "plugin.jar", "application/java-archive",
                "fake-jar".getBytes());
        Plugin plugin = Plugin.builder().id(1L).pluginId("my-plugin").pluginType("JAR").build();
        when(pluginUploadService.uploadJar(any(), eq("my-plugin"), eq("my-plugin"),
                isNull(), isNull())).thenReturn(plugin);

        Plugin result = controller.uploadJar(file, "my-plugin", "my-plugin", null, null);
        assertEquals("JAR", result.getPluginType());
        verify(pluginUploadService).uploadJar(any(), eq("my-plugin"), eq("my-plugin"),
                isNull(), isNull());
    }

    @Test
    void validateGroovy() {
        when(pluginUploadService.validateGroovy("def x = 1"))
                .thenReturn(Map.of("is_valid", true, "error_line", 0, "error_message", ""));
        Map<String, Object> result = controller.validateGroovy(
                new PluginController.ValidateGroovyRequest("def x = 1"));
        assertEquals(true, result.get("is_valid"));
        verify(pluginUploadService).validateGroovy("def x = 1");
    }
}
