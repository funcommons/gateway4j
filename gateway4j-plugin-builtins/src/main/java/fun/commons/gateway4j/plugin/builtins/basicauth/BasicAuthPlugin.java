package fun.commons.gateway4j.plugin.builtins.basicauth;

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

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Map;

public class BasicAuthPlugin extends AbstractGatewayPlugin {

    private static final Logger log = LoggerFactory.getLogger(BasicAuthPlugin.class);
    private static final String AUTH_HEADER = "Authorization";
    private static final String BASIC_PREFIX = "Basic ";

    private volatile BasicAuthPluginConfig config;

    public BasicAuthPlugin() {
        super(BuiltinPluginConstants.BASIC_AUTH, "Basic认证插件", "PRE", 2);
    }

    /**
     * S24 位置模型（ADR-023）：引擎调用入口——账号表按本链位置的生效配置行事（无配置 /
     * 空白退回定义配置兜底）。
     */
    @Override
    public Mono<Void> execute(PluginContext ctx, PluginChain chain) {
        BasicAuthPluginConfig cfg = PluginConfigs.get(ctx, BasicAuthPluginConfig.class, () -> config);
        ServerWebExchange exchange = ctx.exchange();
        if (cfg == null || cfg.getAccounts() == null || cfg.getAccounts().isEmpty()) {
            return chain.execute(exchange);
        }

        String authHeader = exchange.getRequest().getHeaders().getFirst(AUTH_HEADER);
        if (authHeader == null || !authHeader.startsWith(BASIC_PREFIX)) {
            exchange.getResponse().setStatusCode(HttpStatus.UNAUTHORIZED);
            exchange.getResponse().getHeaders().set("WWW-Authenticate", "Basic realm=\"Gateway\"");
            return exchange.getResponse().setComplete();
        }

        String decoded;
        try {
            decoded = new String(Base64.getDecoder().decode(authHeader.substring(BASIC_PREFIX.length())), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            log.debug("Basic auth decode failed: {}", e.getMessage());
            exchange.getResponse().setStatusCode(HttpStatus.UNAUTHORIZED);
            return exchange.getResponse().setComplete();
        }

        int colonIndex = decoded.indexOf(':');
        if (colonIndex <= 0) {
            exchange.getResponse().setStatusCode(HttpStatus.UNAUTHORIZED);
            return exchange.getResponse().setComplete();
        }

        String username = decoded.substring(0, colonIndex);
        String password = decoded.substring(colonIndex + 1);

        String expectedPassword = cfg.getAccounts().get(username);
        if (expectedPassword == null) {
            log.debug("Basic auth unknown user: {}", username);
            exchange.getResponse().setStatusCode(HttpStatus.UNAUTHORIZED);
            return exchange.getResponse().setComplete();
        }

        if (!constantTimeEquals(password, expectedPassword)) {
            log.debug("Basic auth invalid password for user: {}", username);
            exchange.getResponse().setStatusCode(HttpStatus.UNAUTHORIZED);
            return exchange.getResponse().setComplete();
        }

        var requestBuilder = exchange.getRequest().mutate();
        requestBuilder.header("X-User", username);
        return chain.execute(exchange.mutate().request(requestBuilder.build()).build());
    }

    /** 旧签名：无配置 ctx → 兜底定义配置（既有单测 / 第三方调用方语义不变）。 */
    @Override
    public Mono<Void> execute(ServerWebExchange exchange, PluginChain chain) {
        return execute(new DefaultPluginContext(exchange), chain);
    }

    @Override
    public void onConfigChange(PluginConfig config) {
        this.config = JsonUtils.parseObject(config.config(), BasicAuthPluginConfig.class);
    }

    private boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null) return false;
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }
}
