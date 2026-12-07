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
                .pluginPhase("PRE").scope("GLOBAL").status("ENABLED").sortOrder(1).build();
        cache.putPlugin(plugin);
        assertEquals(plugin, cache.getPlugin(1L));
    }

    @Test
    void getMissingReturnsNull() {
        assertNull(cache.getPlugin(999L));
    }

    /**
     * S23-B2 去相位：{@code getGlobalPlugins()} 无参——GLOBAL + ENABLED 全量、
     * sort_order 升序、同序按行 id 升序兜底；plugin_phase 不再参与过滤/排序。
     */
    @Test
    void getGlobalPluginsReturnsEnabledGlobalRowsSortedWithIdTieBreak() {
        cache.refreshAll(List.of(
                Plugin.builder().id(22L).pluginPhase("POST").scope("GLOBAL").status("ENABLED").sortOrder(1).build(),
                Plugin.builder().id(21L).pluginPhase("PRE").scope("GLOBAL").status("ENABLED").sortOrder(1).build(),
                Plugin.builder().id(30L).pluginPhase("AROUND").scope("GLOBAL").status("ENABLED").sortOrder(0).build(),
                Plugin.builder().id(31L).pluginPhase("PRE").scope("ROUTE").status("ENABLED").sortOrder(0).build(),
                Plugin.builder().id(32L).pluginPhase("PRE").scope("GLOBAL").status("DISABLED").sortOrder(0).build()
        ));
        assertEquals(List.of(30L, 21L, 22L),
                cache.getGlobalPlugins().stream().map(Plugin::getId).toList(),
                "GLOBAL+ENABLED 全量（不分相位）、sort 升序、同 sort 按 id 升序");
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
