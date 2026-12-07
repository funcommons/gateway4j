package fun.commons.gateway4j.admin.service;

import java.util.List;

/**
 * 路由导入导出包结构（自包含，无雪花 ID，引用用 route_name / plugin_id）。
 *
 * <p>P2-2 多环境：顶层 {@code environment} 为导出指纹——导出路由同属一个环境时
 * 为该环境标识，混合环境导出为 {@code mixed}。旧包（无该字段）经 Jackson 反序列化
 * 得 null，导入/预检按 {@code default} 处理，完全向后兼容。</p>
 */
public record RoutePackage(
        String version,
        Long exportedAt,
        List<RouteNode> routes,
        /** 导出环境指纹：单一环境为其标识，混合导出为 "mixed"；旧包为 null（= default）。 */
        String environment
) {
    /** 旧三参构造（存量调用方/旧包语义）：environment=null，导入侧按 default 处理。 */
    public RoutePackage(String version, Long exportedAt, List<RouteNode> routes) {
        this(version, exportedAt, routes, null);
    }

    public record RouteNode(
            String routeName,
            String routeType,
            String path,
            String upstreamUrl,
            Integer sortOrder,
            String remark,
            List<ConditionNode> conditions,
            List<PluginNode> plugins,
            List<RouteNode> children,
            /**
             * S13-B2：SCG 原生谓词定义串（{@code Host=api.example.com}…）。<b>{@code Path=}
             * 已抽取至 {@code path} 不重复出现</b>（与 gw_route 落库口径一致）；无行为
             * 空数组。旧包（无该字段）反序列化为 null = 无（导入不改既有语义）。
             */
            List<String> predicates,
            /** S13-B2：SCG 原生 filter 定义串（{@code StripPrefix=1}…），按 sort_order 有序；旧包 null = 无。 */
            List<String> filters,
            /** S13-B2：路由元数据（gw_route.metadata JSONB 的 JSON 字符串）；旧包 null → 导入落缺省 {}。 */
            String metadata
    ) {
        /**
         * 旧 9 参构造（存量调用方兼容，同 RoutePackage 旧参构造风格）：
         * SCG 谓词/过滤器与 metadata 缺省 = 无（旧包语义，导入不写 SCG 行、metadata 落 {}）。
         */
        public RouteNode(String routeName, String routeType, String path, String upstreamUrl,
                         Integer sortOrder, String remark, List<ConditionNode> conditions,
                         List<PluginNode> plugins, List<RouteNode> children) {
            this(routeName, routeType, path, upstreamUrl, sortOrder, remark, conditions,
                    plugins, children, null, null, null);
        }
    }

    public record ConditionNode(
            String conditionType,
            String operator,
            String conditionKey,
            String conditionValue,
            String targetRouteKey,
            Integer priority
    ) {}

    /**
     * {@code plugin_phase} 显式豁免（S23-B4b 导入兼容）：行模型去相位（gw_plugin 无
     * plugin_phase 列）后，旧工具 / 第三方按行模型导出的包里 plugins[] 项可能多带
     * {@code plugin_phase}——守卫的严格解析（FAIL_ON_UNKNOWN_PROPERTIES，ADR-006）
     * 只对该键放行（绑定后导入逻辑不读、等效忽略），其余未知字段仍整单拒收。
     */
    @com.fasterxml.jackson.annotation.JsonIgnoreProperties({"plugin_phase"})
    public record PluginNode(
            String pluginId,
            String bindingConfig,
            Integer sortOrder
    ) {}
}
