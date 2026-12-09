package fun.commons.gateway4j.plugin.builtins.redirect;

import fun.commons.gateway4j.common.util.JsonUtils;
import fun.commons.gateway4j.plugin.api.AbstractGatewayPlugin;
import fun.commons.gateway4j.plugin.api.DefaultPluginContext;
import fun.commons.gateway4j.plugin.api.PluginChain;
import fun.commons.gateway4j.plugin.api.PluginConfig;
import fun.commons.gateway4j.plugin.api.PluginContext;
import fun.commons.gateway4j.plugin.builtins.BuiltinPluginConstants;
import fun.commons.gateway4j.plugin.builtins.common.PluginConfigs;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

public class RedirectPlugin extends AbstractGatewayPlugin {

    private static final Logger log = LoggerFactory.getLogger(RedirectPlugin.class);

    private volatile RedirectPluginConfig config;

    public RedirectPlugin() {
        super(BuiltinPluginConstants.REDIRECT, "重定向插件", "PRE", 21);
    }

    /**
     * S24 位置模型（ADR-023）：引擎调用入口——重定向目标 / 状态码按本链位置的生效配置
     * 行事（无配置 / 空白退回定义配置兜底）。
     */
    @Override
    public Mono<Void> execute(PluginContext ctx, PluginChain chain) {
        RedirectPluginConfig cfg = PluginConfigs.get(ctx, RedirectPluginConfig.class, () -> config);
        ServerWebExchange exchange = ctx.exchange();
        if (cfg == null) {
            return chain.execute(exchange);
        }

        if (cfg.getRedirectURI() == null || cfg.getRedirectURI().isEmpty()) {
            return chain.execute(exchange);
        }

        String redirectURI = cfg.getRedirectURI();

        if (redirectURI.startsWith("/")) {
            if (redirectURI.length() > 1 && redirectURI.charAt(1) == '/') {
                log.warn("Potential SSRF via protocol-relative redirect URI: {}", redirectURI);
                exchange.getResponse().setStatusCode(HttpStatus.FORBIDDEN);
                return exchange.getResponse().setComplete();
            }
            log.debug("Internal forward to: {}", redirectURI);
            ServerWebExchange mutated = exchange.mutate().request(builder -> builder.path(redirectURI)).build();
            return chain.execute(mutated);
        }

        int statusCode = resolveStatusCode(cfg.getHttpStatusCode(), 302);
        log.debug("External redirect to: {} with status {}", redirectURI, statusCode);
        exchange.getResponse().setStatusCode(HttpStatus.valueOf(statusCode));
        exchange.getResponse().getHeaders().set("Location", redirectURI);
        return exchange.getResponse().setComplete();
    }

    /** 旧签名：无配置 ctx → 兜底定义配置（既有单测 / 第三方调用方语义不变）。 */
    @Override
    public Mono<Void> execute(ServerWebExchange exchange, PluginChain chain) {
        return execute(new DefaultPluginContext(exchange), chain);
    }

    @Override
    public void onConfigChange(PluginConfig config) {
        this.config = JsonUtils.parseObject(config.config(), RedirectPluginConfig.class);
    }

    private int resolveStatusCode(Integer configured, int fallback) {
        if (configured == null) return fallback;
        try {
            HttpStatus.valueOf(configured);
            return configured;
        } catch (IllegalArgumentException e) {
            log.warn("Invalid redirect status code {}, falling back to {}", configured, fallback);
            return fallback;
        }
    }
}
