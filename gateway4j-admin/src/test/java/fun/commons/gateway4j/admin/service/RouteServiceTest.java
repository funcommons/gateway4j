package fun.commons.gateway4j.admin.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import fun.commons.gateway4j.common.mapper.RouteConditionMapper;
import fun.commons.gateway4j.common.mapper.RouteFilterMapper;
import fun.commons.gateway4j.common.mapper.RouteMapper;
import fun.commons.gateway4j.common.mapper.RoutePluginBindingMapper;
import fun.commons.gateway4j.common.mapper.RoutePredicateMapper;
import fun.commons.gateway4j.common.exception.BusinessException;
import fun.commons.gateway4j.common.model.Plugin;
import fun.commons.gateway4j.common.model.Route;
import fun.commons.gateway4j.common.model.RouteCondition;
import fun.commons.gateway4j.common.model.RouteFilter;
import fun.commons.gateway4j.common.model.RoutePluginBinding;
import fun.commons.gateway4j.common.model.RoutePredicate;
import fun.commons.gateway4j.engine.route.validator.RouteValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.context.ApplicationEventPublisher;

import java.lang.reflect.Field;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.LongStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class RouteServiceTest {

    @Mock private RouteMapper routeMapper;
    @Mock private RouteConditionMapper conditionMapper;
    @Mock private RoutePluginBindingMapper bindingMapper;
    @Mock private RouteValidator routeValidator;
    @Mock private PluginService pluginService;
    @Mock private ApplicationEventPublisher eventPublisher;
    @Mock private RouteVersionService routeVersionService;
    @Mock private RoutePredicateMapper predicateMapper;
    @Mock private RouteFilterMapper filterMapper;
    @Mock private fun.commons.gateway4j.admin.mapper.RouteCanvasMapper canvasMapper;

    private RouteService routeService;

    private Route testRoute;

    @BeforeEach
    void setUp() throws Exception {
        MockitoAnnotations.openMocks(this);
        // S13-B1：装载服务用真实实例（mock 仅是其依赖的两个 mapper）——
        // 列表树/详情的 N+1 钉（mapper 调用次数）只有在真装载服务下才可验证
        RouteScgService routeScgService = new RouteScgService(predicateMapper, filterMapper);
        routeService = new RouteService(conditionMapper, bindingMapper, routeValidator, pluginService,
                eventPublisher, routeVersionService, routeScgService, canvasMapper);
        setBaseMapper(routeService, routeMapper);

        // 纯单测无 MyBatis-Plus 启动流程：手动注册 Route 的 TableInfo，
        // 否则 LambdaQueryWrapper 解析 Route::getEnvironment 时报
        // "can not find lambda cache for this entity"
        if (com.baomidou.mybatisplus.core.metadata.TableInfoHelper.getTableInfo(Route.class) == null) {
            com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                    new org.apache.ibatis.builder.MapperBuilderAssistant(
                            new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""),
                    Route.class);
        }
        initTableInfo(RoutePredicate.class);
        initTableInfo(RouteFilter.class);
        initTableInfo(fun.commons.gateway4j.common.model.RouteCanvas.class);

        testRoute = Route.builder()
                .id(1L).routeName("test-route").routeType("BACKEND")
                .path("/api/users").upstreamUrl("http://users:8080")
                .status("DRAFT").sortOrder(0).build();

        // 装载服务的插行成功为缺省口径（个别用例再自行覆盖为失败）
        when(predicateMapper.insert(any(RoutePredicate.class))).thenReturn(1);
        when(filterMapper.insert(any(RouteFilter.class))).thenReturn(1);
    }

    private void initTableInfo(Class<?> entity) {
        if (com.baomidou.mybatisplus.core.metadata.TableInfoHelper.getTableInfo(entity) == null) {
            com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                    new org.apache.ibatis.builder.MapperBuilderAssistant(
                            new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""), entity);
        }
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
    void createRouteWithoutConditions() {
        when(routeMapper.insert(any(Route.class))).thenAnswer(invocation -> {
            Route r = invocation.getArgument(0);
            r.setId(1L);
            return 1;
        });

        Route result = routeService.createRoute(testRoute, null, null);
        assertNotNull(result);
        verify(routeMapper).insert(testRoute);
        verify(conditionMapper, never()).insert(any(RouteCondition.class));
    }

    // ------------------------------------------------------------------
    // S24-B3 A2（B2b 遗留）：路由创建 / 更新直插绑定前对每个 bindings[].binding_config
    // 走 BindingConfigs.requireObject（必须是 JSON 对象，非对象 → PARAM_ERROR 10100），
    // 且校验在任何写库之前（零写库）——与共享段 / 绑定端点同口径收口。
    // ------------------------------------------------------------------

    /** 创建路径：任一 binding_config 非对象 → 10100，零写库（不建路由、不插绑定）。 */
    @Test
    void createRouteWithBindingsRejectsNonObjectBindingConfig() {
        fun.commons.framework4j.web.ApiException ex = assertThrows(
                fun.commons.framework4j.web.ApiException.class,
                () -> routeService.createRouteWithBindings(testRoute, null, List.of(
                        new RouteService.BindingInput(3L, "{\"ok\":1}"),
                        new RouteService.BindingInput(4L, "[1,2]"))));
        assertEquals(10100, ex.getCode());
        assertTrue(ex.getMessage().contains("binding_config"), ex.getMessage());
        verify(routeMapper, never()).insert(any(Route.class));
        verify(bindingMapper, never()).insert(any(RoutePluginBinding.class));
    }

    /** 更新路径：任一 binding_config 非对象 → 10100，零写库（不改路由、不删不插绑定）。 */
    @Test
    void updateRouteWithBindingsRejectsNonObjectBindingConfig() {
        fun.commons.framework4j.web.ApiException ex = assertThrows(
                fun.commons.framework4j.web.ApiException.class,
                () -> routeService.updateRouteWithBindings(testRoute, null, List.of(
                        new RouteService.BindingInput(3L, "not-json"))));
        assertEquals(10100, ex.getCode());
        verify(routeMapper, never()).updateById(any(Route.class));
        verify(bindingMapper, never()).delete(any(LambdaQueryWrapper.class));
        verify(bindingMapper, never()).insert(any(RoutePluginBinding.class));
    }

    // ------------------------------------------------------------------
    // S24-B6：路由创建 / 更新 bindings[] 的重复绑定（F 步评审遗留）——
    // ① 同一请求重复 plugin_id 保存前拒绝（10402「该插件已绑定该路由」，零写库）；
    // ② 并发 / 既有行撞 uk_binding_route_plugin 的 DuplicateKeyException 翻 10402
    //   （照 RouteBindingService.bindPlugin 的 catch + initCause 写法，只接该异常）。
    // ------------------------------------------------------------------

    /** 创建路径：同一请求 bindings[] 重复 plugin_id → 10402，零写库（不建路由、不插绑定）。 */
    @Test
    void createRouteWithBindingsRejectsDuplicatePluginIds() {
        fun.commons.framework4j.web.ApiException ex = assertThrows(
                fun.commons.framework4j.web.ApiException.class,
                () -> routeService.createRouteWithBindings(testRoute, null, List.of(
                        new RouteService.BindingInput(3L, "{}"),
                        new RouteService.BindingInput(4L, "{}"),
                        new RouteService.BindingInput(3L, "{\"ttl\":5}"))));
        assertEquals(10402, ex.getCode(), "重复绑定 = STATE_CONFLICT");
        assertEquals("该插件已绑定该路由", ex.getMessage());
        verify(routeMapper, never()).insert(any(Route.class));
        verify(bindingMapper, never()).insert(any(RoutePluginBinding.class));
        verify(eventPublisher, never())
                .publishEvent(any(fun.commons.gateway4j.engine.config.event.ConfigChangeEvent.class));
    }

    /** 更新路径：同一请求 bindings[] 重复 plugin_id → 10402，零写库（不改路由、不删不插绑定）。 */
    @Test
    void updateRouteWithBindingsRejectsDuplicatePluginIds() {
        fun.commons.framework4j.web.ApiException ex = assertThrows(
                fun.commons.framework4j.web.ApiException.class,
                () -> routeService.updateRouteWithBindings(testRoute, null, List.of(
                        new RouteService.BindingInput(3L, "{}"),
                        new RouteService.BindingInput(3L, "{}"))));
        assertEquals(10402, ex.getCode());
        assertEquals("该插件已绑定该路由", ex.getMessage());
        verify(routeMapper, never()).updateById(any(Route.class));
        verify(bindingMapper, never()).delete(any(LambdaQueryWrapper.class));
        verify(bindingMapper, never()).insert(any(RoutePluginBinding.class));
    }

    /** 创建路径：落库撞 uk_binding_route_plugin（并发 / 既有行）→ 10402 且保链，零事件。 */
    @Test
    void createRouteWithBindingsTranslatesDuplicateKeyToStateConflict() {
        when(routeMapper.insert(any(Route.class))).thenAnswer(inv -> {
            inv.getArgument(0, Route.class).setId(1L);
            return 1;
        });
        when(bindingMapper.insert(any(RoutePluginBinding.class)))
                .thenReturn(1)
                .thenThrow(new org.springframework.dao.DuplicateKeyException("uk_binding_route_plugin"));

        fun.commons.framework4j.web.ApiException ex = assertThrows(
                fun.commons.framework4j.web.ApiException.class,
                () -> routeService.createRouteWithBindings(testRoute, null, List.of(
                        new RouteService.BindingInput(3L, "{}"),
                        new RouteService.BindingInput(4L, "{}"))));
        assertEquals(10402, ex.getCode(), "唯一索引冲突必须落 10402（非 framework4j 泛化码）");
        assertEquals("该插件已绑定该路由", ex.getMessage());
        assertNotNull(ex.getCause(), "S20-B3 PreserveStackTrace：initCause 保链");
        verify(eventPublisher, never())
                .publishEvent(any(fun.commons.gateway4j.engine.config.event.ConfigChangeEvent.class));
    }

    /** 更新路径：删旧插新途中落库撞唯一索引（并发写同一路由同一插件）→ 10402，不再快照不发事件。 */
    @Test
    void updateRouteWithBindingsTranslatesDuplicateKeyToStateConflict() {
        Route existing = Route.builder().id(1L).routeName("api").routeType("BACKEND")
                .path("/a").upstreamUrl("http://a").status("DRAFT").build();
        when(routeMapper.selectById(1L)).thenReturn(existing);
        when(routeMapper.updateById(any(Route.class))).thenReturn(1);
        when(bindingMapper.insert(any(RoutePluginBinding.class)))
                .thenThrow(new org.springframework.dao.DuplicateKeyException("uk_binding_route_plugin"));

        fun.commons.framework4j.web.ApiException ex = assertThrows(
                fun.commons.framework4j.web.ApiException.class,
                () -> routeService.updateRouteWithBindings(testRoute, null, List.of(
                        new RouteService.BindingInput(3L, "{}"))));
        assertEquals(10402, ex.getCode());
        assertEquals("该插件已绑定该路由", ex.getMessage());
        assertNotNull(ex.getCause());
        // 异常在 insert 循环抛出：版本快照与事件都不发生（真库由事务回滚兜底）
        verify(routeVersionService, never()).recordSnapshot(any(Route.class), any(), any(), any());
        verify(eventPublisher, never())
                .publishEvent(any(fun.commons.gateway4j.engine.config.event.ConfigChangeEvent.class));
    }

    @Test
    void createRouteWithConditions() {
        when(routeMapper.insert(any(Route.class))).thenAnswer(invocation -> {
            Route r = invocation.getArgument(0);
            r.setId(1L);
            return 1;
        });

        RouteCondition cond = RouteCondition.builder()
                .conditionType("HEADER").operator("EQ")
                .conditionKey("X-Version").conditionValue("v2")
                .targetRouteId(2L).priority(0).build();

        Route result = routeService.createRoute(testRoute, List.of(cond), null);
        assertNotNull(result);
        assertEquals(1L, cond.getRouteId());
        verify(conditionMapper).insert(cond);
    }

    @Test
    void createRouteWithPluginIds() {
        when(routeMapper.insert(any(Route.class))).thenAnswer(invocation -> {
            Route r = invocation.getArgument(0);
            r.setId(1L);
            return 1;
        });
        when(bindingMapper.insert(any(RoutePluginBinding.class))).thenReturn(1);

        Route result = routeService.createRoute(testRoute, null, List.of(10L, 20L));
        assertNotNull(result);
        verify(bindingMapper, times(2)).insert(any(RoutePluginBinding.class));
    }

    @Test
    void createDispatchRouteValidatesCycle() {
        testRoute.setRouteType("DISPATCH");
        when(routeMapper.insert(any(Route.class))).thenAnswer(invocation -> {
            Route r = invocation.getArgument(0);
            r.setId(1L);
            return 1;
        });
        when(conditionMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of());

        RouteCondition cond = RouteCondition.builder()
                .conditionType("HEADER").operator("EQ")
                .conditionKey("X-Test").conditionValue("1")
                .targetRouteId(2L).priority(0).build();

        routeService.createRoute(testRoute, List.of(cond), null);
        verify(routeValidator).validateCyclicReference(eq(1L), anyMap());
    }

    @Test
    void createBackendRouteWithoutPathThrows() {
        testRoute.setPath(null);
        // S20-B4：必填缺失 → PARAM_MISSING(10101)
        fun.commons.framework4j.web.ApiException e = assertThrows(
                fun.commons.framework4j.web.ApiException.class,
                () -> routeService.createRoute(testRoute, null, null));
        assertEquals(10101, e.getCode());
    }

    @Test
    void createBackendRouteWithoutUpstreamUrlThrows() {
        testRoute.setUpstreamUrl(null);
        // S20-B4：必填缺失 → PARAM_MISSING(10101)
        fun.commons.framework4j.web.ApiException e = assertThrows(
                fun.commons.framework4j.web.ApiException.class,
                () -> routeService.createRoute(testRoute, null, null));
        assertEquals(10101, e.getCode());
    }

    @Test
    void createDispatchRouteWithoutConditionsThrows() {
        testRoute.setRouteType("DISPATCH");
        // S20-B4 错误码卫生：结构校验 → PARAM_ERROR(10100)，不再借 CONFIG_SYNC_FAILED(10605)
        fun.commons.framework4j.web.ApiException e = assertThrows(
                fun.commons.framework4j.web.ApiException.class,
                () -> routeService.createRoute(testRoute, null, null));
        assertEquals(10100, e.getCode());
        assertEquals("分发路由必须包含至少一个条件", e.getMessage());
    }

    @Test
    void updateRouteSuccess() {
        when(routeMapper.selectById(1L)).thenReturn(testRoute);
        when(routeMapper.updateById(any(Route.class))).thenReturn(1);

        Route update = new Route();
        update.setId(1L);
        update.setRouteName("updated-name");
        routeService.updateRoute(update, null, null);

        verify(routeMapper).updateById(any(Route.class));
    }

    @Test
    void updateRouteNotFound() {
        when(routeMapper.selectById(999L)).thenReturn(null);

        Route update = new Route();
        update.setId(999L);
        assertThrows(BusinessException.class, () -> routeService.updateRoute(update, null, null));
    }

    // ==================== T1：PATCH 静默重置 status（既有缺陷回归） ====================

    /**
     * T1 回归：OFFLINE 路由只 PATCH remark → status 仍 OFFLINE，sort_order/tags/
     * config_version 维持既有值。服务层改为 load-modify-save + 白名单拷贝：
     * 只收 PATCH 可修改字段，status/route_type/config_version 一律不采信入参
     * （null = 请求未携带，由控制器抵消 @Builder.Default 后保证）。
     */
    @Test
    void updateRoutePatchRemarkKeepsOfflineStatusAndUntouchedFields() {
        Route existing = Route.builder().id(1L).routeName("api").routeType("BACKEND")
                .path("/api").upstreamUrl("http://api").status("OFFLINE")
                .sortOrder(5).tags("prod,pay").remark("旧").configVersion(7L).build();
        when(routeMapper.selectById(1L)).thenReturn(existing);
        when(routeMapper.updateById(any(Route.class))).thenReturn(1);

        // 控制器契约：null = 请求未携带（控制器已抵消 @Builder.Default 默认值）
        Route patch = new Route();
        patch.setId(1L);
        patch.setStatus(null);
        patch.setSortOrder(null);
        patch.setTags(null);
        patch.setConfigVersion(null);
        patch.setEnvironment(null);
        patch.setRemark("只改备注");
        routeService.updateRoute(patch, null, null);

        org.mockito.ArgumentCaptor<Route> captor =
                org.mockito.ArgumentCaptor.forClass(Route.class);
        verify(routeMapper).updateById(captor.capture());
        Route saved = captor.getValue();
        assertSame(existing, saved, "应 load-modify-save：更新落在既有实体上");
        assertEquals("OFFLINE", saved.getStatus(), "PATCH remark 不得把 OFFLINE 重置为 DRAFT");
        assertEquals(Integer.valueOf(5), saved.getSortOrder(), "未携带 sort_order 不得被默认 0 覆盖");
        assertEquals("prod,pay", saved.getTags(), "未携带 tags 不得被默认空串覆盖");
        assertEquals(Long.valueOf(7L), saved.getConfigVersion(), "乐观锁版本不得被默认 0 清零");
        assertEquals("只改备注", saved.getRemark());
        assertEquals("/api", saved.getPath());
    }

    /** T1 回归：PUBLISHED 禁改保护不因重构松动（PATCH 仍拒绝、不落任何更新）。
     * S20-B1 错误码卫生：改落 PUBLISHED_ROUTE_IMMUTABLE(10616)，不再借 CONFIG_SYNC_FAILED(10605)。 */
    @Test
    void updateRouteStillRejectsPublishedRoute() {
        Route existing = Route.builder().id(1L).routeName("api").routeType("BACKEND")
                .status("PUBLISHED").sortOrder(2).build();
        when(routeMapper.selectById(1L)).thenReturn(existing);

        Route patch = new Route();
        patch.setId(1L);
        patch.setStatus(null);
        patch.setSortOrder(null);
        patch.setTags(null);
        patch.setEnvironment(null);
        patch.setRemark("x");
        BusinessException ex = assertThrows(BusinessException.class,
                () -> routeService.updateRoute(patch, null, null));
        assertEquals(10616, ex.getCode());
        assertTrue(ex.getMessage().contains("请先下线"), ex.getMessage());
        verify(routeMapper, never()).updateById(any(Route.class));
    }

    /** T1：PATCH 显式携带的合法字段仍正常落库（白名单不放走合法更新）。 */
    @Test
    void updateRouteAppliesExplicitlyCarriedFields() {
        Route existing = Route.builder().id(1L).routeName("api").routeType("BACKEND")
                .path("/old").upstreamUrl("http://old").status("DRAFT")
                .sortOrder(1).configVersion(2L).build();
        when(routeMapper.selectById(1L)).thenReturn(existing);
        when(routeMapper.updateById(any(Route.class))).thenReturn(1);

        Route patch = new Route();
        patch.setId(1L);
        patch.setPath("/new");
        patch.setUpstreamUrl("http://new");
        patch.setSortOrder(9);
        patch.setTags("gray");
        routeService.updateRoute(patch, null, null);

        assertEquals("/new", existing.getPath());
        assertEquals("http://new", existing.getUpstreamUrl());
        assertEquals(Integer.valueOf(9), existing.getSortOrder());
        assertEquals("gray", existing.getTags());
        assertEquals("DRAFT", existing.getStatus(), "入参即便携带也不得改 status");
        assertEquals(Long.valueOf(2L), existing.getConfigVersion(), "config_version 不经 PATCH 变更");
    }

    @Test
    void updatePublishedRouteThrows() {
        testRoute.setStatus("PUBLISHED");
        when(routeMapper.selectById(1L)).thenReturn(testRoute);

        Route update = new Route();
        update.setId(1L);
        assertThrows(BusinessException.class, () -> routeService.updateRoute(update, null, null));
    }

    @Test
    void deleteRouteSuccess() {
        when(routeMapper.selectById(1L)).thenReturn(testRoute);
        when(conditionMapper.selectCount(any(LambdaQueryWrapper.class))).thenReturn(0L);
        when(routeMapper.deleteById(1L)).thenReturn(1);

        routeService.deleteRoute(1L);
        verify(routeMapper).deleteById(1L);
        verify(conditionMapper).delete(any(LambdaQueryWrapper.class));
        verify(bindingMapper).delete(any(LambdaQueryWrapper.class));
    }

    // ==================== S13-B2：删除级联（谓词/过滤器/画布三类行） ====================

    /**
     * S13-B2 删除级联：deleteRoute 连带逻辑删除该路由的谓词行、过滤器行、画布行
     * （conditions/bindings 既有处理保持；三类行都钉在 route_id 上，@TableLogic → 逻辑删）。
     */
    @Test
    void deleteRouteCascadesPredicateFilterAndCanvasRows() {
        when(routeMapper.selectById(1L)).thenReturn(testRoute);
        when(conditionMapper.selectCount(any(LambdaQueryWrapper.class))).thenReturn(0L);
        when(routeMapper.deleteById(1L)).thenReturn(1);

        routeService.deleteRoute(1L);

        org.mockito.ArgumentCaptor<LambdaQueryWrapper<RoutePredicate>> predCap =
                org.mockito.ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(predicateMapper, times(1)).delete(predCap.capture());
        assertTrue(predCap.getValue().getSqlSegment().contains("route_id"),
                "谓词行删除须钉在 route_id 上，实际: " + predCap.getValue().getSqlSegment());

        org.mockito.ArgumentCaptor<LambdaQueryWrapper<RouteFilter>> filterCap =
                org.mockito.ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(filterMapper, times(1)).delete(filterCap.capture());
        assertTrue(filterCap.getValue().getSqlSegment().contains("route_id"),
                "过滤器行删除须钉在 route_id 上，实际: " + filterCap.getValue().getSqlSegment());

        org.mockito.ArgumentCaptor<LambdaQueryWrapper<fun.commons.gateway4j.common.model.RouteCanvas>> canvasCap =
                org.mockito.ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(canvasMapper, times(1)).delete(canvasCap.capture());
        assertTrue(canvasCap.getValue().getSqlSegment().contains("route_id"),
                "画布行删除须钉在 route_id 上，实际: " + canvasCap.getValue().getSqlSegment());

        // 既有处理不回归：conditions 与 bindings 照删
        verify(conditionMapper).delete(any(LambdaQueryWrapper.class));
        verify(bindingMapper).delete(any(LambdaQueryWrapper.class));
    }

    /** 删除级联不越界：被其它分发路由引用（既有规则）仍拒删，且不发生任何级联删除。 */
    @Test
    void deleteRouteReferencedStillRejectedWithoutCascade() {
        when(routeMapper.selectById(1L)).thenReturn(testRoute);
        when(conditionMapper.selectCount(any(LambdaQueryWrapper.class))).thenReturn(2L);

        assertThrows(BusinessException.class, () -> routeService.deleteRoute(1L));

        verify(routeMapper, never()).deleteById(anyLong());
        verify(predicateMapper, never()).delete(any(LambdaQueryWrapper.class));
        verify(filterMapper, never()).delete(any(LambdaQueryWrapper.class));
        verify(canvasMapper, never()).delete(any(LambdaQueryWrapper.class));
    }

    /** S20-B4 错误码卫生：被引用不可删 → ROUTE_REFERENCED(10619)，不再借 CONFIG_SYNC_FAILED(10605)。 */
    @Test
    void deleteRouteReferencedByOthersThrows() {
        when(routeMapper.selectById(1L)).thenReturn(testRoute);
        when(conditionMapper.selectCount(any(LambdaQueryWrapper.class))).thenReturn(2L);

        BusinessException e = assertThrows(BusinessException.class, () -> routeService.deleteRoute(1L));
        assertEquals(10619, e.getCode(), "被引用不可删 = ROUTE_REFERENCED");
    }

    /** S20-B4：已发布不可删与不可改共用 PUBLISHED_ROUTE_IMMUTABLE(10616)，detail 区分动作。 */
    @Test
    void deletePublishedRouteThrows() {
        testRoute.setStatus("PUBLISHED");
        when(routeMapper.selectById(1L)).thenReturn(testRoute);

        BusinessException e = assertThrows(BusinessException.class, () -> routeService.deleteRoute(1L));
        assertEquals(10616, e.getCode(), "已发布不可删 = PUBLISHED_ROUTE_IMMUTABLE");
        assertTrue(e.getMessage().contains("先下线"), e.getMessage());
    }

    @Test
    void publishRouteSuccess() {
        when(routeMapper.selectById(1L)).thenReturn(testRoute);
        when(routeMapper.updateById(any(Route.class))).thenReturn(1);

        routeService.publishRoute(1L);
        assertEquals("PUBLISHED", testRoute.getStatus());
    }

    /** S20-B4 错误码卫生：状态机违反 → STATE_CONFLICT(10402)，不再借 CONFIG_SYNC_FAILED(10605)。 */
    @Test
    void publishAlreadyPublishedRouteThrows() {
        testRoute.setStatus("PUBLISHED");
        when(routeMapper.selectById(1L)).thenReturn(testRoute);

        fun.commons.framework4j.web.ApiException e = assertThrows(
                fun.commons.framework4j.web.ApiException.class, () -> routeService.publishRoute(1L));
        assertEquals(10402, e.getCode(), "已发布再发布 = STATE_CONFLICT");
        assertEquals("仅 DRAFT/OFFLINE 状态可发布", e.getMessage());
    }

    @Test
    void offlineRouteSuccess() {
        testRoute.setStatus("PUBLISHED");
        when(routeMapper.selectById(1L)).thenReturn(testRoute);
        when(routeMapper.updateById(any(Route.class))).thenReturn(1);

        routeService.offlineRoute(1L);
        assertEquals("OFFLINE", testRoute.getStatus());
    }

    /** S20-B4 错误码卫生：草稿下线 → STATE_CONFLICT(10402)，不再借 CONFIG_SYNC_FAILED(10605)。 */
    @Test
    void offlineDraftRouteThrows() {
        testRoute.setStatus("DRAFT");
        when(routeMapper.selectById(1L)).thenReturn(testRoute);

        fun.commons.framework4j.web.ApiException e = assertThrows(
                fun.commons.framework4j.web.ApiException.class, () -> routeService.offlineRoute(1L));
        assertEquals(10402, e.getCode(), "仅 PUBLISHED 可下线 = STATE_CONFLICT");
        assertEquals("仅 PUBLISHED 状态可下线", e.getMessage());
    }

    @Test
    void validateRouteCallsValidator() {
        when(routeMapper.selectById(1L)).thenReturn(testRoute);
        when(conditionMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of());

        RouteCondition cond = RouteCondition.builder()
                .conditionType("HEADER").operator("EQ")
                .conditionKey("X-Test").conditionValue("1")
                .targetRouteId(2L).priority(0).build();

        routeService.validateRoute(1L, List.of(cond));
        verify(routeValidator).validateCyclicReference(eq(1L), anyMap());
    }

    @Test
    void validateRouteNotFoundThrows() {
        when(routeMapper.selectById(999L)).thenReturn(null);
        assertThrows(BusinessException.class, () -> routeService.validateRoute(999L, List.of()));
    }

    // ==================== S20-B4 遗留同码异义清理：新码钉 ====================

    /** 条件不存在或不属于该路由 → CONDITION_NOT_FOUND(10618)，不再借 ROUTE_NOT_FOUND(10601)。 */
    @Test
    void updateConditionMissingOrForeignThrowsConditionNotFound() {
        // 条件不存在
        when(conditionMapper.selectById(404L)).thenReturn(null);
        BusinessException missing = assertThrows(BusinessException.class,
                () -> routeService.updateCondition(1L, 404L, new RouteCondition()));
        assertEquals(10618, missing.getCode(), "条件不存在 = CONDITION_NOT_FOUND");

        // 条件存在但不属于该路由（routeId 不匹配）
        RouteCondition foreign = RouteCondition.builder().id(5L).routeId(999L).build();
        when(conditionMapper.selectById(5L)).thenReturn(foreign);
        BusinessException foreignEx = assertThrows(BusinessException.class,
                () -> routeService.updateCondition(1L, 5L, new RouteCondition()));
        assertEquals(10618, foreignEx.getCode(), "不属于该路由 = 同码 CONDITION_NOT_FOUND");
    }

    /** deleteCondition 与 updateCondition 同码：CONDITION_NOT_FOUND(10618)。 */
    @Test
    void deleteConditionMissingThrowsConditionNotFound() {
        when(conditionMapper.selectById(404L)).thenReturn(null);
        BusinessException e = assertThrows(BusinessException.class,
                () -> routeService.deleteCondition(1L, 404L));
        assertEquals(10618, e.getCode());
    }

    /** 创建必填字段缺失 → PARAM_MISSING(10101)，不再借 CONFIG_SYNC_FAILED(10605)。 */
    @Test
    void createRouteMissingRequiredFieldsThrowsParamMissing() {
        Route noName = Route.builder().routeType("BACKEND").path("/a").upstreamUrl("http://a").build();
        fun.commons.framework4j.web.ApiException e1 = assertThrows(
                fun.commons.framework4j.web.ApiException.class,
                () -> routeService.createRoute(noName, null, null));
        assertEquals(10101, e1.getCode(), "路由名称缺失 = PARAM_MISSING");
        assertEquals("路由名称不能为空", e1.getMessage());

        Route noType = Route.builder().routeName("r").path("/a").upstreamUrl("http://a").build();
        fun.commons.framework4j.web.ApiException e2 = assertThrows(
                fun.commons.framework4j.web.ApiException.class,
                () -> routeService.createRoute(noType, null, null));
        assertEquals(10101, e2.getCode(), "路由类型缺失 = PARAM_MISSING");

        Route noUpstream = Route.builder().routeName("r").routeType("BACKEND").path("/a").build();
        fun.commons.framework4j.web.ApiException e3 = assertThrows(
                fun.commons.framework4j.web.ApiException.class,
                () -> routeService.createRoute(noUpstream, null, null));
        assertEquals(10101, e3.getCode(), "上游地址缺失 = PARAM_MISSING");

        verify(routeMapper, never()).insert(any(Route.class));
    }

    /** sortRoutes 空 ids → PARAM_MISSING(10101)，不再借 CONFIG_SYNC_FAILED(10605)。 */
    @Test
    void sortRoutesWithoutIdsThrowsParamMissing() {
        fun.commons.framework4j.web.ApiException e = assertThrows(
                fun.commons.framework4j.web.ApiException.class, () -> routeService.sortRoutes(List.of()));
        assertEquals(10101, e.getCode());
        assertEquals("route_ids 不能为空", e.getMessage());
    }

    /** 副本路由名耗尽（业务规则）→ BUSINESS_RULE_ERROR(10106)，不再借 CONFIG_SYNC_FAILED(10605)。 */
    @Test
    void duplicateRouteNameExhaustionThrowsBusinessRule() {
        Route source = Route.builder().id(1L).routeName("api").routeType("BACKEND")
                .path("/api").upstreamUrl("http://api").status("DRAFT").build();
        when(routeMapper.selectById(1L)).thenReturn(source);
        // 所有候选名（_copy、_copy_2…_copy_99）全被占用 → 名称生成耗尽
        when(routeMapper.selectCount(any(LambdaQueryWrapper.class))).thenReturn(1L);

        fun.commons.framework4j.web.ApiException e = assertThrows(
                fun.commons.framework4j.web.ApiException.class, () -> routeService.duplicateRoute(1L));
        assertEquals(10106, e.getCode(), "副本名耗尽 = BUSINESS_RULE_ERROR");
        assertTrue(e.getMessage().contains("副本路由名"), e.getMessage());
    }

    // ==================== 阶段二 T3：路由复制 ====================

    @Test
    void duplicateRouteCopiesConditionsAndBindingsAsDraft() {
        Route source = Route.builder().id(1L).routeName("api").routeType("BACKEND")
                .path("/api").upstreamUrl("http://api").status("PUBLISHED")
                .sortOrder(3).remark("r").tags("prod,pay").build();
        when(routeMapper.selectById(1L)).thenReturn(source);
        when(routeMapper.selectCount(any(LambdaQueryWrapper.class))).thenReturn(0L);
        when(routeMapper.insert(any(Route.class))).thenAnswer(invocation -> {
            Route r = invocation.getArgument(0);
            r.setId(200L);
            return 1;
        });
        when(conditionMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(
                RouteCondition.builder().routeId(1L).targetRouteId(9L)
                        .conditionType("HEADER").operator("EQ").priority(1).build()));
        when(bindingMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(
                RoutePluginBinding.builder().routeId(1L).pluginId(7L).sortOrder(0).build()));

        Route copy = routeService.duplicateRoute(1L);

        assertEquals("api_copy", copy.getRouteName());
        assertEquals("DRAFT", copy.getStatus());
        assertEquals("prod,pay", copy.getTags());
        assertEquals("http://api", copy.getUpstreamUrl());
        verify(conditionMapper).insert(any(RouteCondition.class));
        verify(bindingMapper).insert(any(RoutePluginBinding.class));
    }

    @Test
    void duplicateRouteNameConflictGetsSuffix() {
        Route source = Route.builder().id(1L).routeName("api").routeType("BACKEND")
                .path("/api").upstreamUrl("http://api").build();
        when(routeMapper.selectById(1L)).thenReturn(source);
        // api_copy 已存在 → 追加 _2（首次 count 命中冲突，其后放行）
        when(routeMapper.selectCount(any(LambdaQueryWrapper.class))).thenReturn(1L, 0L);
        when(routeMapper.insert(any(Route.class))).thenAnswer(invocation -> {
            Route r = invocation.getArgument(0);
            r.setId(201L);
            return 1;
        });

        Route copy = routeService.duplicateRoute(1L);

        assertEquals("api_copy_2", copy.getRouteName());
    }

    @Test
    void duplicateRouteNotFoundThrows() {
        when(routeMapper.selectById(404L)).thenReturn(null);
        assertThrows(BusinessException.class, () -> routeService.duplicateRoute(404L));
    }

    // ==================== P2-2 多环境：CRUD env 缺省/校验/筛选/复制继承 ====================

    @Test
    void createRouteDefaultsEnvironmentToDefault() {
        when(routeMapper.insert(any(Route.class))).thenAnswer(invocation -> {
            Route r = invocation.getArgument(0);
            r.setId(2L);
            return 1;
        });

        Route created = routeService.createRoute(
                Route.builder().routeName("no_env").routeType("BACKEND")
                        .path("/a").upstreamUrl("http://a").build(),
                null, null);

        assertEquals("default", created.getEnvironment(), "缺省 environment 落 default");
    }

    @Test
    void createRouteKeepsCustomEnvironment() {
        when(routeMapper.insert(any(Route.class))).thenAnswer(invocation -> {
            Route r = invocation.getArgument(0);
            r.setId(2L);
            return 1;
        });

        Route created = routeService.createRoute(
                Route.builder().routeName("stg").routeType("BACKEND")
                        .path("/a").upstreamUrl("http://a").environment("staging").build(),
                null, null);

        assertEquals("staging", created.getEnvironment());
    }

    @Test
    void createRouteRejectsInvalidEnvironment() {
        Route bad = Route.builder().routeName("bad").routeType("BACKEND")
                .path("/a").upstreamUrl("http://a").environment("PROD X!").build();
        // S20-B4 错误码卫生：非法 environment = 纯入参 → PARAM_ERROR(10100)
        fun.commons.framework4j.web.ApiException e = assertThrows(
                fun.commons.framework4j.web.ApiException.class,
                () -> routeService.createRoute(bad, null, null));
        assertEquals(10100, e.getCode());
        verify(routeMapper, never()).insert(any(Route.class));
    }

    @Test
    void updateRouteWithoutEnvironmentKeepsExisting() {
        when(routeMapper.selectById(1L)).thenReturn(testRoute);
        when(routeMapper.updateById(any(Route.class))).thenReturn(1);
        when(conditionMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of());

        // 控制器契约：请求不带 environment 时显式置 null（抵消 @Builder.Default 的 new 默认值）
        Route patch = new Route();
        patch.setId(1L);
        patch.setRemark("只改备注");
        patch.setEnvironment(null);
        routeService.updateRoute(patch, List.of(), null);

        assertNull(patch.getEnvironment(), "服务层不得给未携带 environment 的更新注入环境");
    }

    @Test
    void updateRouteWithEnvironmentValidates() {
        when(routeMapper.selectById(1L)).thenReturn(testRoute);

        Route patch = new Route();
        patch.setId(1L);
        patch.setEnvironment("BAD NAME");
        // S20-B4：environment 非法 = 纯入参 → PARAM_ERROR(10100)
        fun.commons.framework4j.web.ApiException e = assertThrows(
                fun.commons.framework4j.web.ApiException.class,
                () -> routeService.updateRoute(patch, null, null));
        assertEquals(10100, e.getCode());
    }

    @Test
    void listRoutesFiltersByEnvironment() {
        when(routeMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of());

        routeService.listRoutes(null, null, null, null, "staging");

        org.mockito.ArgumentCaptor<LambdaQueryWrapper<Route>> captor =
                org.mockito.ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(routeMapper).selectList(captor.capture());
        LambdaQueryWrapper<Route> wrapper = captor.getValue();
        assertTrue(wrapper.getSqlSegment().contains("environment"),
                "wrapper 应含 environment 列条件，实际: " + wrapper.getSqlSegment());
        assertTrue(wrapper.getParamNameValuePairs().containsValue("staging"),
                "wrapper 参数应含 staging，实际: " + wrapper.getParamNameValuePairs());
    }

    @Test
    void duplicateRouteInheritsEnvironment() {
        Route source = Route.builder().id(1L).routeName("api").routeType("BACKEND")
                .path("/api").upstreamUrl("http://api").environment("staging").build();
        when(routeMapper.selectById(1L)).thenReturn(source);
        when(routeMapper.selectCount(any(LambdaQueryWrapper.class))).thenReturn(0L);
        when(routeMapper.insert(any(Route.class))).thenAnswer(invocation -> {
            Route r = invocation.getArgument(0);
            r.setId(202L);
            return 1;
        });
        when(conditionMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of());
        when(bindingMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of());

        Route copy = routeService.duplicateRoute(1L);

        assertEquals("staging", copy.getEnvironment(), "副本留在源路由环境内");
    }

    // ==================== S13-B2：复制连带（谓词/过滤器/metadata） ====================

    /**
     * S13-B2 复制连带：duplicateRoute 连带复制谓词、过滤器（保持 sort_order→id 相对
     * 顺序，新行 sort_order 从 0 重建）与 metadata——否则副本一旦发布，Host 限制等
     * 全部消失（实测缺陷）。
     */
    @Test
    void duplicateRouteCopiesPredicatesFiltersAndMetadata() {
        Route source = Route.builder().id(1L).routeName("api").routeType("BACKEND")
                .path("/api").upstreamUrl("http://api").status("DRAFT")
                .metadata("{\"team\":\"pay\"}").build();
        when(routeMapper.selectById(1L)).thenReturn(source);
        when(routeMapper.selectCount(any(LambdaQueryWrapper.class))).thenReturn(0L);
        when(routeMapper.insert(any(Route.class))).thenAnswer(invocation -> {
            Route r = invocation.getArgument(0);
            r.setId(210L);
            return 1;
        });
        when(conditionMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of());
        when(bindingMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of());
        when(predicateMapper.selectList(any())).thenReturn(List.of(
                RoutePredicate.builder().id(30L).routeId(1L).definition("Method=GET,POST").sortOrder(1).build(),
                RoutePredicate.builder().id(20L).routeId(1L).definition("Host=api.example.com").sortOrder(0).build()));
        when(filterMapper.selectList(any())).thenReturn(List.of(
                RouteFilter.builder().id(40L).routeId(1L).definition("StripPrefix=1").sortOrder(0).build()));

        Route copy = routeService.duplicateRoute(1L);

        assertEquals("{\"team\":\"pay\"}", copy.getMetadata(), "metadata 连带复制");

        org.mockito.ArgumentCaptor<RoutePredicate> predCap =
                org.mockito.ArgumentCaptor.forClass(RoutePredicate.class);
        verify(predicateMapper, times(2)).insert(predCap.capture());
        assertEquals(210L, predCap.getAllValues().get(0).getRouteId(), "复制挂到副本路由上");
        assertEquals("Host=api.example.com", predCap.getAllValues().get(0).getDefinition(),
                "sort_order 0 的谓词在前（相对顺序保持）");
        assertEquals(0, predCap.getAllValues().get(0).getSortOrder());
        assertEquals("Method=GET,POST", predCap.getAllValues().get(1).getDefinition());
        assertEquals(1, predCap.getAllValues().get(1).getSortOrder(), "sort_order 从 0 重建");

        org.mockito.ArgumentCaptor<RouteFilter> filterCap =
                org.mockito.ArgumentCaptor.forClass(RouteFilter.class);
        verify(filterMapper, times(1)).insert(filterCap.capture());
        assertEquals(210L, filterCap.getAllValues().get(0).getRouteId());
        assertEquals("StripPrefix=1", filterCap.getAllValues().get(0).getDefinition());
        assertEquals(0, filterCap.getAllValues().get(0).getSortOrder());
    }

    /** 源路由 metadata 为 null（存量行）→ 副本落缺省 "{}"（不得以 null 覆盖 JSONB 缺省）。 */
    @Test
    void duplicateRouteNullMetadataDefaultsToObject() {
        Route source = Route.builder().id(1L).routeName("api").routeType("BACKEND")
                .path("/api").upstreamUrl("http://api").build();
        source.setMetadata(null);
        when(routeMapper.selectById(1L)).thenReturn(source);
        when(routeMapper.selectCount(any(LambdaQueryWrapper.class))).thenReturn(0L);
        when(routeMapper.insert(any(Route.class))).thenAnswer(invocation -> {
            Route r = invocation.getArgument(0);
            r.setId(211L);
            return 1;
        });
        when(conditionMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of());
        when(bindingMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of());
        when(predicateMapper.selectList(any())).thenReturn(List.of());
        when(filterMapper.selectList(any())).thenReturn(List.of());

        routeService.duplicateRoute(1L);

        org.mockito.ArgumentCaptor<Route> captor = org.mockito.ArgumentCaptor.forClass(Route.class);
        verify(routeMapper).insert(captor.capture());
        assertEquals("{}", captor.getValue().getMetadata(), "null metadata 落缺省 {}");
        verify(predicateMapper, never()).insert(any(RoutePredicate.class));
        verify(filterMapper, never()).insert(any(RouteFilter.class));
    }

    @Test
    void normalizeEnvironmentHandlesNullBlankAndTrims() {
        assertEquals("default", RouteService.normalizeEnvironment(null));
        assertEquals("default", RouteService.normalizeEnvironment("  "));
        assertEquals("prod", RouteService.normalizeEnvironment(" prod "));
    }

    // ==================== S13-B1：SCG 谓词/过滤器读写模型（详情/列表可见 + PATCH 可改） ====================

    /** 列表树每个节点（含子路由）带 predicates/filters 定义串数组，组内 sort_order→id 有序。 */
    @Test
    void listRouteTreeNodesCarryPredicatesAndFilters() {
        Route root = Route.builder().id(1L).routeName("root").routeType("BACKEND")
                .path("/api/**").upstreamUrl("http://a").status("DRAFT").sortOrder(0).build();
        Route child = Route.builder().id(2L).routeName("child").routeType("BACKEND")
                .path("/api/b/**").upstreamUrl("http://b").status("DRAFT")
                .sortOrder(1).parentRouteId(1L).build();
        when(routeMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(root, child));
        when(predicateMapper.selectList(any())).thenReturn(List.of(
                RoutePredicate.builder().id(30L).routeId(1L).definition("Method=GET").sortOrder(1).build(),
                RoutePredicate.builder().id(20L).routeId(1L).definition("Host=api.example.com").sortOrder(0).build(),
                RoutePredicate.builder().id(40L).routeId(2L).definition("Cookie=session,^v1$").sortOrder(0).build()));
        when(filterMapper.selectList(any())).thenReturn(List.of(
                RouteFilter.builder().id(50L).routeId(1L).definition("StripPrefix=1").sortOrder(0).build()));

        List<Map<String, Object>> tree = routeService.listRouteTree(null, null, null, null, null);

        assertEquals(1, tree.size());
        assertEquals(List.of("Host=api.example.com", "Method=GET"), tree.get(0).get("predicates"),
                "根节点谓词须带出且有序");
        assertEquals(List.of("StripPrefix=1"), tree.get(0).get("filters"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> children = (List<Map<String, Object>>) tree.get(0).get("children");
        assertEquals(List.of("Cookie=session,^v1$"), children.get(0).get("predicates"),
                "子路由节点同样带出谓词");
        assertEquals(List.of(), children.get(0).get("filters"), "无行路由为空数组（非 null）");
    }

    /**
     * S17-U1 D-6：树接口插件项下发 status——前端「请求链路」据此把已停用插件的节点
     * 灰显 + 标注「已停用，不执行」（此前无 status 字段，前端只能显「—」）。
     */
    @Test
    void listRouteTreePluginItemsCarryStatus() {
        Route root = Route.builder().id(1L).routeName("root").routeType("BACKEND")
                .path("/api/**").upstreamUrl("http://a").status("DRAFT").sortOrder(0).build();
        when(routeMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(root));
        when(predicateMapper.selectList(any())).thenReturn(List.of());
        when(filterMapper.selectList(any())).thenReturn(List.of());
        when(bindingMapper.selectList(any())).thenReturn(List.of(
                RoutePluginBinding.builder().id(90L).routeId(1L).pluginId(5L).sortOrder(1).build()));
        when(pluginService.listByIds(List.of(5L))).thenReturn(List.of(
                Plugin.builder().id(5L).pluginName("keyauth")
                        .status("DISABLED").build()));

        List<Map<String, Object>> tree = routeService.listRouteTree(null, null, null, null, null);

        assertEquals(1, tree.size());
        List<?> plugins = (List<?>) tree.get(0).get("plugins");
        assertEquals(1, plugins.size(), "绑定级插件项必须下发");
        Map<?, ?> item = (Map<?, ?>) plugins.get(0);
        assertEquals("keyauth", item.get("plugin_name"));
        assertEquals("DISABLED", item.get("status"), "插件项必须带 status（D-6 灰显依据）");
    }

    /**
     * S23-B6（E1b 实播打回补丁）：树节点 plugins[] 元素恰等键集 {plugin_id,
     * plugin_name, status, sort_order, stages}——项内 plugin_id 是插件行主键（数值串），
     * 目录 builtin-types 按字符串 plugin_id 键入，前端拿行主键查目录永远 miss
     * （「请求链路」阶段徽章从不渲染），stages 内联（与模拟链路同口径）：内置 →
     * 目录口径，JAR / Groovy / 目录未收录 → []。目录是静态内存目录（registry 查表
     * 零 DB 查询），随已装载的 Plugin 行逐项内联，无 N+1。
     */
    @Test
    void listRouteTreePluginItemsCarryStages() {
        Route root = Route.builder().id(1L).routeName("root").routeType("BACKEND")
                .path("/api/**").upstreamUrl("http://a").status("DRAFT").sortOrder(0).build();
        when(routeMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(root));
        when(predicateMapper.selectList(any())).thenReturn(List.of());
        when(filterMapper.selectList(any())).thenReturn(List.of());
        when(bindingMapper.selectList(any())).thenReturn(List.of(
                RoutePluginBinding.builder().id(90L).routeId(1L).pluginId(5L).sortOrder(1).build(),
                RoutePluginBinding.builder().id(91L).routeId(1L).pluginId(6L).sortOrder(2).build()));
        when(pluginService.listByIds(any())).thenReturn(List.of(
                Plugin.builder().id(5L).pluginId("logging").pluginName("日志插件")
                        .pluginType("BUILTIN").status("ENABLED").build(),
                Plugin.builder().id(6L).pluginId("my-flow").pluginName("自定义脚本")
                        .pluginType("GROOVY").status("ENABLED").build()));

        List<Map<String, Object>> tree = routeService.listRouteTree(null, null, null, null, null);

        assertEquals(1, tree.size());
        List<?> plugins = (List<?>) tree.get(0).get("plugins");
        assertEquals(2, plugins.size(), "绑定级插件项必须下发");
        Map<?, ?> builtin = (Map<?, ?>) plugins.get(0);
        assertEquals("5", builtin.get("plugin_id"), "项内 plugin_id 仍是行主键串（既有口径不动）");
        assertEquals("日志插件", builtin.get("plugin_name"));
        assertEquals(List.of("PRE", "POST"), builtin.get("stages"),
                "内置行 stages = 目录口径（logging 前后两段产生效果）");
        assertEquals(Set.of("plugin_id", "plugin_name", "status", "sort_order", "stages"),
                builtin.keySet(), "plugins[] 元素恰等键集（S23-B6 加 stages）");
        Map<?, ?> groovy = (Map<?, ?>) plugins.get(1);
        assertEquals(List.of(), groovy.get("stages"), "Groovy 自定义 → 空数组（不画徽章）");
    }

    /**
     * N+1 钉（票面要求）：路由数从 1 涨到 5，谓词/过滤器 mapper 的 selectList 调用次数
     * 不变（恒为各 1 次——整页 id 批量装载一次）。
     */
    @Test
    void listRouteTreeDefinitionQueryCountConstantRegardlessOfRouteCount() {
        List<Route> fiveRoutes = LongStream.rangeClosed(1, 5)
                .mapToObj(i -> Route.builder().id(i).routeName("r" + i).routeType("BACKEND")
                        .path("/r" + i).upstreamUrl("http://r" + i).status("DRAFT").sortOrder((int) i).build())
                .toList();
        when(routeMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(fiveRoutes);

        routeService.listRouteTree(null, null, null, null, null);
        verify(predicateMapper, times(1)).selectList(any());
        verify(filterMapper, times(1)).selectList(any());

        // 5 → 1：调用次数不变
        clearInvocations(predicateMapper, filterMapper);
        Route single = Route.builder().id(1L).routeName("r1").routeType("BACKEND")
                .path("/r1").upstreamUrl("http://r1").status("DRAFT").sortOrder(0).build();
        when(routeMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(single));
        routeService.listRouteTree(null, null, null, null, null);
        verify(predicateMapper, times(1)).selectList(any());
        verify(filterMapper, times(1)).selectList(any());
    }

    /** 空列表页：不发起谓词/过滤器装载查询（空入参安全）。 */
    @Test
    void listRouteTreeWithoutRoutesSkipsDefinitionQueries() {
        when(routeMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of());

        routeService.listRouteTree(null, null, null, null, null);

        verify(predicateMapper, never()).selectList(any());
        verify(filterMapper, never()).selectList(any());
    }

    /** PATCH 携带 predicates（控制器已抽取完 Path=）→ 整体替换谓词行；无 Path= → path 显式落 null。 */
    @Test
    void patchCarryingPredicatesReplacesRowsAndClearsPathWhenExtractedPathNull() {
        Route existing = Route.builder().id(1L).routeName("api").routeType("BACKEND")
                .path("/old").upstreamUrl("http://old").status("DRAFT").build();
        when(routeMapper.selectById(1L)).thenReturn(existing);
        when(routeMapper.updateById(any(Route.class))).thenReturn(1);

        Route patch = new Route();
        patch.setId(1L);
        patch.setStatus(null);
        patch.setSortOrder(null);
        patch.setTags(null);
        patch.setConfigVersion(null);
        patch.setEnvironment(null);
        // 控制器已抽取：predicates 只剩非 Path= 谓词；无 Path= → 抽取结果 path = null（显式清除）
        patch.setPath(null);
        patch.setPredicates(List.of("Host=api.example.com"));
        routeService.updateRouteWithBindings(patch, null, null);

        assertNull(existing.getPath(), "携带 predicates 且无 Path= 时 path 须显式清除（Path= 是唯一真相源）");
        // V 实播缺陷回归钉：内存置 null 不够——updateById（NOT_NULL 策略）真库跳过 null，
        // 必须补显式 set-null 定向更新（形态断言见下一用例）
        verify(routeMapper, times(1)).update(isNull(), any(com.baomidou.mybatisplus.core.conditions.Wrapper.class));
        verify(predicateMapper, times(1)).delete(any(LambdaQueryWrapper.class));
        org.mockito.ArgumentCaptor<RoutePredicate> cap =
                org.mockito.ArgumentCaptor.forClass(RoutePredicate.class);
        verify(predicateMapper, times(1)).insert(cap.capture());
        assertEquals("Host=api.example.com", cap.getValue().getDefinition());
        assertEquals(0, cap.getValue().getSortOrder());
        verify(filterMapper, never()).delete(any(LambdaQueryWrapper.class));
    }

    /** PATCH 携带 predicates 且抽取结果非 null → 写回 gw_route.path，且无需定向 set-null 更新。 */
    @Test
    void patchCarryingPredicatesWritesExtractedPath() {
        Route existing = Route.builder().id(1L).routeName("api").routeType("BACKEND")
                .path("/old").upstreamUrl("http://old").status("DRAFT").build();
        when(routeMapper.selectById(1L)).thenReturn(existing);
        when(routeMapper.updateById(any(Route.class))).thenReturn(1);

        Route patch = new Route();
        patch.setId(1L);
        patch.setStatus(null);
        patch.setSortOrder(null);
        patch.setTags(null);
        patch.setConfigVersion(null);
        patch.setEnvironment(null);
        patch.setPath("/api/**");
        patch.setPredicates(List.of("Host=api.example.com"));
        routeService.updateRouteWithBindings(patch, null, null);

        assertEquals("/api/**", existing.getPath());
        verify(routeMapper, never()).update(any(), any());
        verify(predicateMapper, times(1)).delete(any(LambdaQueryWrapper.class));
    }

    /**
     * V 实播真库缺陷回归钉（防 NOT_NULL 坑）：「携带 predicates 且无 Path=」的清空
     * 必须走<b>显式 set-null 的定向更新</b>（LambdaUpdateWrapper SET path = null），
     * 不能只靠 updateById——MyBatis-Plus 默认更新策略 NOT_NULL 会把 null 字段排除在
     * UPDATE 语句外（mock updateById 探不到，真库 path 残留旧值）。本用例在 mock 层
     * 钉死调用形态：SET 子句显式含 path 列、绑定的参数值就是 null、且只发一条；
     * 真库端到端落 NULL 由 admin-boot 的 RouteScgPatchPathNullSmokeTest 兜底。
     */
    @Test
    void patchPredicatesWithoutPathPredicateIssuesExplicitSetNullTargetedUpdate() {
        Route existing = Route.builder().id(1L).routeName("api").routeType("BACKEND")
                .path("/vb1/**").upstreamUrl("http://vb1").status("DRAFT").build();
        when(routeMapper.selectById(1L)).thenReturn(existing);
        when(routeMapper.updateById(any(Route.class))).thenReturn(1);

        Route patch = new Route();
        patch.setId(1L);
        patch.setStatus(null);
        patch.setSortOrder(null);
        patch.setTags(null);
        patch.setConfigVersion(null);
        patch.setEnvironment(null);
        patch.setPath(null); // 控制器抽取结果：predicates 不带 Path= → path = null
        patch.setPredicates(List.of("Header=X-T, acme"));
        routeService.updateRouteWithBindings(patch, null, null);

        org.mockito.ArgumentCaptor<com.baomidou.mybatisplus.core.conditions.Wrapper<Route>> cap =
                org.mockito.ArgumentCaptor.forClass(com.baomidou.mybatisplus.core.conditions.Wrapper.class);
        verify(routeMapper, times(1)).update(isNull(), cap.capture());
        @SuppressWarnings("unchecked")
        com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<Route> wrapper =
                (com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<Route>) cap.getValue();

        String sqlSet = wrapper.getSqlSet();
        assertNotNull(sqlSet, "定向更新必须带 SET 子句");
        assertTrue(sqlSet.contains("path"), "SET 子句必须显式含 path 列，实际: " + sqlSet);
        // MP 3.5.15 的 WHERE 条件参数在 getSqlSegment() 物化时才注册进参数表（SET 参数
        // 则是 eager）——先物化再断言，避免惰性注册导致误报
        String sqlSegment = wrapper.getSqlSegment();
        assertTrue(sqlSegment.contains("id ="), "定向更新必须钉在 id 上，实际: " + sqlSegment);
        Collection<Object> params = wrapper.getParamNameValuePairs().values();
        assertTrue(params.contains(null), "set 进去的必须就是 null（真库才落 NULL）: " + params);
        assertTrue(params.contains(1L), "定向更新必须钉在该路由行上（id=1）: " + params);
    }

    /** 只改 path / 其它字段（不带 predicates/filters）→ 谓词与 filter 行原样不动。 */
    @Test
    void patchWithoutScgFieldsLeavesPredicateAndFilterRowsUntouched() {
        Route existing = Route.builder().id(1L).routeName("api").routeType("BACKEND")
                .path("/old").upstreamUrl("http://old").status("DRAFT").metadata("{}").build();
        when(routeMapper.selectById(1L)).thenReturn(existing);
        when(routeMapper.updateById(any(Route.class))).thenReturn(1);

        Route patch = new Route();
        patch.setId(1L);
        patch.setStatus(null);
        patch.setSortOrder(null);
        patch.setTags(null);
        patch.setConfigVersion(null);
        patch.setEnvironment(null);
        patch.setPath("/new");
        routeService.updateRouteWithBindings(patch, null, null);

        assertEquals("/new", existing.getPath());
        verify(routeMapper, never()).update(any(), any());
        verify(predicateMapper, never()).delete(any(LambdaQueryWrapper.class));
        verify(predicateMapper, never()).insert(any(RoutePredicate.class));
        verify(filterMapper, never()).delete(any(LambdaQueryWrapper.class));
        verify(filterMapper, never()).insert(any(RouteFilter.class));
    }

    /** PATCH 携带 filters → 整体替换 filter 行（删旧插新，定义串原样）。 */
    @Test
    void patchCarryingFiltersReplacesRowsVerbatim() {
        Route existing = Route.builder().id(1L).routeName("api").routeType("BACKEND")
                .path("/a").upstreamUrl("http://old").status("DRAFT").build();
        when(routeMapper.selectById(1L)).thenReturn(existing);
        when(routeMapper.updateById(any(Route.class))).thenReturn(1);

        Route patch = new Route();
        patch.setId(1L);
        patch.setStatus(null);
        patch.setSortOrder(null);
        patch.setTags(null);
        patch.setConfigVersion(null);
        patch.setEnvironment(null);
        patch.setFilters(List.of("AddRequestHeader=X-Foo, bar", "StripPrefix=1"));
        routeService.updateRouteWithBindings(patch, null, null);

        verify(filterMapper, times(1)).delete(any(LambdaQueryWrapper.class));
        org.mockito.ArgumentCaptor<RouteFilter> cap =
                org.mockito.ArgumentCaptor.forClass(RouteFilter.class);
        verify(filterMapper, times(2)).insert(cap.capture());
        assertEquals("AddRequestHeader=X-Foo, bar", cap.getAllValues().get(0).getDefinition());
        assertEquals(1, cap.getAllValues().get(1).getSortOrder());
    }

    /** PATCH 携带 metadata → 白名单拷贝覆盖既有值；未携带 → 既有值不动。 */
    @Test
    void patchMetadataCopiedOnlyWhenCarried() {
        Route existing = Route.builder().id(1L).routeName("api").routeType("BACKEND")
                .path("/a").upstreamUrl("http://old").status("DRAFT").metadata("{\"old\":1}").build();
        when(routeMapper.selectById(1L)).thenReturn(existing);
        when(routeMapper.updateById(any(Route.class))).thenReturn(1);

        Route patch = new Route();
        patch.setId(1L);
        patch.setStatus(null);
        patch.setSortOrder(null);
        patch.setTags(null);
        patch.setConfigVersion(null);
        patch.setEnvironment(null);
        patch.setMetadata("{\"new\":2}");
        routeService.updateRouteWithBindings(patch, null, null);
        assertEquals("{\"new\":2}", existing.getMetadata());

        Route patch2 = new Route();
        patch2.setId(1L);
        patch2.setStatus(null);
        patch2.setSortOrder(null);
        patch2.setTags(null);
        patch2.setConfigVersion(null);
        patch2.setEnvironment(null);
        patch2.setMetadata(null); // 控制器契约：未携带 = null（抵消 @Builder.Default 的 "{}"）
        patch2.setRemark("只改备注");
        routeService.updateRouteWithBindings(patch2, null, null);
        assertEquals("{\"new\":2}", existing.getMetadata(), "未携带 metadata 不得被覆盖");
    }

    /** 已发布路由仍拒收：即使携带 predicates/filters，也不得发生任何写入。 */
    @Test
    void publishedRoutePatchWithScgFieldsStillRejectedBeforeAnyWrite() {
        Route existing = Route.builder().id(1L).routeName("api").routeType("BACKEND")
                .path("/a").upstreamUrl("http://a").status("PUBLISHED").build();
        when(routeMapper.selectById(1L)).thenReturn(existing);

        Route patch = new Route();
        patch.setId(1L);
        patch.setStatus(null);
        patch.setSortOrder(null);
        patch.setTags(null);
        patch.setConfigVersion(null);
        patch.setEnvironment(null);
        patch.setPredicates(List.of("Host=api.example.com"));
        patch.setFilters(List.of("StripPrefix=1"));
        assertThrows(BusinessException.class, () -> routeService.updateRouteWithBindings(patch, null, null));

        verify(routeMapper, never()).updateById(any(Route.class));
        verify(predicateMapper, never()).delete(any(LambdaQueryWrapper.class));
        verify(predicateMapper, never()).insert(any(RoutePredicate.class));
        verify(filterMapper, never()).delete(any(LambdaQueryWrapper.class));
    }

    /** 详情带出且有序：fillScgDefinitions 把 sort_order→id 有序的定义串填进瞬态字段。 */
    @Test
    void fillScgDefinitionsFillsOrderedDefinitionsOnRoute() {
        when(predicateMapper.selectList(any())).thenReturn(List.of(
                RoutePredicate.builder().id(20L).routeId(9L).definition("Method=POST").sortOrder(1).build(),
                RoutePredicate.builder().id(10L).routeId(9L).definition("Host=api.example.com").sortOrder(0).build()));
        when(filterMapper.selectList(any())).thenReturn(List.of(
                RouteFilter.builder().id(30L).routeId(9L).definition("StripPrefix=1").sortOrder(0).build()));

        Route detail = Route.builder().id(9L).routeName("detail_demo").build();
        routeService.fillScgDefinitions(detail);

        assertEquals(List.of("Host=api.example.com", "Method=POST"), detail.getPredicates());
        assertEquals(List.of("StripPrefix=1"), detail.getFilters());
    }
}
