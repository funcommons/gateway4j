package fun.commons.gateway4j.engine.plugin.group;

import fun.commons.gateway4j.engine.plugin.runtime.PluginInstanceRegistry;
import fun.commons.gateway4j.plugin.api.AbstractGatewayPlugin;
import fun.commons.gateway4j.plugin.api.DefaultPluginContext;
import fun.commons.gateway4j.plugin.api.GatewayPlugin;
import fun.commons.gateway4j.plugin.api.PluginChain;
import fun.commons.gateway4j.plugin.api.PluginConfig;
import fun.commons.gateway4j.plugin.api.PluginContext;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.List;

/**
 * GROUP 插件（S24 位置模型 / 契约 §16.7 目标模型 7）：成员执行时经新重载调用，并绑定
 * <b>成员自己定义行</b>的最近一次配置（{@link PluginInstanceRegistry#lastConfig}）——
 * 组的位置配置只作用于组本身（on_error 等通用键），不下渗给成员。成员没有配置记录时
 * 组 ctx 原样透传。
 */
public class GroupPlugin extends AbstractGatewayPlugin {

    private final List<GatewayPlugin> members;
    /** 成员定义配置来源（S24）；null = 旧构造形态，成员原样拿组 ctx。 */
    private final PluginInstanceRegistry registry;

    public GroupPlugin(String pluginId, String pluginName, String phase, int order,
                       List<GatewayPlugin> members) {
        this(pluginId, pluginName, phase, order, members, null);
    }

    /** S24 位置模型形态：带注册表以便成员取各自定义行的最近一次配置。 */
    public GroupPlugin(String pluginId, String pluginName, String phase, int order,
                       List<GatewayPlugin> members, PluginInstanceRegistry registry) {
        super(pluginId, pluginName, phase, order);
        this.members = List.copyOf(members);
        this.registry = registry;
    }

    @Override
    public Mono<Void> execute(ServerWebExchange exchange, PluginChain chain) {
        return execute(new DefaultPluginContext(exchange), chain);
    }

    /** 引擎调用入口：子链以组 ctx 执行，成员各取自己定义行的配置（不可变视图绑定）。 */
    @Override
    public Mono<Void> execute(PluginContext ctx, PluginChain chain) {
        PluginChain subChain = new GroupPluginChain(members, chain, ctx,
                this::memberConfig);
        return subChain.execute(ctx.exchange());
    }

    public List<GatewayPlugin> members() {
        return members;
    }

    /** 成员自己定义行的最近一次配置；注册表为空或无记录 → null（原样透传）。 */
    private PluginConfig memberConfig(GatewayPlugin member) {
        return registry == null ? null : registry.lastConfig(member.pluginId());
    }
}
