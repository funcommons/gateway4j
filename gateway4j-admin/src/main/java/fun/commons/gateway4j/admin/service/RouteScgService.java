package fun.commons.gateway4j.admin.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import fun.commons.gateway4j.common.constant.ErrorCode;
import fun.commons.gateway4j.common.exception.BusinessException;
import fun.commons.gateway4j.common.mapper.RouteFilterMapper;
import fun.commons.gateway4j.common.mapper.RoutePredicateMapper;
import fun.commons.gateway4j.common.model.Route;
import fun.commons.gateway4j.common.model.RouteFilter;
import fun.commons.gateway4j.common.model.RoutePredicate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * S13-B1：管理面 SCG 谓词/过滤器<b>装载与改写服务</b>（读写模型）。
 *
 * <p>S12-1/7a 起 SCG 原生谓词与 filter 分别落 {@code gw_route_predicate} /
 * {@code gw_route_filter}（route_id + definition + sort_order），但管理面只有
 * batch 创建写这两张表——详情、列表、PATCH 均不可见。本服务补齐读模型：</p>
 * <ul>
 *   <li><b>批量装载</b>（{@link #loadDefinitionsByRoute}）：按一批 routeId
 *       <b>恰好两条 IN 查询</b>（谓词一条、过滤器一条），内存按 route_id 分组、
 *       组内 {@code sort_order → id} 排序（决定论 = SCG 数组声明顺序语义）；
 *       空入参安全（零查询）。<b>禁 N+1</b>——路由树页每节点一查必炸，
 *       RouteServiceTest 钉死「路由数 1→5，mapper 调用次数不变」。</li>
 *   <li><b>填充瞬态字段</b>（{@link #fillDefinitions}）：定义串写进
 *       {@code Route.predicates}/{@code Route.filters}（{@code @TableField(exist=false)}），
 *       供详情 GET /v1/routes/{id} 与 PATCH 响应消费。</li>
 *   <li><b>整体替换</b>（{@link #replacePredicates}/{@code #replaceFilters}）：
 *       删旧插新（PATCH 携带即替换、未携带不动），落库失败 10605 与 batch 同口径。</li>
 * </ul>
 *
 * <p>S13-B2 落地：复制连带（{@link #copyDefinitions}）与删除级联
 * （{@link #deleteDefinitions}）也收拢在本服务——以「路由 + SCG 定义串」为单元的
 * 管理面读写不散落各 Service 重复摸这两张表。</p>
 */
@Service
public class RouteScgService {

    private final RoutePredicateMapper predicateMapper;
    private final RouteFilterMapper filterMapper;

    /** S18-B5 dry-run 预览：谓词 + 过滤器两表当前行数合计（回滚将清空的 SCG 侧计数）。 */
    public long countDefinitions() {
        Long predicates = predicateMapper.selectCount(null);
        Long filters = filterMapper.selectCount(null);
        return (predicates == null ? 0L : predicates) + (filters == null ? 0L : filters);
    }

    public RouteScgService(RoutePredicateMapper predicateMapper, RouteFilterMapper filterMapper) {
        this.predicateMapper = predicateMapper;
        this.filterMapper = filterMapper;
    }

    /** 一条路由的 SCG 谓词与 filter 定义串（组内按 sort_order→id 有序；无行 = 空数组）。 */
    public record ScgDefinitions(List<String> predicates, List<String> filters) {
        public static final ScgDefinitions EMPTY = new ScgDefinitions(List.of(), List.of());
    }

    // ==================== 装载（读） ====================

    /**
     * 按一批 routeId 一次装载谓词与过滤器：<b>恰好两条 IN 查询</b>（谓词一条、
     * 过滤器一条），内存按 route_id 分组、组内 sort_order→id 排序。
     *
     * <p>返回 Map 对请求过的每个 routeId 都有键（无行 = {@link ScgDefinitions#EMPTY}），
     * 调用方免判空；空入参（null/空集）安全——零查询、返回空 Map。</p>
     */
    public Map<Long, ScgDefinitions> loadDefinitionsByRoute(Collection<Long> routeIds) {
        List<Long> ids = routeIds == null ? List.of()
                : routeIds.stream().filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) {
            return Map.of();
        }
        // 恰好两条 IN 查询（禁 N+1）：排序在内存做，SQL 只按 route_id 过滤
        List<RoutePredicate> predicates =
                predicateMapper.selectList(new LambdaQueryWrapper<RoutePredicate>()
                        .in(RoutePredicate::getRouteId, ids));
        List<RouteFilter> filters = filterMapper.selectList(new LambdaQueryWrapper<RouteFilter>()
                .in(RouteFilter::getRouteId, ids));

        Map<Long, List<RoutePredicate>> predicatesByRoute = new HashMap<>();
        for (RoutePredicate p : predicates) {
            predicatesByRoute.computeIfAbsent(p.getRouteId(), k -> new ArrayList<>()).add(p);
        }
        Map<Long, List<RouteFilter>> filtersByRoute = new HashMap<>();
        for (RouteFilter f : filters) {
            filtersByRoute.computeIfAbsent(f.getRouteId(), k -> new ArrayList<>()).add(f);
        }

        Map<Long, ScgDefinitions> result = new LinkedHashMap<>();
        for (Long id : ids) {
            result.put(id, new ScgDefinitions(
                    sortedDefinitions(predicatesByRoute.get(id),
                            p -> p.getDefinition(), p -> p.getSortOrder(), p -> p.getId()),
                    sortedDefinitions(filtersByRoute.get(id),
                            f -> f.getDefinition(), f -> f.getSortOrder(), f -> f.getId())));
        }
        return result;
    }

    /** 组内排序：sort_order 升序（null 视同 0）、同序按 id 升序（决定论）。 */
    private <T> List<String> sortedDefinitions(List<T> rows,
                                               java.util.function.Function<T, String> definition,
                                               java.util.function.Function<T, Integer> sortOrder,
                                               java.util.function.Function<T, Long> id) {
        if (rows == null) {
            return List.of();
        }
        return rows.stream()
                .sorted(Comparator
                        .comparing((T r) -> sortOrder.apply(r) != null ? sortOrder.apply(r) : 0)
                        .thenComparing(r -> id.apply(r) != null ? id.apply(r) : 0L))
                .map(definition)
                .toList();
    }

    /** 给单个 Route 实体填充 predicates/filters 瞬态字段（详情/PATCH 响应消费；null 安全）。 */
    public void fillDefinitions(Route route) {
        if (route == null || route.getId() == null) {
            return;
        }
        ScgDefinitions defs = loadDefinitionsByRoute(List.of(route.getId()))
                .getOrDefault(route.getId(), ScgDefinitions.EMPTY);
        route.setPredicates(defs.predicates());
        route.setFilters(defs.filters());
    }

    /** 整页路由一次批量装载后逐实体分发（两条 IN 查询，禁 N+1；null/空安全）。 */
    public void fillDefinitions(List<Route> routes) {
        if (routes == null || routes.isEmpty()) {
            return;
        }
        List<Long> ids = routes.stream().map(Route::getId).filter(Objects::nonNull).toList();
        Map<Long, ScgDefinitions> defsByRoute = loadDefinitionsByRoute(ids);
        for (Route route : routes) {
            if (route.getId() == null) {
                continue;
            }
            ScgDefinitions defs = defsByRoute.getOrDefault(route.getId(), ScgDefinitions.EMPTY);
            route.setPredicates(defs.predicates());
            route.setFilters(defs.filters());
        }
    }

    // ==================== 整体替换（写，删旧插新） ====================

    /**
     * 整体替换某路由的谓词定义串：先删该路由全部旧行（逻辑删，同 conditions/bindings
     * 先例），再按定义串声明顺序插新行（sort_order 从 0 递增）；空列表 = 清空。
     * 落库失败 → 10605 {@link ErrorCode#CONFIG_SYNC_FAILED}（与 batch 同口径）。
     * 调用方（RouteService.updateRouteWithBindings）已在事务内。
     */
    @Transactional
    public void replacePredicates(Long routeId, List<String> definitions) {
        predicateMapper.delete(new LambdaQueryWrapper<RoutePredicate>()
                .eq(RoutePredicate::getRouteId, routeId));
        insertPredicates(routeId, definitions);
    }

    /** 整体替换某路由的 filter 定义串（口径同 {@link #replacePredicates}，定义串原样落库）。 */
    @Transactional
    public void replaceFilters(Long routeId, List<String> definitions) {
        filterMapper.delete(new LambdaQueryWrapper<RouteFilter>()
                .eq(RouteFilter::getRouteId, routeId));
        insertFilters(routeId, definitions);
    }

    private void insertPredicates(Long routeId, List<String> definitions) {
        if (definitions == null) {
            return;
        }
        int order = 0;
        for (String definition : definitions) {
            RoutePredicate predicate = RoutePredicate.builder()
                    .routeId(routeId)
                    .definition(definition)
                    .sortOrder(order)
                    .build();
            order++;
            if (predicateMapper.insert(predicate) <= 0) {
                throw new BusinessException(ErrorCode.CONFIG_SYNC_FAILED, "谓词落库失败：" + definition);
            }
        }
    }

    private void insertFilters(Long routeId, List<String> definitions) {
        if (definitions == null) {
            return;
        }
        int order = 0;
        for (String definition : definitions) {
            RouteFilter filter = RouteFilter.builder()
                    .routeId(routeId)
                    .definition(definition)
                    .sortOrder(order)
                    .build();
            order++;
            if (filterMapper.insert(filter) <= 0) {
                throw new BusinessException(ErrorCode.CONFIG_SYNC_FAILED, "filter 落库失败：" + definition);
            }
        }
    }

    // ==================== S13-B2：复制连带 / 删除级联 ====================

    /**
     * S13-B2 复制连带：把源路由的谓词与 filter 定义串复制到目标路由上。
     *
     * <p>经 {@link #loadDefinitionsByRoute}（selectList，MyBatis-Plus @TableLogic 在
     * SQL 层自动剔除 is_deleted=1 的行 → <b>已逻辑删除的行不进副本</b>）按
     * sort_order→id 有序读出后插到目标路由，新行 sort_order 从 0 重建——
     * <b>相对顺序保持</b>（= SCG 数组声明顺序语义）。源路由无行 → 零插行。
     * 调用方（RouteService.duplicateRoute）已在事务内。</p>
     */
    @Transactional
    public void copyDefinitions(Long sourceRouteId, Long targetRouteId) {
        ScgDefinitions defs = loadDefinitionsByRoute(List.of(sourceRouteId))
                .getOrDefault(sourceRouteId, ScgDefinitions.EMPTY);
        insertPredicates(targetRouteId, defs.predicates());
        insertFilters(targetRouteId, defs.filters());
    }

    /**
     * S13-B2 删除级联：逻辑删除某路由的全部谓词行与 filter 行
     *（{@code delete} 走 @TableLogic → UPDATE is_deleted=1，与 conditions/bindings
     * 既有删除同口径）。画布行不归本服务（gw_route_canvas 由 RouteService 级联）。
     * 调用方（RouteService.deleteRoute）已在事务内。
     */
    public void deleteDefinitions(Long routeId) {
        predicateMapper.delete(new LambdaQueryWrapper<RoutePredicate>()
                .eq(RoutePredicate::getRouteId, routeId));
        filterMapper.delete(new LambdaQueryWrapper<RouteFilter>()
                .eq(RouteFilter::getRouteId, routeId));
    }

    /**
     * S13-B2：物理删除<b>全量</b>谓词行与 filter 行（两表各一条 {@code DELETE FROM}，
     * 走各自 mapper 的 {@code deleteAllHard()}）。仅导入回滚事务内使用——回滚把路由
     * 全量硬删后按快照重建为<b>新雪花 id</b>，旧 id 下的谓词/filter 行若只做逻辑删
     * 会以 {@code is_deleted=0} 的活行永久留库成孤儿（界面上看不见却一直占表），
     * 故与 conditions/bindings/canvas/route 四表一样全表硬删。
     * 调用方（ImportSnapshotService.rollback）已在事务内。
     */
    public void deleteAllHard() {
        predicateMapper.deleteAllHard();
        filterMapper.deleteAllHard();
    }
}
