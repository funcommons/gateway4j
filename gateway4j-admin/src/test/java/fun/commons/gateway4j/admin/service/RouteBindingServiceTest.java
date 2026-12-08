package fun.commons.gateway4j.admin.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import fun.commons.framework4j.redis.manager.MultiRedisManager;
import fun.commons.framework4j.web.ApiException;
import fun.commons.gateway4j.admin.mapper.ConfigPushLogMapper;
import fun.commons.gateway4j.common.mapper.RoutePluginBindingMapper;
import fun.commons.gateway4j.common.exception.BusinessException;
import fun.commons.gateway4j.common.model.Plugin;
import fun.commons.gateway4j.common.model.Route;
import fun.commons.gateway4j.common.model.RoutePluginBinding;
import fun.commons.gateway4j.engine.config.event.ConfigChangeEvent;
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
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.event.TransactionalEventListenerFactory;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionDefinition;
import org.springframework.transaction.support.DefaultTransactionStatus;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class RouteBindingServiceTest {

    @Mock private RoutePluginBindingMapper bindingMapper;
    @Mock private RouteService routeService;
    @Mock private PluginService pluginService;
    @Mock private ApplicationEventPublisher eventPublisher;

    private RouteBindingService bindingService;

    @BeforeEach
    void setUp() throws Exception {
        MockitoAnnotations.openMocks(this);
        bindingService = new RouteBindingService(routeService, pluginService, eventPublisher);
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
                Plugin.builder().id(3L).pluginName("jwt").build()));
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
     * S24-B2a（C 方案既定行为提前落地，只为编译；「bind 规则实际由本票落地」）：
     * 「全局插件无需绑定」拒绝删除——行 = 定义后任何定义都可绑到路由，binding_config
     * 即覆盖配置；共享段 + 路由段的重复执行由引擎 composeChain 的覆盖规则防（路由段
     * 优先，S14-B4 病根在位置模型下不再存在）。
     */
    @Test
    void bindPluginAcceptsAnyDefinitionBindingConfigIsOverride() {
        when(routeService.getById(1L)).thenReturn(Route.builder().id(1L).build());
        when(pluginService.getById(5L)).thenReturn(Plugin.builder().id(5L).pluginName("logging")
                .status("ENABLED").build());
        when(bindingMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of());
        when(bindingMapper.insert(any(RoutePluginBinding.class))).thenAnswer(inv -> {
            inv.getArgument(0, RoutePluginBinding.class).setId(11L);
            return 1;
        });

        RoutePluginBinding result = assertDoesNotThrow(() -> bindingService.bindPlugin(1L, 5L, "{}"));
        assertEquals(11L, result.getId(), "任何定义都可绑（无 GLOBAL 拒绝）");
        verify(bindingMapper).insert(any(RoutePluginBinding.class));
    }

    /** 绑定照常保存（行 = 定义后绑定即路由段位置，binding_config = 位置覆盖配置）。 */
    @Test
    void bindPluginStillSaves() {
        when(routeService.getById(1L)).thenReturn(Route.builder().id(1L).build());
        when(pluginService.getById(3L)).thenReturn(Plugin.builder().id(3L)
                .status("ENABLED").build());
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
                () -> bindingService.sortBindings(1L, null));
        assertEquals(10100, ex.getCode());
        assertTrue(ex.getMessage().contains("binding_ids"), ex.getMessage());

        ApiException empty = assertThrows(ApiException.class,
                () -> bindingService.sortBindings(1L, List.of()));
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

    // ------------------------------------------------------------------
    // S23-B1：绑定写操作必须发布 ROUTE 配置变更事件（bind→CREATE / update→UPDATE /
    // unbind→DELETE / sort→恰好一条 UPDATE），否则既不推送、指纹也不变——单独一次
    // 绑定变更在网关侧从不生效（F1 实锤）。事件经 ConfigChangeNotifier AFTER_COMMIT
    // 广播 gateway4j:config:changed，驱动网关即时 reload。
    // ------------------------------------------------------------------

    /** bind → 恰好一条 ROUTE/CREATE 事件，configId=routeId。 */
    @Test
    void bindPluginPublishesExactlyOneConfigChangeEvent() {
        when(routeService.getById(1L)).thenReturn(Route.builder().id(1L).configVersion(3L).build());
        when(pluginService.getById(3L)).thenReturn(Plugin.builder().id(3L).build());
        when(bindingMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of());
        when(bindingMapper.insert(any(RoutePluginBinding.class))).thenReturn(1);

        bindingService.bindPlugin(1L, 3L, "{}");

        List<ConfigChangeEvent> events = capturedEvents();
        assertEquals(1, events.size(), "bind 应恰好发布一条事件");
        assertRouteEvent(events.get(0), 1L, "CREATE");
    }

    /** updateBinding → 恰好一条 ROUTE/UPDATE 事件。 */
    @Test
    void updateBindingPublishesExactlyOneConfigChangeEvent() {
        when(bindingMapper.selectById(9L)).thenReturn(RoutePluginBinding.builder().id(9L).routeId(1L).build());
        when(bindingMapper.updateById(any(RoutePluginBinding.class))).thenReturn(1);

        bindingService.updateBinding(1L, 9L, "{\"x\":2}", 3);

        List<ConfigChangeEvent> events = capturedEvents();
        assertEquals(1, events.size(), "update 应恰好发布一条事件");
        assertRouteEvent(events.get(0), 1L, "UPDATE");
    }

    /** unbind → 恰好一条 ROUTE/DELETE 事件；路由行已读不到（getById 为 null）时仍用入参 routeId 发事件。 */
    @Test
    void unbindPluginPublishesConfigChangeEventEvenWhenRouteRowMissing() {
        when(bindingMapper.selectById(9L)).thenReturn(RoutePluginBinding.builder().id(9L).routeId(1L).build());
        when(bindingMapper.deleteById(9L)).thenReturn(1);

        bindingService.unbindPlugin(1L, 9L);

        List<ConfigChangeEvent> events = capturedEvents();
        assertEquals(1, events.size(), "unbind 应恰好发布一条事件");
        assertRouteEvent(events.get(0), 1L, "DELETE");
    }

    /** sortBindings → 循环结束后只发一条 ROUTE/UPDATE 事件（不逐行轰炸）。 */
    @Test
    void sortBindingsPublishesExactlyOneConfigChangeEvent() {
        when(bindingMapper.selectById(9L)).thenReturn(RoutePluginBinding.builder().id(9L).routeId(1L).build());
        when(bindingMapper.selectById(10L)).thenReturn(RoutePluginBinding.builder().id(10L).routeId(1L).build());
        when(bindingMapper.updateById(any(RoutePluginBinding.class))).thenReturn(1);

        bindingService.sortBindings(1L, List.of(9L, 10L));

        List<ConfigChangeEvent> events = capturedEvents();
        assertEquals(1, events.size(), "排序多条行也应只发布一条事件");
        assertRouteEvent(events.get(0), 1L, "UPDATE");
    }

    /** 涉及绑定的读操作（listBindings / getPluginChain）不发布事件。 */
    @Test
    void readOperationsDoNotPublishConfigChangeEvents() {
        when(routeService.getById(1L)).thenReturn(Route.builder().id(1L).routeName("r1").build());
        when(bindingMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of());
        when(pluginService.listByIds(any())).thenReturn(List.of());
        when(pluginService.listGlobalPlugins()).thenReturn(List.of());

        bindingService.listBindings(1L);
        bindingService.getPluginChain(1L);

        verifyNoInteractions(eventPublisher);
    }

    /** 校验事件口径：configType=ROUTE、configId=routeId、changeType 如票面。 */
    private void assertRouteEvent(ConfigChangeEvent event, Long routeId, String changeType) {
        assertEquals("ROUTE", event.getConfigType());
        assertEquals(routeId, event.getConfigId());
        assertEquals(changeType, event.getChangeType());
    }

    private List<ConfigChangeEvent> capturedEvents() {
        ArgumentCaptor<ConfigChangeEvent> captor = ArgumentCaptor.forClass(ConfigChangeEvent.class);
        verify(eventPublisher, atLeast(0)).publishEvent(captor.capture());
        return captor.getAllValues();
    }

    /**
     * 事件里的 version 仅作展示（广播 payload 取全局 max config_version，见
     * ConfigChangeNotifier#resolveGlobalVersion）——version 读取失败不得拖垮已成功的写操作。
     */
    @Test
    void writeStillSucceedsWhenVersionLookupFails() {
        when(bindingMapper.selectById(9L)).thenReturn(RoutePluginBinding.builder().id(9L).routeId(1L).build());
        when(bindingMapper.updateById(any(RoutePluginBinding.class))).thenReturn(1);
        when(routeService.getById(1L)).thenThrow(new IllegalStateException("db hiccup"));

        RoutePluginBinding result = bindingService.updateBinding(1L, 9L, "{}", 5);

        assertEquals(5, result.getSortOrder(), "写操作不受 version 读取失败影响");
        List<ConfigChangeEvent> events = capturedEvents();
        assertEquals(1, events.size(), "事件照发（version=null，广播侧取全局 max）");
        assertNull(events.get(0).getConfigVersion());
        assertRouteEvent(events.get(0), 1L, "UPDATE");
    }

    /**
     * 「提交后才广播」语义钉（F brief）：事件发布发生在 @Transactional 写方法内部
     * （提交前），真正广播由 ConfigChangeNotifier 的 AFTER_COMMIT 监听承担——事务回滚
     * （bind 唯一索引冲突 / sort 抛错等）绝不广播，否则网关会 reload 到回滚前的旧库
     * 白白空转。admin 无 Spring 上下文测试基建（全模块零 @SpringBootTest /
     * Testcontainers），这里用最小真 Spring 事务机制复刻：no-op
     * AbstractPlatformTransactionManager + 真监听容器 + 真 ConfigChangeNotifier
     * （Redis / 审计 mock）——AFTER_COMMIT 投递走框架原生路径，与生产同一套代码。
     */
    @Test
    void bindingEventBroadcastHappensOnlyAfterCommit() {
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
            // 生产（Boot TransactionAutoConfiguration / @EnableTransactionManagement）会装配
            // TransactionalEventListenerFactory，把 @TransactionalEventListener 方法织成事务感知
            // 监听；裸 context 缺它会把该方法当普通监听器发布即执行——必须显式补齐才算
            // 复刻了生产装配。
            ctx.registerBean(TransactionalEventListenerFactory.class);
            ctx.refresh();

            AbstractPlatformTransactionManager txManager = noOpTransactionManager();

            // 事务内发布 → 回滚：不得广播
            TransactionStatus tx = txManager.getTransaction(new DefaultTransactionDefinition());
            ctx.publishEvent(new ConfigChangeEvent(this, "ROUTE", 1L, 3L, "CREATE"));
            txManager.rollback(tx);
            verify(template, never()).convertAndSend(any(String.class), any(String.class));

            // 事务内发布 → 提交前不广播；提交后才广播
            tx = txManager.getTransaction(new DefaultTransactionDefinition());
            ctx.publishEvent(new ConfigChangeEvent(this, "ROUTE", 1L, 3L, "UPDATE"));
            verify(template, never()).convertAndSend(any(String.class), any(String.class));
            txManager.commit(tx);
            verify(template).convertAndSend(eq(ConfigChangeNotifier.CONFIG_CHANGED_CHANNEL), anyString());
        }
    }

    /**
     * 注解参数钉：ConfigChangeNotifier 必须以 AFTER_COMMIT + fallbackExecution=true
     * 监听——改成 BEFORE_COMMIT 会在提交前广播（网关 reload 到未提交数据），去掉
     * fallbackExecution 会让无事务调用点的发布被静默丢弃。
     */
    @Test
    void notifierMustListenAfterCommitWithFallbackExecution() throws Exception {
        Method listener = ConfigChangeNotifier.class.getMethod("onConfigChange", ConfigChangeEvent.class);
        TransactionalEventListener annotation = listener.getAnnotation(TransactionalEventListener.class);
        assertNotNull(annotation, "onConfigChange 必须带 @TransactionalEventListener");
        assertEquals(TransactionPhase.AFTER_COMMIT, annotation.phase(), "必须提交后才广播");
        assertTrue(annotation.fallbackExecution(), "无事务调用点必须立即执行（fallback）");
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

    @Test
    void getPluginChainNotFound() {
        when(routeService.getById(1L)).thenReturn(null);
        assertThrows(BusinessException.class, () -> bindingService.getPluginChain(1L));
    }

    /** S23-B4a 单链形状：{route_id, route_name, chain:[...]}，pre_chain / post_chain 移除。 */
    @Test
    void getPluginChainAssembles() {
        when(routeService.getById(1L)).thenReturn(Route.builder().id(1L).routeName("r1").build());
        RoutePluginBinding b1 = RoutePluginBinding.builder().id(9L).routeId(1L).pluginId(3L).sortOrder(0).build();
        RoutePluginBinding b2 = RoutePluginBinding.builder().id(10L).routeId(1L).pluginId(4L).sortOrder(1).build();
        when(bindingMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(b1, b2));
        when(pluginService.listByIds(any())).thenReturn(List.of(
                Plugin.builder().id(3L).pluginName("jwt").status("ENABLED").build(),
                Plugin.builder().id(4L).pluginName("logging").status("ENABLED").build()));
        when(pluginService.listGlobalPlugins()).thenReturn(List.of());

        Map<String, Object> result = bindingService.getPluginChain(1L);
        assertEquals("1", result.get("route_id"));
        assertEquals("r1", result.get("route_name"));
        assertFalse(result.containsKey("pre_chain"), "pre_chain 已移除，实际键: " + result.keySet());
        assertFalse(result.containsKey("post_chain"), "post_chain 已移除，实际键: " + result.keySet());
        List<?> chain = (List<?>) result.get("chain");
        assertEquals(2, chain.size(), "单链 = 路由绑定两条（共享段本例为空）");
    }

    /**
     * S23-B4a 单链顺序 = 执行的外→内序：共享段位置（过渡 listGlobalPlugins 给定的位置序）
     * 在前，路由绑定行（绑定 sort_order 升序、同值 binding id 升序）在后。
     * S24-B2a：scope 键改表「位置所在段」（GLOBAL = 共享段 / ROUTE = 路由段）；
     * 共享段条目的 sort_order 随行级 sort_order 删除暂为 null（B3 重做链视图）。
     */
    @Test
    void getPluginChainOrdersSharedSegmentFirstThenBindings() {
        when(routeService.getById(1L)).thenReturn(Route.builder().id(1L).routeName("r1").build());
        // 绑定 sort_order 相同 → 按 binding id 升序兜底；该兜底由 SQL wrapper 的
        // orderByAsc(sort_order).orderByAsc(id) 承担（mapper 桩按 DB 返回序给数）
        RoutePluginBinding b19 = RoutePluginBinding.builder().id(19L).routeId(1L).pluginId(3L).sortOrder(1).build();
        RoutePluginBinding b20 = RoutePluginBinding.builder().id(20L).routeId(1L).pluginId(4L).sortOrder(1).build();
        when(bindingMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(b19, b20));
        when(pluginService.listByIds(any())).thenReturn(List.of(
                Plugin.builder().id(3L).pluginName("jwt").status("ENABLED").build(),
                Plugin.builder().id(4L).pluginName("logging").status("ENABLED").build()));
        // 共享段：过渡 listGlobalPlugins 给定顺序即输出顺序（位置序自保证）
        when(pluginService.listGlobalPlugins()).thenReturn(List.of(
                Plugin.builder().id(5L).pluginName("tracing").status("ENABLED").build(),
                Plugin.builder().id(6L).pluginName("sharing").status("ENABLED").build()));

        Map<String, Object> result = bindingService.getPluginChain(1L);
        List<?> chain = (List<?>) result.get("chain");
        assertEquals(4, chain.size());
        assertEquals("5", ((Map<?, ?>) chain.get(0)).get("plugin_id"), "共享段在前（外→内）");
        assertEquals("6", ((Map<?, ?>) chain.get(1)).get("plugin_id"));
        assertEquals("3", ((Map<?, ?>) chain.get(2)).get("plugin_id"), "绑定行在后，同序按 binding id 兜底");
        assertEquals("4", ((Map<?, ?>) chain.get(3)).get("plugin_id"));
        // 共享段条目 scope=GLOBAL（段语义）/ binding_config 恒 {}；绑定条目 scope=ROUTE
        assertEquals("GLOBAL", ((Map<?, ?>) chain.get(0)).get("scope"));
        assertEquals("{}", ((Map<?, ?>) chain.get(0)).get("binding_config"));
        assertNull(((Map<?, ?>) chain.get(0)).get("sort_order"),
                "共享段条目 sort_order 暂 null（行级 sort_order 已删，B3 换位置序）");
        assertEquals("ROUTE", ((Map<?, ?>) chain.get(2)).get("scope"));
        assertEquals(1, ((Map<?, ?>) chain.get(2)).get("sort_order"));
    }

    // ------------------------------------------------------------------
    // S23-B6（E1b 实播打回补丁）：链项内联 stages。项内 plugin_id 是插件行主键
    // （数值串），目录 builtin-types 按字符串 plugin_id 键入——前端拿行主键查目录
    // 永远 miss，路由详情 / 路由表单的阶段徽章从不渲染。与模拟链路
    // （RouteSimulateService，S23-B4b）同口径：内置 → 目录 stages，JAR / Groovy /
    // GROUP / 目录未收录 → []（前端不画徽章）；plugin_id 本身仍是行主键串。
    // ------------------------------------------------------------------

    /** chain 项恰等键集含 stages；内置行 = 目录口径，Groovy 自定义 / 目录未收录 = []。 */
    @Test
    void getPluginChainItemsCarryStages() {
        when(routeService.getById(1L)).thenReturn(Route.builder().id(1L).routeName("r1").build());
        RoutePluginBinding builtinBinding = RoutePluginBinding.builder().id(9L).routeId(1L)
                .pluginId(3L).sortOrder(0).build();
        RoutePluginBinding groovyBinding = RoutePluginBinding.builder().id(10L).routeId(1L)
                .pluginId(4L).sortOrder(1).build();
        when(bindingMapper.selectList(any(LambdaQueryWrapper.class)))
                .thenReturn(List.of(builtinBinding, groovyBinding));
        when(pluginService.listByIds(any())).thenReturn(List.of(
                Plugin.builder().id(3L).pluginId("logging").pluginName("日志插件")
                        .pluginType("BUILTIN").status("ENABLED").build(),
                Plugin.builder().id(4L).pluginId("my-flow").pluginName("自定义脚本")
                        .pluginType("GROOVY").status("ENABLED").build()));
        // 共享段：目录收录的内置行 + 目录未收录的历史内置行 → 目录口径 / []
        when(pluginService.listGlobalPlugins()).thenReturn(List.of(
                Plugin.builder().id(5L).pluginId("tracing").pluginName("追踪")
                        .pluginType("BUILTIN").status("ENABLED").build(),
                Plugin.builder().id(6L).pluginId("legacy-x").pluginName("历史内置")
                        .pluginType("BUILTIN").status("ENABLED").build()));

        Map<String, Object> result = bindingService.getPluginChain(1L);
        List<?> chain = (List<?>) result.get("chain");
        assertEquals(4, chain.size());

        Map<?, ?> globalBuiltin = (Map<?, ?>) chain.get(0);
        assertEquals("5", globalBuiltin.get("plugin_id"), "项内 plugin_id 仍是行主键串（既有口径不动）");
        assertEquals(List.of("PRE"), globalBuiltin.get("stages"), "内置行 stages = 目录口径（tracing 只前置段）");
        assertEquals(Set.of("plugin_id", "plugin_name", "scope", "sort_order", "binding_config", "stages"),
                globalBuiltin.keySet(), "chain 项恰等键集（S23-B6 加 stages）");

        Map<?, ?> globalUncataloged = (Map<?, ?>) chain.get(1);
        assertEquals(List.of(), globalUncataloged.get("stages"), "目录未收录的内置行 → 空数组（不画徽章）");

        Map<?, ?> boundBuiltin = (Map<?, ?>) chain.get(2);
        assertEquals(List.of("PRE", "POST"), boundBuiltin.get("stages"), "logging 前后两段产生效果 → [PRE, POST]");

        Map<?, ?> groovy = (Map<?, ?>) chain.get(3);
        assertEquals(List.of(), groovy.get("stages"), "Groovy 自定义 → 空数组（不画徽章）");
    }

    // ------------------------------------------------------------------
    // S24-B2a：「GLOBAL 行不可绑」的防线已撤（C 方案）——绑到任何定义的绑定都是
    // 合法路由段位置。同一定义既有共享段位置、又有本路由路由段位置时，过渡视图
    // 两段各出一条；引擎侧由 composeChain 覆盖规则保证只执行路由段那份（不双跑），
    // 「overridden 标记 + 有效链视图」由 B3 收口。
    // ------------------------------------------------------------------

    /** 同一定义共享段 + 路由段并存：过渡视图两段各出一条（覆盖规则在引擎侧）。 */
    @Test
    void getPluginChainListsSharedAndRoutePositionsSideBySide() {
        when(routeService.getById(1L)).thenReturn(Route.builder().id(1L).routeName("r1").build());
        RoutePluginBinding routeBinding =
                RoutePluginBinding.builder().id(9L).routeId(1L).pluginId(3L).sortOrder(0)
                        .bindingConfig("{\"rewrite\":\"/v2\"}").build();
        RoutePluginBinding anotherRouteBinding =
                RoutePluginBinding.builder().id(11L).routeId(1L).pluginId(5L).sortOrder(1)
                        .bindingConfig("{\"legacy\":true}").build();
        when(bindingMapper.selectList(any(LambdaQueryWrapper.class)))
                .thenReturn(List.of(routeBinding, anotherRouteBinding));
        when(pluginService.listByIds(any())).thenReturn(List.of(
                Plugin.builder().id(3L).pluginName("jwt").status("ENABLED").build(),
                Plugin.builder().id(5L).pluginName("logging").status("ENABLED").build()));
        // 共享段：logging 也在共享段（同一定义两个位置并存）
        when(pluginService.listGlobalPlugins()).thenReturn(List.of(
                Plugin.builder().id(5L).pluginName("logging").status("ENABLED").build()));

        Map<String, Object> result = bindingService.getPluginChain(1L);
        List<?> chain = (List<?>) result.get("chain");
        assertEquals(3, chain.size(),
                "chain = 共享段 logging + 路由段 jwt + 路由段 logging（过渡视图不做覆盖折叠，B3 加 overridden）");
        assertEquals("5", ((Map<?, ?>) chain.get(0)).get("plugin_id"), "共享段在前：logging");
        assertEquals("{}", ((Map<?, ?>) chain.get(0)).get("binding_config"), "共享段条目 binding_config 恒 {}");
        assertEquals("3", ((Map<?, ?>) chain.get(1)).get("plugin_id"), "路由段按绑定序：jwt");
        assertEquals("{\"rewrite\":\"/v2\"}", ((Map<?, ?>) chain.get(1)).get("binding_config"));
        assertEquals("5", ((Map<?, ?>) chain.get(2)).get("plugin_id"), "路由段第二条：logging 的覆盖位置");
        assertEquals("{\"legacy\":true}", ((Map<?, ?>) chain.get(2)).get("binding_config"));
        assertEquals("ROUTE", ((Map<?, ?>) chain.get(2)).get("scope"));
    }

    /** 停用插件的绑定行不进链（视图口径与引擎装配一致：只列 ENABLED）。 */
    @Test
    void getPluginChainSkipsDisabledBoundPlugins() {
        when(routeService.getById(1L)).thenReturn(Route.builder().id(1L).routeName("r1").build());
        RoutePluginBinding enabled = RoutePluginBinding.builder().id(9L).routeId(1L).pluginId(3L).sortOrder(0).build();
        RoutePluginBinding disabled = RoutePluginBinding.builder().id(10L).routeId(1L).pluginId(4L).sortOrder(1).build();
        when(bindingMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(enabled, disabled));
        when(pluginService.listByIds(any())).thenReturn(List.of(
                Plugin.builder().id(3L).pluginName("jwt").status("ENABLED").build(),
                Plugin.builder().id(4L).pluginName("logging").status("DISABLED").build()));
        when(pluginService.listGlobalPlugins()).thenReturn(List.of());

        Map<String, Object> result = bindingService.getPluginChain(1L);
        List<?> chain = (List<?>) result.get("chain");
        assertEquals(1, chain.size(), "DISABLED 绑定不进链");
        assertEquals("3", ((Map<?, ?>) chain.get(0)).get("plugin_id"));
    }

    // ------------------------------------------------------------------
    // S24-B2b：路由段端点的绑定规则收紧——
    // ① listBindings 行新增 effective_config（= 定义 config ‖ binding_config 浅合并）；
    // ② binding_config 入参必须是 JSON 对象（非法 / 非对象 → 10100）；
    // ③ 共享段位置（route_id IS NULL）的 id 打到路由段端点必须落 BINDING_NOT_FOUND(10614)
    //    而不是 NPE（existing.getRouteId().equals(routeId) 在 null 上炸）。
    // ------------------------------------------------------------------

    /** listBindings 行新增 effective_config：定义 {"limit":10} ‖ 位置 {"limit":20} → 位置同名键覆盖。 */
    @Test
    void listBindingsCarriesEffectiveConfig() {
        when(routeService.getById(1L)).thenReturn(Route.builder().id(1L).build());
        RoutePluginBinding b = RoutePluginBinding.builder().id(9L).routeId(1L).pluginId(3L).sortOrder(0)
                .bindingConfig("{\"limit\":20}").build();
        when(bindingMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(b));
        when(pluginService.listByIds(any())).thenReturn(List.of(
                Plugin.builder().id(3L).pluginName("rate-limiter").config("{\"limit\":10}").build()));

        List<Map<String, Object>> result = bindingService.listBindings(1L);
        assertEquals("{\"limit\":20}", result.get(0).get("effective_config"),
                "生效配置 = 定义配置 ‖ 位置覆盖配置（同名键位置覆盖，紧凑 JSON）");
    }

    /** 悬空绑定（定义行读不到）：effective_config 退化为位置覆盖配置（merge(null, override)）。 */
    @Test
    void listBindingsEffectiveConfigFallsBackOnDanglingBinding() {
        when(routeService.getById(1L)).thenReturn(Route.builder().id(1L).build());
        RoutePluginBinding b = RoutePluginBinding.builder().id(9L).routeId(1L).pluginId(99L).sortOrder(0)
                .bindingConfig("{\"x\":1}").build();
        when(bindingMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(b));
        when(pluginService.listByIds(any())).thenReturn(List.of());

        List<Map<String, Object>> result = bindingService.listBindings(1L);
        assertEquals("{\"x\":1}", result.get(0).get("effective_config"),
                "定义缺失时生效配置 = 位置覆盖配置");
    }

    /** bindPlugin 的 binding_config 必须是 JSON 对象：数组 → 10100，零写库。 */
    @Test
    void bindPluginRejectsNonObjectBindingConfig() {
        when(routeService.getById(1L)).thenReturn(Route.builder().id(1L).build());
        when(pluginService.getById(3L)).thenReturn(Plugin.builder().id(3L).build());
        ApiException ex = assertThrows(ApiException.class,
                () -> bindingService.bindPlugin(1L, 3L, "[1,2]"));
        assertEquals(10100, ex.getCode());
        assertTrue(ex.getMessage().contains("binding_config"), ex.getMessage());
        verify(bindingMapper, never()).insert(any(RoutePluginBinding.class));
    }

    /** bindPlugin 的 binding_config 非法 JSON 同样 → 10100。 */
    @Test
    void bindPluginRejectsIllegalJsonBindingConfig() {
        when(routeService.getById(1L)).thenReturn(Route.builder().id(1L).build());
        when(pluginService.getById(3L)).thenReturn(Plugin.builder().id(3L).build());
        ApiException ex = assertThrows(ApiException.class,
                () -> bindingService.bindPlugin(1L, 3L, "not-json"));
        assertEquals(10100, ex.getCode());
    }

    /** updateBinding 接 binding_config 时同样校验：非对象 → 10100，零写库。 */
    @Test
    void updateBindingRejectsNonObjectBindingConfig() {
        when(bindingMapper.selectById(9L)).thenReturn(
                RoutePluginBinding.builder().id(9L).routeId(1L).build());
        ApiException ex = assertThrows(ApiException.class,
                () -> bindingService.updateBinding(1L, 9L, "[1]", null));
        assertEquals(10100, ex.getCode());
        verify(bindingMapper, never()).updateById(any(RoutePluginBinding.class));
    }

    /** 共享段位置（route_id=null）打到路由段更新端点 → BINDING_NOT_FOUND(10614)，不再是 NPE。 */
    @Test
    void updateBindingOnSharedSegmentPositionIsNotFoundNotNpe() {
        RoutePluginBinding shared = RoutePluginBinding.builder().id(30L).routeId(null).pluginId(3L).build();
        when(bindingMapper.selectById(30L)).thenReturn(shared);
        BusinessException ex = assertThrows(BusinessException.class,
                () -> bindingService.updateBinding(1L, 30L, "{}", null));
        assertEquals(10614, ex.getCode(), "共享段位置不属于任何路由 → 10614（修复前 null.equals NPE）");
    }

    /** 共享段位置打到路由段解绑端点 → BINDING_NOT_FOUND(10614)，不再是 NPE。 */
    @Test
    void unbindPluginOnSharedSegmentPositionIsNotFoundNotNpe() {
        RoutePluginBinding shared = RoutePluginBinding.builder().id(30L).routeId(null).pluginId(3L).build();
        when(bindingMapper.selectById(30L)).thenReturn(shared);
        BusinessException ex = assertThrows(BusinessException.class,
                () -> bindingService.unbindPlugin(1L, 30L));
        assertEquals(10614, ex.getCode());
        verify(bindingMapper, never()).deleteById(30L);
    }

    /** sortBindings 收到共享段位置 id：跳过（不占序号、不写库），仍只发一条 ROUTE/UPDATE 事件。 */
    @Test
    void sortBindingsSkipsSharedSegmentPositions() {
        when(bindingMapper.selectById(30L)).thenReturn(
                RoutePluginBinding.builder().id(30L).routeId(null).build());

        bindingService.sortBindings(1L, List.of(30L));

        verify(bindingMapper, never()).updateById(any(RoutePluginBinding.class));
        List<ConfigChangeEvent> events = capturedEvents();
        assertEquals(1, events.size(), "排序（即便全被跳过）仍只发布一条事件");
        assertRouteEvent(events.get(0), 1L, "UPDATE");
    }
}
