package fun.commons.gateway4j.admin.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import fun.commons.gateway4j.common.mapper.PluginMapper;
import fun.commons.gateway4j.common.mapper.RoutePluginBindingMapper;
import fun.commons.gateway4j.common.model.Plugin;
import fun.commons.gateway4j.common.model.RoutePluginBinding;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 拓扑接口的插件链单链数据（S23-B4a 单链化，docs/ui-v2/实施契约.md §16.6）：
 * 顶层 {@code global_chain} = 名字列表（gw_plugin 中 scope=GLOBAL ∧ status=ENABLED
 * ∧ 未逻辑删除，执行的外→内序 = sort_order 升序再 id 升序）+ 每路由
 * {@code route_plugins} = 名字列表（gw_route_plugin_binding 绑定 ∧ 底层插件 ENABLED，
 * 绑定 sort_order 升序再 binding id 升序；键恒在、无则空数组）。
 *
 * <p><b>查询纪律</b>：插件与绑定各<b>一次</b>查询（禁 N+1）——插件一次取全部
 * ENABLED（全局链在内存再按 scope=GLOBAL 过滤，路由绑定按 plugin_id join 内存
 * Map）；逻辑删除口径由实体 {@code @TableLogic} 自动追加 {@code is_deleted=0}，
 * 不自拼条件绕过。读取抛任何异常 → {@link ChainData#degraded()}=true +
 * {@code global_chain=null} + 各路由空链，<b>不拖垮拓扑</b>；注意该降级标记是
 * {@code plugins_degraded}，与既有 {@code degraded}（指标快照语义）互不相干。</p>
 */
@Service
public class TopologyChainService {

    private static final Logger log = LoggerFactory.getLogger(TopologyChainService.class);

    private final PluginMapper pluginMapper;
    private final RoutePluginBindingMapper bindingMapper;

    public TopologyChainService(PluginMapper pluginMapper, RoutePluginBindingMapper bindingMapper) {
        this.pluginMapper = pluginMapper;
        this.bindingMapper = bindingMapper;
    }

    /**
     * @param routeIds 拓扑里的全部路由 id（保证返回的 routeChains 对每个 id 都有键）
     * @return 全局链 + 逐路由链 + 降级标记；失败时 globalChain 为 null、各路由为空链、degraded=true
     */
    public ChainData load(Collection<Long> routeIds) {
        try {
            // ① 插件一次查询：全部 ENABLED（is_deleted=0 由 @TableLogic 追加）。
            // SQL wrapper 已按 status=ENABLED 过滤；内存再滤一道是双保险——mapper 桩/脏行
            // 不走 SQL 条件，口径必须在本类内自洽（单测即钉这条）。
            List<Plugin> enabledPlugins = new ArrayList<>();
            for (Plugin p : pluginMapper.selectList(new LambdaQueryWrapper<Plugin>()
                    .eq(Plugin::getStatus, "ENABLED"))) {
                if ("ENABLED".equals(p.getStatus())) {
                    enabledPlugins.add(p);
                }
            }
            Map<Long, Plugin> enabledById = new HashMap<>();
            for (Plugin p : enabledPlugins) {
                enabledById.put(p.getId(), p);
            }

            // ② 全局链：scope=GLOBAL，执行的外→内序 = sort_order 升序再 id 升序
            List<Plugin> globalEnabled = new ArrayList<>();
            for (Plugin p : enabledPlugins) {
                if ("GLOBAL".equals(p.getScope())) {
                    globalEnabled.add(p);
                }
            }
            globalEnabled.sort(Comparator.comparing(Plugin::getSortOrder,
                            Comparator.nullsLast(Comparator.naturalOrder()))
                    .thenComparing(Plugin::getId, Comparator.nullsLast(Comparator.naturalOrder())));
            List<String> globalChain = new ArrayList<>();
            for (Plugin p : globalEnabled) {
                globalChain.add(p.getPluginName());
            }

            // ③ 绑定一次查询（全量），内存按 route 分组；按 binding sort_order 升序（再 id 兜底）
            // 注意：拷贝后再排序（mapper 返回值不保证可变，List.of 桩/不可变实现都会 UOE）
            List<RoutePluginBinding> bindings = new ArrayList<>(
                    bindingMapper.selectList(null));
            bindings.sort(Comparator.comparing(RoutePluginBinding::getSortOrder,
                            Comparator.nullsLast(Comparator.naturalOrder()))
                    .thenComparing(RoutePluginBinding::getId, Comparator.nullsLast(Comparator.naturalOrder())));
            Map<Long, List<String>> routeChains = new HashMap<>();
            for (Long id : routeIds) {
                routeChains.put(id, emptyChain());
            }
            for (RoutePluginBinding b : bindings) {
                List<String> chain = routeChains.get(b.getRouteId());
                if (chain == null) {
                    continue; // 绑定指向拓扑外路由（不在本次 routeIds 内）
                }
                Plugin plugin = enabledById.get(b.getPluginId());
                if (plugin == null) {
                    continue; // 底层插件不存在或非 ENABLED
                }
                chain.add(plugin.getPluginName());
            }
            return new ChainData(globalChain, routeChains, false);
        } catch (Exception e) {
            // 降级：插件链整体不可信 → global_chain=null + 各路由空链，拓扑其余部分照常
            log.warn("topology plugin-chain read degraded: {}", e.getMessage(), e);
            Map<Long, List<String>> empty = new HashMap<>();
            for (Long id : routeIds) {
                empty.put(id, emptyChain());
            }
            return new ChainData(null, empty, true);
        }
    }

    /** 空链（单链列表，键恒在、无成员时为空数组）。 */
    public static List<String> emptyChain() {
        return new ArrayList<>();
    }

    /**
     * @param globalChain 全局链名字列表（外→内）；降级时 null
     * @param routeChains 路由 id → 名字列表（绑定序；键恒在）
     * @param degraded    插件链读取是否降级（plugins_degraded，≠ 既有指标 degraded）
     */
    public record ChainData(List<String> globalChain,
                            Map<Long, List<String>> routeChains,
                            boolean degraded) {}
}
