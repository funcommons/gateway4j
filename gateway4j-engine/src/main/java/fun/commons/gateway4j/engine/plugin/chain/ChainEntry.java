package fun.commons.gateway4j.engine.plugin.chain;

import fun.commons.gateway4j.common.model.Plugin;

/**
 * 链位置（S24 位置模型 / ADR-023）：执行的最小单位不再是「插件行」，而是
 * {@code gw_route_plugin_binding} 的一行——
 *
 * <ul>
 *   <li>{@code rowId} / {@code pluginId} / {@code pluginType} / {@code pluginName} /
 *       {@code configVersion}：定义行（{@code gw_plugin}）的关键字段在此定格——决定类型实例、
 *       统计标签与编排期日志；</li>
 *   <li>{@code bindingId}：位置 id（绑定行主键）；{@code route_id IS NULL} = 共享段位置，
 *       否则为该路由的路由段位置；</li>
 *   <li>{@code order}：段内顺序（binding sort_order，null 视 0）；</li>
 *   <li>{@code effectiveConfig}：生效配置 = 定义配置 ‖ binding_config（浅合并，见
 *       {@link EffectiveConfigs#merge}）。</li>
 * </ul>
 *
 * <p>装载期由 {@code ConfigService.loadAllConfig} 建索引（共享段 / 每路由一份），请求期
 * O(1) 取用。组件刻意<b>不含 {@link Plugin} 实体引用</b>：本 record 是跨线程共享的不可变
 * 索引快照，暴露可变实体既违 SpotBugs EI_EXPOSE_REP（豁免文件冻结，ADR-017），也让
 * 缓存里的定义行可被链外改写。</p>
 */
public record ChainEntry(long rowId, String pluginId, String pluginType, String pluginName,
                         long configVersion, long bindingId, int order, String effectiveConfig) {

    /** 从定义行 + 位置三要素定格一条链位置（rowId / version 的 null 归 0）。 */
    public static ChainEntry of(Plugin row, long bindingId, int order, String effectiveConfig) {
        return new ChainEntry(
                row.getId() != null ? row.getId() : 0L,
                row.getPluginId(),
                row.getPluginType(),
                row.getPluginName(),
                row.getConfigVersion() != null ? row.getConfigVersion() : 0L,
                bindingId,
                order,
                effectiveConfig);
    }
}
