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
        when(pluginService.getById(3L)).thenReturn(Plugin.builder().id(3L).scope("ROUTE").build());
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

        bindingService.sortBindings(1L, "PRE", List.of(9L, 10L));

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
        when(pluginService.listGlobalPlugins("PRE")).thenReturn(List.of());
        when(pluginService.listGlobalPlugins("POST")).thenReturn(List.of());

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
