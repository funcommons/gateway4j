package fun.commons.gateway4j.plugin.builtins.security;

import fun.commons.gateway4j.common.util.JsonUtils;
import fun.commons.gateway4j.plugin.api.AbstractGatewayPlugin;
import fun.commons.gateway4j.plugin.api.DefaultPluginContext;
import fun.commons.gateway4j.plugin.api.PluginChain;
import fun.commons.gateway4j.plugin.api.PluginConfig;
import fun.commons.gateway4j.plugin.api.PluginContext;
import fun.commons.gateway4j.plugin.builtins.common.PluginBodySupport;
import fun.commons.gateway4j.plugin.builtins.common.PluginConfigs;
import fun.commons.gateway4j.plugin.builtins.BuiltinPluginConstants;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.Map;

public class SecurityPlugin extends AbstractGatewayPlugin {

    private static final Logger log = LoggerFactory.getLogger(SecurityPlugin.class);

    private volatile SecurityPluginConfig config;

    public SecurityPlugin() {
        super(BuiltinPluginConstants.SECURITY, "安全插件", "PRE", 1);
    }

    /**
     * S24 位置模型（ADR-023）：引擎调用入口——IP 黑白名单 / 必需头按本链位置的生效配置
     * 行事（无配置 / 空白退回定义配置兜底）。
     */
    @Override
    public Mono<Void> execute(PluginContext ctx, PluginChain chain) {
        SecurityPluginConfig cfg = PluginConfigs.get(ctx, SecurityPluginConfig.class, () -> config);
        ServerWebExchange exchange = ctx.exchange();
        if (cfg == null) {
            return chain.execute(exchange);
        }

        String clientIp = resolveClientIp(exchange);

        if (cfg.getIpBlacklist() != null && isIpMatched(clientIp, cfg.getIpBlacklist())) {
            log.warn("IP blacklisted: {}", clientIp);
            exchange.getResponse().setStatusCode(HttpStatus.FORBIDDEN);
            return exchange.getResponse().setComplete();
        }

        if (cfg.getIpWhitelist() != null && !cfg.getIpWhitelist().isEmpty()) {
            if (!isIpMatched(clientIp, cfg.getIpWhitelist())) {
                log.warn("IP not in whitelist: {}", clientIp);
                exchange.getResponse().setStatusCode(HttpStatus.FORBIDDEN);
                return exchange.getResponse().setComplete();
            }
        }

        if (cfg.getRequiredHeaders() != null) {
            HttpHeaders headers = exchange.getRequest().getHeaders();
            for (Map.Entry<String, String> entry : cfg.getRequiredHeaders().entrySet()) {
                String headerValue = headers.getFirst(entry.getKey());
                if (headerValue == null || !headerValue.equals(entry.getValue())) {
                    log.warn("Required header missing or mismatched: {}", entry.getKey());
                    exchange.getResponse().setStatusCode(HttpStatus.FORBIDDEN);
                    return exchange.getResponse().setComplete();
                }
            }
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
        this.config = JsonUtils.parseObject(config.config(), SecurityPluginConfig.class);
    }

    private String resolveClientIp(ServerWebExchange exchange) {
        // S20-B3 CPD 提取：与 AbstractExternalLoggingPlugin 共用实现（PluginBodySupport）
        return PluginBodySupport.resolveClientIp(exchange);
    }

    private boolean isIpMatched(String clientIp, List<String> patterns) {
        for (String pattern : patterns) {
            if (pattern.endsWith("/*")) {
                String prefix = pattern.substring(0, pattern.length() - 2);
                if (clientIp.startsWith(prefix)) {
                    return true;
                }
            } else if (clientIp.equals(pattern)) {
                return true;
            }
        }
        return false;
    }
}
