package fun.commons.gateway4j.engine.config.cache;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import fun.commons.gateway4j.common.model.Route;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

public class RouteConfigCache {

    private final Cache<Long, Route> cache;
    private volatile Map<String, Route> pathIndex = Map.of();

    /**
     * S20-B5 / ADR-021：配置缓存无 TTL。本缓存是数据面路由/分发条件的只读事实源
     * 快照，刷新只由 {@code ConfigService.loadAllConfig → refreshAll} 显式驱动
     * （变更事件 + 60s 指纹轮询 + 一致性巡检）；此前 5 分钟 expireAfterWrite 会让
     * 空闲网关静默丢光路由（SCG 侧路由表还在转发，极隐蔽）。{@code maximumSize}
     * 仅作内存上限，非过期策略。
     */
    public RouteConfigCache() {
        this.cache = Caffeine.newBuilder()
                .maximumSize(10_000)
                .build();
    }

    /** 测试专用（S20-B5）：暴露内部 Caffeine 实例，供缓存策略断言（无 TTL 钉子，ADR-021）。 */
    Cache<Long, Route> caffeineCache() {
        return cache;
    }

    public Route getRoute(Long id) {
        return cache.getIfPresent(id);
    }

    public List<Route> getAllRoutes() {
        return cache.asMap().values().stream().toList();
    }

    public List<Route> getBackendRoutes() {
        return cache.asMap().values().stream()
                .filter(r -> "BACKEND".equals(r.getRouteType()))
                .toList();
    }

    public List<Route> getDispatchRoutes() {
        return cache.asMap().values().stream()
                .filter(r -> "DISPATCH".equals(r.getRouteType()))
                .toList();
    }

    public Route getByPath(String path) {
        return pathIndex.get(path);
    }

    public void putRoute(Route route) {
        cache.put(route.getId(), route);
        rebuildPathIndex();
    }

    public void invalidateRoute(Long id) {
        cache.invalidate(id);
        rebuildPathIndex();
    }

    public void refreshAll(List<Route> routes) {
        cache.invalidateAll();
        for (Route route : routes) {
            cache.put(route.getId(), route);
        }
        rebuildPathIndex();
    }

    private void rebuildPathIndex() {
        Map<String, Route> index = new ConcurrentHashMap<>();
        for (Route route : cache.asMap().values()) {
            if (route.getPath() != null) {
                index.put(route.getPath(), route);
            }
        }
        this.pathIndex = index;
    }
}
