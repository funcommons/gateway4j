package fun.commons.gateway4j.admin.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import fun.commons.gateway4j.common.mapper.PluginMapper;
import fun.commons.gateway4j.common.mapper.RouteConditionMapper;
import fun.commons.gateway4j.common.mapper.RoutePluginBindingMapper;
import fun.commons.gateway4j.common.exception.BusinessException;
import fun.commons.gateway4j.common.model.Plugin;
import fun.commons.gateway4j.common.model.Route;
import fun.commons.gateway4j.common.model.RouteCondition;
import fun.commons.gateway4j.common.model.RoutePluginBinding;
import fun.commons.gateway4j.engine.route.validator.RouteValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class RouteTransferServiceTest {

    @Mock private RouteService routeService;
    @Mock private RouteConditionMapper conditionMapper;
    @Mock private RoutePluginBindingMapper bindingMapper;
    @Mock private PluginMapper pluginMapper;
    @Mock private fun.commons.gateway4j.common.mapper.RoutePredicateMapper predicateMapper;
    @Mock private fun.commons.gateway4j.common.mapper.RouteFilterMapper filterMapper;

    private RouteTransferService transferService;
    private RouteScgService routeScgService;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        // S13-B2：SCG 读写模型用真实实例（mock 仅是其依赖的 mapper）——
        // 导出批量装载 N+1 钉（mapper 调用次数）只有在真装载服务下才可验证
        routeScgService = new RouteScgService(predicateMapper, filterMapper);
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
        transferService = new RouteTransferService(routeService, conditionMapper, bindingMapper,
                pluginMapper, routeScgService, new RouteValidator());
        // 插行成功为缺省口径
        org.mockito.Mockito.when(predicateMapper.insert(
                any(fun.commons.gateway4j.common.model.RoutePredicate.class))).thenReturn(1);
        org.mockito.Mockito.when(filterMapper.insert(
                any(fun.commons.gateway4j.common.model.RouteFilter.class))).thenReturn(1);
    }

    // ==================== 导出 ====================

    @Test
    void exportEmpty() {
        when(routeService.listRoutes(null, null, null)).thenReturn(List.of());
        RoutePackage pkg = transferService.exportRoutes(null, null);
        assertEquals("1.0", pkg.version());
        assertTrue(pkg.routes().isEmpty());
    }

    @Test
    void exportBackendRoute() {
        Route backend = Route.builder().id(1L).routeName("b1").routeType("BACKEND")
                .path("/api/a").upstreamUrl("http://a:8080").sortOrder(0).build();
        when(routeService.listRoutes(null, null, null)).thenReturn(List.of(backend));
        when(routeService.listByIds(anySet())).thenReturn(List.of(backend));
        when(conditionMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of());
        when(bindingMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of());

        RoutePackage pkg = transferService.exportRoutes(null, null);
        assertEquals(1, pkg.routes().size());
        RoutePackage.RouteNode node = pkg.routes().get(0);
        assertEquals("b1", node.routeName());
        assertEquals("BACKEND", node.routeType());
        assertEquals("/api/a", node.path());
    }

    @Test
    void exportDispatchWithConditionAndPlugin() {
        Route dispatch = Route.builder().id(1L).routeName("d1").routeType("DISPATCH").build();
        Route backend = Route.builder().id(2L).routeName("b1").routeType("BACKEND")
                .path("/api/a").build();
        when(routeService.listRoutes(null, null, null)).thenReturn(List.of(dispatch, backend));
        when(routeService.listByIds(anySet())).thenReturn(List.of(dispatch, backend));
        when(conditionMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(
                RouteCondition.builder().routeId(1L).conditionType("HEADER").operator("EQ")
                        .conditionKey("X-V").conditionValue("2").targetRouteId(2L).priority(0).build()));
        Plugin jwt = Plugin.builder().id(10L).pluginId("jwt").pluginName("JWT").build();
        when(bindingMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(
                RoutePluginBinding.builder().routeId(1L).pluginId(10L).sortOrder(0)
                        .bindingConfig("{\"k\":1}").build()));
        when(pluginMapper.selectByIds(anyList())).thenReturn(List.of(jwt));

        RoutePackage pkg = transferService.exportRoutes(null, null);
        RoutePackage.RouteNode node = pkg.routes().stream()
                .filter(n -> "d1".equals(n.routeName())).findFirst().orElseThrow();
        assertEquals(1, node.conditions().size());
        assertEquals("b1", node.conditions().get(0).targetRouteKey());
        assertEquals(1, node.plugins().size());
        assertEquals("jwt", node.plugins().get(0).pluginId());
        assertEquals("{\"k\":1}", node.plugins().get(0).bindingConfig());
    }

    @Test
    void exportNestedChildren() {
        Route parent = Route.builder().id(1L).routeName("p").routeType("DISPATCH").build();
        Route child = Route.builder().id(2L).routeName("c").routeType("BACKEND")
                .parentRouteId(1L).path("/api/c").build();
        when(routeService.listRoutes(null, null, null)).thenReturn(List.of(parent, child));
        when(routeService.listByIds(anySet())).thenReturn(List.of(parent, child));
        when(conditionMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of());
        when(bindingMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of());

        RoutePackage pkg = transferService.exportRoutes(null, null);
        assertEquals(1, pkg.routes().size());
        assertEquals(1, pkg.routes().get(0).children().size());
        assertEquals("c", pkg.routes().get(0).children().get(0).routeName());
    }

    // ==================== 导入 ====================

    @Test
    void importNullPackageThrows() {
        // S20-B4 错误码卫生：必填缺失 → PARAM_MISSING(10101)，不再借 CONFIG_SYNC_FAILED(10605)
        fun.commons.framework4j.web.ApiException e = assertThrows(
                fun.commons.framework4j.web.ApiException.class,
                () -> transferService.importRoutes(null, "SKIP"));
        assertEquals(10101, e.getCode());
        assertEquals("导入包不能为空", e.getMessage());
    }

    @Test
    void importInvalidStrategyThrows() {
        RoutePackage.RouteNode node = new RoutePackage.RouteNode(
                "b1", "BACKEND", "/api/a", "http://a:8080", 0, null, List.of(), List.of(), List.of());
        RoutePackage pkg = new RoutePackage("1.0", 0L, List.of(node));
        // S20-B4 错误码卫生：取值非法 → PARAM_ERROR(10100)
        fun.commons.framework4j.web.ApiException e = assertThrows(
                fun.commons.framework4j.web.ApiException.class,
                () -> transferService.importRoutes(pkg, "BAD"));
        assertEquals(10100, e.getCode());
        assertEquals("strategy 必须为 SKIP/OVERWRITE/ERROR", e.getMessage());
    }

    @Test
    void importCreatesNewRoute() {
        RoutePackage.RouteNode node = new RoutePackage.RouteNode(
                "b1", "BACKEND", "/api/a", "http://a:8080", 0, null, List.of(), List.of(), List.of());
        RoutePackage pkg = new RoutePackage("1.0", 0L, List.of(node));

        when(routeService.getOne(any(LambdaQueryWrapper.class), eq(false))).thenReturn(null);
        when(routeService.save(any(Route.class))).thenAnswer(inv -> {
            inv.getArgument(0, Route.class).setId(100L);
            return true;
        });
        when(pluginMapper.selectList(null)).thenReturn(List.of());

        Map<String, Object> result = transferService.importRoutes(pkg, "SKIP");
        assertEquals(1, result.get("total"));
        assertEquals(1, result.get("created"));
        assertEquals(0, result.get("updated"));
        assertEquals(0, result.get("skipped"));
        verify(routeService).save(any(Route.class));
    }

    /**
     * S24-B3 A2：导入包 bindings[].binding_config 必须是 JSON 对象——非对象<b>不整包失败</b>：
     * 该条记入既有 errors 列表并跳过（不插绑定行），其余插件条目照常落。
     */
    @Test
    void importSkipsNonObjectBindingConfigPerItemNotWholePackage() {
        RoutePackage.RouteNode node = new RoutePackage.RouteNode(
                "b1", "BACKEND", "/api/a", "http://a:8080", 0, null, List.of(),
                List.of(new RoutePackage.PluginNode("jwt", "[1,2]", 0),
                        new RoutePackage.PluginNode("logging", "{\"ok\":1}", 1)),
                List.of());
        RoutePackage pkg = new RoutePackage("1.0", 0L, List.of(node));

        when(routeService.getOne(any(LambdaQueryWrapper.class), eq(false))).thenReturn(null);
        when(routeService.save(any(Route.class))).thenAnswer(inv -> {
            inv.getArgument(0, Route.class).setId(100L);
            return true;
        });
        Plugin jwt = Plugin.builder().id(3L).pluginId("jwt").build();
        Plugin logging = Plugin.builder().id(4L).pluginId("logging").build();
        when(pluginMapper.selectList(null)).thenReturn(List.of(jwt, logging));

        Map<String, Object> result = transferService.importRoutes(pkg, "SKIP");

        assertEquals(1, result.get("created"), "包本身照常导入（非整包失败）");
        List<?> errors = (List<?>) result.get("errors");
        assertEquals(1, errors.size(), "非对象 binding_config 恰好一条节点级错误");
        assertTrue(String.valueOf(errors.get(0)).contains("binding_config"),
                "错误文案指明 binding_config: " + errors.get(0));
        org.mockito.ArgumentCaptor<RoutePluginBinding> cap =
                org.mockito.ArgumentCaptor.forClass(RoutePluginBinding.class);
        verify(bindingMapper, times(1)).insert(cap.capture());
        assertEquals(4L, cap.getValue().getPluginId(), "只落 binding_config 合法的那条");
        assertEquals("{\"ok\":1}", cap.getValue().getBindingConfig());
    }

    /**
     * S24-B6：导入包同一节点（同一路由）里同一插件的重复绑定条目 → 第二条记入既有
     * errors 列表并跳过（不撞 {@code uk_binding_route_plugin}、不整包失败），其余条目照常落。
     */
    @Test
    void importSkipsDuplicatePluginBindingPerNodeNotWholePackage() {
        RoutePackage.RouteNode node = new RoutePackage.RouteNode(
                "b1", "BACKEND", "/api/a", "http://a:8080", 0, null, List.of(),
                List.of(new RoutePackage.PluginNode("jwt", "{}", 0),
                        new RoutePackage.PluginNode("logging", "{\"x\":1}", 1),
                        new RoutePackage.PluginNode("jwt", "{\"y\":2}", 2)),
                List.of());
        RoutePackage pkg = new RoutePackage("1.0", 0L, List.of(node));

        when(routeService.getOne(any(LambdaQueryWrapper.class), eq(false))).thenReturn(null);
        when(routeService.save(any(Route.class))).thenAnswer(inv -> {
            inv.getArgument(0, Route.class).setId(100L);
            return true;
        });
        Plugin jwt = Plugin.builder().id(3L).pluginId("jwt").build();
        Plugin logging = Plugin.builder().id(4L).pluginId("logging").build();
        when(pluginMapper.selectList(null)).thenReturn(List.of(jwt, logging));

        Map<String, Object> result = transferService.importRoutes(pkg, "SKIP");

        assertEquals(1, result.get("created"), "包本身照常导入（非整包失败）");
        List<?> errors = (List<?>) result.get("errors");
        assertEquals(1, errors.size(), "同包重复恰好一条节点级错误");
        assertTrue(String.valueOf(errors.get(0)).contains("重复"),
                "错误文案指明重复绑定: " + errors.get(0));
        org.mockito.ArgumentCaptor<RoutePluginBinding> cap =
                org.mockito.ArgumentCaptor.forClass(RoutePluginBinding.class);
        verify(bindingMapper, times(2)).insert(cap.capture());
        assertEquals(3L, cap.getAllValues().get(0).getPluginId(), "首条 jwt 照常落库");
        assertEquals(4L, cap.getAllValues().get(1).getPluginId(), "logging 照常落库");
    }

    @Test
    void importSkipsExistingWithSkipStrategy() {
        RoutePackage.RouteNode node = new RoutePackage.RouteNode(
                "b1", "BACKEND", "/api/a", "http://a:8080", 0, null, List.of(), List.of(), List.of());
        RoutePackage pkg = new RoutePackage("1.0", 0L, List.of(node));

        when(routeService.getOne(any(LambdaQueryWrapper.class), eq(false)))
                .thenReturn(Route.builder().id(50L).routeName("b1").build());
        when(pluginMapper.selectList(null)).thenReturn(List.of());

        Map<String, Object> result = transferService.importRoutes(pkg, "SKIP");
        assertEquals(1, result.get("skipped"));
        assertEquals(0, result.get("created"));
        verify(routeService, never()).save(any(Route.class));
    }

    @Test
    void importErrorStrategyReportsConflict() {
        RoutePackage.RouteNode node = new RoutePackage.RouteNode(
                "b1", "BACKEND", "/api/a", "http://a:8080", 0, null, List.of(), List.of(), List.of());
        RoutePackage pkg = new RoutePackage("1.0", 0L, List.of(node));

        when(routeService.getOne(any(LambdaQueryWrapper.class), eq(false)))
                .thenReturn(Route.builder().id(50L).routeName("b1").build());
        when(pluginMapper.selectList(null)).thenReturn(List.of());

        Map<String, Object> result = transferService.importRoutes(pkg, "ERROR");
        assertEquals(1, ((List<?>) result.get("errors")).size());
        assertEquals(0, result.get("created"));
    }

    @Test
    void importOverwriteUpdatesExisting() {
        RoutePackage.RouteNode node = new RoutePackage.RouteNode(
                "b1", "BACKEND", "/api/new", "http://new:8080", 1, "new remark",
                List.of(), List.of(), List.of());
        RoutePackage pkg = new RoutePackage("1.0", 0L, List.of(node));

        Route existing = Route.builder().id(50L).routeName("b1").path("/api/old").build();
        when(routeService.getOne(any(LambdaQueryWrapper.class), eq(false))).thenReturn(existing);
        when(routeService.updateById(any(Route.class))).thenReturn(true);
        when(pluginMapper.selectList(null)).thenReturn(List.of());

        Map<String, Object> result = transferService.importRoutes(pkg, "OVERWRITE");
        assertEquals(1, result.get("updated"));
        assertEquals("/api/new", existing.getPath());
        assertEquals("DRAFT", existing.getStatus());
        verify(conditionMapper).delete(any(LambdaQueryWrapper.class));
        verify(bindingMapper).delete(any(LambdaQueryWrapper.class));
    }

    // ------------------------------------------------------------------
    // S16-B2（A 方案落地）：OVERWRITE 命中 PUBLISHED 路由 = **拒绝**——该节点进
    // errors（「路由已发布，请先下线再导入覆盖」），不写库、不改状态、不清子行，
    // 其余节点语义不动（沿用按节点收集 errors 的既有做法，非整包原子拒绝）。
    // 配套：预检 validateImport 以 published_conflicts 显式标注（is_valid 不受影响，
    // 见 validateImportFlagsPublishedConflicts）；契约见 docs/reference/api-contract.md §14.2/§14.3。
    // ------------------------------------------------------------------

    /** OVERWRITE 命中 PUBLISHED：该节点被拒（errors 含路由名与「请先下线」），
     *  不调 updateById / 不清条件与绑定 / 不经 publishRoute。 */
    @Test
    void importOverwriteOnPublishedRouteIsRejectedWithOfflineHint() {
        RoutePackage.RouteNode node = new RoutePackage.RouteNode(
                "b1", "BACKEND", "/api/new", "http://new:8080", 1, "new remark",
                List.of(), List.of(), List.of());
        RoutePackage pkg = new RoutePackage("1.0", 0L, List.of(node));

        Route existing = Route.builder().id(50L).routeName("b1").path("/api/old")
                .status("PUBLISHED").configVersion(7L).build();
        when(routeService.getOne(any(LambdaQueryWrapper.class), eq(false))).thenReturn(existing);
        when(pluginMapper.selectList(null)).thenReturn(List.of());

        Map<String, Object> result = transferService.importRoutes(pkg, "OVERWRITE");
        assertEquals(1, result.get("total"));
        assertEquals(0, result.get("updated"), "PUBLISHED 命中不得计为 updated");
        assertEquals(0, result.get("created"));

        List<?> errors = (List<?>) result.get("errors");
        assertEquals(1, errors.size(), "恰好一条节点级错误");
        Map<?, ?> error = (Map<?, ?>) errors.get(0);
        assertEquals("b1", error.get("route_name"));
        assertTrue(String.valueOf(error.get("message")).contains("请先下线"),
                "文案须含「请先下线」，实际: " + error.get("message"));

        verify(routeService, never()).updateById(any(Route.class));
        verify(routeService, never()).publishRoute(anyLong(), any(), any());
        verify(conditionMapper, never()).delete(any(LambdaQueryWrapper.class));
        verify(bindingMapper, never()).delete(any(LambdaQueryWrapper.class));
        assertEquals("PUBLISHED", existing.getStatus(), "既有行原样保留（连状态都不动）");
        assertEquals("/api/old", existing.getPath());
    }

    /** OVERWRITE 命中 OFFLINE / DRAFT 路由：照旧原地覆盖（沿用既有强制 DRAFT 语义），
     *  不受 PUBLISHED 拒绝影响——只有线上路由受保护。 */
    @Test
    void importOverwriteStillAppliesToOfflineAndDraftRoutes() {
        RoutePackage.RouteNode offNode = new RoutePackage.RouteNode(
                "off", "BACKEND", "/new-off", "http://off:8080", 0, null,
                List.of(), List.of(), List.of());
        RoutePackage.RouteNode draftNode = new RoutePackage.RouteNode(
                "draft", "BACKEND", "/new-draft", "http://draft:8080", 0, null,
                List.of(), List.of(), List.of());
        RoutePackage pkg = new RoutePackage("1.0", 0L, List.of(offNode, draftNode));

        Route offline = Route.builder().id(60L).routeName("off")
                .status("OFFLINE").path("/old-off").build();
        Route draft = Route.builder().id(61L).routeName("draft")
                .status("DRAFT").path("/old-draft").build();
        // 依包内节点顺序命中：第一个 off（OFFLINE）、第二个 draft（DRAFT）
        when(routeService.getOne(any(LambdaQueryWrapper.class), eq(false)))
                .thenReturn(offline, draft);
        when(routeService.updateById(any(Route.class))).thenReturn(true);
        when(pluginMapper.selectList(null)).thenReturn(List.of());

        Map<String, Object> result = transferService.importRoutes(pkg, "OVERWRITE");
        assertEquals(2, result.get("updated"));
        assertEquals(0, ((List<?>) result.get("errors")).size());
        assertEquals("/new-off", offline.getPath());
        assertEquals("DRAFT", offline.getStatus(), "OFFLINE 被覆盖后落 DRAFT（既有语义不变）");
        assertEquals("/new-draft", draft.getPath());
        assertEquals("DRAFT", draft.getStatus());
        verify(routeService, times(2)).updateById(any(Route.class));
    }

    /** 导入包 RouteNode 没有 status 字段——新建路由一律落 DRAFT，包内
     * 「想以 PUBLISHED 直进」的意图无从表达（即使包 JSON 塞了 status 也会被
     * Jackson 忽略/无字段可绑）。 */
    @Test
    void importNewRouteAlwaysLandsAsDraft() {
        RoutePackage.RouteNode node = new RoutePackage.RouteNode(
                "fresh", "BACKEND", "/api/fresh", "http://fresh:8080", 0, null,
                List.of(), List.of(), List.of());
        RoutePackage pkg = new RoutePackage("1.0", 0L, List.of(node));

        when(routeService.getOne(any(LambdaQueryWrapper.class), eq(false))).thenReturn(null);
        when(routeService.save(any(Route.class))).thenReturn(true);
        when(pluginMapper.selectList(null)).thenReturn(List.of());

        Map<String, Object> result = transferService.importRoutes(pkg, "OVERWRITE");
        assertEquals(1, result.get("created"));

        ArgumentCaptor<Route> captor = ArgumentCaptor.forClass(Route.class);
        verify(routeService).save(captor.capture());
        assertEquals("DRAFT", captor.getValue().getStatus(),
                "现状：导入新建路由一律 DRAFT（状态不随包走）");
    }

    /** 预检对 PUBLISHED 同名路由给 {@code published_conflicts} 条目（键恒在，空包也带
     *  空数组）；is_valid 不受其影响——OVERWRITE 导入时才真正拒，预检只做提示。 */
    @Test
    void validateImportFlagsPublishedConflicts() {
        RoutePackage.RouteNode node = new RoutePackage.RouteNode(
                "b1", "BACKEND", "/api/new", "http://new:8080", 1, null,
                List.of(), List.of(), List.of());
        RoutePackage pkg = new RoutePackage("1.0", 0L, List.of(node));

        Route published = Route.builder().id(50L).routeName("b1")
                .status("PUBLISHED").path("/api/old").build();
        when(routeService.getOne(any(LambdaQueryWrapper.class), eq(false))).thenReturn(published);

        Map<String, Object> result = transferService.validateImport(pkg, null);
        assertEquals(List.of("b1"), result.get("published_conflicts"),
                "PUBLISHED 同名必须显式标注（OVERWRITE 导入将被拒）");
        assertEquals(List.of("b1"), result.get("conflicts"), "同名冲突口径不变");
        assertEquals(true, result.get("is_valid"),
                "published_conflicts 只是提示，不算 invalid（拒收发生在导入侧）");
    }

    /** 无冲突包场景 published_conflicts 键恒在（空数组），前端渲染无需判缺失。 */
    @Test
    void validateImportAlwaysCarriesPublishedConflictsKey() {
        RoutePackage.RouteNode node = new RoutePackage.RouteNode(
                "clean_route", "BACKEND", "/api/clean", "http://clean:8080", 0, null, List.of(), List.of(), List.of());
        when(routeService.getOne(any(LambdaQueryWrapper.class), eq(false))).thenReturn(null);
        Map<String, Object> result = transferService.validateImport(
                new RoutePackage("1.0", 0L, List.of(node)));
        assertTrue(result.containsKey("published_conflicts"), "键恒在");
        assertTrue(((List<?>) result.get("published_conflicts")).isEmpty());
    }

    @Test
    void importWiresConditionsAndPlugins() {
        RoutePackage.ConditionNode cond = new RoutePackage.ConditionNode(
                "HEADER", "EQ", "X-V", "2", "backend", 0);
        RoutePackage.PluginNode plugin = new RoutePackage.PluginNode("jwt", "{}", 0);
        RoutePackage.RouteNode dispatch = new RoutePackage.RouteNode(
                "dispatch", "DISPATCH", null, null, 0, null,
                List.of(cond), List.of(plugin), List.of());
        RoutePackage.RouteNode backend = new RoutePackage.RouteNode(
                "backend", "BACKEND", "/api/a", "http://a:8080", 0, null,
                List.of(), List.of(), List.of());
        RoutePackage pkg = new RoutePackage("1.0", 0L, List.of(dispatch, backend));

        when(routeService.getOne(any(LambdaQueryWrapper.class), eq(false))).thenReturn(null);
        long[] nextId = {100L};
        when(routeService.save(any(Route.class))).thenAnswer(inv -> {
            inv.getArgument(0, Route.class).setId(nextId[0]++);
            return true;
        });
        Plugin jwt = Plugin.builder().id(10L).pluginId("jwt").build();
        when(pluginMapper.selectList(null)).thenReturn(List.of(jwt));

        Map<String, Object> result = transferService.importRoutes(pkg, "SKIP");
        assertEquals(2, result.get("created"));
        assertTrue(((List<?>) result.get("errors")).isEmpty());
        verify(conditionMapper).insert(argThat((RouteCondition c) ->
                c.getTargetRouteId() != null && "HEADER".equals(c.getConditionType())));
        verify(bindingMapper).insert(argThat((RoutePluginBinding b) ->
                b.getPluginId().equals(10L)));
    }

    @Test
    void importReportsMissingPlugin() {
        RoutePackage.PluginNode plugin = new RoutePackage.PluginNode("nope", "{}", 0);
        RoutePackage.RouteNode node = new RoutePackage.RouteNode(
                "b1", "BACKEND", "/api/a", "http://a:8080", 0, null,
                List.of(), List.of(plugin), List.of());
        RoutePackage pkg = new RoutePackage("1.0", 0L, List.of(node));

        when(routeService.getOne(any(LambdaQueryWrapper.class), eq(false))).thenReturn(null);
        when(routeService.save(any(Route.class))).thenAnswer(inv -> {
            inv.getArgument(0, Route.class).setId(100L);
            return true;
        });
        when(pluginMapper.selectList(null)).thenReturn(List.of());

        Map<String, Object> result = transferService.importRoutes(pkg, "SKIP");
        assertEquals(1, ((List<?>) result.get("errors")).size());
        assertTrue(((List<?>) result.get("errors")).get(0).toString().contains("nope"));
    }

    // ==================== 预检 ====================

    @Test
    void validateCleanPackage() {
        RoutePackage.RouteNode node = new RoutePackage.RouteNode(
                "b1", "BACKEND", "/api/a", "http://a:8080", 0, null, List.of(), List.of(), List.of());
        when(routeService.getOne(any(LambdaQueryWrapper.class), eq(false))).thenReturn(null);

        Map<String, Object> result = transferService.validateImport(new RoutePackage("1.0", 0L, List.of(node)));
        assertEquals(true, result.get("is_valid"));
        assertTrue(((List<?>) result.get("conflicts")).isEmpty());
    }

    @Test
    void validateDetectsConflict() {
        RoutePackage.RouteNode node = new RoutePackage.RouteNode(
                "b1", "BACKEND", "/api/a", "http://a:8080", 0, null, List.of(), List.of(), List.of());
        when(routeService.getOne(any(LambdaQueryWrapper.class), eq(false)))
                .thenReturn(Route.builder().id(1L).routeName("b1").build());

        Map<String, Object> result = transferService.validateImport(new RoutePackage("1.0", 0L, List.of(node)));
        assertEquals(List.of("b1"), result.get("conflicts"));
    }

    @Test
    void validateDetectsMissingPluginAndTarget() {
        RoutePackage.ConditionNode cond = new RoutePackage.ConditionNode(
                "HEADER", "EQ", "X-V", "2", "ghost-route", 0);
        RoutePackage.PluginNode plugin = new RoutePackage.PluginNode("ghost-plugin", "{}", 0);
        RoutePackage.RouteNode node = new RoutePackage.RouteNode(
                "d1", "DISPATCH", null, null, 0, null, List.of(cond), List.of(plugin), List.of());
        when(routeService.getOne(any(LambdaQueryWrapper.class), eq(false))).thenReturn(null);
        when(pluginMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(null);

        Map<String, Object> result = transferService.validateImport(new RoutePackage("1.0", 0L, List.of(node)));
        assertEquals(false, result.get("is_valid"));
        assertEquals(List.of("ghost-plugin"), result.get("missing_plugins"));
        assertEquals(List.of("ghost-route"), result.get("missing_targets"));
    }

    @Test
    void validateDetectsCycle() {
        RoutePackage.ConditionNode toB = new RoutePackage.ConditionNode("HEADER", "EQ", "X", "1", "rb", 0);
        RoutePackage.ConditionNode toA = new RoutePackage.ConditionNode("HEADER", "EQ", "X", "2", "ra", 0);
        RoutePackage.RouteNode a = new RoutePackage.RouteNode("ra", "DISPATCH", null, null, 0, null,
                List.of(toB), List.of(), List.of());
        RoutePackage.RouteNode b = new RoutePackage.RouteNode("rb", "DISPATCH", null, null, 0, null,
                List.of(toA), List.of(), List.of());
        when(routeService.getOne(any(LambdaQueryWrapper.class), eq(false))).thenReturn(null);

        Map<String, Object> result = transferService.validateImport(new RoutePackage("1.0", 0L, List.of(a, b)));
        assertEquals(false, result.get("is_valid"));
        assertFalse(((List<?>) result.get("cycle_warnings")).isEmpty());
    }

    // ==================== P2-2 多环境：导出指纹 / 导入目标环境 / 旧包兼容 ====================

    private Route envRoute(long id, String name, String environment) {
        Route r = Route.builder().id(id).routeName(name).routeType("BACKEND")
                .path("/" + name).upstreamUrl("http://" + name).sortOrder(0).build();
        r.setEnvironment(environment);
        return r;
    }

    @Test
    void exportSingleEnvironmentFingerprint() {
        when(routeService.listRoutes(null, null, null)).thenReturn(List.of(envRoute(1L, "b1", "default")));
        when(routeService.listByIds(anySet())).thenReturn(List.of(envRoute(1L, "b1", "default")));
        when(conditionMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of());
        when(bindingMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of());

        RoutePackage pkg = transferService.exportRoutes(null, null);
        assertEquals("default", pkg.environment(), "单环境导出指纹为该环境标识");
    }

    @Test
    void exportMixedEnvironmentFingerprint() {
        when(routeService.listRoutes(null, null, null))
                .thenReturn(List.of(envRoute(1L, "b1", "default"), envRoute(2L, "b2", "staging")));
        when(routeService.listByIds(anySet()))
                .thenReturn(List.of(envRoute(1L, "b1", "default"), envRoute(2L, "b2", "staging")));
        when(conditionMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of());
        when(bindingMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of());

        RoutePackage pkg = transferService.exportRoutes(null, null);
        assertEquals("mixed", pkg.environment(), "混合环境导出指纹为 mixed");
    }

    @Test
    void importLegacyPackageWithoutEnvironmentLandsInDefault() {
        RoutePackage.RouteNode node = new RoutePackage.RouteNode(
                "legacy", "BACKEND", "/api/l", "http://l:8080", 0, null, List.of(), List.of(), List.of());
        // 旧包：environment 组件为 null（Jackson 反序列化旧 JSON 的等价形态）
        RoutePackage pkg = new RoutePackage("1.0", 0L, List.of(node), null);

        when(routeService.getOne(any(LambdaQueryWrapper.class), eq(false))).thenReturn(null);
        when(routeService.save(any(Route.class))).thenAnswer(inv -> {
            inv.getArgument(0, Route.class).setId(300L);
            return true;
        });
        when(pluginMapper.selectList(null)).thenReturn(List.of());

        Map<String, Object> result = transferService.importRoutes(pkg, "SKIP");
        assertEquals(1, result.get("created"));
        assertEquals("default", result.get("environment"), "旧包目标环境 = default");
        assertEquals("default", result.get("package_environment"));
        org.mockito.ArgumentCaptor<Route> captor = org.mockito.ArgumentCaptor.forClass(Route.class);
        verify(routeService).save(captor.capture());
        assertEquals("default", captor.getValue().getEnvironment(), "旧包导入落 default 环境");
    }

    @Test
    void importWithTargetEnvironmentCreatesInThatEnvironment() {
        RoutePackage.RouteNode node = new RoutePackage.RouteNode(
                "stg", "BACKEND", "/api/s", "http://s:8080", 0, null, List.of(), List.of(), List.of());
        RoutePackage pkg = new RoutePackage("1.0", 0L, List.of(node), "default");

        when(routeService.getOne(any(LambdaQueryWrapper.class), eq(false))).thenReturn(null);
        when(routeService.save(any(Route.class))).thenAnswer(inv -> {
            inv.getArgument(0, Route.class).setId(301L);
            return true;
        });
        when(pluginMapper.selectList(null)).thenReturn(List.of());

        Map<String, Object> result = transferService.importRoutes(pkg, "SKIP", "staging");
        assertEquals("staging", result.get("environment"), "目标环境取请求参数");
        org.mockito.ArgumentCaptor<Route> captor = org.mockito.ArgumentCaptor.forClass(Route.class);
        verify(routeService).save(captor.capture());
        assertEquals("staging", captor.getValue().getEnvironment());
    }

    @Test
    void importSameNameInDifferentEnvironmentTreatedAsNew() {
        // default 环境已有 b1；导入目标 staging → 同名视为新增
        RoutePackage.RouteNode node = new RoutePackage.RouteNode(
                "b1", "BACKEND", "/api/a", "http://a:8080", 0, null, List.of(), List.of(), List.of());
        RoutePackage pkg = new RoutePackage("1.0", 0L, List.of(node), "default");

        when(routeService.getOne(any(LambdaQueryWrapper.class), eq(false))).thenReturn(null);
        when(routeService.save(any(Route.class))).thenAnswer(inv -> {
            inv.getArgument(0, Route.class).setId(302L);
            return true;
        });
        when(pluginMapper.selectList(null)).thenReturn(List.of());

        Map<String, Object> result = transferService.importRoutes(pkg, "SKIP", "staging");
        assertEquals(1, result.get("created"), "环境不同即视为新增");
        assertEquals(0, result.get("skipped"));
    }

    @Test
    void importRejectsInvalidTargetEnvironment() {
        RoutePackage pkg = new RoutePackage("1.0", 0L, List.of());
        // S20-B4：目标环境标识非法 = 纯入参 → PARAM_ERROR(10100)（normalizeEnvironment 同口径）
        fun.commons.framework4j.web.ApiException e = assertThrows(
                fun.commons.framework4j.web.ApiException.class,
                () -> transferService.importRoutes(pkg, "SKIP", "INVALID ENV"));
        assertEquals(10100, e.getCode());
    }

    @Test
    void validateImportShowsTargetAndPackageEnvironment() {
        RoutePackage.RouteNode node = new RoutePackage.RouteNode(
                "b1", "BACKEND", "/api/a", "http://a:8080", 0, null, List.of(), List.of(), List.of());
        when(routeService.getOne(any(LambdaQueryWrapper.class), eq(false))).thenReturn(null);

        // 旧包 + 缺省目标：environment=default，package_environment=default
        Map<String, Object> legacy = transferService.validateImport(new RoutePackage("1.0", 0L, List.of(node)));
        assertEquals("default", legacy.get("environment"));
        assertEquals("default", legacy.get("package_environment"));

        // 旧包 + 指定目标 staging：conflicts 按 staging 环境内比对
        Map<String, Object> targeted = transferService.validateImport(
                new RoutePackage("1.0", 0L, List.of(node), null), "staging");
        assertEquals("staging", targeted.get("environment"));
        assertEquals("default", targeted.get("package_environment"));
        assertTrue(((List<?>) targeted.get("conflicts")).isEmpty(),
                "default 环境的同名路由不应算入 staging 的 conflicts");
    }

    @Test
    void exportEmptyWithEnvironmentFilterCarriesFingerprint() {
        when(routeService.listRoutes(null, null, null, null, "staging")).thenReturn(List.of());
        RoutePackage pkg = transferService.exportRoutes(null, null, "staging");
        assertEquals("staging", pkg.environment());
        assertTrue(pkg.routes().isEmpty());
    }

    // ==================== S13-B2：路由包携带 SCG 谓词/过滤器/metadata ====================

    /** 导出带出谓词/过滤器/metadata，嵌套子路由（children 内）同样带出且有序。 */
    @Test
    void exportCarriesPredicatesFiltersMetadataForNestedChildren() {
        Route parent = Route.builder().id(1L).routeName("p").routeType("DISPATCH")
                .metadata("{\"team\":\"pay\"}").build();
        Route child = Route.builder().id(2L).routeName("c").routeType("BACKEND")
                .parentRouteId(1L).path("/api/c").metadata("{\"gray\":true}").build();
        when(routeService.listRoutes(null, null, null)).thenReturn(List.of(parent, child));
        when(routeService.listByIds(anyCollection())).thenReturn(List.of(parent, child));
        when(conditionMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of());
        when(bindingMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of());
        when(predicateMapper.selectList(any())).thenReturn(List.of(
                fun.commons.gateway4j.common.model.RoutePredicate.builder()
                        .id(30L).routeId(1L).definition("Method=GET,POST").sortOrder(1).build(),
                fun.commons.gateway4j.common.model.RoutePredicate.builder()
                        .id(20L).routeId(1L).definition("Host=api.example.com").sortOrder(0).build(),
                fun.commons.gateway4j.common.model.RoutePredicate.builder()
                        .id(40L).routeId(2L).definition("Cookie=session,^v1$").sortOrder(0).build()));
        when(filterMapper.selectList(any())).thenReturn(List.of(
                fun.commons.gateway4j.common.model.RouteFilter.builder()
                        .id(50L).routeId(2L).definition("StripPrefix=1").sortOrder(0).build()));

        RoutePackage pkg = transferService.exportRoutes(List.of(1L, 2L), null);

        RoutePackage.RouteNode parentNode = pkg.routes().stream()
                .filter(n -> "p".equals(n.routeName())).findFirst().orElseThrow();
        assertEquals(List.of("Host=api.example.com", "Method=GET,POST"), parentNode.predicates(),
                "父节点谓词带出且按 sort_order 有序");
        assertEquals(List.of(), parentNode.filters(), "无行节点 filters 为空数组");
        assertEquals("{\"team\":\"pay\"}", parentNode.metadata(), "metadata 随节点带出");

        assertEquals(1, parentNode.children().size());
        RoutePackage.RouteNode childNode = parentNode.children().get(0);
        assertEquals(List.of("Cookie=session,^v1$"), childNode.predicates(),
                "嵌套子路由的谓词同样带出");
        assertEquals(List.of("StripPrefix=1"), childNode.filters());
        assertEquals("{\"gray\":true}", childNode.metadata());
    }

    /** N+1 钉（票面要求）：整包路由（含嵌套子路由）一次批量装载——谓词/过滤器各恰好一条 IN 查询。 */
    @Test
    void exportLoadsDefinitionsInExactlyTwoQueriesRegardlessOfRouteCount() {
        java.util.List<Route> routes = new java.util.ArrayList<>();
        for (long i = 1; i <= 5; i++) {
            Route r = Route.builder().id(i).routeName("r" + i).routeType("BACKEND")
                    .path("/r" + i).upstreamUrl("http://r" + i).sortOrder((int) i).build();
            routes.add(r);
        }
        when(routeService.listRoutes(null, null, null)).thenReturn(routes);
        when(routeService.listByIds(anySet())).thenReturn(routes);
        when(conditionMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of());
        when(bindingMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of());
        when(predicateMapper.selectList(any())).thenReturn(List.of());
        when(filterMapper.selectList(any())).thenReturn(List.of());

        transferService.exportRoutes(null, null);

        verify(predicateMapper, times(1)).selectList(any());
        verify(filterMapper, times(1)).selectList(any());
    }

    /** 导入新建路由：predicates 里的 Path= 是 path 的真相源（抽取落 gw_route.path），谓词/过滤器落行（sort_order 从 0）。 */
    @Test
    void importCreatesRouteWithPredicatesFiltersAndExtractedPath() {
        RoutePackage.RouteNode node = new RoutePackage.RouteNode(
                "scg1", "BACKEND", null, "http://a:8080", 0, null,
                List.of(), List.of(), List.of(),
                List.of("Path=/api/scg1", "Host=api.example.com"),
                List.of("StripPrefix=1"),
                "{\"team\":\"pay\"}");
        RoutePackage pkg = new RoutePackage("1.0", 0L, List.of(node));

        when(routeService.getOne(any(LambdaQueryWrapper.class), eq(false))).thenReturn(null);
        when(routeService.save(any(Route.class))).thenAnswer(inv -> {
            inv.getArgument(0, Route.class).setId(400L);
            return true;
        });
        when(pluginMapper.selectList(null)).thenReturn(List.of());

        Map<String, Object> result = transferService.importRoutes(pkg, "SKIP");
        assertEquals(1, result.get("created"));

        org.mockito.ArgumentCaptor<Route> routeCap = org.mockito.ArgumentCaptor.forClass(Route.class);
        verify(routeService).save(routeCap.capture());
        assertEquals("/api/scg1", routeCap.getValue().getPath(),
                "包内 predicates 出现 Path= 时以它为 path 的真相源（不静默二选一：不一致已在预检/导入拒收）");
        assertEquals("{\"team\":\"pay\"}", routeCap.getValue().getMetadata());

        org.mockito.ArgumentCaptor<fun.commons.gateway4j.common.model.RoutePredicate> predCap =
                org.mockito.ArgumentCaptor.forClass(fun.commons.gateway4j.common.model.RoutePredicate.class);
        verify(predicateMapper, times(1)).insert(predCap.capture());
        assertEquals(400L, predCap.getAllValues().get(0).getRouteId());
        assertEquals("Host=api.example.com", predCap.getAllValues().get(0).getDefinition(),
                "Path= 抽取后不落行（由 path 生成唯一 Path 谓词），剩余谓词落行");
        assertEquals(0, predCap.getAllValues().get(0).getSortOrder());

        org.mockito.ArgumentCaptor<fun.commons.gateway4j.common.model.RouteFilter> filterCap =
                org.mockito.ArgumentCaptor.forClass(fun.commons.gateway4j.common.model.RouteFilter.class);
        verify(filterMapper, times(1)).insert(filterCap.capture());
        assertEquals("StripPrefix=1", filterCap.getAllValues().get(0).getDefinition());
        assertEquals(0, filterCap.getAllValues().get(0).getSortOrder());
    }

    /** 旧包（无 predicates/filters/metadata 字段）导入：path 以包内 path 为准、metadata 缺省 {}、不写 SCG 行。 */
    @Test
    void importLegacyPackageWithoutScgWritesNoScgRows() {
        RoutePackage.RouteNode node = new RoutePackage.RouteNode(
                "legacy", "BACKEND", "/api/l", "http://l:8080", 0, null, List.of(), List.of(), List.of());
        RoutePackage pkg = new RoutePackage("1.0", 0L, List.of(node));

        when(routeService.getOne(any(LambdaQueryWrapper.class), eq(false))).thenReturn(null);
        when(routeService.save(any(Route.class))).thenAnswer(inv -> {
            inv.getArgument(0, Route.class).setId(401L);
            return true;
        });
        when(pluginMapper.selectList(null)).thenReturn(List.of());

        Map<String, Object> result = transferService.importRoutes(pkg, "SKIP");
        assertEquals(1, result.get("created"));

        org.mockito.ArgumentCaptor<Route> routeCap = org.mockito.ArgumentCaptor.forClass(Route.class);
        verify(routeService).save(routeCap.capture());
        assertEquals("/api/l", routeCap.getValue().getPath());
        assertEquals("{}", routeCap.getValue().getMetadata(), "metadata 缺省 {}");
        verify(predicateMapper, never()).insert(any(fun.commons.gateway4j.common.model.RoutePredicate.class));
        verify(filterMapper, never()).insert(any(fun.commons.gateway4j.common.model.RouteFilter.class));
    }

    /** OVERWRITE 命中既有路由：谓词/过滤器整体替换（删旧插新），Path= 重写 path。 */
    @Test
    void importOverwriteReplacesPredicatesFiltersAndRewritesPath() {
        RoutePackage.RouteNode node = new RoutePackage.RouteNode(
                "b1", "BACKEND", "/api/new", "http://new:8080", 1, null,
                List.of(), List.of(), List.of(),
                List.of("Path=/api/new", "Method=POST"),
                List.of("StripPrefix=1"),
                "{\"v\":2}");
        RoutePackage pkg = new RoutePackage("1.0", 0L, List.of(node));

        Route existing = Route.builder().id(50L).routeName("b1").path("/api/old").build();
        when(routeService.getOne(any(LambdaQueryWrapper.class), eq(false))).thenReturn(existing);
        when(routeService.updateById(any(Route.class))).thenReturn(true);
        when(pluginMapper.selectList(null)).thenReturn(List.of());

        Map<String, Object> result = transferService.importRoutes(pkg, "OVERWRITE");
        assertEquals(1, result.get("updated"));

        assertEquals("/api/new", existing.getPath(), "Path= 抽取重写 path");
        assertEquals("{\"v\":2}", existing.getMetadata(), "metadata 整体替换");

        verify(predicateMapper, times(1)).delete(any(LambdaQueryWrapper.class));
        org.mockito.ArgumentCaptor<fun.commons.gateway4j.common.model.RoutePredicate> predCap =
                org.mockito.ArgumentCaptor.forClass(fun.commons.gateway4j.common.model.RoutePredicate.class);
        verify(predicateMapper, times(1)).insert(predCap.capture());
        assertEquals(50L, predCap.getAllValues().get(0).getRouteId());
        assertEquals("Method=POST", predCap.getAllValues().get(0).getDefinition());
        assertEquals(0, predCap.getAllValues().get(0).getSortOrder());

        verify(filterMapper, times(1)).delete(any(LambdaQueryWrapper.class));
        verify(filterMapper, times(1)).insert(any(fun.commons.gateway4j.common.model.RouteFilter.class));
    }

    /**
     * OVERWRITE 且包内无 Path=（如纯 Host 路由）：path 必须真正清 NULL——
     * MyBatis-Plus updateById（NOT_NULL 策略）会跳过 null 列（S13-B1 前车之鉴），
     * 必须走定向 set-null 更新（routeService.clearPath）。
     */
    @Test
    void importOverwriteWithoutPathPredicateClearsExistingPathViaTargetedUpdate() {
        RoutePackage.RouteNode node = new RoutePackage.RouteNode(
                "b1", "BACKEND", null, "http://new:8080", 0, null,
                List.of(), List.of(), List.of(),
                List.of("Host=api.example.com"), List.of(), null);
        RoutePackage pkg = new RoutePackage("1.0", 0L, List.of(node));

        Route existing = Route.builder().id(50L).routeName("b1").path("/api/old").build();
        when(routeService.getOne(any(LambdaQueryWrapper.class), eq(false))).thenReturn(existing);
        when(routeService.updateById(any(Route.class))).thenReturn(true);
        when(pluginMapper.selectList(null)).thenReturn(List.of());

        transferService.importRoutes(pkg, "OVERWRITE");

        assertNull(existing.getPath(), "包内无 path 且无 Path= → 内存实体 path 清 null");
        // 真库 path 残留由定向 set-null 更新兜底（NOT_NULL 策略前车之鉴）
        verify(routeService).clearPath(50L);
    }

    /** 包内 path 与 Path= 不一致 → 正式导入整单拒收（10100），不落任何路由。 */
    @Test
    void importRejectsPathConflictingWithPathPredicate() {
        RoutePackage.RouteNode node = new RoutePackage.RouteNode(
                "bad", "BACKEND", "/api/other", "http://a:8080", 0, null,
                List.of(), List.of(), List.of(),
                List.of("Path=/api/scg"), List.of(), null);
        RoutePackage pkg = new RoutePackage("1.0", 0L, List.of(node));

        fun.commons.framework4j.web.ApiException ex =
                assertThrows(fun.commons.framework4j.web.ApiException.class,
                        () -> transferService.importRoutes(pkg, "SKIP"));
        assertEquals(10100, ex.getCode());
        assertTrue(ex.getMessage().contains("bad"), "错误文案须含路由名，实际: " + ex.getMessage());
        verify(routeService, never()).save(any(Route.class));
        verify(predicateMapper, never()).insert(
                any(fun.commons.gateway4j.common.model.RoutePredicate.class));
    }

    /** 预检报出坏定义（超长 / path 与 Path= 不一致），条目可读、is_valid=false、干净路由不受牵连。 */
    @Test
    void validateReportsInvalidDefinitions() {
        String tooLong = "Header=x," + "a".repeat(500);
        RoutePackage.RouteNode overlong = new RoutePackage.RouteNode(
                "over", "BACKEND", "/api/over", "http://o:8080", 0, null,
                List.of(), List.of(), List.of(),
                List.of(tooLong), List.of(), null);
        RoutePackage.RouteNode mismatch = new RoutePackage.RouteNode(
                "clash", "BACKEND", "/api/other", "http://c:8080", 0, null,
                List.of(), List.of(), List.of(),
                List.of("Path=/api/scg"), List.of(), null);
        RoutePackage.RouteNode clean = new RoutePackage.RouteNode(
                "clean", "BACKEND", "/api/clean", "http://ok:8080", 0, null,
                List.of(), List.of(), List.of(),
                List.of("Host=ok.example.com"), List.of(), null);
        RoutePackage pkg = new RoutePackage("1.0", 0L, List.of(overlong, mismatch, clean));
        when(routeService.getOne(any(LambdaQueryWrapper.class), eq(false))).thenReturn(null);

        Map<String, Object> result = transferService.validateImport(pkg);

        assertEquals(false, result.get("is_valid"), "坏定义必须让预检不通过");
        List<?> invalidDefs = (List<?>) result.get("invalid_definitions");
        assertEquals(2, invalidDefs.size(), "两条坏定义各报一条，干净路由不受牵连");
        assertTrue(invalidDefs.get(0).toString().contains("over"), "条目须可读（含路由名）: " + invalidDefs.get(0));
        assertTrue(invalidDefs.get(0).toString().contains("超长"));
        assertTrue(invalidDefs.get(1).toString().contains("clash"), "条目须可读（含路由名）: " + invalidDefs.get(1));
    }

    /** 预检干净包：invalid_definitions 为空数组且 is_valid 不受影响（既有四类结果保持）。 */
    @Test
    void validateCleanPackageHasEmptyInvalidDefinitions() {
        RoutePackage.RouteNode node = new RoutePackage.RouteNode(
                "b1", "BACKEND", "/api/a", "http://a:8080", 0, null, List.of(), List.of(), List.of());
        when(routeService.getOne(any(LambdaQueryWrapper.class), eq(false))).thenReturn(null);

        Map<String, Object> result = transferService.validateImport(new RoutePackage("1.0", 0L, List.of(node)));
        assertEquals(true, result.get("is_valid"));
        assertEquals(List.of(), result.get("invalid_definitions"));
    }

    /**
     * 预检<b>收集式</b>（V 审读补票）：同一节点上的全部结构问题一次报全、互不遮蔽——
     * 每条坏定义串各报一条、path 与 Path= 不一致也报，用户不该改一处再跑一次才发现下一处。
     */
    @Test
    void validateCollectsAllProblemsOfOneNodeNotOnlyTheFirst() {
        String overlongPredicate = "Header=x," + "a".repeat(500);
        String overlongFilter = "Header=y," + "b".repeat(500);
        RoutePackage.RouteNode node = new RoutePackage.RouteNode(
                "multi", "BACKEND", "/api/other", "http://m:8080", 0, null,
                List.of(), List.of(), List.of(),
                List.of(overlongPredicate, "Path=/api/scg"),
                List.of(overlongFilter),
                null);
        when(routeService.getOne(any(LambdaQueryWrapper.class), eq(false))).thenReturn(null);

        Map<String, Object> result = transferService.validateImport(new RoutePackage("1.0", 0L, List.of(node)));

        assertEquals(false, result.get("is_valid"));
        List<?> invalidDefs = (List<?>) result.get("invalid_definitions");
        assertEquals(3, invalidDefs.size(), "三条问题须全部报出（超长谓词 + path≠Path= 不一致 + 超长 filter），实际: "
                + invalidDefs);
        assertTrue(invalidDefs.get(0).toString().contains("multi") && invalidDefs.get(0).toString().contains("超长"),
                "第 1 条 = 超长谓词，可读含路由名: " + invalidDefs.get(0));
        assertTrue(invalidDefs.get(1).toString().contains("multi")
                        && invalidDefs.get(1).toString().contains("不一致"),
                "第 2 条 = path 与 Path= 不一致: " + invalidDefs.get(1));
        assertTrue(invalidDefs.get(2).toString().contains("multi") && invalidDefs.get(2).toString().contains("超长"),
                "第 3 条 = 超长 filter: " + invalidDefs.get(2));
    }

    /** 正式导入保持 fail-fast：多问题节点仍 10100 整单拒收、零落库（首条错误信息照旧）。 */
    @Test
    void importMultiProblemNodeStillFailsFastWith10100AndZeroWrites() {
        String overlongPredicate = "Header=x," + "a".repeat(500);
        RoutePackage.RouteNode node = new RoutePackage.RouteNode(
                "multi", "BACKEND", "/api/other", "http://m:8080", 0, null,
                List.of(), List.of(), List.of(),
                List.of(overlongPredicate, "Path=/api/scg"),
                List.of(), null);
        RoutePackage pkg = new RoutePackage("1.0", 0L, List.of(node));

        fun.commons.framework4j.web.ApiException ex =
                assertThrows(fun.commons.framework4j.web.ApiException.class,
                        () -> transferService.importRoutes(pkg, "SKIP"));
        assertEquals(10100, ex.getCode());
        assertTrue(ex.getMessage().contains("超长"), "首条问题（列表序第一个）照旧报出: " + ex.getMessage());
        verify(routeService, never()).save(any(Route.class));
        verify(predicateMapper, never()).insert(
                any(fun.commons.gateway4j.common.model.RoutePredicate.class));
        verify(filterMapper, never()).insert(
                any(fun.commons.gateway4j.common.model.RouteFilter.class));
    }
}
