package fun.commons.gateway4j.engine.config.cache;

import fun.commons.gateway4j.common.model.RoutePredicate;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * S20-B3 覆盖率补齐：路由级谓词缓存（分组 / 排序 / 空值容错）。
 * 结构与 RouteFilterCacheTest 同口径（同一层缓存族）。
 */
class RoutePredicateCacheTest {

    private RoutePredicate row(Long id, Long routeId, String definition, Integer sortOrder) {
        RoutePredicate p = new RoutePredicate();
        p.setId(id);
        p.setRouteId(routeId);
        p.setDefinition(definition);
        p.setSortOrder(sortOrder);
        return p;
    }

    @Test
    void refreshAllGroupsByRouteIdAndSortsStable() {
        RoutePredicateCache cache = new RoutePredicateCache();
        cache.refreshAll(Arrays.asList(
                row(3L, 1L, "Path=/b", 2),
                row(1L, 1L, "Method=GET", 2),      // 同 sort_order → id 升序稳定排序
                row(2L, 1L, "Header=X-Role,admin", 0),
                row(null, 2L, "Path=/skip-null-route", 0),
                null,                               // null 行直接跳过
                row(9L, null, "Path=/skip-null-id", 0)));

        assertEquals(List.of("Header=X-Role,admin", "Method=GET", "Path=/b"),
                cache.getDefinitions(1L), "sort_order 升序 → id 升序稳定序");
        // route1 三行 + route2 一行（null id 的行只要 routeId 非空就入组）；null 行 / routeId null 行跳过
        assertEquals(4, cache.size());
        assertEquals(List.of("Path=/skip-null-route"), cache.getDefinitions(2L));
    }

    @Test
    void nullSortOrderFallsBackToZeroAndNullIdSortsFirst() {
        RoutePredicateCache cache = new RoutePredicateCache();
        cache.refreshAll(List.of(
                row(2L, 1L, "Path=/late", 5),
                row(null, 1L, "Method=POST", null),  // sortOrder null → 0，排最前
                row(1L, 1L, "Path=/mid", null)));    // sortOrder 相同 → id null 视 0 排前

        assertEquals(List.of("Method=POST", "Path=/mid", "Path=/late"), cache.getDefinitions(1L));
    }

    @Test
    void nullOrEmptyRefreshClearsCache() {
        RoutePredicateCache cache = new RoutePredicateCache();
        cache.refreshAll(List.of(row(1L, 1L, "Path=/a", 0)));
        assertEquals(1, cache.size());

        cache.refreshAll(null);
        assertEquals(0, cache.size());
        assertEquals(List.of(), cache.getByRouteId(1L));

        cache.refreshAll(List.of());
        assertEquals(0, cache.size());
    }

    @Test
    void getByRouteIdNullAndMissReturnEmpty() {
        RoutePredicateCache cache = new RoutePredicateCache();
        assertEquals(List.of(), cache.getByRouteId(null));
        assertEquals(List.of(), cache.getByRouteId(42L));
    }

    @Test
    void getDefinitionsSkipsBlankDefinitions() {
        RoutePredicateCache cache = new RoutePredicateCache();
        cache.refreshAll(Arrays.asList(
                row(1L, 1L, "Path=/a", 0),
                row(2L, 1L, "  ", 1),
                row(3L, 1L, null, 2)));

        assertEquals(List.of("Path=/a"), cache.getDefinitions(1L));
    }
}
