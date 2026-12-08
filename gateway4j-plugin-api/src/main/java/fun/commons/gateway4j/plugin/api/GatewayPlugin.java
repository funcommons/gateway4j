package fun.commons.gateway4j.plugin.api;

import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

public interface GatewayPlugin {

    /** 描述性相位元数据：纯前置（默认短路/守卫类）。 */
    String PHASE_PRE = "PRE";
    /** 描述性相位元数据：纯后置（观察类）。 */
    String PHASE_POST = "POST";
    /** 描述性相位元数据：前后都有（观测/治理类）。 */
    String PHASE_AROUND = "AROUND";

    String pluginId();

    String pluginName();

    /**
     * 描述性元数据（S23 单链化起<b>不参与排序</b>）：PRE / POST / AROUND，取值用
     * {@link #PHASE_PRE} / {@link #PHASE_POST} / {@link #PHASE_AROUND}。执行序只由
     * gw_plugin.sort_order（全局行）与绑定 sort_order（路由绑定行）决定——单链洋葱：
     * index 0 最外层，排前者前置段先执行、后置段后执行。
     *
     * <p>对自定义插件的破坏性变化：POST 相位的观察逻辑必须写成
     * {@code chain.execute(exchange).doOnSuccess(...)}（洋葱后置段），<b>不能</b>再假设
     * 「execute 被调时响应状态已就绪」——execute 被调时转发尚未发生。</p>
     */
    String phase();

    int order();

    default boolean skip(ServerWebExchange exchange) {
        return false;
    }

    /**
     * 洋葱钩子：调 {@code chain.execute(exchange)} 把请求交给下游（最终到转发终点），
     * 在返回的 Mono 上挂 doOnSuccess/doOnError 即后置段；不调 chain.execute 即短路
     * （请求到此为止，外层插件的后置段照常执行）。
     */
    Mono<Void> execute(ServerWebExchange exchange, PluginChain chain);

    /**
     * S24 位置模型（ADR-023）：<b>引擎与所有包装器的调用入口</b>。{@code ctx.config()}
     * 是<b>当前链位置</b>的生效配置（定义配置 ‖ 位置覆盖配置，JSON 浅合并）——内置插件
     * 自 B4/B5 起改为执行期经它取配置。默认实现落回旧签名 {@link #execute(ServerWebExchange,
     * PluginChain)}（{@code ctx.exchange()}），只实现旧签名的第三方 JAR / Groovy 插件行为
     * 不变——继续拿 {@code onConfigChange} 推来的定义配置，位置覆盖对它们不生效（设计内边界）。
     */
    default Mono<Void> execute(PluginContext ctx, PluginChain chain) {
        return execute(ctx.exchange(), chain);
    }

    default void onConfigChange(PluginConfig config) {}

    default void onDestroy() {}

    /**
     * Returns a JSON Schema describing this plugin's config, used by the admin
     * console to generate a dynamic configuration form. Default: permissive object.
     */
    default String configSchema() {
        return "{\"type\":\"object\"}";
    }
}
