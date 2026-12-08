package fun.commons.gateway4j.engine.config.cache;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import fun.commons.gateway4j.common.model.Plugin;

import java.util.List;

public class PluginConfigCache {

    private final Cache<Long, Plugin> cache;

    /**
     * S20-B5 / ADR-021：配置缓存无 TTL。本缓存是数据面插件链（全局 + 路由级）的
     * 只读事实源快照，刷新只由 {@code ConfigService.loadAllConfig → refreshAll}
     * 显式驱动；此前 5 分钟 expireAfterWrite 会让空闲网关静默丢光全局插件链
     * （实播：空闲 6m21s 后 LoggingPlugin 零日志而请求仍被转发）。{@code maximumSize}
     * 仅作内存上限，非过期策略。
     */
    public PluginConfigCache() {
        this.cache = Caffeine.newBuilder()
                .maximumSize(10_000)
                .build();
    }

    /** 测试专用（S20-B5）：暴露内部 Caffeine 实例，供缓存策略断言（无 TTL 钉子，ADR-021）。 */
    Cache<Long, Plugin> caffeineCache() {
        return cache;
    }

    public Plugin getPlugin(Long id) {
        return cache.getIfPresent(id);
    }

    // S24 位置模型（ADR-023）：本缓存退化为「定义行快照」——scope 不再参与任何过滤，
    // 共享段 / 路由段链索引由 ConfigService.loadAllConfig 装载期建（见 ChainEntry）。

    public List<Plugin> getAllPlugins() {
        return cache.asMap().values().stream().toList();
    }

    public void putPlugin(Plugin plugin) {
        cache.put(plugin.getId(), plugin);
    }

    public void invalidatePlugin(Long id) {
        cache.invalidate(id);
    }

    public void refreshAll(List<Plugin> plugins) {
        cache.invalidateAll();
        for (Plugin plugin : plugins) {
            cache.put(plugin.getId(), plugin);
        }
    }
}
