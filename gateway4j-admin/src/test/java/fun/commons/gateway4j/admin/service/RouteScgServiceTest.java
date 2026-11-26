package fun.commons.gateway4j.admin.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import fun.commons.gateway4j.common.constant.ErrorCode;
import fun.commons.gateway4j.common.exception.BusinessException;
import fun.commons.gateway4j.common.mapper.RouteFilterMapper;
import fun.commons.gateway4j.common.mapper.RoutePredicateMapper;
import fun.commons.gateway4j.common.model.Route;
import fun.commons.gateway4j.common.model.RouteFilter;
import fun.commons.gateway4j.common.model.RoutePredicate;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * S13-B1：管理面 SCG 谓词/过滤器读写模型——装载服务单测。
 *
 * <p>契约要点（由本文件断言倒逼实现）：</p>
 * <ul>
 *   <li><b>批量装载恰好两条 IN 查询</b>：谓词一条、过滤器一条（禁 N+1——每路由一查
 *       在路由树页必炸）；空入参安全：routeIds 为空 → 零查询、返回空 Map。</li>
 *   <li><b>内存分组 + 组内 sort_order→id 排序</b>：结果按 routeId 分组；同组内
 *       sort_order 升序、同序按 id 升序（决定论顺序，SCG 声明顺序语义）。</li>
 *   <li><b>无行路由返回空数组</b>（非 null），请求过的每个 routeId 在结果 Map 都有键。</li>
 *   <li><b>整体替换（删旧插新）</b>：replacePredicates/replaceFilters 先删该路由全部
 *       旧行再按定义串顺序插新行（sort_order 从 0 递增）；空列表 = 清空（删旧插零行）；
 *       落库失败 → 10605 CONFIG_SYNC_FAILED（与 batch 同口径）。</li>
 *   <li><b>填充瞬态字段</b>：fillDefinitions 把定义串写进 Route.predicates/filters
 *       （{@code @TableField(exist = false)}，详情/PATCH 响应消费；null 路由/无 id 安全）。</li>
 * </ul>
 *
 * <p>写法先例：RouteBatchServiceTest（TableInfoHelper 手动注册 + 纯 JUnit5+Mockito）。</p>
 */
class RouteScgServiceTest {

    @Mock private RoutePredicateMapper predicateMapper;
    @Mock private RouteFilterMapper filterMapper;

