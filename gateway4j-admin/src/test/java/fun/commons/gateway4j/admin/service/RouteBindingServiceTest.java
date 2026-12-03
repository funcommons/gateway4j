package fun.commons.gateway4j.admin.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import fun.commons.framework4j.web.ApiException;
import fun.commons.gateway4j.common.mapper.RoutePluginBindingMapper;
import fun.commons.gateway4j.common.exception.BusinessException;
import fun.commons.gateway4j.common.model.Plugin;
import fun.commons.gateway4j.common.model.Route;
import fun.commons.gateway4j.common.model.RoutePluginBinding;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class RouteBindingServiceTest {

    @Mock private RoutePluginBindingMapper bindingMapper;
    @Mock private RouteService routeService;
    @Mock private PluginService pluginService;

    private RouteBindingService bindingService;

    @BeforeEach
    void setUp() throws Exception {
        MockitoAnnotations.openMocks(this);
        bindingService = new RouteBindingService(routeService, pluginService);
        setBaseMapper(bindingService, bindingMapper);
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
    void listBindingsRouteNotFound() {
        when(routeService.getById(1L)).thenReturn(null);
        assertThrows(BusinessException.class, () -> bindingService.listBindings(1L));
    }

    @Test
    void listBindingsEmpty() {
        when(routeService.getById(1L)).thenReturn(Route.builder().id(1L).build());
        when(bindingMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of());
        List<Map<String, Object>> result = bindingService.listBindings(1L);
        assertTrue(result.isEmpty());
    }

    @Test
    void listBindingsWithPlugin() {
        when(routeService.getById(1L)).thenReturn(Route.builder().id(1L).build());
        RoutePluginBinding b = RoutePluginBinding.builder().id(9L).routeId(1L).pluginId(3L).sortOrder(0).build();
        when(bindingMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(b));
        when(pluginService.listByIds(any())).thenReturn(List.of(
                Plugin.builder().id(3L).pluginName("jwt").pluginPhase("PRE").build()));
        List<Map<String, Object>> result = bindingService.listBindings(1L);
        assertEquals(1, result.size());
        assertEquals("9", result.get(0).get("binding_id"));
        assertEquals("jwt", result.get(0).get("plugin_name"));
    }

    @Test
    void bindPluginRouteNotFound() {
        when(routeService.getById(1L)).thenReturn(null);
        assertThrows(BusinessException.class, () -> bindingService.bindPlugin(1L, 3L, "{}"));
    }

    @Test
    void bindPluginPluginNotFound() {
        when(routeService.getById(1L)).thenReturn(Route.builder().id(1L).build());
        when(pluginService.getById(3L)).thenReturn(null);
        assertThrows(BusinessException.class, () -> bindingService.bindPlugin(1L, 3L, "{}"));
    }

    @Test
    void bindPluginSuccess() {
        when(routeService.getById(1L)).thenReturn(Route.builder().id(1L).build());
        when(pluginService.getById(3L)).thenReturn(Plugin.builder().id(3L).build());
        when(bindingMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of());
        when(bindingMapper.insert(any(RoutePluginBinding.class))).thenAnswer(inv -> {
            inv.getArgument(0, RoutePluginBinding.class).setId(9L);
            return 1;
        });
        RoutePluginBinding result = bindingService.bindPlugin(1L, 3L, "{\"a\":1}");
        assertEquals(9L, result.getId());
        assertEquals("{\"a\":1}", result.getBindingConfig());
        assertEquals(0, result.getSortOrder());
    }

    /**
     * S14-B4：GLOBAL 作用域插件对所有路由生效（引擎全局位已执行），再绑定到路由
     * 会对命中路由双跑——bindPlugin 必须拒绝。
     * <p>S20-B1 错误码卫生：不再借 CONFIG_SYNC_FAILED(10605)「配置同步失败」，
     * 改落 framework4j {@link ApiCode#BUSINESS_RULE_ERROR}(10106) 业务规则段
     * （「全局插件无需绑定」是业务规则拒绝，非同步失败）。</p>
     */
    @Test
    void bindPluginRejectsGlobalScopePlugin() {
        when(routeService.getById(1L)).thenReturn(Route.builder().id(1L).build());
        when(pluginService.getById(5L)).thenReturn(Plugin.builder().id(5L).pluginName("logging")
                .pluginPhase("PRE").scope("GLOBAL").status("ENABLED").build());

        ApiException ex = assertThrows(ApiException.class,
                () -> bindingService.bindPlugin(1L, 5L, "{}"));

        assertEquals(10106, ex.getCode(), "错误码 = BUSINESS_RULE_ERROR(10106)");
        assertTrue(ex.getMessage().contains("无需绑定"), "message 应含『无需绑定』，实际: " + ex.getMessage());
        verify(bindingMapper, never()).insert(any(RoutePluginBinding.class));
    }

    /** 既有 ROUTE 作用域绑定零改动：显式 scope=ROUTE 的插件照常可绑。 */
    @Test
    void bindPluginRouteScopeExplicitStillSaves() {
        when(routeService.getById(1L)).thenReturn(Route.builder().id(1L).build());
        when(pluginService.getById(3L)).thenReturn(Plugin.builder().id(3L)
                .pluginPhase("PRE").scope("ROUTE").status("ENABLED").build());
        when(bindingMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of());
        when(bindingMapper.insert(any(RoutePluginBinding.class))).thenAnswer(inv -> {
            inv.getArgument(0, RoutePluginBinding.class).setId(10L);
            return 1;
        });
        RoutePluginBinding result = bindingService.bindPlugin(1L, 3L, "{}");
        assertEquals(10L, result.getId());
    }

    /** S20-B1 错误码卫生：绑定缺失/不属于该路由 → BINDING_NOT_FOUND(10614)，不再借 ROUTE_NOT_FOUND(10601)。 */
    @Test
    void updateBindingNotFound() {
        when(bindingMapper.selectById(9L)).thenReturn(null);
        BusinessException ex = assertThrows(BusinessException.class,
                () -> bindingService.updateBinding(1L, 9L, "{}", null));
        assertEquals(10614, ex.getCode());
        assertTrue(ex.getMessage().contains("绑定不存在"), ex.getMessage());
    }

    @Test
    void updateBindingWrongRoute() {
        RoutePluginBinding b = RoutePluginBinding.builder().id(9L).routeId(2L).build();
        when(bindingMapper.selectById(9L)).thenReturn(b);
        BusinessException ex = assertThrows(BusinessException.class,
                () -> bindingService.updateBinding(1L, 9L, "{}", null));
        assertEquals(10614, ex.getCode());
    }

    /** S20-B1 错误码卫生：binding_ids 缺失属纯入参校验 → PARAM_ERROR(10100)，不再借 10605。 */
    @Test
    void sortBindingsRejectsEmptyBindingIds() {
        ApiException ex = assertThrows(ApiException.class,
                () -> bindingService.sortBindings(1L, "PRE", null));
        assertEquals(10100, ex.getCode());
        assertTrue(ex.getMessage().contains("binding_ids"), ex.getMessage());

        ApiException empty = assertThrows(ApiException.class,
                () -> bindingService.sortBindings(1L, "PRE", List.of()));
        assertEquals(10100, empty.getCode());
    }

    @Test
    void updateBindingSuccess() {
        RoutePluginBinding b = RoutePluginBinding.builder().id(9L).routeId(1L).sortOrder(0).build();
        when(bindingMapper.selectById(9L)).thenReturn(b);
        when(bindingMapper.updateById(any(RoutePluginBinding.class))).thenReturn(1);
        RoutePluginBinding result = bindingService.updateBinding(1L, 9L, "{\"x\":2}", 3);
        assertEquals("{\"x\":2}", result.getBindingConfig());
        assertEquals(3, result.getSortOrder());
    }

    @Test
    void unbindPluginSuccess() {
        RoutePluginBinding b = RoutePluginBinding.builder().id(9L).routeId(1L).build();
        when(bindingMapper.selectById(9L)).thenReturn(b);
        when(bindingMapper.deleteById(9L)).thenReturn(1);
        bindingService.unbindPlugin(1L, 9L);
        verify(bindingMapper).deleteById(9L);
    }

    @Test
    void getPluginChainNotFound() {
        when(routeService.getById(1L)).thenReturn(null);
        assertThrows(BusinessException.class, () -> bindingService.getPluginChain(1L));
    }

    @Test
    void getPluginChainAssembles() {
        when(routeService.getById(1L)).thenReturn(Route.builder().id(1L).routeName("r1").build());
        RoutePluginBinding preB = RoutePluginBinding.builder().id(9L).routeId(1L).pluginId(3L).sortOrder(0).build();
        RoutePluginBinding postB = RoutePluginBinding.builder().id(10L).routeId(1L).pluginId(4L).sortOrder(0).build();
        when(bindingMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(preB, postB));
        when(pluginService.listByIds(any())).thenReturn(List.of(
                Plugin.builder().id(3L).pluginName("jwt").pluginPhase("PRE").scope("ROUTE").status("ENABLED").build(),
                Plugin.builder().id(4L).pluginName("logging").pluginPhase("POST").scope("ROUTE").status("ENABLED").build()));
        when(pluginService.listGlobalPlugins("PRE")).thenReturn(List.of());
        when(pluginService.listGlobalPlugins("POST")).thenReturn(List.of());

        Map<String, Object> result = bindingService.getPluginChain(1L);
        assertEquals("1", result.get("route_id"));
        assertEquals(1, ((List<?>) result.get("pre_chain")).size());
        assertEquals(1, ((List<?>) result.get("post_chain")).size());
    }

    // ------------------------------------------------------------------
    // S15-B4-1：链视图路由段排除 scope=GLOBAL 的插件行（对齐 S14-B4 引擎口径
    // ConfigService#getRouteBoundPluginRows 的 !"GLOBAL".equals(scope)）——S14-B4
    // 之前 API 允许绑 GLOBAL 行，历史绑定行不应再出现在路由段（会对命中路由双跑）。
    // 返回结构无独立 global 段：全局行经 listGlobalPlugins 以 binding=null 只出现一次。
    // ------------------------------------------------------------------

    /** ROUTE PRE 绑定 + 历史 GLOBAL PRE 绑定 → 路由段只含 ROUTE 那条；该 GLOBAL 行
     * 只经全局位出现一次（binding=null，不携带历史绑定的 binding_config）。 */
    @Test
    void getPluginChainExcludesHistoricalGlobalBindingFromPreSegment() {
        when(routeService.getById(1L)).thenReturn(Route.builder().id(1L).routeName("r1").build());
        RoutePluginBinding routeBinding =
                RoutePluginBinding.builder().id(9L).routeId(1L).pluginId(3L).sortOrder(0)
                        .bindingConfig("{\"rewrite\":\"/v2\"}").build();
        // S14-B4 之前的历史遗留：GLOBAL 插件被绑到路由
        RoutePluginBinding historicalGlobalBinding =
                RoutePluginBinding.builder().id(11L).routeId(1L).pluginId(5L).sortOrder(1)
                        .bindingConfig("{\"legacy\":true}").build();
        when(bindingMapper.selectList(any(LambdaQueryWrapper.class)))
                .thenReturn(List.of(routeBinding, historicalGlobalBinding));
        when(pluginService.listByIds(any())).thenReturn(List.of(
                Plugin.builder().id(3L).pluginName("jwt").pluginPhase("PRE").scope("ROUTE")
                        .status("ENABLED").build(),
                Plugin.builder().id(5L).pluginName("logging").pluginPhase("PRE").scope("GLOBAL")
                        .status("ENABLED").sortOrder(1).build()));
        // 现行全局位：同一插件以全局行出现（binding=null）
        when(pluginService.listGlobalPlugins("PRE")).thenReturn(List.of(
                Plugin.builder().id(5L).pluginName("logging").pluginPhase("PRE").scope("GLOBAL")
                        .status("ENABLED").sortOrder(1).build()));
        when(pluginService.listGlobalPlugins("POST")).thenReturn(List.of());

        Map<String, Object> result = bindingService.getPluginChain(1L);
        List<?> preChain = (List<?>) result.get("pre_chain");
        assertEquals(2, preChain.size(),
                "pre 段 = 全局位 logging（1 次）+ 路由位 jwt；历史 GLOBAL 绑定不得再算一条");
        Map<?, ?> first = (Map<?, ?>) preChain.get(0);
        Map<?, ?> second = (Map<?, ?>) preChain.get(1);
        assertEquals("5", first.get("plugin_id"), "全局位在前：logging");
        assertEquals("{}", first.get("binding_config"), "全局位的条目不带历史绑定配置");
        assertEquals("3", second.get("plugin_id"), "路由位在后：jwt");
        assertEquals("{\"rewrite\":\"/v2\"}", second.get("binding_config"));
    }

    /** GLOBAL POST 插件的历史绑定行同样从 post 路由段排除。 */
    @Test
    void getPluginChainExcludesHistoricalGlobalBindingFromPostSegment() {
        when(routeService.getById(1L)).thenReturn(Route.builder().id(1L).routeName("r1").build());
        RoutePluginBinding routeBinding =
                RoutePluginBinding.builder().id(10L).routeId(1L).pluginId(4L).sortOrder(0).build();
        RoutePluginBinding historicalGlobalBinding =
                RoutePluginBinding.builder().id(12L).routeId(1L).pluginId(6L).sortOrder(1).build();
        when(bindingMapper.selectList(any(LambdaQueryWrapper.class)))
                .thenReturn(List.of(routeBinding, historicalGlobalBinding));
        when(pluginService.listByIds(any())).thenReturn(List.of(
                Plugin.builder().id(4L).pluginName("metrics").pluginPhase("POST").scope("ROUTE")
                        .status("ENABLED").build(),
                Plugin.builder().id(6L).pluginName("audit").pluginPhase("POST").scope("GLOBAL")
                        .status("ENABLED").build()));
        when(pluginService.listGlobalPlugins("PRE")).thenReturn(List.of());
        when(pluginService.listGlobalPlugins("POST")).thenReturn(List.of());

        Map<String, Object> result = bindingService.getPluginChain(1L);
        List<?> postChain = (List<?>) result.get("post_chain");
        assertEquals(1, postChain.size(), "post 段只含 ROUTE 绑定那条");
        assertEquals("4", ((Map<?, ?>) postChain.get(0)).get("plugin_id"));
    }
}
