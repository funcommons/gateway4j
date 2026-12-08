package fun.commons.gateway4j.admin.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import fun.commons.gateway4j.common.mapper.PluginMapper;
import fun.commons.gateway4j.common.mapper.RoutePluginBindingMapper;
import fun.commons.gateway4j.common.model.Plugin;
import fun.commons.gateway4j.common.model.RoutePluginBinding;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * S24-B3 拓扑插件链服务级钉（契约 §16.7「GET /v1/monitor/topology」行：global_chain
 * 改取共享段位置、形状不变；控制器级的形状 / 降级钉在 MonitorControllerTest）：
 * {@code global_chain} = 共享段位置（route_id IS NULL 绑定）的 ENABLED 定义名，位置
 * sort_order 升序、绑定 id 升序；节点 {@code route_plugins} 不变（仍按路由段绑定）。
 */
class TopologyChainServiceTest {

    @Mock private PluginMapper pluginMapper;
    @Mock private RoutePluginBindingMapper bindingMapper;

    private TopologyChainService service;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        service = new TopologyChainService(pluginMapper, bindingMapper);
        // 纯单测无 MyBatis-Plus 启动流程：手动注册 TableInfo（MonitorControllerTest 同坑同解）
        initTableInfo(Plugin.class);
        initTableInfo(RoutePluginBinding.class);
    }

    private static void initTableInfo(Class<?> entity) {
        if (TableInfoHelper.getTableInfo(entity) == null) {
            TableInfoHelper.initTableInfo(
                    new MapperBuilderAssistant(new MybatisConfiguration(), ""), entity);
        }
    }

    private static Plugin plugin(long id, String name, String status) {
        return Plugin.builder().id(id).pluginName(name).status(status).build();
    }

    private static RoutePluginBinding binding(long id, Long routeId, long pluginId, int sortOrder) {
        return RoutePluginBinding.builder().id(id).routeId(routeId).pluginId(pluginId)
                .sortOrder(sortOrder).build();
    }

    /** global_chain 只来自共享段位置（route_id IS NULL）的 ENABLED 定义，位置序；路由段位置不进。 */
    @Test
    void globalChainComesFromSharedPositionsOnly() {
        when(pluginMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(
                plugin(11L, "pre-a", "ENABLED"),
                plugin(12L, "pre-b", "ENABLED"),
                plugin(13L, "pre-disabled", "DISABLED"),
                plugin(14L, "route-only", "ENABLED"),
                plugin(15L, "dangling", "ENABLED")));
        // mapper 桩按 DB 返回序给数：服务内按 sort_order 升序、binding id 兜底重排
        when(bindingMapper.selectList(any())).thenReturn(List.of(
                binding(2L, null, 12L, 0),
                binding(1L, null, 11L, 1),
                binding(3L, null, 13L, 2),   // DISABLED 定义 → 不进 global_chain
                binding(4L, 1L, 14L, 0),     // 路由段位置 → 不进 global_chain
                binding(5L, null, 15L, 3)));

        TopologyChainService.ChainData data = service.load(List.of(1L));

        assertFalse(data.degraded());
        assertEquals(List.of("pre-b", "pre-a", "dangling"), data.globalChain(),
                "global_chain = 共享段位置序（12→11 按 sort_order；13 禁用剔；14 是路由段位置不进）");
        assertEquals(List.of("route-only"), data.routeChains().get(1L),
                "route_plugins 不变（仍按路由段绑定）");
    }

    /** 位置 sort_order 相同时按 binding id 升序兜底（稳定外→内序）。 */
    @Test
    void globalChainTieBreaksByBindingId() {
        when(pluginMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(
                plugin(20L, "first", "ENABLED"), plugin(21L, "second", "ENABLED")));
        when(bindingMapper.selectList(any())).thenReturn(List.of(
                binding(21L, null, 21L, 1),
                binding(20L, null, 20L, 1)));

        TopologyChainService.ChainData data = service.load(List.of());

        assertEquals(List.of("first", "second"), data.globalChain(),
                "同 sort_order 按 binding id 升序兜底");
    }

    /** 悬空共享段位置（定义行读不到）不进 global_chain；降级口径保持。 */
    @Test
    void danglingSharedPositionsAreSkippedAndDegradationPreserved() {
        when(pluginMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(
                plugin(30L, "alive", "ENABLED")));
        when(bindingMapper.selectList(any())).thenReturn(List.of(
                binding(30L, null, 30L, 0),
                binding(31L, null, 99L, 1)));  // 定义行已删 → 悬空跳过

        TopologyChainService.ChainData ok = service.load(List.of());
        assertEquals(List.of("alive"), ok.globalChain(), "悬空位置不进 global_chain");

        when(pluginMapper.selectList(any(LambdaQueryWrapper.class)))
                .thenThrow(new IllegalStateException("db hiccup"));
        TopologyChainService.ChainData degraded = service.load(List.of(7L));
        assertNull(degraded.globalChain(), "读取失败 → global_chain=null");
        assertTrue(degraded.degraded(), "降级标记 plugins_degraded");
        Map<Long, List<String>> chains = degraded.routeChains();
        assertEquals(List.of(), chains.get(7L), "降级时各路由空链、键恒在");
    }
}