    private RouteScgService service;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        initTableInfo(RoutePredicate.class);
        initTableInfo(RouteFilter.class);
        service = new RouteScgService(predicateMapper, filterMapper);
        // 插行成功为缺省口径（落库失败用例再自行覆盖为 0）
        when(predicateMapper.insert(any(RoutePredicate.class))).thenReturn(1);
        when(filterMapper.insert(any(RouteFilter.class))).thenReturn(1);
    }

    private void initTableInfo(Class<?> entity) {
        if (TableInfoHelper.getTableInfo(entity) == null) {
            TableInfoHelper.initTableInfo(
                    new MapperBuilderAssistant(new MybatisConfiguration(), ""), entity);
        }
    }

    private RoutePredicate predicate(Long id, Long routeId, String definition, int sortOrder) {
        return RoutePredicate.builder().id(id).routeId(routeId).definition(definition)
                .sortOrder(sortOrder).build();
    }

    private RouteFilter filter(Long id, Long routeId, String definition, int sortOrder) {
        return RouteFilter.builder().id(id).routeId(routeId).definition(definition)
                .sortOrder(sortOrder).build();
    }

    // ==================== 1. 批量装载：恰好两条 IN 查询 ====================

    /** 一批 routeId 一次装载：谓词一条 IN 查询、过滤器一条 IN 查询，共两条。 */
    @Test
    void loadDefinitionsByRouteIssuesExactlyTwoInQueries() {
        when(predicateMapper.selectList(any())).thenReturn(List.of());
        when(filterMapper.selectList(any())).thenReturn(List.of());

        service.loadDefinitionsByRoute(List.of(1L, 2L, 3L));

        ArgumentCaptor<LambdaQueryWrapper<RoutePredicate>> predCap =
                ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(predicateMapper, times(1)).selectList(predCap.capture());
        assertTrue(predCap.getValue().getSqlSegment().contains("IN"),
                "谓词装载须为一条 IN 查询，实际: " + predCap.getValue().getSqlSegment());

        ArgumentCaptor<LambdaQueryWrapper<RouteFilter>> filterCap =
                ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(filterMapper, times(1)).selectList(filterCap.capture());
        assertTrue(filterCap.getValue().getSqlSegment().contains("IN"),
                "过滤器装载须为一条 IN 查询，实际: " + filterCap.getValue().getSqlSegment());
    }

    /** 空入参安全：routeIds 为空 → 零查询、返回空 Map。 */
    @Test
    void loadDefinitionsByRouteEmptyInputQueriesNothing() {
        Map<Long, RouteScgService.ScgDefinitions> result = service.loadDefinitionsByRoute(List.of());

        assertTrue(result.isEmpty());
        verify(predicateMapper, never()).selectList(any());
        verify(filterMapper, never()).selectList(any());

        assertTrue(service.loadDefinitionsByRoute(null).isEmpty(), "null 入参同样安全");
        verify(predicateMapper, never()).selectList(any());
        verify(filterMapper, never()).selectList(any());
    }

    // ==================== 2. 内存分组 + 组内 sort_order→id 排序 ====================

    /** 组内 sort_order 升序、同序按 id 升序（决定论 = SCG filters[] 声明顺序语义）。 */
    @Test
    void loadDefinitionsGroupsByRouteAndSortsSortOrderThenId() {
        when(predicateMapper.selectList(any())).thenReturn(List.of(
                predicate(30L, 1L, "Method=GET", 1),
                predicate(20L, 1L, "Host=api.example.com", 0),
                predicate(10L, 1L, "Cookie=session,^v1$", 0),
                predicate(40L, 2L, "RemoteAddr=10.0.0.0/8", 5)));
        when(filterMapper.selectList(any())).thenReturn(List.of(
                filter(50L, 2L, "StripPrefix=1", 0),
                filter(60L, 1L, "AddRequestHeader=X-Foo, bar", 2)));

        Map<Long, RouteScgService.ScgDefinitions> result =
                service.loadDefinitionsByRoute(List.of(1L, 2L, 3L));

        assertEquals(List.of("Cookie=session,^v1$", "Host=api.example.com", "Method=GET"),
                result.get(1L).predicates(), "组内按 sort_order→id 排序");
        assertEquals(List.of("AddRequestHeader=X-Foo, bar"), result.get(1L).filters());
        assertEquals(List.of("RemoteAddr=10.0.0.0/8"), result.get(2L).predicates());
        assertEquals(List.of("StripPrefix=1"), result.get(2L).filters());
    }

    /** 无行路由返回空数组（非 null）；请求过的每个 routeId 都有键。 */
    @Test
    void loadDefinitionsReturnsEmptyListsForRoutesWithoutRows() {
        when(predicateMapper.selectList(any())).thenReturn(List.of());
        when(filterMapper.selectList(any())).thenReturn(List.of());

        Map<Long, RouteScgService.ScgDefinitions> result =
                service.loadDefinitionsByRoute(List.of(7L, 8L));

        assertEquals(2, result.size());
        assertTrue(result.containsKey(7L));
        assertEquals(List.of(), result.get(7L).predicates());
        assertEquals(List.of(), result.get(7L).filters());
        assertEquals(List.of(), result.get(8L).predicates());
    }

    // ==================== 3. 瞬态字段填充 ====================

    /** fillDefinitions 把有序定义串写进 Route.predicates/filters 瞬态字段。 */
    @Test
    void fillDefinitionsFillsRouteTransientFields() {
        when(predicateMapper.selectList(any())).thenReturn(List.of(
                predicate(20L, 9L, "Method=POST", 1),
                predicate(10L, 9L, "Host=api.example.com", 0)));
        when(filterMapper.selectList(any())).thenReturn(List.of(
                filter(30L, 9L, "StripPrefix=1", 0)));

        Route route = Route.builder().id(9L).routeName("detail_demo").build();
        service.fillDefinitions(route);

        assertEquals(List.of("Host=api.example.com", "Method=POST"), route.getPredicates(),
                "详情带出的谓词须有序");
        assertEquals(List.of("StripPrefix=1"), route.getFilters());
    }

    /** null 路由 / 无 id 路由安全：不查库、不抛。 */
    @Test
    void fillDefinitionsNullSafe() {
        assertDoesNotThrow(() -> service.fillDefinitions((Route) null));
        assertDoesNotThrow(() -> service.fillDefinitions(Route.builder().build()));
        assertDoesNotThrow(() -> service.fillDefinitions((List<Route>) null));
        verify(predicateMapper, never()).selectList(any());
        verify(filterMapper, never()).selectList(any());
    }

    /** 整页路由填充 = 一次批量装载（两条查询），逐路由分发。 */
    @Test
    void fillDefinitionsForListLoadsWholePageOnce() {
        when(predicateMapper.selectList(any())).thenReturn(List.of(
                predicate(10L, 1L, "Host=a", 0)));
        when(filterMapper.selectList(any())).thenReturn(List.of());

        Route r1 = Route.builder().id(1L).build();
        Route r2 = Route.builder().id(2L).build();
        service.fillDefinitions(List.of(r1, r2));

        verify(predicateMapper, times(1)).selectList(any());
        verify(filterMapper, times(1)).selectList(any());
        assertEquals(List.of("Host=a"), r1.getPredicates());
        assertEquals(List.of(), r2.getPredicates(), "无行路由填充空数组");
    }

    // ==================== 4. 整体替换（删旧插新） ====================

    /** replacePredicates：先删该路由旧行，再按定义串顺序插新行（sort_order 从 0 递增）。 */
    @Test
    void replacePredicatesDeletesOldThenInsertsWithSortOrderFromZero() {
        service.replacePredicates(5L, List.of("Host=api.example.com", "Method=GET,POST"));

        verify(predicateMapper, times(1)).delete(any(LambdaQueryWrapper.class));
        ArgumentCaptor<RoutePredicate> cap = ArgumentCaptor.forClass(RoutePredicate.class);
        verify(predicateMapper, times(2)).insert(cap.capture());
        List<RoutePredicate> inserted = cap.getAllValues();
        assertEquals(5L, inserted.get(0).getRouteId());
        assertEquals("Host=api.example.com", inserted.get(0).getDefinition());
        assertEquals(0, inserted.get(0).getSortOrder());
        assertEquals("Method=GET,POST", inserted.get(1).getDefinition());
        assertEquals(1, inserted.get(1).getSortOrder());
    }

    /** replaceFilters：同删旧插新口径，定义串原样落库（写入侧不做语义校验）。 */
    @Test
    void replaceFiltersDeletesOldThenInserts() {
        service.replaceFilters(5L, List.of("AddRequestHeader=X-Foo, bar", "StripPrefix=1"));

        verify(filterMapper, times(1)).delete(any(LambdaQueryWrapper.class));
        ArgumentCaptor<RouteFilter> cap = ArgumentCaptor.forClass(RouteFilter.class);
        verify(filterMapper, times(2)).insert(cap.capture());
        assertEquals("AddRequestHeader=X-Foo, bar", cap.getAllValues().get(0).getDefinition());
        assertEquals(0, cap.getAllValues().get(0).getSortOrder());
        assertEquals("StripPrefix=1", cap.getAllValues().get(1).getDefinition());
        assertEquals(1, cap.getAllValues().get(1).getSortOrder());
    }

    /** 空列表 = 清空：删旧、插零行。 */
    @Test
    void replacePredicatesEmptyListClearsAllRows() {
        service.replacePredicates(5L, List.of());

        verify(predicateMapper, times(1)).delete(any(LambdaQueryWrapper.class));
        verify(predicateMapper, never()).insert(any(RoutePredicate.class));
    }

    /** 落库失败 → 10605 CONFIG_SYNC_FAILED（与 batch 插行失败同口径）。 */
    @Test
    void replacePredicatesInsertFailureThrowsConfigSyncFailed() {
        when(predicateMapper.insert(any(RoutePredicate.class))).thenReturn(0);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.replacePredicates(5L, List.of("Host=a")));
        assertEquals(ErrorCode.CONFIG_SYNC_FAILED.code(), ex.getCode());
    }

    // ==================== S13-B2：复制连带（读旧路由 → 插新路由，保持顺序） ====================

    /**
     * copyDefinitions：按 sort_order→id 有序读源路由行，插到目标路由上且 sort_order
     * 从 0 重建（相对顺序保持 = SCG 数组声明顺序语义）。
     */
    @Test
    void copyDefinitionsCopiesRowsInOrderToTargetRoute() {
        when(predicateMapper.selectList(any())).thenReturn(List.of(
                predicate(30L, 1L, "Method=GET,POST", 1),
                predicate(20L, 1L, "Host=api.example.com", 0)));
        when(filterMapper.selectList(any())).thenReturn(List.of(
                filter(40L, 1L, "StripPrefix=1", 0)));

        service.copyDefinitions(1L, 2L);

        ArgumentCaptor<RoutePredicate> predCap = ArgumentCaptor.forClass(RoutePredicate.class);
        verify(predicateMapper, times(2)).insert(predCap.capture());
        assertEquals(2L, predCap.getAllValues().get(0).getRouteId(), "复制目标 = 新路由");
        assertEquals("Host=api.example.com", predCap.getAllValues().get(0).getDefinition());
        assertEquals(0, predCap.getAllValues().get(0).getSortOrder(), "sort_order 从 0 重建");
        assertEquals("Method=GET,POST", predCap.getAllValues().get(1).getDefinition());
        assertEquals(1, predCap.getAllValues().get(1).getSortOrder(), "相对顺序保持");

        ArgumentCaptor<RouteFilter> filterCap = ArgumentCaptor.forClass(RouteFilter.class);
        verify(filterMapper, times(1)).insert(filterCap.capture());
        assertEquals(2L, filterCap.getAllValues().get(0).getRouteId());
        assertEquals("StripPrefix=1", filterCap.getAllValues().get(0).getDefinition());
        assertEquals(0, filterCap.getAllValues().get(0).getSortOrder());
    }

    /**
     * 复制只带「活行」：行只经 selectList 读出（生产环境 MyBatis-Plus @TableLogic 在
     * SQL 层自动过滤 is_deleted=1 的行，mock 层以「只返回活行」模拟同一口径），
     * 已逻辑删除的行不进副本。
     */
    @Test
    void copyDefinitionsOnlyCarriesLiveRowsViaSelectList() {
        // 逻辑删除行（is_deleted=1）在真库不会出现在 selectList 结果里——mock 只给活行
        when(predicateMapper.selectList(any())).thenReturn(List.of(
                predicate(20L, 1L, "Host=api.example.com", 0)));
        when(filterMapper.selectList(any())).thenReturn(List.of());

        service.copyDefinitions(1L, 2L);

        verify(predicateMapper, times(1)).selectList(any());
        verify(predicateMapper, times(1)).insert(any(RoutePredicate.class));
        verify(filterMapper, times(1)).selectList(any());
        verify(filterMapper, never()).insert(any(RouteFilter.class));
    }

    /** 源路由无 SCG 行 → 复制零插行（不炸、不插空行）。 */
    @Test
    void copyDefinitionsWithoutSourceRowsInsertsNothing() {
        when(predicateMapper.selectList(any())).thenReturn(List.of());
        when(filterMapper.selectList(any())).thenReturn(List.of());

        assertDoesNotThrow(() -> service.copyDefinitions(1L, 2L));

        verify(predicateMapper, never()).insert(any(RoutePredicate.class));
        verify(filterMapper, never()).insert(any(RouteFilter.class));
    }

    // ==================== S13-B2：删除级联（逻辑删该路由的谓词/过滤器行） ====================

    /** deleteDefinitions：谓词与过滤器两表各一次按 route_id 删除（@TableLogic → 逻辑删）。 */
    @Test
    void deleteDefinitionsDeletesPredicateAndFilterRowsByRouteId() {
        service.deleteDefinitions(7L);

        ArgumentCaptor<LambdaQueryWrapper<RoutePredicate>> predCap =
                ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(predicateMapper, times(1)).delete(predCap.capture());
        assertTrue(predCap.getValue().getSqlSegment().contains("route_id"),
                "谓词删除须钉在 route_id 上，实际: " + predCap.getValue().getSqlSegment());

        ArgumentCaptor<LambdaQueryWrapper<RouteFilter>> filterCap =
                ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(filterMapper, times(1)).delete(filterCap.capture());
        assertTrue(filterCap.getValue().getSqlSegment().contains("route_id"),
                "过滤器删除须钉在 route_id 上，实际: " + filterCap.getValue().getSqlSegment());
    }
}
