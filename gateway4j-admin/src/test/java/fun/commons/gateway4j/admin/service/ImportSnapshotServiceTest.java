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
     * ——谓词表与过滤器表必须与 conditions/canvas/route 一起<b>全表硬删</b>
     *（{@code DELETE FROM}），否则回滚前旧 id 下的 SCG 行以 {@code is_deleted=0} 的
     * 活行永久留库成孤儿（界面上看不见却一直占表，比删除不级联更隐蔽）。
     * S24-B3：绑定表改<b>分段硬删</b>——路由段位置（route_id IS NOT NULL）硬删重建；
     * 本例是旧快照（无 shared_chain）→ 共享段一行不动（{@code deleteSharedSegmentHard}
     * 不调用）。真库端到端（含「库里无指向旧路由 id 的 SCG 活行」断言）由 admin-boot 的
     * RouteScgRollbackSnapshotSmokeTest 兜底。
     */
    @Test
    void rollbackHardDeletesAllTablesBindingsScopedToRouteSegment() {
        String json = "{\"version\":\"1.0\",\"exportedAt\":0,\"routes\":["
                + "{\"routeName\":\"api\",\"routeType\":\"BACKEND\",\"path\":\"/api\","
                + "\"upstreamUrl\":\"http://api\",\"status\":\"DRAFT\",\"sortOrder\":0,"
                + "\"parentRouteName\":null,\"conditions\":null,\"bindings\":null}]}";
        when(snapshotMapper.selectById(1L)).thenReturn(snapshotOf(json));

        service.rollback(1L, "1");

        verify(routeMapper, times(1)).deleteAllHard();
        verify(conditionMapper, times(1)).deleteAllHard();
        verify(bindingMapper, times(1)).deleteRouteSegmentHard();
        verify(bindingMapper, never()).deleteSharedSegmentHard();
        verify(bindingMapper, never()).deleteAllHard();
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
                        .pluginName("缓存插件").pluginType("BUILTIN").build();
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
        verify(bindingMapper, never()).deleteRouteSegmentHard();
        verify(bindingMapper, never()).deleteSharedSegmentHard();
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
        // S24-B3：bindings 只算路由段位置（第 1 次 selectCount(isNotNull(route_id))）；
        // S24-B6：共享段计数永远查当前（第 2 次 selectCount(isNull(route_id))），与快照新旧无关
        when(bindingMapper.selectCount(any(com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper.class)))
                .thenReturn(3L, 5L);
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
        assertEquals(3L, current.get("bindings"), "bindings 只算路由段位置（S24-B3 口径）");
        assertEquals(5L, current.get("shared_chain"),
                "S24-B6：current_counts 是当前事实——旧快照也照实报当前共享段数");
        assertEquals(1L, current.get("canvases"));
        assertEquals(3L, current.get("scg_definitions"));

        // S24-B6：will_delete 与 current_counts 拆开——旧快照不动共享段 → shared_chain 记 0，
        // 其余键值 = current_counts 的副本（不再是同一个 Map）
        @SuppressWarnings("unchecked")
        Map<String, Object> willDelete = (Map<String, Object>) preview.get("will_delete");
        assertNotSame(current, willDelete, "两张表不得再共用一个 Map");
        assertEquals(0L, willDelete.get("shared_chain"), "旧快照不动共享段 → will_delete.shared_chain = 0");
        for (Map.Entry<String, Object> en : current.entrySet()) {
            if ("shared_chain".equals(en.getKey())) {
                continue;
            }
            assertEquals(en.getValue(), willDelete.get(en.getKey()),
                    "键 " + en.getKey() + " 其余值须 = current_counts 副本");
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> willRestore = (Map<String, Object>) preview.get("will_restore");
        assertEquals(1, willRestore.get("routes"));
        assertEquals(Boolean.TRUE, willRestore.get("shared_chain_untouched"),
                "旧快照 → 共享段原样不动");
        assertNull(willRestore.get("shared_chain"), "旧快照无共享段数量 → null");

        @SuppressWarnings("unchecked")
        Map<String, Object> diff = (Map<String, Object>) preview.get("diff");
        assertEquals(0, diff.get("to_add_count"));
        assertEquals(1, diff.get("to_delete_count"));
        assertEquals(List.of("zzz_extra"), diff.get("to_delete"));
        assertEquals(List.of("api"), diff.get("unchanged"));

        // 零写零事件：不硬删、不 save、不 insert；共享段计数照查（S24-B6：旧快照也查当前）
        verify(routeMapper, never()).deleteAllHard();
        verify(routeService, never()).save(any(Route.class));
        verify(routeService, never()).updateById(any(Route.class));
        verify(conditionMapper, never()).insert(any(RouteCondition.class));
        verify(bindingMapper, times(2)).selectCount(any(com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper.class));
    }

    // ==================== S24-B3：快照 shared_chain 与分段回滚 ====================

    /**
     * 建快照（版本 1.2）：route_id IS NULL 的活位置（共享段）按 sort 升序写入顶层
     * {@code shared_chain}；分组路由绑定时跳过 route_id 为空的行（不再静默丢进
     * null 键组）。
     */
    @Test
    void createSnapshotWritesSharedChainAndSkipsNullRouteRows() {
        Route route = Route.builder().id(700L).routeName("api").routeType("BACKEND")
                .path("/api").upstreamUrl("http://api").status("DRAFT").sortOrder(0).build();
        when(routeService.listRoutes(null, null, null)).thenReturn(List.of(route));
        when(bindingMapper.selectList(isNull())).thenReturn(List.of(
                // 顺序打乱给数：共享段按 sort 升序重建（3 → 2），路由段绑定 1 条
                fun.commons.gateway4j.common.model.RoutePluginBinding.builder()
                        .id(3L).routeId(null).pluginId(6L).sortOrder(1).bindingConfig("{\"y\":2}").build(),
                fun.commons.gateway4j.common.model.RoutePluginBinding.builder()
                        .id(2L).routeId(null).pluginId(5L).sortOrder(0).bindingConfig("{\"x\":1}").build(),
                fun.commons.gateway4j.common.model.RoutePluginBinding.builder()
                        .id(1L).routeId(700L).pluginId(5L).sortOrder(0).bindingConfig("{}").build()));

        service.createSnapshot();

        org.mockito.ArgumentCaptor<ImportSnapshot> snapCap =
                org.mockito.ArgumentCaptor.forClass(ImportSnapshot.class);
        verify(snapshotMapper).insert(snapCap.capture());
        ImportSnapshotService.SnapshotPackage pkg = JsonUtils.parseObject(
                snapCap.getAllValues().get(0).getSnapshotData(), ImportSnapshotService.SnapshotPackage.class);
        assertEquals("1.2", pkg.version(), "快照版本 1.1 → 1.2");
        assertEquals(2, pkg.sharedChain().size(), "共享段两条位置入快照");
        assertEquals(5L, pkg.sharedChain().get(0).pluginId(), "共享段按 sort 升序（sort 0 在前）");
        assertEquals("{\"x\":1}", pkg.sharedChain().get(0).bindingConfig());
        assertEquals(0, pkg.sharedChain().get(0).sortOrder());
        assertEquals(6L, pkg.sharedChain().get(1).pluginId());
        assertEquals(1, pkg.routes().get(0).bindings().size(),
                "路由绑定分组跳过 route_id 为空的行（只剩路由段那条）");
        assertEquals(5L, pkg.routes().get(0).bindings().get(0).pluginId());
    }

    /** dry-run 预览（新快照带 shared_chain）：绑定计数只算路由段 + 共享段计数与将恢复口径。 */
    @Test
    void previewRollbackCountsSharedChainForVersion12Snapshot() {
        ImportSnapshotService.SnapshotPackage pkg = new ImportSnapshotService.SnapshotPackage(
                "1.2", 0L,
                List.of(new ImportSnapshotService.SnapshotRoute(
                        "api", "BACKEND", "/api", "http://api", "PUBLISHED", 1,
                        null, null, null, "staging", null, null)),
                List.of(new ImportSnapshotService.SnapshotSharedPlacement(5L, "{\"x\":1}", 0),
                        new ImportSnapshotService.SnapshotSharedPlacement(6L, "{}", 1)));
        when(snapshotMapper.selectById(1L)).thenReturn(snapshotOf(JsonUtils.toCompactJson(pkg)));
        when(routeService.listRoutes(null, null, null)).thenReturn(List.of());
        // 调用序：第 1 次 = 路由段计数（route_id IS NOT NULL），第 2 次 = 共享段计数
        when(bindingMapper.selectCount(any(com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper.class)))
                .thenReturn(3L, 5L);

        Map<String, Object> preview = service.previewRollback(1L);

        @SuppressWarnings("unchecked")
        Map<String, Object> current = (Map<String, Object>) preview.get("current_counts");
        assertEquals(3L, current.get("bindings"), "bindings 只算路由段位置");
        assertEquals(5L, current.get("shared_chain"), "共享段计数 = 当前共享段位置数");
        @SuppressWarnings("unchecked")
        Map<String, Object> willDelete = (Map<String, Object>) preview.get("will_delete");
        assertEquals(5L, willDelete.get("shared_chain"), "带 shared_chain 的快照 → 当前共享段位置将被整体替换");
        // S24-B6：新快照两者相等（整体替换=现状），但仍是两份独立的 Map
        assertEquals(current, willDelete, "新快照 will_delete 各键值 = current_counts");
        assertNotSame(current, willDelete, "两张表不得共用一个 Map");
        @SuppressWarnings("unchecked")
        Map<String, Object> willRestore = (Map<String, Object>) preview.get("will_restore");
        assertEquals(2, willRestore.get("shared_chain"), "将恢复的共享段位置数 = 快照携带数");
        assertEquals(Boolean.FALSE, willRestore.get("shared_chain_untouched"), "新快照会动共享段");
        // 只读：不硬删、不 insert
        verify(bindingMapper, never()).deleteRouteSegmentHard();
        verify(bindingMapper, never()).deleteSharedSegmentHard();
    }

    /**
     * 回滚（快照带 shared_chain）→ 共享段<b>整体替换</b>：路由段与共享段分段硬删、
     * 按快照重建共享段位置（route_id=null），随后发<b>一条</b> GLOBAL_PLUGIN/UPDATE
     * 事件（changedType=global-plugin → 网关全量重载）；路由与路由段重建逻辑不变。
     */
    @Test
    void rollbackWithSharedChainReplacesSharedSegmentAndPublishesGlobalPluginEvent() {
        ImportSnapshotService.SnapshotPackage pkg = new ImportSnapshotService.SnapshotPackage(
                "1.2", 0L,
                List.of(new ImportSnapshotService.SnapshotRoute(
                        "api", "BACKEND", "/api", "http://api", "PUBLISHED", 1,
                        null, null, null, null,
                        null,
                        List.of(new ImportSnapshotService.SnapshotBinding(5L, "{}", 0)))),
                List.of(new ImportSnapshotService.SnapshotSharedPlacement(5L, "{\"a\":1}", 0),
                        new ImportSnapshotService.SnapshotSharedPlacement(6L, null, 1)));
        when(snapshotMapper.selectById(1L)).thenReturn(snapshotOf(JsonUtils.toCompactJson(pkg)));
        fun.commons.gateway4j.common.model.Plugin p5 =
                fun.commons.gateway4j.common.model.Plugin.builder().id(5L).pluginId("logging").build();
        fun.commons.gateway4j.common.model.Plugin p6 =
                fun.commons.gateway4j.common.model.Plugin.builder().id(6L).pluginId("tracing").build();
        when(pluginMapper.selectByIds(anyList())).thenReturn(List.of(p5, p6));

        Map<String, Object> result = service.rollback(1L, "1");

        assertEquals(1, result.get("restored"));
        verify(bindingMapper, times(1)).deleteRouteSegmentHard();
        verify(bindingMapper, times(1)).deleteSharedSegmentHard();

        // 共享段按快照重建（先于路由段 insert）：route_id=null、定义顺序与覆盖配置保持（null 归一 {}）
        org.mockito.ArgumentCaptor<fun.commons.gateway4j.common.model.RoutePluginBinding> bindCap =
                org.mockito.ArgumentCaptor.forClass(fun.commons.gateway4j.common.model.RoutePluginBinding.class);
        verify(bindingMapper, times(3)).insert(bindCap.capture());
        fun.commons.gateway4j.common.model.RoutePluginBinding shared1 = bindCap.getAllValues().get(0);
        fun.commons.gateway4j.common.model.RoutePluginBinding shared2 = bindCap.getAllValues().get(1);
        assertNull(shared1.getRouteId(), "共享段位置 route_id 必须 null");
        assertEquals(5L, shared1.getPluginId());
        assertEquals("{\"a\":1}", shared1.getBindingConfig());
        assertEquals(0, shared1.getSortOrder());
        assertNull(shared2.getRouteId());
        assertEquals(6L, shared2.getPluginId());
        assertEquals("{}", shared2.getBindingConfig(), "快照 null 覆盖配置归一 {}");
        assertEquals(1, shared2.getSortOrder());
        // 路由段位置照常重建（第 3 条 insert = 路由段，共享段重建在路由恢复之后统一进行）
        assertEquals(Long.valueOf(900L), bindCap.getAllValues().get(2).getRouteId());
        assertEquals(5L, bindCap.getAllValues().get(2).getPluginId());

        // 恰好一条 GLOBAL_PLUGIN/UPDATE 事件（另按路由重建各发一条 ROUTE/CREATE）
        org.mockito.ArgumentCaptor<fun.commons.gateway4j.engine.config.event.ConfigChangeEvent> evCap =
                org.mockito.ArgumentCaptor.forClass(
                        fun.commons.gateway4j.engine.config.event.ConfigChangeEvent.class);
        verify(eventPublisher, atLeast(0)).publishEvent(evCap.capture());
        long globalEvents = evCap.getAllValues().stream()
                .filter(e -> "GLOBAL_PLUGIN".equals(e.getConfigType())).count();
        assertEquals(1, globalEvents, "共享段替换后恰好一条 GLOBAL_PLUGIN 事件");
        assertEquals("UPDATE", evCap.getAllValues().stream()
                .filter(e -> "GLOBAL_PLUGIN".equals(e.getConfigType()))
                .findFirst().orElseThrow().getChangeType());
    }

    /** 回滚（快照带 shared_chain）：定义行已删的位置跳过（悬空不重建、不炸）。 */
    @Test
    void rollbackWithSharedChainSkipsMissingDefinitions() {
        ImportSnapshotService.SnapshotPackage pkg = new ImportSnapshotService.SnapshotPackage(
                "1.2", 0L, List.of(),
                List.of(new ImportSnapshotService.SnapshotSharedPlacement(777L, "{}", 0),
                        new ImportSnapshotService.SnapshotSharedPlacement(5L, "{}", 1)));
        when(snapshotMapper.selectById(1L)).thenReturn(snapshotOf(JsonUtils.toCompactJson(pkg)));
        // 库里只有插件 5（777 已删）
        when(pluginMapper.selectByIds(anyList())).thenReturn(List.of(
                fun.commons.gateway4j.common.model.Plugin.builder().id(5L).pluginId("logging").build()));

        assertDoesNotThrow(() -> service.rollback(1L, "1"));

        org.mockito.ArgumentCaptor<fun.commons.gateway4j.common.model.RoutePluginBinding> bindCap =
                org.mockito.ArgumentCaptor.forClass(fun.commons.gateway4j.common.model.RoutePluginBinding.class);
        verify(bindingMapper, times(1)).insert(bindCap.capture());
        assertEquals(5L, bindCap.getValue().getPluginId(), "悬空共享段位置跳过，只重建定义存活的位置");
        assertNull(bindCap.getValue().getRouteId());
    }

    /**
     * 回滚（旧快照，无 shared_chain）→ 共享段<b>原样不动</b>：不硬删共享段、不重建、
     * 不发 GLOBAL_PLUGIN 事件（路由与路由段照常硬删重建）。
     */
    @Test
    void rollbackLegacySnapshotLeavesSharedSegmentUntouched() {
        String json = "{\"version\":\"1.0\",\"exportedAt\":0,\"routes\":["
                + "{\"routeName\":\"api\",\"routeType\":\"BACKEND\",\"path\":\"/api\","
                + "\"upstreamUrl\":\"http://api\",\"status\":\"DRAFT\",\"sortOrder\":0,"
                + "\"parentRouteName\":null,\"conditions\":null,\"bindings\":null}]}";
        when(snapshotMapper.selectById(1L)).thenReturn(snapshotOf(json));

        service.rollback(1L, "1");

        verify(bindingMapper, times(1)).deleteRouteSegmentHard();
        verify(bindingMapper, never()).deleteSharedSegmentHard();
        verify(bindingMapper, never())
                .insert(any(fun.commons.gateway4j.common.model.RoutePluginBinding.class));
        org.mockito.ArgumentCaptor<fun.commons.gateway4j.engine.config.event.ConfigChangeEvent> evCap =
                org.mockito.ArgumentCaptor.forClass(
                        fun.commons.gateway4j.engine.config.event.ConfigChangeEvent.class);
        verify(eventPublisher, atLeast(0)).publishEvent(evCap.capture());
        assertEquals(0, evCap.getAllValues().stream()
                        .filter(e -> "GLOBAL_PLUGIN".equals(e.getConfigType())).count(),
                "旧快照不动共享段 → 不发 GLOBAL_PLUGIN 事件");
    }
}
