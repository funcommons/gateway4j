package fun.commons.gateway4j.plugin.builtins.keyauth;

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

import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;

public class KeyAuthPlugin extends AbstractGatewayPlugin {

    private static final Logger log = LoggerFactory.getLogger(KeyAuthPlugin.class);

    private volatile KeyAuthPluginConfig config;

    public KeyAuthPlugin() {
        super(BuiltinPluginConstants.KEY_AUTH, "API Key认证插件", "PRE", 3);
    }

    /**
     * S24 位置模型（ADR-023）：引擎调用入口——key 名与期望值按本链位置的生效配置行事
     * （无配置 / 空白退回定义配置兜底）。
     */
    @Override
    public Mono<Void> execute(PluginContext ctx, PluginChain chain) {
        KeyAuthPluginConfig cfg = PluginConfigs.get(ctx, KeyAuthPluginConfig.class, () -> config);
        ServerWebExchange exchange = ctx.exchange();
        if (cfg == null) {
            return chain.execute(exchange);
        }

        if (cfg.getKeyName() == null || cfg.getKeyName().isBlank()
                || cfg.getKey() == null || cfg.getKey().isBlank()) {
            log.warn("KeyAuth plugin configured with blank keyName or key, skipping authentication");
            return chain.execute(exchange);
        }

        if (checkKey(exchange, cfg.getKeyName(), cfg.getKey())) {
            return chain.execute(exchange);
        }

        log.warn("Key auth failed for keyName: {}", cfg.getKeyName());
        exchange.getResponse().setStatusCode(HttpStatus.UNAUTHORIZED);
        return exchange.getResponse().setComplete();
    }

    /** 旧签名：无配置 ctx → 兜底定义配置（既有单测 / 第三方调用方语义不变）。 */
    @Override
    public Mono<Void> execute(ServerWebExchange exchange, PluginChain chain) {
        return execute(new DefaultPluginContext(exchange), chain);
    }

    @Override
    public void onConfigChange(PluginConfig config) {
        this.config = JsonUtils.parseObject(config.config(), KeyAuthPluginConfig.class);
    }

    private boolean checkKey(ServerWebExchange exchange, String keyName, String key) {
        String headerValue = exchange.getRequest().getHeaders().getFirst(keyName);
        if (headerValue != null && constantTimeEquals(key, headerValue)) {
            return true;
        }

        String queryValue = exchange.getRequest().getQueryParams().getFirst(keyName);
        return queryValue != null && constantTimeEquals(key, queryValue);
    }

    private boolean constantTimeEquals(String a, String b) {
        byte[] aBytes = a.getBytes(StandardCharsets.UTF_8);
        byte[] bBytes = b.getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(aBytes, bBytes);
    }
}
