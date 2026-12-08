package fun.commons.gateway4j.admin.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import fun.commons.framework4j.redis.manager.MultiRedisManager;
import fun.commons.framework4j.web.ApiException;
import fun.commons.gateway4j.admin.mapper.ConfigPushLogMapper;
import fun.commons.gateway4j.common.mapper.RoutePluginBindingMapper;
import fun.commons.gateway4j.common.exception.BusinessException;
import fun.commons.gateway4j.common.model.Plugin;
import fun.commons.gateway4j.common.model.RoutePluginBinding;
import fun.commons.gateway4j.engine.config.event.ConfigChangeEvent;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.event.TransactionalEventListenerFactory;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionDefinition;
import org.springframework.transaction.support.DefaultTransactionStatus;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * S24-B2b：共享段（global-chain）服务测试——位置行（route_id IS NULL 的绑定行）的
 * 增 / 改 / 删 / 排序 / 列表，item 形状（契约 §16.7 线上契约表「共享段（新）」行）、
 * 悬空跳过、10402 / 10100 / BINDING_NOT_FOUND 错误口径、GLOBAL_PLUGIN 事件（每个写
 * 操作恰好一条，AFTER_COMMIT 广播由 {@link ConfigChangeNotifier} 承担）。
 */
class SharedChainServiceTest {

    @Mock private RoutePluginBindingMapper bindingMapper;
    @Mock private PluginService pluginService;
    @Mock private ApplicationEventPublisher eventPublisher;

    private SharedChainService sharedChainService;

