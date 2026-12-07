package fun.commons.gateway4j.admin.service;

import fun.commons.gateway4j.admin.mapper.ImportSnapshotMapper;
import fun.commons.gateway4j.admin.mapper.RouteCanvasMapper;
import fun.commons.gateway4j.common.mapper.PluginMapper;
import fun.commons.gateway4j.common.mapper.RouteConditionMapper;
import fun.commons.gateway4j.common.mapper.RouteMapper;
import fun.commons.gateway4j.common.mapper.RoutePluginBindingMapper;
import fun.commons.gateway4j.common.model.ImportSnapshot;
import fun.commons.gateway4j.common.model.Route;
import fun.commons.gateway4j.common.model.RouteCondition;
import fun.commons.gateway4j.common.util.JsonUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.context.ApplicationEventPublisher;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.*;

/**
 * T5（P2-2 遗留）：快照回滚按快照原路由还原 environment（缺省 default）。
 */
class ImportSnapshotServiceTest {

    @Mock private ImportSnapshotMapper snapshotMapper;
    @Mock private RouteService routeService;
    @Mock private RouteMapper routeMapper;
    @Mock private RouteConditionMapper conditionMapper;
    @Mock private RoutePluginBindingMapper bindingMapper;
    @Mock private RouteCanvasMapper canvasMapper;
    @Mock private PluginMapper pluginMapper;
    @Mock private ApplicationEventPublisher eventPublisher;
    @Mock private fun.commons.gateway4j.common.mapper.RoutePredicateMapper predicateMapper;
    @Mock private fun.commons.gateway4j.common.mapper.RouteFilterMapper filterMapper;

