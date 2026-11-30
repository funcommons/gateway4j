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
 * 拓扑接口的插件链两段数据（S14-B2，docs/ui-v2/实施契约.md §12）：
 * 顶层 {@code global_chain}（gw_plugin 中 scope=GLOBAL ∧ status=ENABLED ∧ 未逻辑删除，
 * 按 plugin_phase 分桶、桶内 sort_order 升序再 id 升序）+ 每路由
 * {@code route_plugins}（gw_route_plugin_binding 绑定 ∧ 底层插件 ENABLED，按 binding
 * sort_order 升序，phase 取插件行；键恒在、无则空数组）。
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

            // ② 全局链：scope=GLOBAL，按 phase 分桶（PRE→pre、POST→post）
            List<Plugin> globalEnabled = new ArrayList<>();
            for (Plugin p : enabledPlugins) {
                if ("GLOBAL".equals(p.getScope())) {
                    globalEnabled.add(p);
                }
            }
            globalEnabled.sort(Comparator.comparing(Plugin::getSortOrder,
                            Comparator.nullsLast(Comparator.naturalOrder()))
                    .thenComparing(Plugin::getId, Comparator.nullsLast(Comparator.naturalOrder())));
            Map<String, Object> globalChain = new LinkedHashMap<>();
            globalChain.put("pre", bucketNames(globalEnabled, "PRE"));
            globalChain.put("post", bucketNames(globalEnabled, "POST"));

            // ③ 绑定一次查询（全量），内存按 route 分组；全局按 binding sort_order 升序（再 id 兜底）
            // 注意：拷贝后再排序（mapper 返回值不保证可变，List.of 桩/不可变实现都会 UOE）
            List<RoutePluginBinding> bindings = new ArrayList<>(
                    bindingMapper.selectList(null));
            bindings.sort(Comparator.comparing(RoutePluginBinding::getSortOrder,
                            Comparator.nullsLast(Comparator.naturalOrder()))
                    .thenComparing(RoutePluginBinding::getId, Comparator.nullsLast(Comparator.naturalOrder())));
            Map<Long, Map<String, List<String>>> routeChains = new HashMap<>();
            for (Long id : routeIds) {
                routeChains.put(id, emptyChain());
            }
            for (RoutePluginBinding b : bindings) {
                Map<String, List<String>> chain = routeChains.get(b.getRouteId());
                if (chain == null) {
                    continue; // 绑定指向拓扑外路由（不在本次 routeIds 内）
                }
                Plugin plugin = enabledById.get(b.getPluginId());
                if (plugin == null) {
                    continue; // 底层插件不存在或非 ENABLED
                }
                bucket(chain, plugin.getPluginPhase()).add(plugin.getPluginName());
            }
            return new ChainData(globalChain, routeChains, false);
        } catch (Exception e) {
            // 降级：插件链整体不可信 → global_chain=null + 各路由空链，拓扑其余部分照常
            log.warn("topology plugin-chain read degraded: {}", e.getMessage(), e);
            Map<Long, Map<String, List<String>>> empty = new HashMap<>();
            for (Long id : routeIds) {
                empty.put(id, emptyChain());
            }
            return new ChainData(null, empty, true);
        }
    }

    /** 空链（pre/post 键恒在）。 */
    public static Map<String, List<String>> emptyChain() {
        Map<String, List<String>> chain = new LinkedHashMap<>();
        chain.put("pre", new ArrayList<>());
        chain.put("post", new ArrayList<>());
        return chain;
    }

    /** 桶内取名字列表（已按 sort_order,id 排好序的入参直接顺序收集）。 */
    private static List<String> bucketNames(List<Plugin> sorted, String phase) {
        List<String> names = new ArrayList<>();
        for (Plugin p : sorted) {
            if (phase.equals(p.getPluginPhase())) {
                names.add(p.getPluginName());
            }
        }
        return names;
    }

    /** phase 归桶：POST→post，其余（含 PRE 与未知值）→pre，保证不丢条目。 */
    private static List<String> bucket(Map<String, List<String>> chain, String phase) {
        return "POST".equals(phase) ? chain.get("post") : chain.get("pre");
    }

    /**
     * @param globalChain 全局链 {pre:[名字...], post:[名字...]}；降级时 null
     * @param routeChains 路由 id → {pre:[...], post:[...]}（键恒在）
     * @param degraded    插件链读取是否降级（plugins_degraded，≠ 既有指标 degraded）
     */
    public record ChainData(Map<String, Object> globalChain,
                            Map<Long, Map<String, List<String>>> routeChains,
                            boolean degraded) {}
}
