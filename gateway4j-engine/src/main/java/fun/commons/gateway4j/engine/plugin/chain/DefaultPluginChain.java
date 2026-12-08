package fun.commons.gateway4j.engine.plugin.chain;

import fun.commons.gateway4j.plugin.api.DefaultPluginContext;
import fun.commons.gateway4j.plugin.api.GatewayPlugin;
import fun.commons.gateway4j.plugin.api.PluginChain;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.List;

public class DefaultPluginChain implements PluginChain {

    private final List<GatewayPlugin> plugins;
    private int index;

    public DefaultPluginChain(List<GatewayPlugin> plugins) {
        this.plugins = List.copyOf(plugins);
        this.index = 0;
    }

    @Override
    public Mono<Void> execute(ServerWebExchange exchange) {
        if (index < plugins.size()) {
            GatewayPlugin plugin = plugins.get(index);
            index = index + 1;
            if (plugin.skip(exchange)) {
                return execute(exchange);
            }
            // S24 位置模型：与引擎主链同口径——一律走新重载（只实现旧签名的插件经
            // default 落回旧签名；ConfiguredPlugin 才能经 ctx.withConfig 绑定位置配置）
            return plugin.execute(new DefaultPluginContext(exchange), this);
        }
        return Mono.empty();
    }
}