    private ImportSnapshotService service;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        // S13-B2：SCG 读写模型用真实实例（mock 仅是其依赖的 mapper）——
        // 建快照批量装载 N+1 钉（mapper 调用次数）只有在真装载服务下才可验证
        fun.commons.gateway4j.admin.service.RouteScgService routeScgService =
                new fun.commons.gateway4j.admin.service.RouteScgService(predicateMapper, filterMapper);
        if (com.baomidou.mybatisplus.core.metadata.TableInfoHelper.getTableInfo(
                fun.commons.gateway4j.common.model.RoutePredicate.class) == null) {
            com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                    new org.apache.ibatis.builder.MapperBuilderAssistant(
                            new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""),
                    fun.commons.gateway4j.common.model.RoutePredicate.class);
        }
        if (com.baomidou.mybatisplus.core.metadata.TableInfoHelper.getTableInfo(
                fun.commons.gateway4j.common.model.RouteFilter.class) == null) {
            com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                    new org.apache.ibatis.builder.MapperBuilderAssistant(
                            new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""),
                    fun.commons.gateway4j.common.model.RouteFilter.class);
        }
        service = new ImportSnapshotService(snapshotMapper, routeService, routeMapper,
                conditionMapper, bindingMapper, canvasMapper, pluginMapper, eventPublisher,
                routeScgService);
        when(routeService.save(any(Route.class))).thenAnswer(invocation -> {
            Route r = invocation.getArgument(0);
            r.setId(900L);
            return true;
        });
        when(predicateMapper.insert(
                any(fun.commons.gateway4j.common.model.RoutePredicate.class))).thenReturn(1);
        when(filterMapper.insert(
                any(fun.commons.gateway4j.common.model.RouteFilter.class))).thenReturn(1);
    }

    private ImportSnapshot snapshotOf(String json) {
        ImportSnapshot snapshot = ImportSnapshot.builder().build();
        snapshot.setId(1L);
        snapshot.setSnapshotData(json);
        return snapshot;
    }

    /** S20-B4 错误码卫生：快照包体损坏 → SNAPSHOT_CORRUPTED(10620)，不再借 CONFIG_SYNC_FAILED(10605)。 */
    @Test
    void rollbackCorruptedSnapshotThrowsSnapshotCorrupted() {
        when(snapshotMapper.selectById(1L)).thenReturn(snapshotOf("{not-valid-json"));

        fun.commons.gateway4j.common.exception.BusinessException e = assertThrows(
                fun.commons.gateway4j.common.exception.BusinessException.class,
                () -> service.rollback(1L, "1"));
        assertEquals(10620, e.getCode(), "快照数据损坏 = SNAPSHOT_CORRUPTED");
        assertTrue(e.getMessage().contains("快照数据损坏"), e.getMessage());
    }

    /** 快照原路由 environment=staging → 回滚还原为 staging（不再落 default）。 */
    @Test
    void rollbackRestoresSnapshotEnvironment() {
        ImportSnapshotService.SnapshotPackage pkg = new ImportSnapshotService.SnapshotPackage(
                "1.1", 0L,
                List.of(new ImportSnapshotService.SnapshotRoute(
                        "api", "BACKEND", "/api", "http://api", "PUBLISHED", 1,
                        null, null, null, "staging", null, null)));
        when(snapshotMapper.selectById(1L)).thenReturn(snapshotOf(JsonUtils.toCompactJson(pkg)));

        Map<String, Object> result = service.rollback(1L, "1");

        assertEquals(1, result.get("restored"));
        ArgumentCaptor<Route> captor = ArgumentCaptor.forClass(Route.class);
        verify(routeService).save(captor.capture());
        assertEquals("staging", captor.getValue().getEnvironment(), "回滚还原快照原路由环境");
        assertEquals("api", captor.getValue().getRouteName());
    }

    /** 旧版快照（无 environment 字段）→ 回滚归一 default，与迁移前行为一致。 */
    @Test
    void rollbackLegacySnapshotWithoutEnvironmentFallsBackToDefault() {
        String legacyJson = "{\"version\":\"1.0\",\"exportedAt\":0,\"routes\":["
                + "{\"routeName\":\"legacy\",\"routeType\":\"BACKEND\",\"path\":\"/legacy\","
                + "\"upstreamUrl\":\"http://legacy\",\"status\":\"DRAFT\",\"sortOrder\":0,"
                + "\"parentRouteName\":null,\"conditions\":null,\"bindings\":null}]}";
        when(snapshotMapper.selectById(1L)).thenReturn(snapshotOf(legacyJson));

        Map<String, Object> result = service.rollback(1L, "1");

        assertEquals(1, result.get("restored"));
        ArgumentCaptor<Route> captor = ArgumentCaptor.forClass(Route.class);
        verify(routeService).save(captor.capture());
        assertEquals("default", captor.getValue().getEnvironment(), "旧快照缺 environment → default");
    }

    /** 快照不存在 → 业务异常。S20-B1 错误码卫生：SNAPSHOT_NOT_FOUND(10615)，不再借 ROUTE_NOT_FOUND(10601)。 */
    @Test
    void rollbackMissingSnapshotThrows() {
        when(snapshotMapper.selectById(404L)).thenReturn(null);
        fun.commons.gateway4j.common.exception.BusinessException ex =
                assertThrows(fun.commons.gateway4j.common.exception.BusinessException.class,
                        () -> service.rollback(404L, "404"));
        assertEquals(10615, ex.getCode());
        assertTrue(ex.getMessage().contains("快照不存在"), ex.getMessage());
    }

    /** S20-B1 补钉：dry-run 预览同样落 SNAPSHOT_NOT_FOUND(10615)。 */
    @Test
    void previewRollbackMissingSnapshotThrows() {
        when(snapshotMapper.selectById(404L)).thenReturn(null);
        fun.commons.gateway4j.common.exception.BusinessException ex =
                assertThrows(fun.commons.gateway4j.common.exception.BusinessException.class,
                        () -> service.previewRollback(404L));
        assertEquals(10615, ex.getCode());
    }

    // ==================== S13-B2：快照携带 SCG 谓词/过滤器/metadata ====================

    /**
     * 快照 → 回滚往返保真：建快照批量装载谓词/过滤器（含 metadata），序列化进快照；
     * 回滚按原顺序还原（sort_order 从 0 重建，相对顺序 = SCG 声明顺序语义）。
     */
    @Test
    void snapshotRoundTripCarriesPredicatesFiltersAndMetadata() {
        Route route = Route.builder().id(700L).routeName("api").routeType("BACKEND")
                .path("/api").upstreamUrl("http://api").status("DRAFT").sortOrder(0)
                .metadata("{\"team\":\"pay\"}").build();
        when(routeService.listRoutes(null, null, null)).thenReturn(List.of(route));
        when(predicateMapper.selectList(any())).thenReturn(List.of(
                fun.commons.gateway4j.common.model.RoutePredicate.builder()
                        .id(30L).routeId(700L).definition("Method=GET,POST").sortOrder(1).build(),
                fun.commons.gateway4j.common.model.RoutePredicate.builder()
                        .id(20L).routeId(700L).definition("Host=api.example.com").sortOrder(0).build()));
        when(filterMapper.selectList(any())).thenReturn(List.of(
                fun.commons.gateway4j.common.model.RouteFilter.builder()
                        .id(40L).routeId(700L).definition("StripPrefix=1").sortOrder(0).build()));

        service.createSnapshot();

        org.mockito.ArgumentCaptor<ImportSnapshot> snapCap =
                org.mockito.ArgumentCaptor.forClass(ImportSnapshot.class);
        verify(snapshotMapper).insert(snapCap.capture());
        String json = snapCap.getAllValues().get(0).getSnapshotData();
        assertTrue(json.contains("Host=api.example.com"), "快照 JSON 须携带谓词定义串: " + json);
        assertTrue(json.contains("StripPrefix=1"), "快照 JSON 须携带 filter 定义串");
        assertTrue(json.contains("predicates") && json.contains("filters") && json.contains("metadata"),
                "快照 JSON 须携带 SCG 三字段: " + json);
        assertTrue(json.contains("team"), "metadata 内容进快照: " + json);

        // 建快照恰好两条 IN 查询（禁 N+1）
        verify(predicateMapper, times(1)).selectList(any());
        verify(filterMapper, times(1)).selectList(any());

        // 回滚还原
        when(snapshotMapper.selectById(1L)).thenReturn(snapshotOf(json));
        Map<String, Object> result = service.rollback(1L, "1");
        assertEquals(1, result.get("restored"));

        org.mockito.ArgumentCaptor<Route> routeCap = org.mockito.ArgumentCaptor.forClass(Route.class);
        verify(routeService).save(routeCap.capture());
        assertEquals("{\"team\":\"pay\"}", routeCap.getValue().getMetadata(), "metadata 回滚还原");

        verify(predicateMapper, times(1)).delete(any(com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper.class));
        org.mockito.ArgumentCaptor<fun.commons.gateway4j.common.model.RoutePredicate> predCap =
                org.mockito.ArgumentCaptor.forClass(fun.commons.gateway4j.common.model.RoutePredicate.class);
        verify(predicateMapper, times(2)).insert(predCap.capture());
        assertEquals("Host=api.example.com", predCap.getAllValues().get(0).getDefinition(),
                "回滚按快照原顺序还原（sort_order 0 在前）");
        assertEquals(0, predCap.getAllValues().get(0).getSortOrder());
        assertEquals("Method=GET,POST", predCap.getAllValues().get(1).getDefinition());
        assertEquals(1, predCap.getAllValues().get(1).getSortOrder());

        org.mockito.ArgumentCaptor<fun.commons.gateway4j.common.model.RouteFilter> filterCap =
                org.mockito.ArgumentCaptor.forClass(fun.commons.gateway4j.common.model.RouteFilter.class);
        verify(filterMapper, times(1)).insert(filterCap.capture());
        assertEquals("StripPrefix=1", filterCap.getAllValues().get(0).getDefinition());
    }

    /**
     * 旧快照兼容口径（票面钉子）：无 predicates/filters/metadata 字段的旧快照回滚
     * 不炸、不写 SCG 行、metadata 归一 {}。
     */
    @Test
    void rollbackLegacySnapshotWithoutScgFieldsLeavesScgTablesUntouched() {
        String legacyJson = "{\"version\":\"1.0\",\"exportedAt\":0,\"routes\":["
                + "{\"routeName\":\"legacy\",\"routeType\":\"BACKEND\",\"path\":\"/legacy\","
                + "\"upstreamUrl\":\"http://legacy\",\"status\":\"DRAFT\",\"sortOrder\":0,"
                + "\"parentRouteName\":null,\"conditions\":null,\"bindings\":null}]}";
        when(snapshotMapper.selectById(1L)).thenReturn(snapshotOf(legacyJson));

        Map<String, Object> result = service.rollback(1L, "1");

        assertEquals(1, result.get("restored"));
        org.mockito.ArgumentCaptor<Route> captor = org.mockito.ArgumentCaptor.forClass(Route.class);
        verify(routeService).save(captor.capture());
        assertEquals("{}", captor.getValue().getMetadata(), "旧快照缺 metadata → 缺省 {}");
        verify(predicateMapper, never())
                .delete(any(com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper.class));
        verify(predicateMapper, never())
                .insert(any(fun.commons.gateway4j.common.model.RoutePredicate.class));
        verify(filterMapper, never())
                .delete(any(com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper.class));
        verify(filterMapper, never())
                .insert(any(fun.commons.gateway4j.common.model.RouteFilter.class));
    }

    /**
     * S13-B2 回滚硬删钉（V 审读补票）：回滚把路由全量硬删后按快照重建为<b>新雪花 id</b>
     * ——谓词表与过滤器表必须与 conditions/bindings/canvas/route 一起<b>全表硬删</b>
     *（{@code DELETE FROM}），否则回滚前旧 id 下的 SCG 行以 {@code is_deleted=0} 的
     * 活行永久留库成孤儿（界面上看不见却一直占表，比删除不级联更隐蔽）。
     * 六个 mapper 的 {@code deleteAllHard()} 均被调用、各恰好一次；真库端到端
     * （含「库里无指向旧路由 id 的 SCG 活行」断言）由 admin-boot 的
     * RouteScgRollbackSnapshotSmokeTest 兜底。
     */
    @Test
    void rollbackHardDeletesAllSixTablesIncludingPredicateAndFilter() {
        String json = "{\"version\":\"1.0\",\"exportedAt\":0,\"routes\":["
                + "{\"routeName\":\"api\",\"routeType\":\"BACKEND\",\"path\":\"/api\","
                + "\"upstreamUrl\":\"http://api\",\"status\":\"DRAFT\",\"sortOrder\":0,"
                + "\"parentRouteName\":null,\"conditions\":null,\"bindings\":null}]}";
        when(snapshotMapper.selectById(1L)).thenReturn(snapshotOf(json));

        service.rollback(1L, "1");

        verify(routeMapper, times(1)).deleteAllHard();
        verify(conditionMapper, times(1)).deleteAllHard();
        verify(bindingMapper, times(1)).deleteAllHard();
        verify(canvasMapper, times(1)).deleteAllHard();
        verify(predicateMapper, times(1)).deleteAllHard();
        verify(filterMapper, times(1)).deleteAllHard();
    }

    /**
     * S23-B4b 兼容钉：旧快照里指向<b>已不存在插件行</b>的绑定（如 V1.8.0 迁移把成对
     * {@code *-post} 行合并删除后，25 份存量快照里的 cache-post 绑定）必须被<b>跳过</b>
     * 而不是让整次回滚报错——其余指向存活插件的绑定照常还原。
     */
    @Test
    void rollbackSkipsBindingsPointingToMissingPluginRows() {
        String json = "{\"version\":\"1.0\",\"exportedAt\":0,\"routes\":["
                + "{\"routeName\":\"api\",\"routeType\":\"BACKEND\",\"path\":\"/api\","
                + "\"upstreamUrl\":\"http://api\",\"status\":\"DRAFT\",\"sortOrder\":0,"
                + "\"parentRouteName\":null,\"conditions\":null,"
                + "\"bindings\":["
                + "{\"pluginId\":777,\"bindingConfig\":\"{}\",\"sortOrder\":1},"
                + "{\"pluginId\":5,\"bindingConfig\":\"{\\\"ttlSeconds\\\":60}\",\"sortOrder\":2},"
                + "{\"pluginId\":null,\"bindingConfig\":\"{}\",\"sortOrder\":3}]}]}";
        when(snapshotMapper.selectById(1L)).thenReturn(snapshotOf(json));
        // 库里只有插件 5：777 已被合并迁移删除、null 本就无行
        fun.commons.gateway4j.common.model.Plugin alive =
                fun.commons.gateway4j.common.model.Plugin.builder().id(5L).pluginId("cache")
                        .pluginName("缓存插件").pluginType("BUILTIN").scope("GLOBAL").build();
        when(pluginMapper.selectByIds(anyList())).thenReturn(List.of(alive));

        Map<String, Object> result = assertDoesNotThrow(() -> service.rollback(1L, "1"),
                "悬空绑定必须跳过而非报错");

        assertEquals(1, result.get("restored"));
        ArgumentCaptor<fun.commons.gateway4j.common.model.RoutePluginBinding> bindingCaptor =
                ArgumentCaptor.forClass(fun.commons.gateway4j.common.model.RoutePluginBinding.class);
        verify(bindingMapper, times(1)).insert(bindingCaptor.capture());
        assertEquals(5L, bindingCaptor.getValue().getPluginId(), "只还原指向存活插件的绑定");
        assertEquals("{\"ttlSeconds\":60}", bindingCaptor.getValue().getBindingConfig());
    }

    // ==================== S18-B5 回滚安全 ====================

    /** 真回滚必须 confirm_snapshot_id 等于 snapshot_id（缺失/不符 → 10100，零写库）。 */
    @Test
    void rollbackWithoutMatchingConfirmIdIsRejectedBeforeAnyWrite() {
        String json = "{\"version\":\"1.0\",\"exportedAt\":0,\"routes\":[]}";
        when(snapshotMapper.selectById(1L)).thenReturn(snapshotOf(json));

        fun.commons.framework4j.web.ApiException missing =
                assertThrows(fun.commons.framework4j.web.ApiException.class,
                        () -> service.rollback(1L, null));
        assertEquals(10100, missing.getCode());
        assertTrue(missing.getMessage().contains("需确认快照 id"), missing.getMessage());

        fun.commons.framework4j.web.ApiException wrong =
                assertThrows(fun.commons.framework4j.web.ApiException.class,
                        () -> service.rollback(1L, "999"));
        assertEquals(10100, wrong.getCode());

        verify(routeMapper, never()).deleteAllHard();
        verify(conditionMapper, never()).deleteAllHard();
        verify(bindingMapper, never()).deleteAllHard();
        verify(canvasMapper, never()).deleteAllHard();
        verify(routeService, never()).save(any(Route.class));
    }

    /** dry-run 预览：快照信息 / 当前计数 / 将删 / 将恢复 / 差异摘要，且零写零事件。 */
    @Test
    void previewRollbackIsReadOnlyAndCarriesCountsAndDiff() {
        String json = "{\"version\":\"1.0\",\"exportedAt\":0,\"routes\":["
                + "{\"routeName\":\"api\",\"routeType\":\"BACKEND\",\"path\":\"/api\","
                + "\"upstreamUrl\":\"http://api\",\"status\":\"DRAFT\",\"sortOrder\":0,"
                + "\"parentRouteName\":null,\"conditions\":null,\"bindings\":null}]}";
        when(snapshotMapper.selectById(1L)).thenReturn(snapshotOf(json));
        when(routeService.listRoutes(null, null, null)).thenReturn(List.of(
                Route.builder().id(1L).routeName("api").build(),
                Route.builder().id(2L).routeName("zzz_extra").build()));
        when(routeMapper.selectCount(isNull())).thenReturn(2L);
        when(conditionMapper.selectCount(isNull())).thenReturn(7L);
        when(bindingMapper.selectCount(isNull())).thenReturn(3L);
        when(canvasMapper.selectCount(isNull())).thenReturn(1L);
        when(predicateMapper.selectCount(isNull())).thenReturn(2L);
        when(filterMapper.selectCount(isNull())).thenReturn(1L);

        Map<String, Object> preview = service.previewRollback(1L);

        @SuppressWarnings("unchecked")
        Map<String, Object> snapshotInfo = (Map<String, Object>) preview.get("snapshot");
        assertEquals("1", snapshotInfo.get("snapshot_id"));
        assertEquals(1, snapshotInfo.get("route_count"));

        @SuppressWarnings("unchecked")
        Map<String, Object> current = (Map<String, Object>) preview.get("current_counts");
        assertEquals(2L, current.get("routes"));
        assertEquals(7L, current.get("conditions"));
        assertEquals(3L, current.get("bindings"));
        assertEquals(1L, current.get("canvases"));
        assertEquals(3L, current.get("scg_definitions"));

        assertSame(preview.get("current_counts"), preview.get("will_delete"), "将删=六表硬删清空=现状计数");
        @SuppressWarnings("unchecked")
        Map<String, Object> willRestore = (Map<String, Object>) preview.get("will_restore");
        assertEquals(1, willRestore.get("routes"));

        @SuppressWarnings("unchecked")
        Map<String, Object> diff = (Map<String, Object>) preview.get("diff");
        assertEquals(0, diff.get("to_add_count"));
        assertEquals(1, diff.get("to_delete_count"));
        assertEquals(List.of("zzz_extra"), diff.get("to_delete"));
        assertEquals(List.of("api"), diff.get("unchanged"));

        // 零写零事件：不硬删、不 save、不 insert
        verify(routeMapper, never()).deleteAllHard();
        verify(routeService, never()).save(any(Route.class));
        verify(routeService, never()).updateById(any(Route.class));
        verify(conditionMapper, never()).insert(any(RouteCondition.class));
    }
}
