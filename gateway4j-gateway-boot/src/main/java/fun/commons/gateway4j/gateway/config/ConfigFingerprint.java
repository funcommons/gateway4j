package fun.commons.gateway4j.gateway.config;

import fun.commons.gateway4j.common.model.Plugin;
import fun.commons.gateway4j.common.model.Route;
import fun.commons.gateway4j.common.model.RouteCondition;
import fun.commons.gateway4j.common.model.RouteFilter;
import fun.commons.gateway4j.common.model.RoutePluginBinding;
import fun.commons.gateway4j.common.model.RoutePredicate;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.function.ToLongFunction;

/**
 * 引擎装载配置集合的内容指纹（S23-B1，纯函数、不依赖 Spring，可单测）。
 *
 * <p>覆盖引擎 {@code ConfigService#loadAllConfig()} 装载的全部六类表：
 * gw_route / gw_route_condition / gw_plugin / gw_route_plugin_binding /
 * gw_route_predicate / gw_route_filter。此前只折叠 gw_route / gw_plugin 两张表，
 * 绑定、分发条件、SCG 谓词 / filter 行变更不改指纹——推送到达网关后被
 * {@code ConfigPushHandler#checkVersion()} 以「指纹未变」丢弃，单独一次绑定 /
 * 解绑 / 拖拽排序在网关侧从不生效（缺陷 F1）。</p>
 *
 * <p>合并规则：<b>行哈希先经 fmix64 非线性扩散、再对行求和</b>（求和可交换），
 * 最后并入总哈希——两层各有各的理由：</p>
 * <ol>
 *   <li><b>行间用求和（可交换）</b>：{@code selectList(null)} 无 ORDER BY，UPDATE
 *       会改变物理行序，顺序敏感的 {@code hash = 31*hash + x} 折叠在行序变化时
 *       产生假「指纹变化」（每 60s 假 reload）；求和与行序无关。表与表之间的合并
 *       顺序由本类固定，且各表带不同 31^k 权重，跨表换位本就可检出。</li>
 *   <li><b>行哈希并入求和前必须扩散（fmix64）</b>：线性折叠（{@code *31 + field}
 *       连乘）得到的行哈希是字段的<b>线性</b>函数，线性函数对可交换求和封闭——
 *       「两行互换某个字段值」总和不变：{@code (A+s1)+(B+s2) == (A+s2)+(B+s1)}。
 *       实播 P1：两条绑定拖拽互换 sort_order，指纹纹丝不动，推送被
 *       {@code ConfigPushHandler#checkVersion} 以「指纹未变」丢弃，网关一次都不
 *       reload（bind/unbind/update 之所以正常，是因为行数或行内容单侧变化不构成
 *       换位）。fmix64（MurmurHash3 终混）给行哈希加雪崩扩散，使其成为字段值的
 *       高次非线性函数，任何换位都同时改变两行哈希 → 和改变。</li>
 * </ol>
 *
 * <p>各行折叠字段（内容即口径，updated_at 触发器只作兜底）：</p>
 * <ul>
 *   <li>route / plugin：维持旧口径 (id, config_version, updated_at, status)；</li>
 *   <li>binding：(id, route_id, plugin_id, sort_order, binding_config)——binding_config
 *       为 jsonb 规范化文本（同键序），直接 {@code hashCode()}；</li>
 *   <li>condition：(id, route_id, target_route_id, condition_type, operator,
 *       condition_key, condition_value, priority)——该表无 config_version /
 *       updated_at，内容字段即全部；</li>
 *   <li>predicate / filter：(id, route_id, definition, sort_order, updated_at)。</li>
 * </ul>
 *
 * <p>软删行不参与（有 {@code is_deleted} 的实体行 {@code is_deleted != 0} 直接跳过）：
 * 生产路径上 MyBatis-Plus {@code @TableLogic} 已让 {@code selectList(null)} 只回活行，
 * 这里再防御一层，避免软删行算进指纹后被物理清理（导入回滚 deleteAllHard）造成假变化。
 * 生产调用方传 {@code mapper.selectList(null)} 的结果；任何一表读失败由 supplier
 * 抛异常 → checkVersion 不刷新水位（与现状一致），本类对 null 列表按空表处理。</p>
 */
public final class ConfigFingerprint {

    private ConfigFingerprint() {
    }

    /**
     * 六表内容指纹。任一行的插入 / 内容修改 / （逻辑）删除都会改变它；
     * 行顺序、软删行、null 列表不影响结果。
     */
    public static long compute(List<Route> routes,
                               List<RouteCondition> conditions,
                               List<Plugin> plugins,
                               List<RoutePluginBinding> bindings,
                               List<RoutePredicate> routePredicates,
                               List<RouteFilter> routeFilters) {
        long hash = 17;
        hash = 31 * hash + rowSum(routes, ConfigFingerprint::routeRowHash);
        hash = 31 * hash + rowSum(conditions, ConfigFingerprint::conditionRowHash);
        hash = 31 * hash + rowSum(plugins, ConfigFingerprint::pluginRowHash);
        hash = 31 * hash + rowSum(bindings, ConfigFingerprint::bindingRowHash);
        hash = 31 * hash + rowSum(routePredicates, ConfigFingerprint::predicateRowHash);
        hash = 31 * hash + rowSum(routeFilters, ConfigFingerprint::filterRowHash);
        return hash;
    }

