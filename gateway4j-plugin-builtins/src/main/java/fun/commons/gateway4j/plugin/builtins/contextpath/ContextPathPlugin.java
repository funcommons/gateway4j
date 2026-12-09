package fun.commons.gateway4j.plugin.builtins.contextpath;

import fun.commons.gateway4j.common.util.JsonUtils;
import fun.commons.gateway4j.plugin.api.AbstractGatewayPlugin;
import fun.commons.gateway4j.plugin.api.DefaultPluginContext;
import fun.commons.gateway4j.plugin.api.PluginChain;
import fun.commons.gateway4j.plugin.api.PluginConfig;
import fun.commons.gateway4j.plugin.api.PluginContext;
import fun.commons.gateway4j.plugin.builtins.BuiltinPluginConstants;
import fun.commons.gateway4j.plugin.builtins.common.PluginConfigs;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

public class ContextPathPlugin extends AbstractGatewayPlugin {


    private volatile ContextPathPluginConfig config;

    public ContextPathPlugin() {
        super(BuiltinPluginConstants.CONTEXT_PATH, "上下文路径插件", "PRE", 30);
    }

    /**
     * S24 位置模型（ADR-023）：引擎调用入口——剥前缀 / 加前缀 / 重写上下文路径按本链
     * 位置的生效配置行事（无配置 / 空白退回定义配置兜底）。
     */
    @Override
    public Mono<Void> execute(PluginContext ctx, PluginChain chain) {
        ContextPathPluginConfig cfg = PluginConfigs.get(ctx, ContextPathPluginConfig.class, () -> config);
        ServerWebExchange exchange = ctx.exchange();
        if (cfg == null) {
            return chain.execute(exchange);
        }

        String path = exchange.getRequest().getURI().getRawPath();
        String modifiedPath = path;

        if (cfg.getStripPrefix() != null && cfg.getStripPrefix() > 0) {
            modifiedPath = stripPrefix(modifiedPath, cfg.getStripPrefix());
        }

        if (cfg.getAddPrefix() != null && !cfg.getAddPrefix().isEmpty()) {
            String prefix = cfg.getAddPrefix();
            if (!prefix.startsWith("/")) {
                prefix = "/" + prefix;
            }
            modifiedPath = prefix + modifiedPath;
        }

        if (cfg.getRewriteContextPath() != null && !cfg.getRewriteContextPath().isEmpty()) {
            String contextPath = cfg.getRewriteContextPath();
            if (!contextPath.startsWith("/")) {
                contextPath = "/" + contextPath;
            }
            if (!contextPath.endsWith("/")) {
                contextPath = contextPath + "/";
            }
            if (modifiedPath.startsWith(contextPath)) {
                modifiedPath = modifiedPath.substring(contextPath.length() - 1);
            }
        }

        if (modifiedPath.equals(path)) {
            return chain.execute(exchange);
        }

        if (!modifiedPath.startsWith("/")) {
            modifiedPath = "/" + modifiedPath;
        }

        String finalPath = modifiedPath;
        ServerWebExchange mutated = exchange.mutate().request(builder -> {
            builder.path(finalPath);
        }).build();

        return chain.execute(mutated);
    }

    /** 旧签名：无配置 ctx → 兜底定义配置（既有单测 / 第三方调用方语义不变）。 */
    @Override
    public Mono<Void> execute(ServerWebExchange exchange, PluginChain chain) {
        return execute(new DefaultPluginContext(exchange), chain);
    }

    @Override
    public void onConfigChange(PluginConfig config) {
        this.config = JsonUtils.parseObject(config.config(), ContextPathPluginConfig.class);
    }

    private String stripPrefix(String path, int count) {
        String normalized = path;
        while (normalized.startsWith("//")) {
            normalized = normalized.substring(1);
        }
        String[] segments = normalized.split("/");
        int toKeep = Math.min(count, segments.length - 1);
        StringBuilder sb = new StringBuilder();
        for (int i = toKeep + 1; i < segments.length; i++) {
            if (!segments[i].isEmpty()) {
                sb.append("/").append(segments[i]);
            }
        }
        return sb.length() == 0 ? "/" : sb.toString();
    }
}