    @BeforeEach
    void setUp() throws Exception {
        MockitoAnnotations.openMocks(this);
        // 目录是静态数据，直构无害（RouteBindingServiceTest 同款口径）
        sharedChainService = new SharedChainService(pluginService, eventPublisher,
                new BuiltinPluginTypeRegistry());
        setBaseMapper(sharedChainService, bindingMapper);
        // 纯单测无 MyBatis-Plus 启动流程：手动注册 RoutePluginBinding 的 TableInfo，
        // 否则 LambdaQueryWrapper 解析 RoutePluginBinding::getRouteId 报
        // "can not find lambda cache for this entity"（PluginServiceTest 同坑同解）
        if (TableInfoHelper.getTableInfo(RoutePluginBinding.class) == null) {
            TableInfoHelper.initTableInfo(
                    new MapperBuilderAssistant(new MybatisConfiguration(), ""), RoutePluginBinding.class);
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

    /** 共享段位置（route_id IS NULL）。 */
    private static RoutePluginBinding shared(long id, long pluginId, int sortOrder, String bindingConfig) {
        return RoutePluginBinding.builder().id(id).routeId(null).pluginId(pluginId)
                .sortOrder(sortOrder).bindingConfig(bindingConfig).build();
    }

    // ------------------------------------------------------------------
    // GET /v1/plugins/global-chain：列表
    // ------------------------------------------------------------------

    /** item 形状与顺序：契约定死的键集 + 段内 sort 升序 + 定义行字段 / 合并生效配置 / stages。 */
    @Test
    void listChainBuildsItemsInPositionOrder() {
        // SQL 已按 sort_order 升序、id 升序给出（mapper 桩按 DB 返回序给数）
        when(bindingMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(
                shared(100L, 3L, 0, "{}"),
                shared(101L, 4L, 1, "{\"limit\":20}")));
        when(pluginService.listByIds(any())).thenReturn(List.of(
                Plugin.builder().id(3L).pluginId("logging").pluginName("日志插件")
                        .pluginType("BUILTIN").status("ENABLED").config("{}").configVersion(2L).build(),
                Plugin.builder().id(4L).pluginId("rate-limiter").pluginName("限流插件")
                        .pluginType("BUILTIN").status("DISABLED").config("{\"limit\":10}").build()));

        List<Map<String, Object>> chain = sharedChainService.listChain();

        assertEquals(2, chain.size(), "共享段含 DISABLED 定义（总开关在定义行，位置照列）");
        Map<String, Object> item = chain.get(0);
        assertEquals(Set.of("binding_id", "route_id", "plugin_id", "plugin_name", "plugin_type",
                        "plugin_status", "sort_order", "binding_config", "effective_config", "stages"),
                item.keySet(), "item 键集恰等契约「共享段（新）」行");
        assertEquals("100", item.get("binding_id"), "binding_id = 位置行主键（字符串）");
        assertNull(item.get("route_id"), "共享段位置 route_id 恒 null");
        assertEquals("3", item.get("plugin_id"), "plugin_id = 定义行主键（字符串）");
        assertEquals("日志插件", item.get("plugin_name"));
        assertEquals("BUILTIN", item.get("plugin_type"));
        assertEquals("ENABLED", item.get("plugin_status"));
        assertEquals(0, item.get("sort_order"));
        assertEquals("{}", item.get("binding_config"));
        assertEquals("{}", item.get("effective_config"), "无覆盖时生效配置 = 定义配置");
        assertEquals(List.of("PRE", "POST"), item.get("stages"), "内置行 stages = 目录口径");

        Map<String, Object> overridden = chain.get(1);
        assertEquals(1, overridden.get("sort_order"), "段内 sort 升序");
        assertEquals("DISABLED", overridden.get("plugin_status"), "DISABLED 定义照列");
        assertEquals("{\"limit\":20}", overridden.get("effective_config"),
                "生效配置 = 定义 {\"limit\":10} ‖ 位置 {\"limit\":20}（同名键位置覆盖，紧凑 JSON）");
    }

    /** 定义行已物理删除的悬空位置跳过（Groovy / 目录未收录的 stages = []）。 */
    @Test
    void listChainSkipsDanglingPositions() {
        when(bindingMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(
                shared(100L, 3L, 0, null),      // 定义还在
                shared(101L, 99L, 1, "{}")));   // 定义行已删 → 悬空，跳过
        when(pluginService.listByIds(any())).thenReturn(List.of(
                Plugin.builder().id(3L).pluginName("my-flow")
                        .pluginType("GROOVY").status("ENABLED").config("{}").build()));

        List<Map<String, Object>> chain = sharedChainService.listChain();
        assertEquals(1, chain.size(), "悬空位置不进共享段");
        assertEquals("100", chain.get(0).get("binding_id"));
        assertEquals(List.of(), chain.get(0).get("stages"), "Groovy 自定义 → 空数组（不画徽章）");
        assertEquals("{}", chain.get(0).get("binding_config"), "历史 null 覆盖配置归一 {}");
    }

    /** 空共享段 → 空列表（不查定义表）。 */
    @Test
    void listChainEmpty() {
        when(bindingMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of());
        assertTrue(sharedChainService.listChain().isEmpty());
    }

    /**
     * S24-B3：取数收口方法 {@code listPlacements()}（链视图 / 模拟链路的共享段来源）——
     * 返回「位置 + 定义」对：位置序（sort_order 升序、绑定 id 升序）、悬空位置剔除、
     * <b>含 DISABLED 定义</b>（消费方自行决定是否按 ENABLED 过滤：链视图 / 模拟剔，
     * global-chain 列表不剔）。
     */
    @Test
    void listPlacementsReturnsPositionAndDefinitionPairsSkippingDangling() {
        when(bindingMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(
                shared(100L, 3L, 0, "{}"),
                shared(101L, 99L, 1, "{}"),   // 定义行已删 → 悬空，剔除
                shared(102L, 4L, 2, "{\"limit\":20}")));
        Plugin enabled = Plugin.builder().id(3L).pluginName("logging").status("ENABLED").config("{}").build();
        Plugin disabled = Plugin.builder().id(4L).pluginName("rate-limiter").status("DISABLED")
                .config("{\"limit\":10}").build();
        when(pluginService.listByIds(any())).thenReturn(List.of(enabled, disabled));

        List<SharedChainService.SharedPlacement> placements = sharedChainService.listPlacements();

        assertEquals(2, placements.size(), "悬空位置剔除；DISABLED 定义保留（含开关语义，消费方过滤）");
        assertEquals(100L, placements.get(0).position().getId());
        assertSame(enabled, placements.get(0).definition());
        assertEquals(102L, placements.get(1).position().getId());
        assertSame(disabled, placements.get(1).definition());
        assertEquals("{\"limit\":20}", placements.get(1).position().getBindingConfig());
    }

    // ------------------------------------------------------------------
    // POST /v1/plugins/global-chain：放置（增）
    // ------------------------------------------------------------------

    /** 放置到共享段末尾（当前最大 sort_order + 1）、缺省覆盖配置 {}，回 CREATE 事件。 */
    @Test
    void placePluginAppendsAtEndWithDefaultConfig() {
        Plugin definition = Plugin.builder().id(5L).pluginName("tracing").pluginType("BUILTIN")
                .status("ENABLED").config("{\"enabled\":true}").configVersion(5L).build();
        when(pluginService.getById(5L)).thenReturn(definition);
        // 第 1 次 selectOne = 已在共享段检查 → 无；selectList = 段内最大序 → 现有最大 2
        when(bindingMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(null);
        when(bindingMapper.selectList(any(LambdaQueryWrapper.class)))
                .thenReturn(List.of(shared(100L, 3L, 2, "{}")));
        when(bindingMapper.insert(any(RoutePluginBinding.class))).thenAnswer(inv -> {
            inv.getArgument(0, RoutePluginBinding.class).setId(200L);
            return 1;
        });

        Map<String, Object> item = sharedChainService.placePlugin(5L, null);

        assertEquals("200", item.get("binding_id"), "返回新建位置的 item（id = 新绑定行主键）");
        assertEquals("5", item.get("plugin_id"));
        assertEquals(3, item.get("sort_order"), "sort_order = 当前最大 + 1");
        assertEquals("{}", item.get("binding_config"), "binding_config 缺省 {}");
        assertEquals("{\"enabled\":true}", item.get("effective_config"));
        ArgumentCaptor<RoutePluginBinding> captor = ArgumentCaptor.forClass(RoutePluginBinding.class);
        verify(bindingMapper).insert(captor.capture());
        assertNull(captor.getValue().getRouteId(), "共享段位置 route_id 必须 null");

        List<ConfigChangeEvent> events = capturedEvents();
        assertEquals(1, events.size(), "放置应恰好发布一条事件");
        assertGlobalPluginEvent(events.get(0), 5L, 5L, "CREATE");
    }

    /** 定义不存在 → PLUGIN_NOT_FOUND(10608)，零写库。 */
    @Test
    void placePluginRejectsUnknownDefinition() {
        when(pluginService.getById(404L)).thenReturn(null);
        BusinessException ex = assertThrows(BusinessException.class,
                () -> sharedChainService.placePlugin(404L, null));
        assertEquals(10608, ex.getCode());
        verify(bindingMapper, never()).insert(any(RoutePluginBinding.class));
    }

    /** 该定义已有共享段位置 → STATE_CONFLICT(10402)「已在共享段」，零写库。 */
    @Test
    void placePluginRejectsAlreadyPlaced() {
        when(pluginService.getById(3L)).thenReturn(Plugin.builder().id(3L).build());
        when(bindingMapper.selectOne(any(LambdaQueryWrapper.class)))
                .thenReturn(shared(100L, 3L, 0, "{}"));
        ApiException ex = assertThrows(ApiException.class,
                () -> sharedChainService.placePlugin(3L, null));
        assertEquals(10402, ex.getCode());
        assertTrue(ex.getMessage().contains("已在共享段"), ex.getMessage());
        verify(bindingMapper, never()).insert(any(RoutePluginBinding.class));
    }

    /** binding_config 给了但不是 JSON 对象（数组 / 非法）→ PARAM_ERROR(10100)，零写库。 */
    @Test
    void placePluginRejectsNonObjectBindingConfig() {
        when(pluginService.getById(3L)).thenReturn(Plugin.builder().id(3L).build());
        when(bindingMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(null);

        ApiException array = assertThrows(ApiException.class,
                () -> sharedChainService.placePlugin(3L, "[1,2]"));
        assertEquals(10100, array.getCode());
        assertTrue(array.getMessage().contains("binding_config"), array.getMessage());

        ApiException illegal = assertThrows(ApiException.class,
                () -> sharedChainService.placePlugin(3L, "not-json"));
        assertEquals(10100, illegal.getCode());

        verify(bindingMapper, never()).insert(any(RoutePluginBinding.class));
    }

    /**
     * F 步并发双放钉：两个请求同时 place 同一定义，双方的业务先行校验都可能读空
     * （检查时对方未提交）→ 落库撞 {@code uk_binding_shared_plugin} 部分唯一索引。
     * 竞态输家必须翻成 STATE_CONFLICT(10402)「已在共享段」，而不是让
     * DuplicateKeyException 落到 framework4j 通用 DataAccessExceptionAdvice（业务码
     * 泛化、文案「数据操作失败」不知所云）；且 save 失败不得发 CREATE 事件。
     */
    @Test
    void placePluginTranslatesUniqueViolationToStateConflict() {
        when(pluginService.getById(3L)).thenReturn(Plugin.builder().id(3L)
                .pluginName("jwt").pluginType("BUILTIN").status("ENABLED").config("{}").build());
        // 模拟竞态窗口：业务先行校验（selectOne）读空，真正的并发输家在 insert 撞索引
        when(bindingMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(null);
        when(bindingMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of());
        when(bindingMapper.insert(any(RoutePluginBinding.class)))
                .thenThrow(new org.springframework.dao.DuplicateKeyException(
                        "uk_binding_shared_plugin"));

        ApiException ex = assertThrows(ApiException.class,
                () -> sharedChainService.placePlugin(3L, null));
        assertEquals(10402, ex.getCode(), "唯一索引冲突必须落 10402（非 framework4j 泛化码）");
        assertTrue(ex.getMessage().contains("已在共享段"), ex.getMessage());
        // save 失败（事务将回滚）不得发 CREATE 事件
        verifyNoInteractions(eventPublisher);
    }

    /** binding_config 携带合法对象 → 原样落库（不改写用户文本）。 */
    @Test
    void placePluginKeepsProvidedBindingConfig() {
        when(pluginService.getById(5L)).thenReturn(Plugin.builder().id(5L)
                .pluginName("jwt").pluginType("BUILTIN").status("ENABLED").config("{}").build());
        when(bindingMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(null);
        when(bindingMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of());
        when(bindingMapper.insert(any(RoutePluginBinding.class))).thenAnswer(inv -> {
            inv.getArgument(0, RoutePluginBinding.class).setId(201L);
            return 1;
        });

        Map<String, Object> item = sharedChainService.placePlugin(5L, "{\"secretKey\":\"k\"}");
        assertEquals("{\"secretKey\":\"k\"}", item.get("binding_config"));
        assertEquals("{\"secretKey\":\"k\"}", item.get("effective_config"), "无定义配置键时生效 = 覆盖");
    }

    // ------------------------------------------------------------------
    // PUT /v1/plugins/global-chain/{binding_id}：改位置
    // ------------------------------------------------------------------

    /** 改覆盖配置 + 段内顺序，返回更新后的 item，回一条 UPDATE 事件。 */
    @Test
    void updatePositionUpdatesConfigAndOrder() {
        when(bindingMapper.selectById(200L)).thenReturn(shared(200L, 5L, 0, "{}"));
        when(bindingMapper.updateById(any(RoutePluginBinding.class))).thenReturn(1);
        when(pluginService.getById(5L)).thenReturn(Plugin.builder().id(5L)
                .pluginName("jwt").pluginType("BUILTIN").status("ENABLED")
                .config("{\"keyName\":\"X\"}").configVersion(3L).build());

        Map<String, Object> item = sharedChainService.updatePosition(200L, "{\"keyName\":\"Y\"}", 7);

        assertEquals("{\"keyName\":\"Y\"}", item.get("binding_config"));
        assertEquals(7, item.get("sort_order"));
        assertEquals("{\"keyName\":\"Y\"}", item.get("effective_config"));
        ArgumentCaptor<RoutePluginBinding> captor = ArgumentCaptor.forClass(RoutePluginBinding.class);
        verify(bindingMapper).updateById(captor.capture());
        assertEquals(7, captor.getValue().getSortOrder());
        assertEquals("{\"keyName\":\"Y\"}", captor.getValue().getBindingConfig());

        List<ConfigChangeEvent> events = capturedEvents();
        assertEquals(1, events.size(), "改位置应恰好发布一条事件");
        assertGlobalPluginEvent(events.get(0), 5L, 3L, "UPDATE");
    }

    /** 只带 sort_order（不带配置）也合法；配置保持不变。 */
    @Test
    void updatePositionWithOrderOnlyKeepsConfig() {
        when(bindingMapper.selectById(200L)).thenReturn(shared(200L, 5L, 0, "{\"a\":1}"));
        when(bindingMapper.updateById(any(RoutePluginBinding.class))).thenReturn(1);
        when(pluginService.getById(5L)).thenReturn(Plugin.builder().id(5L)
                .pluginName("jwt").pluginType("BUILTIN").status("ENABLED").config("{}").build());

        Map<String, Object> item = sharedChainService.updatePosition(200L, null, 4);
        assertEquals(4, item.get("sort_order"));
        assertEquals("{\"a\":1}", item.get("binding_config"), "未携带的 binding_config 不写库");
    }

    /** 位置不存在 / route_id 非空（路由段位置）→ BINDING_NOT_FOUND(10614)。 */
    @Test
    void updatePositionRejectsMissingOrRoutePosition() {
        when(bindingMapper.selectById(404L)).thenReturn(null);
        BusinessException missing = assertThrows(BusinessException.class,
                () -> sharedChainService.updatePosition(404L, "{}", null));
        assertEquals(10614, missing.getCode());

        when(bindingMapper.selectById(9L)).thenReturn(
                RoutePluginBinding.builder().id(9L).routeId(1L).pluginId(3L).build());
        BusinessException routePosition = assertThrows(BusinessException.class,
                () -> sharedChainService.updatePosition(9L, "{}", null));
        assertEquals(10614, routePosition.getCode(), "路由段位置不属于共享段 → 10614");
        verify(bindingMapper, never()).updateById(any(RoutePluginBinding.class));
    }

    /** 两个字段都缺 → PARAM_ERROR(10100)，零写库。 */
    @Test
    void updatePositionRejectsEmptyBody() {
        when(bindingMapper.selectById(200L)).thenReturn(shared(200L, 5L, 0, "{}"));
        ApiException ex = assertThrows(ApiException.class,
                () -> sharedChainService.updatePosition(200L, null, null));
        assertEquals(10100, ex.getCode());
        verify(bindingMapper, never()).updateById(any(RoutePluginBinding.class));
    }

    /** binding_config 非对象 → 10100，零写库。 */
    @Test
    void updatePositionRejectsNonObjectBindingConfig() {
        when(bindingMapper.selectById(200L)).thenReturn(shared(200L, 5L, 0, "{}"));
        when(pluginService.getById(5L)).thenReturn(Plugin.builder().id(5L).config("{}").build());
        ApiException ex = assertThrows(ApiException.class,
                () -> sharedChainService.updatePosition(200L, "[1]", null));
        assertEquals(10100, ex.getCode());
        verify(bindingMapper, never()).updateById(any(RoutePluginBinding.class));
    }

    /** 定义行已删的悬空位置改配置 → PLUGIN_NOT_FOUND(10608) fail-fast，零写库零事件。 */
    @Test
    void updatePositionOnDanglingDefinitionFailsFastWithoutWrite() {
        when(bindingMapper.selectById(200L)).thenReturn(shared(200L, 99L, 0, "{}"));
        when(pluginService.getById(99L)).thenReturn(null);
        BusinessException ex = assertThrows(BusinessException.class,
                () -> sharedChainService.updatePosition(200L, "{\"a\":1}", 2));
        assertEquals(10608, ex.getCode());
        verify(bindingMapper, never()).updateById(any(RoutePluginBinding.class));
        verifyNoInteractions(eventPublisher);
    }

    // ------------------------------------------------------------------
    // DELETE /v1/plugins/global-chain/{binding_id}：移出（只删位置）
    // ------------------------------------------------------------------

    /** 移出共享段 = 逻辑删位置行，定义不动，回 DELETE 事件。 */
    @Test
    void removePositionDeletesPlacementOnly() {
        when(bindingMapper.selectById(200L)).thenReturn(shared(200L, 5L, 0, "{}"));
        when(bindingMapper.deleteById(200L)).thenReturn(1);
        when(pluginService.getById(5L)).thenReturn(Plugin.builder().id(5L).configVersion(3L).build());

        sharedChainService.removePosition(200L);

        verify(bindingMapper).deleteById(200L);
        verify(pluginService, never()).removeById(anyLong());
        verify(pluginService, never()).deletePlugin(any());

        List<ConfigChangeEvent> events = capturedEvents();
        assertEquals(1, events.size(), "移出应恰好发布一条事件");
        assertGlobalPluginEvent(events.get(0), 5L, 3L, "DELETE");
    }

    /** 位置不存在 / 路由段位置 → BINDING_NOT_FOUND(10614)。 */
    @Test
    void removePositionRejectsMissingOrRoutePosition() {
        when(bindingMapper.selectById(404L)).thenReturn(null);
        BusinessException missing = assertThrows(BusinessException.class,
                () -> sharedChainService.removePosition(404L));
        assertEquals(10614, missing.getCode());

        when(bindingMapper.selectById(9L)).thenReturn(
                RoutePluginBinding.builder().id(9L).routeId(1L).pluginId(3L).build());
        BusinessException routePosition = assertThrows(BusinessException.class,
                () -> sharedChainService.removePosition(9L));
        assertEquals(10614, routePosition.getCode());
        verify(bindingMapper, never()).deleteById(9L);
    }

    // ------------------------------------------------------------------
    // PUT /v1/plugins/global-chain/sort：按 binding_ids 重排
    // ------------------------------------------------------------------

    /** 按 binding_ids 全量重排 0..n；非共享段位置（路由段 / 不存在）的 id 跳过不占序号。 */
    @Test
    void sortReordersSharedPositionsAndSkipsOthers() {
        when(bindingMapper.selectById(9L)).thenReturn(
                RoutePluginBinding.builder().id(9L).routeId(1L).pluginId(3L).build()); // 路由段 → 跳过
        when(bindingMapper.selectById(10L)).thenReturn(shared(10L, 4L, 5, "{}"));
        when(bindingMapper.selectById(11L)).thenReturn(shared(11L, 5L, 6, "{}"));
        when(bindingMapper.updateById(any(RoutePluginBinding.class))).thenReturn(1);

        sharedChainService.sort(List.of(9L, 10L, 11L));

        ArgumentCaptor<RoutePluginBinding> captor = ArgumentCaptor.forClass(RoutePluginBinding.class);
        verify(bindingMapper, times(2)).updateById(captor.capture());
        assertEquals(10L, captor.getAllValues().get(0).getId());
        assertEquals(0, captor.getAllValues().get(0).getSortOrder(), "第 1 位 → 0（路由段 id 不占序号）");
        assertEquals(11L, captor.getAllValues().get(1).getId());
        assertEquals(1, captor.getAllValues().get(1).getSortOrder());

        List<ConfigChangeEvent> events = capturedEvents();
        assertEquals(1, events.size(), "排序多条位置也只发布一条事件（不逐行轰炸）");
        assertGlobalPluginEvent(events.get(0), 4L, null, "UPDATE");
    }

    /** binding_ids 空 → PARAM_ERROR(10100)。 */
    @Test
    void sortRejectsEmptyBindingIds() {
        ApiException nullIds = assertThrows(ApiException.class, () -> sharedChainService.sort(null));
        assertEquals(10100, nullIds.getCode());
        assertTrue(nullIds.getMessage().contains("binding_ids"), nullIds.getMessage());

        ApiException emptyIds = assertThrows(ApiException.class,
                () -> sharedChainService.sort(List.of()));
        assertEquals(10100, emptyIds.getCode());
        verify(bindingMapper, never()).updateById(any(RoutePluginBinding.class));
    }

    /**
     * F 步钉：binding_ids 里没有任何共享段位置（全是路由段 / 不存在的 id）→ 零写库、
     * <b>不发事件</b>——没有任何数据变化就不该让全网关实例做一次全量重载
     * （广播 payload 的 version 也无意义）。
     */
    @Test
    void sortWithAllIdsSkippedWritesNothingAndPublishesNoEvent() {
        when(bindingMapper.selectById(9L)).thenReturn(
                RoutePluginBinding.builder().id(9L).routeId(1L).pluginId(3L).build()); // 路由段 → 跳过
        when(bindingMapper.selectById(404L)).thenReturn(null); // 不存在 → 跳过

        sharedChainService.sort(List.of(9L, 404L));

        verify(bindingMapper, never()).updateById(any(RoutePluginBinding.class));
        verifyNoInteractions(eventPublisher);
    }

    // ------------------------------------------------------------------
    // PUT /v1/plugins/global/sort 别名：按行主键找共享段位置重排
    // ------------------------------------------------------------------

    /** 按行主键找到共享段位置后重排；没有位置的 id 跳过；排序发一条 UPDATE 事件。 */
    @Test
    void sortByPluginIdsReordersOnlyDefinitionsHavingPositions() {
        when(bindingMapper.selectOne(any(LambdaQueryWrapper.class)))
                .thenReturn(shared(100L, 5L, 0, "{}"))   // 定义 5 有位置
                .thenReturn(shared(101L, 6L, 1, "{}"))   // 定义 6 有位置
                .thenReturn(null);                        // 定义 7 没有位置 → 跳过
        when(bindingMapper.updateById(any(RoutePluginBinding.class))).thenReturn(1);

        sharedChainService.sortByPluginIds(List.of(5L, 6L, 7L));

        ArgumentCaptor<RoutePluginBinding> captor = ArgumentCaptor.forClass(RoutePluginBinding.class);
        verify(bindingMapper, times(2)).updateById(captor.capture());
        assertEquals(0, captor.getAllValues().get(0).getSortOrder(), "第 1 位的定义 → 位置 sort_order 0");
        assertEquals(Long.valueOf(5L), captor.getAllValues().get(0).getPluginId());
        assertEquals(1, captor.getAllValues().get(1).getSortOrder(), "第 2 位的定义 → 位置 sort_order 1");
        assertEquals(Long.valueOf(6L), captor.getAllValues().get(1).getPluginId());

        List<ConfigChangeEvent> events = capturedEvents();
        assertEquals(1, events.size(), "排序恰好一条事件");
        assertGlobalPluginEvent(events.get(0), 5L, null, "UPDATE");
    }

    /** plugin_ids 空 → PARAM_ERROR(10100)。 */
    @Test
    void sortByPluginIdsRejectsEmptyIds() {
        ApiException nullIds = assertThrows(ApiException.class,
                () -> sharedChainService.sortByPluginIds(null));
        assertEquals(10100, nullIds.getCode());
        assertTrue(nullIds.getMessage().contains("plugin_ids"), nullIds.getMessage());

        ApiException emptyIds = assertThrows(ApiException.class,
                () -> sharedChainService.sortByPluginIds(List.of()));
        assertEquals(10100, emptyIds.getCode());
        verify(bindingMapper, never()).updateById(any(RoutePluginBinding.class));
    }

    /** F 步钉：别名排序的 plugin_ids 全都没有共享段位置 → 零写库、不发事件（同 sort 口径）。 */
    @Test
    void sortByPluginIdsWithAllIdsSkippedPublishesNoEvent() {
        when(bindingMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(null);

        sharedChainService.sortByPluginIds(List.of(7L, 8L));

        verify(bindingMapper, never()).updateById(any(RoutePluginBinding.class));
        verifyNoInteractions(eventPublisher);
    }

    /** 读操作（listChain）不发布事件。 */
    @Test
    void readOperationsDoNotPublishConfigChangeEvents() {
        when(bindingMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of());
        sharedChainService.listChain();
        verifyNoInteractions(eventPublisher);
    }

    // ------------------------------------------------------------------
    // 事件口径与 AFTER_COMMIT 语义（RouteBindingServiceTest 同款最小 Spring 复刻）
    // ------------------------------------------------------------------

    /** 校验事件口径：configType=GLOBAL_PLUGIN、configId=定义行 id、changeType 如票面。 */
    private void assertGlobalPluginEvent(ConfigChangeEvent event, Long pluginRowId,
                                         Long version, String changeType) {
        assertEquals("GLOBAL_PLUGIN", event.getConfigType());
        assertEquals(pluginRowId, event.getConfigId());
        assertEquals(version, event.getConfigVersion());
        assertEquals(changeType, event.getChangeType());
    }

    private List<ConfigChangeEvent> capturedEvents() {
        ArgumentCaptor<ConfigChangeEvent> captor = ArgumentCaptor.forClass(ConfigChangeEvent.class);
        verify(eventPublisher, atLeast(0)).publishEvent(captor.capture());
        return captor.getAllValues();
    }

    /**
     * 「提交后才广播」语义钉（RouteBindingServiceTest.bindingEventBroadcastHappensOnlyAfterCommit
     * 的 GLOBAL_PLUGIN 版）：GLOBAL_PLUGIN 事件经 ConfigChangeNotifier AFTER_COMMIT 广播
     * gateway4j:config:changed，payload changedType=global-plugin（网关侧全量重载的触发键）。
     */
    @Test
    void globalPluginEventBroadcastHappensOnlyAfterCommit() {
        MultiRedisManager redisManager = mock(MultiRedisManager.class);
        StringRedisTemplate template = mock(StringRedisTemplate.class);
        ConfigPushLogMapper pushLogMapper = mock(ConfigPushLogMapper.class);
        when(redisManager.getStringRedisTemplate("default")).thenReturn(template);
        when(pushLogMapper.selectMaxGlobalConfigVersion()).thenReturn(7L);

        try (AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext()) {
            ctx.registerBean(MultiRedisManager.class, () -> redisManager);
            ctx.registerBean(ConfigPushLogMapper.class, () -> pushLogMapper);
            ctx.registerBean(OperatorResolver.class);
            ctx.registerBean(ConfigChangeNotifier.class);
            ctx.registerBean(TransactionalEventListenerFactory.class);
            ctx.refresh();

            AbstractPlatformTransactionManager txManager = noOpTransactionManager();

            // 事务内发布 → 回滚：不得广播
            TransactionStatus tx = txManager.getTransaction(new DefaultTransactionDefinition());
            ctx.publishEvent(new ConfigChangeEvent(this, "GLOBAL_PLUGIN", 5L, 3L, "CREATE"));
            txManager.rollback(tx);
            verify(template, never()).convertAndSend(any(String.class), any(String.class));

            // 事务内发布 → 提交前不广播；提交后才广播，changedType=global-plugin
            tx = txManager.getTransaction(new DefaultTransactionDefinition());
            ctx.publishEvent(new ConfigChangeEvent(this, "GLOBAL_PLUGIN", 5L, 3L, "UPDATE"));
            verify(template, never()).convertAndSend(any(String.class), any(String.class));
            txManager.commit(tx);
            org.mockito.ArgumentCaptor<String> payload =
                    org.mockito.ArgumentCaptor.forClass(String.class);
            verify(template).convertAndSend(eq(ConfigChangeNotifier.CONFIG_CHANGED_CHANNEL), payload.capture());
            assertTrue(payload.getValue().contains("global-plugin"),
                    "changedType 必须 global-plugin（网关侧全量重载触发键）: " + payload.getValue());
        }
    }

    /** no-op 事务管理器：只为激活事务同步（AFTER_COMMIT 投递依赖 actualTransactionActive）。 */
    private static AbstractPlatformTransactionManager noOpTransactionManager() {
        return new AbstractPlatformTransactionManager() {
            @Override
            protected Object doGetTransaction() {
                return new Object();
            }

            @Override
            protected void doBegin(Object transaction, TransactionDefinition definition) {
                // no-op：无真实资源
            }

            @Override
            protected void doCommit(DefaultTransactionStatus status) {
                // no-op
            }

            @Override
            protected void doRollback(DefaultTransactionStatus status) {
                // no-op
            }
        };
    }
}
