package fun.commons.gateway4j.engine.plugin.group;

import fun.commons.gateway4j.plugin.api.GatewayPlugin;
import fun.commons.gateway4j.plugin.api.PluginChain;
import fun.commons.gateway4j.plugin.api.PluginConfig;
import fun.commons.gateway4j.plugin.api.PluginContext;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.function.Function;

/**
 * GROUP 子链（S24 位置模型）：成员一律经<b>新重载</b> {@code execute(ctx, chain)} 调用，
 * 并以 {@code ctx.withConfig(...)} 绑定成员各自定义行的配置（取不到原样透传组 ctx）——
 * 与主链 runner 的调用口径一致，成员（含嵌套组 / ConfiguredPlugin）才能拿到自己的配置。
 */
class GroupPluginChain implements PluginChain {

    private final List<GatewayPlugin> members;
    private final PluginChain parentChain;
    /** 组级 ctx（携带组位置自己的生效配置视图；组配置不下渗给成员）。 */
    private final PluginContext groupContext;
    /** 成员 → 成员自己定义行的配置（可返回 null = 透传）；可为 null（旧构造形态）。 */
    private final Function<GatewayPlugin, PluginConfig> memberConfig;
    private int index;

    GroupPluginChain(List<GatewayPlugin> members, PluginChain parentChain,
                     PluginContext groupContext, Function<GatewayPlugin, PluginConfig> memberConfig) {
        this.members = members;
        this.parentChain = parentChain;
        this.groupContext = groupContext;
        this.memberConfig = memberConfig;
        this.index = 0;
    }

    @Override
    public Mono<Void> execute(ServerWebExchange exchange) {
        if (index < members.size()) {
            GatewayPlugin plugin = members.get(index);
            index = index + 1;
            if (plugin.skip(exchange)) {
                return execute(exchange);
            }
            return plugin.execute(memberContext(plugin), this);
        }
        return parentChain.execute(exchange);
    }

    /** 成员视图：绑定成员自己定义行的配置；无记录 → 组 ctx 原样透传。 */
    private PluginContext memberContext(GatewayPlugin member) {
        PluginConfig config = memberConfig == null ? null : memberConfig.apply(member);
        return config == null ? groupContext : groupContext.withConfig(config);
    }
}
