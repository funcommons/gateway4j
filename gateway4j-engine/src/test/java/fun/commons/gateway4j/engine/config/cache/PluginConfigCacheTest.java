package fun.commons.gateway4j.engine.config.cache;

import fun.commons.gateway4j.common.model.Plugin;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PluginConfigCacheTest {

    private PluginConfigCache cache;

    @BeforeEach
    void setUp() {
        cache = new PluginConfigCache();
    }

    @Test
    void putAndGet() {
        Plugin plugin = Plugin.builder().id(1L).pluginId("security").pluginType("BUILTIN")
                .scope("GLOBAL").status("ENABLED").sortOrder(1).build();
        cache.putPlugin(plugin);
        assertEquals(plugin, cache.getPlugin(1L));
    }

    @Test
    void getMissingReturnsNull() {
        assertNull(cache.getPlugin(999L));
    }

    /**
     * S24 位置模型：插件缓存退化为「定义行快照」——只管 put/get/invalidate/refreshAll，
     * 不再按 scope 出链（共享段 / 路由段索引在 {@code ConfigService} 装载期建，见
     * ConfigServiceTest 的 getSharedChain / getRouteChain / composeChain 用例）。
     */
    @Test
    void cacheKeepsAllDefinitionRowsRegardlessOfScope() {
        cache.refreshAll(List.of(
                Plugin.builder().id(22L).scope("GLOBAL").status("ENABLED").sortOrder(1).build(),
                Plugin.builder().id(31L).scope("ROUTE").status("ENABLED").sortOrder(0).build(),
                Plugin.builder().id(32L).scope("GLOBAL").status("DISABLED").sortOrder(0).build()
        ));
        assertEquals(3, cache.getAllPlugins().size(), "缓存保留全部定义行（scope 只是行数据，不再参与过滤）");
        assertEquals(22L, cache.getPlugin(22L).getId());
    }

    @Test
    void invalidate() {
        cache.putPlugin(Plugin.builder().id(1L).build());
        cache.invalidatePlugin(1L);
        assertNull(cache.getPlugin(1L));
    }

    @Test
    void refreshAll() {
        cache.refreshAll(List.of(
                Plugin.builder().id(1L).build(),
                Plugin.builder().id(2L).build()
        ));
        assertEquals(2, cache.getAllPlugins().size());
    }
}
