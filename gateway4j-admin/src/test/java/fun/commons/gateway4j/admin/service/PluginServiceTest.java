package fun.commons.gateway4j.admin.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import fun.commons.gateway4j.admin.mapper.PluginGroupItemMapper;
import fun.commons.gateway4j.admin.mapper.PluginGroovyMapper;
import fun.commons.gateway4j.common.mapper.PluginMapper;
import fun.commons.gateway4j.common.mapper.RoutePluginBindingMapper;
import fun.commons.gateway4j.common.exception.BusinessException;
import fun.commons.gateway4j.common.model.Plugin;
import fun.commons.gateway4j.common.model.PluginGroupItem;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.context.ApplicationEventPublisher;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PluginServiceTest {

    @Mock private PluginMapper pluginMapper;
    @Mock private PluginGroupItemMapper groupItemMapper;
    @Mock private PluginGroovyMapper groovyMapper;
    @Mock private RoutePluginBindingMapper bindingMapper;
    @Mock private ApplicationEventPublisher eventPublisher;

    private PluginService pluginService;

    private Plugin testPlugin;

    @BeforeEach
    void setUp() throws Exception {
        MockitoAnnotations.openMocks(this);
        pluginService = new PluginService(groupItemMapper, groovyMapper, bindingMapper, eventPublisher);
        setBaseMapper(pluginService, pluginMapper);

        // 纯单测无 MyBatis-Plus 启动流程：手动注册 Plugin 的 TableInfo，否则
        // S14-B6 断言 listPlugins wrapper 时 LambdaQueryWrapper 解析 Plugin::getPluginType
        // 报 "can not find lambda cache for this entity"（S14-B2 TopologyChainService /
        // RouteServiceTest 同坑同解）
        if (TableInfoHelper.getTableInfo(Plugin.class) == null) {
            TableInfoHelper.initTableInfo(
                    new MapperBuilderAssistant(new MybatisConfiguration(), ""), Plugin.class);
        }

        testPlugin = Plugin.builder()
                .id(1L).pluginName("test-plugin").pluginId("test-plugin-id")
                .pluginType("BUILTIN")
                .scope("ROUTE").status("DISABLED").sortOrder(0).config("{}")
                .build();
    }

    private void setBaseMapper(Object service, Object mapper) throws Exception {
        Field field = findField(service.getClass(), "baseMapper");
        field.setAccessible(true);
        field.set(service, mapper);
    }

    private Field findField(Class<?> clazz, String name) {
        for (Class<?> c = clazz; c != null; c = c.getSuperclass()) {
            try { return c.getDeclaredField(name); } catch (NoSuchFieldException e) { /* continue */ }
        }
        throw new RuntimeException("Field not found: " + name);
    }

    @Test
    void createPluginSuccess() {
        when(pluginMapper.selectCount(any(LambdaQueryWrapper.class))).thenReturn(0L);
        when(pluginMapper.insert(any(Plugin.class))).thenAnswer(invocation -> {
            Plugin p = invocation.getArgument(0);
            p.setId(1L);
            return 1;
        });

        Plugin result = pluginService.createPlugin(testPlugin, null, null);
        assertNotNull(result);
        verify(pluginMapper).insert(testPlugin);
    }

    /** S20-B1 错误码卫生：插件标识冲突 → PLUGIN_IDENTITY_CONFLICT(10617)，不再借 CONFIG_SYNC_FAILED(10605)。 */
    @Test
    void createPluginDuplicateIdThrows() {
        when(pluginMapper.selectCount(any(LambdaQueryWrapper.class))).thenReturn(1L);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> pluginService.createPlugin(testPlugin, null, null));
        assertEquals(10617, ex.getCode());
        assertTrue(ex.getMessage().contains("插件标识已存在"), ex.getMessage());
    }

    @Test
    void createGroupPluginWithMembers() {
        testPlugin.setPluginType("GROUP");
        when(pluginMapper.selectCount(any(LambdaQueryWrapper.class))).thenReturn(0L);
        when(pluginMapper.insert(any(Plugin.class))).thenAnswer(invocation -> {
            Plugin p = invocation.getArgument(0);
            p.setId(1L);
            return 1;
        });

        Plugin result = pluginService.createPlugin(testPlugin, List.of(2L, 3L), null);
        assertNotNull(result);
        verify(groupItemMapper, times(2)).insert(any(PluginGroupItem.class));
    }

    @Test
    void createGroupPluginWithoutMembersThrows() {
        testPlugin.setPluginType("GROUP");
        // S20-B4 错误码卫生：结构校验 → PARAM_ERROR(10100)，不再借 CONFIG_SYNC_FAILED(10605)
        fun.commons.framework4j.web.ApiException e = assertThrows(
                fun.commons.framework4j.web.ApiException.class,
                () -> pluginService.createPlugin(testPlugin, null, null));
        assertEquals(10100, e.getCode());
        assertEquals("分组插件必须包含至少一个成员", e.getMessage());
    }

    @Test
    void createPluginWithoutNameThrows() {
        testPlugin.setPluginName(null);
        // S20-B4 错误码卫生：必填缺失 → PARAM_MISSING(10101)，不再借 CONFIG_SYNC_FAILED(10605)
        fun.commons.framework4j.web.ApiException e = assertThrows(
                fun.commons.framework4j.web.ApiException.class,
                () -> pluginService.createPlugin(testPlugin, null, null));
        assertEquals(10101, e.getCode());
        assertEquals("插件名称不能为空", e.getMessage());
    }

    /** S20-B4：插件类型缺失落 PARAM_MISSING(10101)。 */
    @Test
    void createPluginWithoutTypeThrows() {
        Plugin noType = Plugin.builder().pluginName("n").pluginId("n-id").build();
        assertEquals(10101, assertThrows(fun.commons.framework4j.web.ApiException.class,
                () -> pluginService.createPlugin(noType, null, null)).getCode());
    }

    /**
     * S23-B4a：行模型去相位——创建不再要求阶段（gw_plugin.plugin_phase 列已删），
     * 不带任何阶段字段的插件照常落库。
     */
    @Test
    void createPluginWithoutPhaseSucceeds() {
        when(pluginMapper.selectCount(any(LambdaQueryWrapper.class))).thenReturn(0L);
        when(pluginMapper.insert(any(Plugin.class))).thenAnswer(invocation -> {
            Plugin p = invocation.getArgument(0);
            p.setId(1L);
            return 1;
        });

        Plugin noPhase = Plugin.builder().pluginName("n").pluginId("n-id").pluginType("JAR").build();
        assertNotNull(pluginService.createPlugin(noPhase, null, null));
        verify(pluginMapper).insert(noPhase);
    }

    @Test
    void createPluginWithoutPluginIdThrows() {
        testPlugin.setPluginId(null);
        // S20-B4 错误码卫生：必填缺失 → PARAM_MISSING(10101)
        fun.commons.framework4j.web.ApiException e = assertThrows(
                fun.commons.framework4j.web.ApiException.class,
                () -> pluginService.createPlugin(testPlugin, null, null));
        assertEquals(10101, e.getCode());
        assertEquals("插件标识不能为空", e.getMessage());
    }

    @Test
    void updatePluginSuccess() {
        when(pluginMapper.selectById(1L)).thenReturn(testPlugin);
        when(pluginMapper.updateById(any(Plugin.class))).thenReturn(1);

        Plugin update = new Plugin();
        update.setId(1L);
        update.setPluginName("updated-name");
        pluginService.updatePlugin(update);

        verify(pluginMapper).updateById(any(Plugin.class));
    }

    @Test
    void updatePluginNotFound() {
        when(pluginMapper.selectById(999L)).thenReturn(null);

        Plugin update = new Plugin();
        update.setId(999L);
        assertThrows(BusinessException.class, () -> pluginService.updatePlugin(update));
    }

    @Test
    void deleteBuiltinPluginThrows() {
        testPlugin.setPluginType("BUILTIN");
        when(pluginMapper.selectById(1L)).thenReturn(testPlugin);

        // S20-B4 错误码卫生：内置插件不可删除 → BUSINESS_RULE_ERROR(10106)（RbacService 同款），不再借 10605
        fun.commons.framework4j.web.ApiException e = assertThrows(
                fun.commons.framework4j.web.ApiException.class, () -> pluginService.deletePlugin(1L));
        assertEquals(10106, e.getCode());
        assertEquals("内置插件不可删除", e.getMessage());
    }

    @Test
    void deleteEnabledPluginThrows() {
        testPlugin.setPluginType("JAR");
        testPlugin.setStatus("ENABLED");
        when(pluginMapper.selectById(1L)).thenReturn(testPlugin);

        // S20-B4 错误码卫生：状态机违反 → STATE_CONFLICT(10402)，不再借 CONFIG_SYNC_FAILED(10605)
        fun.commons.framework4j.web.ApiException e = assertThrows(
                fun.commons.framework4j.web.ApiException.class, () -> pluginService.deletePlugin(1L));
        assertEquals(10402, e.getCode());
        assertEquals("启用中的插件不可删除，请先禁用", e.getMessage());
    }

    @Test
    void deleteDisabledJarPluginSuccess() {
        testPlugin.setPluginType("JAR");
        testPlugin.setStatus("DISABLED");
        when(pluginMapper.selectById(1L)).thenReturn(testPlugin);
        when(pluginMapper.deleteById(1L)).thenReturn(1);

        pluginService.deletePlugin(1L);
        verify(pluginMapper).deleteById(1L);
        verify(groupItemMapper).delete(any(LambdaQueryWrapper.class));
        verify(bindingMapper).delete(any(LambdaQueryWrapper.class));
    }

    @Test
    void enablePluginSuccess() {
        when(pluginMapper.selectById(1L)).thenReturn(testPlugin);
        when(pluginMapper.updateById(any(Plugin.class))).thenReturn(1);

        Plugin result = pluginService.enablePlugin(1L);
        assertEquals("ENABLED", result.getStatus());
    }

    @Test
    void enableAlreadyEnabledPluginThrows() {
        testPlugin.setStatus("ENABLED");
        when(pluginMapper.selectById(1L)).thenReturn(testPlugin);

        // S20-B4：已处目标状态 → STATE_CONFLICT(10402)
        fun.commons.framework4j.web.ApiException e = assertThrows(
                fun.commons.framework4j.web.ApiException.class, () -> pluginService.enablePlugin(1L));
        assertEquals(10402, e.getCode());
        assertEquals("插件已处于启用状态", e.getMessage());
    }

    @Test
    void disablePluginSuccess() {
        testPlugin.setStatus("ENABLED");
        when(pluginMapper.selectById(1L)).thenReturn(testPlugin);
        when(pluginMapper.updateById(any(Plugin.class))).thenReturn(1);

        Plugin result = pluginService.disablePlugin(1L);
        assertEquals("DISABLED", result.getStatus());
    }

    @Test
    void disableAlreadyDisabledPluginThrows() {
        when(pluginMapper.selectById(1L)).thenReturn(testPlugin);

        // S20-B4：已处目标状态 → STATE_CONFLICT(10402)
        fun.commons.framework4j.web.ApiException e = assertThrows(
                fun.commons.framework4j.web.ApiException.class, () -> pluginService.disablePlugin(1L));
        assertEquals(10402, e.getCode());
        assertEquals("插件已处于禁用状态", e.getMessage());
    }

    /** S23-B4a：排序新签名 sortGlobalPlugins(pluginIds)——单链一个 sort_order，无相位分段。 */
    @Test
    void sortGlobalPlugins() {
        Plugin p1 = Plugin.builder().id(1L).scope("GLOBAL").sortOrder(0).build();
        Plugin p2 = Plugin.builder().id(2L).scope("GLOBAL").sortOrder(1).build();

        when(pluginMapper.selectById(1L)).thenReturn(p1);
        when(pluginMapper.selectById(2L)).thenReturn(p2);
        when(pluginMapper.updateById(any(Plugin.class))).thenReturn(1);

        pluginService.sortGlobalPlugins(List.of(2L, 1L));

        assertEquals(0, p2.getSortOrder());
        assertEquals(1, p1.getSortOrder());
        verify(pluginMapper, times(2)).updateById(any(Plugin.class));
    }

    /**
     * S23-B4a：去 plugin_phase 必填校验后，缺 plugin_ids 的 body 不允许 NPE 成 500——
     * 与 sortBindings 同口径落 PARAM_ERROR(10100)（此前「{plugin_phase 仅剩}」形态走
     * 10101，现为 10100；语义化入参校验而非 NPE 兜底）。
     */
    @Test
    void sortGlobalPluginsRejectsNullOrBlankIds() {
        fun.commons.framework4j.web.ApiException nullIds = assertThrows(
                fun.commons.framework4j.web.ApiException.class,
                () -> pluginService.sortGlobalPlugins(null));
        assertEquals(10100, nullIds.getCode());
        assertTrue(nullIds.getMessage().contains("plugin_ids"), nullIds.getMessage());

        fun.commons.framework4j.web.ApiException emptyIds = assertThrows(
                fun.commons.framework4j.web.ApiException.class,
                () -> pluginService.sortGlobalPlugins(List.of()));
        assertEquals(10100, emptyIds.getCode());
        verify(pluginMapper, never()).updateById(any(Plugin.class));
    }

    @Test
    void getPluginDetailReturnsGroovyScriptContent() {
        // T0 契约缺口：GET /v1/plugins/{id} 须带 GROOVY 的 script_content
        Plugin groovyPlugin = Plugin.builder().id(7L).pluginName("g").pluginId("g-id")
                .pluginType("GROOVY").config("{}").build();
        when(pluginMapper.selectById(7L)).thenReturn(groovyPlugin);
        when(groovyMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(
                fun.commons.gateway4j.common.model.PluginGroovy.builder()
                        .pluginId(7L).scriptContent("def x = 1").scriptMd5("md5").build());

        Map<String, Object> detail = pluginService.getPluginDetail(7L);

        assertEquals("g", detail.get("plugin_name"));
        assertEquals("def x = 1", detail.get("script_content"));
        // S23-B4a：行模型去相位——详情里不再有 plugin_phase 键
        assertFalse(detail.containsKey("plugin_phase"), "实际: " + detail.keySet());
    }

    @Test
    void getPluginDetailNonGroovyOmitsScript() {
        when(pluginMapper.selectById(1L)).thenReturn(testPlugin);

        Map<String, Object> detail = pluginService.getPluginDetail(1L);

        assertFalse(detail.containsKey("script_content"));
        assertEquals("test-plugin", detail.get("plugin_name"));
    }

    @Test
    void getPluginDetailNotFoundThrows() {
        when(pluginMapper.selectById(404L)).thenReturn(null);
        assertThrows(BusinessException.class, () -> pluginService.getPluginDetail(404L));
    }

    // ==================== T2：写操作发布 ConfigChangeEvent（驱动 Redis 配置广播） ====================

    @Test
    void createPluginPublishesChangeEvent() {
        when(pluginMapper.selectCount(any(LambdaQueryWrapper.class))).thenReturn(0L);
        when(pluginMapper.insert(any(Plugin.class))).thenAnswer(invocation -> {
            Plugin p = invocation.getArgument(0);
            p.setId(1L);
            return 1;
        });

        pluginService.createPlugin(testPlugin, null, null);

        ArgumentCaptor<fun.commons.gateway4j.engine.config.event.ConfigChangeEvent> eventCaptor =
                ArgumentCaptor.forClass(fun.commons.gateway4j.engine.config.event.ConfigChangeEvent.class);
        verify(eventPublisher).publishEvent(eventCaptor.capture());
        assertEvent(eventCaptor.getValue(), "PLUGIN", 1L, "CREATE");
    }

    @Test
    void updatePluginPublishesChangeEvent() {
        when(pluginMapper.selectById(1L)).thenReturn(testPlugin);
        when(pluginMapper.updateById(any(Plugin.class))).thenReturn(1);

        Plugin update = new Plugin();
        update.setId(1L);
        update.setPluginName("updated-name");
        pluginService.updatePlugin(update);

        ArgumentCaptor<fun.commons.gateway4j.engine.config.event.ConfigChangeEvent> eventCaptor =
                ArgumentCaptor.forClass(fun.commons.gateway4j.engine.config.event.ConfigChangeEvent.class);
        verify(eventPublisher).publishEvent(eventCaptor.capture());
        assertEvent(eventCaptor.getValue(), "PLUGIN", 1L, "UPDATE");
    }

    @Test
    void deleteDisabledPluginPublishesChangeEvent() {
        testPlugin.setPluginType("JAR");
        testPlugin.setStatus("DISABLED");
        when(pluginMapper.selectById(1L)).thenReturn(testPlugin);
        when(pluginMapper.deleteById(1L)).thenReturn(1);

        pluginService.deletePlugin(1L);

        ArgumentCaptor<fun.commons.gateway4j.engine.config.event.ConfigChangeEvent> eventCaptor =
                ArgumentCaptor.forClass(fun.commons.gateway4j.engine.config.event.ConfigChangeEvent.class);
        verify(eventPublisher).publishEvent(eventCaptor.capture());
        assertEvent(eventCaptor.getValue(), "PLUGIN", 1L, "DELETE");
    }

    @Test
    void enableGlobalPluginPublishesGlobalPluginEvent() {
        testPlugin.setScope("GLOBAL");
        when(pluginMapper.selectById(1L)).thenReturn(testPlugin);
        when(pluginMapper.updateById(any(Plugin.class))).thenReturn(1);

        pluginService.enablePlugin(1L);

        ArgumentCaptor<fun.commons.gateway4j.engine.config.event.ConfigChangeEvent> eventCaptor =
                ArgumentCaptor.forClass(fun.commons.gateway4j.engine.config.event.ConfigChangeEvent.class);
        verify(eventPublisher).publishEvent(eventCaptor.capture());
        assertEvent(eventCaptor.getValue(), "GLOBAL_PLUGIN", 1L, "ENABLE");
    }

    private void assertEvent(fun.commons.gateway4j.engine.config.event.ConfigChangeEvent event,
                             String expectedConfigType, Long expectedId, String expectedChangeType) {
        assertEquals(expectedConfigType, event.getConfigType());
        assertEquals(expectedId, event.getConfigId());
        assertEquals(expectedChangeType, event.getChangeType());
    }

    // ==================== P2-1：GROOVY 脚本落库（gw_plugin_groovy） ====================

    @Test
    void createGroovyPluginPersistsScript() {
        // P2-1 数据丢失缺陷回归：plugin_type=GROOVY 时 script_content 必须落 gw_plugin_groovy
        testPlugin.setPluginType("GROOVY");
        when(pluginMapper.selectCount(any(LambdaQueryWrapper.class))).thenReturn(0L);
        when(pluginMapper.insert(any(Plugin.class))).thenAnswer(invocation -> {
            Plugin p = invocation.getArgument(0);
            p.setId(9L);
            return 1;
        });
        when(groovyMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(null);

        pluginService.createPlugin(testPlugin, null, "def greet() { 'hi' }");

        ArgumentCaptor<fun.commons.gateway4j.common.model.PluginGroovy> groovyCaptor =
                ArgumentCaptor.forClass(fun.commons.gateway4j.common.model.PluginGroovy.class);
        verify(groovyMapper).insert(groovyCaptor.capture());
        fun.commons.gateway4j.common.model.PluginGroovy saved = groovyCaptor.getValue();
        assertEquals(9L, saved.getPluginId());
        assertEquals("def greet() { 'hi' }", saved.getScriptContent());
        assertNotNull(saved.getScriptMd5());
        assertEquals(32, saved.getScriptMd5().length());
        assertEquals("PENDING", saved.getCompileStatus());
    }

    @Test
    void createGroovyPluginWithoutScriptThrows() {
        // 契约 5.2：script_content 对 GROOVY 条件必填——缺失直接拒绝，防止落空脚本
        testPlugin.setPluginType("GROOVY");
        // S20-B4：条件必填缺失 → PARAM_ERROR(10100)
        assertEquals(10100, assertThrows(fun.commons.framework4j.web.ApiException.class,
                () -> pluginService.createPlugin(testPlugin, null, null)).getCode());
        assertEquals(10100, assertThrows(fun.commons.framework4j.web.ApiException.class,
                () -> pluginService.createPlugin(testPlugin, null, "   ")).getCode());
        verify(pluginMapper, never()).insert(any(Plugin.class));
        verify(groovyMapper, never()).insert(any(fun.commons.gateway4j.common.model.PluginGroovy.class));
    }

    @Test
    void createNonGroovyPluginDoesNotTouchGroovyTable() {
        when(pluginMapper.selectCount(any(LambdaQueryWrapper.class))).thenReturn(0L);
        when(pluginMapper.insert(any(Plugin.class))).thenAnswer(invocation -> {
            Plugin p = invocation.getArgument(0);
            p.setId(1L);
            return 1;
        });

        pluginService.createPlugin(testPlugin, null, null);

        verifyNoInteractions(groovyMapper);
    }

    @Test
    void updateGroovyPluginOverwritesScript() {
        testPlugin.setPluginType("GROOVY");
        when(pluginMapper.selectById(1L)).thenReturn(testPlugin);
        when(pluginMapper.updateById(any(Plugin.class))).thenReturn(1);
        fun.commons.gateway4j.common.model.PluginGroovy existing =
                fun.commons.gateway4j.common.model.PluginGroovy.builder()
                        .id(100L).pluginId(1L).scriptContent("old").scriptMd5("oldmd5")
                        .compileStatus("SUCCESS").compileError(null)
                        .build();
        when(groovyMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(existing);
        when(groovyMapper.updateById(any(fun.commons.gateway4j.common.model.PluginGroovy.class))).thenReturn(1);

        Plugin scriptUpdate = new Plugin();
        scriptUpdate.setId(1L);
        pluginService.updatePlugin(scriptUpdate, "def x = 2");

        ArgumentCaptor<fun.commons.gateway4j.common.model.PluginGroovy> captor =
                ArgumentCaptor.forClass(fun.commons.gateway4j.common.model.PluginGroovy.class);
        verify(groovyMapper).updateById(captor.capture());
        assertEquals("def x = 2", captor.getValue().getScriptContent());
        assertNotEquals("oldmd5", captor.getValue().getScriptMd5());
        assertEquals("PENDING", captor.getValue().getCompileStatus());
    }

    @Test
    void updatePluginWithNullScriptKeepsExistingScript() {
        // PATCH 语义：script_content=null 表示本次不涉及脚本，绝不能清空原脚本
        testPlugin.setPluginType("GROOVY");
        when(pluginMapper.selectById(1L)).thenReturn(testPlugin);
        when(pluginMapper.updateById(any(Plugin.class))).thenReturn(1);

        Plugin update = new Plugin();
        update.setId(1L);
        update.setPluginName("renamed");
        pluginService.updatePlugin(update, null);

        verifyNoInteractions(groovyMapper);
    }

    @Test
    void deletePluginCleansGroovyRow() {
        testPlugin.setPluginType("GROOVY");
        testPlugin.setStatus("DISABLED");
        when(pluginMapper.selectById(1L)).thenReturn(testPlugin);
        when(pluginMapper.deleteById(1L)).thenReturn(1);

        pluginService.deletePlugin(1L);

        verify(groovyMapper).delete(any(LambdaQueryWrapper.class));
    }

    // ==================== P3-j：分页口径统一（尊重请求 pageSize，钳 [1,100]） ====================

    @Test
    @SuppressWarnings("unchecked")
    void listPluginsRespectsRequestedPageSize() {
        // FW-V 实播回归：pageSize=1 必须精确生效（与 UserService/AuditLogService 口径对齐，
        // 不再吃隐式下限）
        pluginService.listPlugins(1, 1, null, null, null, null);

        ArgumentCaptor<Page<Plugin>> pageCaptor = ArgumentCaptor.forClass(Page.class);
        verify(pluginMapper).selectPage(pageCaptor.capture(), any(LambdaQueryWrapper.class));
        assertEquals(1, pageCaptor.getValue().getSize());
    }

    @Test
    @SuppressWarnings("unchecked")
    void listPluginsClampsPageSizeToLowerBound() {
        // 防 0/负数：0 与负值钳到 1（避免 MP size=0 跳过分页 / LIMIT 负数 SQL 异常）
        pluginService.listPlugins(1, 0, null, null, null, null);
        pluginService.listPlugins(1, -5, null, null, null, null);

        ArgumentCaptor<Page<Plugin>> pageCaptor = ArgumentCaptor.forClass(Page.class);
        verify(pluginMapper, times(2)).selectPage(pageCaptor.capture(), any(LambdaQueryWrapper.class));
        assertEquals(1, pageCaptor.getAllValues().get(0).getSize());
        assertEquals(1, pageCaptor.getAllValues().get(1).getSize());
    }

    @Test
    @SuppressWarnings("unchecked")
    void listPluginsClampsPageSizeToUpperBound() {
        // 上限与 AuditLogService.MAX_PAGE_SIZE（100）对齐：服务层兜底，超限钳到 100
        pluginService.listPlugins(1, 500, null, null, null, null);

        ArgumentCaptor<Page<Plugin>> pageCaptor = ArgumentCaptor.forClass(Page.class);
        verify(pluginMapper).selectPage(pageCaptor.capture(), any(LambdaQueryWrapper.class));
        assertEquals(100, pageCaptor.getValue().getSize());
    }

    // ==================== S14-B6：列表过滤条件真实进 wrapper ====================
    // 事实源：E2E 06-04 曾实测「plugin_type=BUILTIN/JAR/GROOVY 三种查询返回完全同一页数据」
    // （根因 = 旧 Controller camelCase 绑定，ca4bb0f 已修）。Controller 侧 binding 回归钉在
    // PluginControllerParamBindingTest（MockMvc）；本节钉 Service 侧 wrapper 语义——
    // 防过滤条件从 wrapper 里被删掉后ParamBinding 测试（只 verify 透传实参）仍全绿。

    @SuppressWarnings("unchecked")
    private LambdaQueryWrapper<Plugin> captureListWrapper() {
        ArgumentCaptor<LambdaQueryWrapper<Plugin>> captor = ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(pluginMapper).selectPage(any(Page.class), captor.capture());
        return captor.getValue();
    }

    private String sqlSegmentOf(LambdaQueryWrapper<Plugin> wrapper) {
        return wrapper.getSqlSegment() == null ? "" : wrapper.getSqlSegment();
    }

    @Test
    @SuppressWarnings("unchecked")
    void listPluginsFiltersByPluginType() {
        // pluginType=BUILTIN 只返回 BUILTIN：wrapper 必须带 plugin_type 列等值条件
        pluginService.listPlugins(1, 20, "BUILTIN", null, null, null);

        LambdaQueryWrapper<Plugin> wrapper = captureListWrapper();
        String sql = sqlSegmentOf(wrapper);
        assertTrue(sql.contains("plugin_type"), "wrapper 应含 plugin_type 条件，实际: " + sql);
        assertTrue(wrapper.getParamNameValuePairs().containsValue("BUILTIN"),
                "plugin_type 条件实参应为 BUILTIN，实际: " + wrapper.getParamNameValuePairs());
        assertFalse(sql.contains("plugin_phase"), "未传 pluginPhase 不应混入 plugin_phase 条件，实际: " + sql);
    }

    /**
     * S23-B4a：全局列表新口径（listGlobalPlugins 无参）——wrapper 必须带
     * scope=GLOBAL ∧ status=ENABLED 等值条件 + 排序（sort_order 升序、id 升序兜底 =
     * 执行的外→内序）；plugin_phase 过滤已随行模型去相位删除。
     */
    @Test
    @SuppressWarnings("unchecked")
    void listGlobalPluginsFiltersEnabledGlobalAndOrdersBySortThenId() {
        pluginService.listGlobalPlugins();

        ArgumentCaptor<LambdaQueryWrapper<Plugin>> captor = ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(pluginMapper).selectList(captor.capture());

        LambdaQueryWrapper<Plugin> wrapper = captor.getValue();
        String sql = sqlSegmentOf(wrapper);
        assertTrue(sql.contains("scope") && sql.contains("status"),
                "wrapper 应含 scope=GLOBAL 与 status=ENABLED 条件，实际: " + sql);
        assertTrue(wrapper.getParamNameValuePairs().containsValue("GLOBAL")
                        && wrapper.getParamNameValuePairs().containsValue("ENABLED"),
                "实参应为 GLOBAL/ENABLED，实际: " + wrapper.getParamNameValuePairs());
        assertTrue(sql.contains("sort_order") && sql.contains("id ASC"),
                "排序 = sort_order 升序、id 升序兜底（外→内序），实际: " + sql);
        assertFalse(sql.contains("plugin_phase"), "相位过滤已删除，实际: " + sql);
    }

    @Test
    @SuppressWarnings("unchecked")
    void listPluginsCombinesTypeAndScopeFilters() {
        // 两者叠加：两个条件同时进 wrapper（AND），缺一即退回「掺杂」缺陷形态
        pluginService.listPlugins(1, 20, "BUILTIN", "ROUTE", null, null);

        LambdaQueryWrapper<Plugin> wrapper = captureListWrapper();
        String sql = sqlSegmentOf(wrapper);
        assertTrue(sql.contains("plugin_type") && sql.contains("scope"),
                "叠加筛选应同时含 plugin_type 与 scope 条件，实际: " + sql);
        assertTrue(wrapper.getParamNameValuePairs().containsValue("BUILTIN")
                        && wrapper.getParamNameValuePairs().containsValue("ROUTE"),
                "两条件实参应为 BUILTIN/ROUTE，实际: " + wrapper.getParamNameValuePairs());
    }

    @Test
    @SuppressWarnings("unchecked")
    void listPluginsWithoutFiltersReturnsAll() {
        // 不带参数返回全部：除排序外不应有任何列条件（防「缺省也带隐藏过滤」回归）
        pluginService.listPlugins(1, 20, null, null, null, null);

        LambdaQueryWrapper<Plugin> wrapper = captureListWrapper();
        String sql = sqlSegmentOf(wrapper);
        assertFalse(sql.contains("plugin_type"), "实际: " + sql);
        assertFalse(sql.contains("plugin_phase"), "实际: " + sql);
        assertFalse(sql.contains("scope"), "实际: " + sql);
        assertFalse(sql.contains("status"), "实际: " + sql);
        assertFalse(sql.toUpperCase().contains("LIKE"), "实际: " + sql);
        assertTrue(sql.contains("sort_order"), "排序口径不变（sort_order 升序），实际: " + sql);
        assertTrue(wrapper.getParamNameValuePairs().isEmpty(),
                "无过滤时不应绑定任何条件实参，实际: " + wrapper.getParamNameValuePairs());
    }

    @Test
    @SuppressWarnings("unchecked")
    void listPluginsFiltersByScopeAndStatus() {
        // scope/status 过滤不回归（单词参数不受 S14-B6 缺陷影响，钉住防删）
        pluginService.listPlugins(1, 20, null, "GLOBAL", "ENABLED", null);

        LambdaQueryWrapper<Plugin> wrapper = captureListWrapper();
        String sql = sqlSegmentOf(wrapper);
        assertTrue(sql.contains("scope") && sql.contains("status"),
                "wrapper 应含 scope 与 status 条件，实际: " + sql);
        assertTrue(wrapper.getParamNameValuePairs().containsValue("GLOBAL")
                        && wrapper.getParamNameValuePairs().containsValue("ENABLED"),
                "scope/status 实参应为 GLOBAL/ENABLED，实际: " + wrapper.getParamNameValuePairs());
    }

    @Test
    @SuppressWarnings("unchecked")
    void listPluginsKeywordLikesNameOrId() {
        // 修复 D6 回归钉：keyword 对 plugin_name / plugin_id 模糊匹配（OR）
        pluginService.listPlugins(1, 20, null, null, null, "rate");

        LambdaQueryWrapper<Plugin> wrapper = captureListWrapper();
        String sql = sqlSegmentOf(wrapper);
        assertTrue(sql.contains("plugin_name") && sql.contains("plugin_id"),
                "keyword 应同时匹配 plugin_name 与 plugin_id，实际: " + sql);
        assertTrue(sql.toUpperCase().contains("LIKE"), "keyword 走模糊匹配，实际: " + sql);
        assertTrue(sql.toUpperCase().contains("OR"), "name/id 匹配应为 OR 关系，实际: " + sql);
        assertTrue(wrapper.getParamNameValuePairs().containsValue("%rate%"),
                "keyword 实参应带 % 通配，实际: " + wrapper.getParamNameValuePairs());
    }

    @Test
    @SuppressWarnings("unchecked")
    void listPluginsBlankKeywordAddsNoCondition() {
        // 空串 keyword 不进 wrapper（修复 D6 的 !keyword.isEmpty() 分支）
        pluginService.listPlugins(1, 20, null, null, null, "");

        LambdaQueryWrapper<Plugin> wrapper = captureListWrapper();
        String sql = sqlSegmentOf(wrapper);
        assertFalse(sql.toUpperCase().contains("LIKE"), "空 keyword 不应产生模糊条件，实际: " + sql);
        assertTrue(wrapper.getParamNameValuePairs().isEmpty(),
                "空 keyword 不应绑定条件实参，实际: " + wrapper.getParamNameValuePairs());
    }
}
