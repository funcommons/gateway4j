package fun.commons.gateway4j.common.model;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PluginTest {

    @Test
    void defaultStatus() {
        Plugin plugin = Plugin.builder().build();
        assertEquals("DISABLED", plugin.getStatus());
    }

    @Test
    void defaultConfig() {
        Plugin plugin = Plugin.builder().build();
        assertEquals("{}", plugin.getConfig());
    }

    @Test
    void defaultConfigVersion() {
        Plugin plugin = Plugin.builder().build();
        assertEquals(0L, plugin.getConfigVersion());
    }

    /** S24-B2a：行 = 定义——scope / sort_order 字段已删（顺序只属于位置）。 */
    @Test
    void builderWithAllFields() {
        Plugin plugin = Plugin.builder()
                .id(100L)
                .pluginName("安全插件")
                .pluginId("security")
                .pluginType("BUILTIN")
                .status("ENABLED")
                .config("{\"ipWhitelist\":[\"10.0.0.0/8\"]}")
                .remark("IP白名单")
                .configVersion(3L)
                .build();

        assertEquals(100L, plugin.getId());
        assertEquals("security", plugin.getPluginId());
        assertEquals("BUILTIN", plugin.getPluginType());
        assertEquals("ENABLED", plugin.getStatus());
        assertEquals("{\"ipWhitelist\":[\"10.0.0.0/8\"]}", plugin.getConfig());
    }

    /**
     * S24-B2a：派生位置字段是非表字段（{@code @TableField(exist=false)}，admin 查询后
     * 填充）——builder 默认 null，引擎侧拿到 null 不影响任何逻辑。
     */
    @Test
    void derivedPlacementFieldsDefaultNull() {
        Plugin plugin = Plugin.builder().build();
        assertNull(plugin.getInSharedChain(), "inSharedChain 非表字段，默认 null");
        assertNull(plugin.getRouteCount(), "routeCount 非表字段，默认 null");
    }

    @Test
    void derivedPlacementFieldsSettable() {
        Plugin plugin = Plugin.builder().build();
        plugin.setInSharedChain(Boolean.TRUE);
        plugin.setRouteCount(2);
        assertEquals(Boolean.TRUE, plugin.getInSharedChain());
        assertEquals(Integer.valueOf(2), plugin.getRouteCount());
    }
}
