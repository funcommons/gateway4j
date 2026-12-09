package fun.commons.gateway4j.plugin.builtins.waf;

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

public class WafPlugin extends AbstractGatewayPlugin {

    private static final Logger log = LoggerFactory.getLogger(WafPlugin.class);
    private static final String MODEL_BLACK = "black";
    private static final String MODEL_MIXED = "mixed";
    private static final String PERMISSION_REJECT = "reject";
    private static final String PERMISSION_ALLOW = "allow";

    private volatile WafPluginConfig config;

    public WafPlugin() {
        super(BuiltinPluginConstants.WAF, "WAF防火墙插件", "PRE", 0);
    }

    /**
     * S24 位置模型（ADR-023）：引擎调用入口——模式 / permission / 拒绝状态码按本链位置
     * 的生效配置行事（无配置 / 空白退回定义配置兜底）。
     */
    @Override
    public Mono<Void> execute(PluginContext ctx, PluginChain chain) {
        WafPluginConfig cfg = PluginConfigs.get(ctx, WafPluginConfig.class, () -> config);
        ServerWebExchange exchange = ctx.exchange();
        if (cfg == null) {
            return chain.execute(exchange);
        }

        String model = cfg.getModel() != null ? cfg.getModel() : MODEL_BLACK;
        String permission = cfg.getPermission();

        if (permission == null || permission.isEmpty()) {
            if (MODEL_MIXED.equals(model)) {
                log.debug("WAF mixed mode: no rule matched, rejecting");
                exchange.getResponse().setStatusCode(HttpStatus.FORBIDDEN);
                return exchange.getResponse().setComplete();
            }
            return chain.execute(exchange);
        }

        if (PERMISSION_REJECT.equals(permission)) {
            int statusCode = resolveStatusCode(cfg.getStatusCode(), HttpStatus.FORBIDDEN.value());
            log.debug("WAF rejecting request with status {}", statusCode);
            exchange.getResponse().setStatusCode(HttpStatus.valueOf(statusCode));
            return exchange.getResponse().setComplete();
        }

        if (PERMISSION_ALLOW.equals(permission)) {
            return chain.execute(exchange);
        }

        return chain.execute(exchange);
    }

    /** 旧签名：无配置 ctx → 兜底定义配置（既有单测 / 第三方调用方语义不变）。 */
    @Override
    public Mono<Void> execute(ServerWebExchange exchange, PluginChain chain) {
        return execute(new DefaultPluginContext(exchange), chain);
    }

    @Override
    public void onConfigChange(PluginConfig config) {
        this.config = JsonUtils.parseObject(config.config(), WafPluginConfig.class);
    }

    private int resolveStatusCode(Integer configured, int fallback) {
        if (configured == null) return fallback;
        try {
            HttpStatus.valueOf(configured);
            return configured;
        } catch (IllegalArgumentException e) {
            log.warn("Invalid WAF status code {}, falling back to {}", configured, fallback);
            return fallback;
        }
    }
}