    /**
     * 逐行哈希经 fmix64 扩散后求和（可交换）→ 行顺序无关；null 列表按空表计。
     * <b>扩散不可省</b>：行哈希是字段的线性函数时，可交换求和探测不到「两行互换
     * 某个字段值」——(A+s1)+(B+s2) 与 (A+s2)+(B+s1) 相等，拖拽排序指纹不变、
     * 推送被丢弃（实播 P1）。fmix64 把行哈希变成字段值的高次非线性函数，
     * 任何字段换位都会同时改变两行的哈希 → 和改变（见类注释）。
     */
    private static <T> long rowSum(List<T> rows, ToLongFunction<T> rowHash) {
        if (rows == null) {
            return 0L;
        }
        long sum = 0L;
        for (T row : rows) {
            if (row != null) {
                sum += fmix64(rowHash.applyAsLong(row));
            }
        }
        return sum;
    }

    /** MurmurHash3 fmix64 终混（64 位）：雪崩扩散，消除行哈希对字段的线性性。 */
    private static long fmix64(long seed) {
        long h = seed;
        h ^= h >>> 33;
        h *= 0xff51afd7ed558ccdL;
        h ^= h >>> 33;
        h *= 0xc4ceb9fe1a85ec53L;
        h ^= h >>> 33;
        return h;
    }

    private static long routeRowHash(Route route) {
        if (isSoftDeleted(route.getIsDeleted())) {
            return 0L;
        }
        long h = nvl(route.getId());
        h = h * 31 + nvl(route.getConfigVersion());
        h = h * 31 + timeMicros(route.getUpdatedAt());
        h = h * 31 + safeHash(route.getStatus());
        return h;
    }

    private static long pluginRowHash(Plugin plugin) {
        if (isSoftDeleted(plugin.getIsDeleted())) {
            return 0L;
        }
        long h = nvl(plugin.getId());
        h = h * 31 + nvl(plugin.getConfigVersion());
        h = h * 31 + timeMicros(plugin.getUpdatedAt());
        h = h * 31 + safeHash(plugin.getStatus());
        return h;
    }

    private static long bindingRowHash(RoutePluginBinding binding) {
        if (isSoftDeleted(binding.getIsDeleted())) {
            return 0L;
        }
        long h = nvl(binding.getId());
        h = h * 31 + nvl(binding.getRouteId());
        h = h * 31 + nvl(binding.getPluginId());
        h = h * 31 + (binding.getSortOrder() != null ? binding.getSortOrder() : 0);
        h = h * 31 + safeHash(binding.getBindingConfig());
        return h;
    }

    private static long conditionRowHash(RouteCondition condition) {
        long h = nvl(condition.getId());
        h = h * 31 + nvl(condition.getRouteId());
        h = h * 31 + nvl(condition.getTargetRouteId());
        h = h * 31 + safeHash(condition.getConditionType());
        h = h * 31 + safeHash(condition.getOperator());
        h = h * 31 + safeHash(condition.getConditionKey());
        h = h * 31 + safeHash(condition.getConditionValue());
        h = h * 31 + (condition.getPriority() != null ? condition.getPriority() : 0);
        return h;
    }

    private static long predicateRowHash(RoutePredicate predicate) {
        if (isSoftDeleted(predicate.getIsDeleted())) {
            return 0L;
        }
        long h = nvl(predicate.getId());
        h = h * 31 + nvl(predicate.getRouteId());
        h = h * 31 + safeHash(predicate.getDefinition());
        h = h * 31 + (predicate.getSortOrder() != null ? predicate.getSortOrder() : 0);
        h = h * 31 + timeMicros(predicate.getUpdatedAt());
        return h;
    }

    private static long filterRowHash(RouteFilter filter) {
        if (isSoftDeleted(filter.getIsDeleted())) {
            return 0L;
        }
        long h = nvl(filter.getId());
        h = h * 31 + nvl(filter.getRouteId());
        h = h * 31 + safeHash(filter.getDefinition());
        h = h * 31 + (filter.getSortOrder() != null ? filter.getSortOrder() : 0);
        h = h * 31 + timeMicros(filter.getUpdatedAt());
        return h;
    }

    /** 软删行不参与指纹（防御层：@TableLogic 生产路径已只回活行）。 */
    private static boolean isSoftDeleted(Integer isDeleted) {
        return isDeleted != null && isDeleted != 0;
    }

    private static long nvl(Long value) {
        return value != null ? value : 0L;
    }

    private static long timeMicros(OffsetDateTime time) {
        if (time == null) {
            return 0L;
        }
        java.time.Instant instant = time.toInstant();
        return instant.getEpochSecond() * 1_000_000L + instant.getNano() / 1_000L;
    }

    private static long safeHash(String value) {
        return value != null ? value.hashCode() : 0;
    }
}
