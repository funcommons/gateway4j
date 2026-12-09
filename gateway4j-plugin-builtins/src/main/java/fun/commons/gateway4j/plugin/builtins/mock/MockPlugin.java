package fun.commons.gateway4j.plugin.builtins.mock;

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
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DefaultDataBufferFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.util.Map;

public class MockPlugin extends AbstractGatewayPlugin {

    private static final Logger log = LoggerFactory.getLogger(MockPlugin.class);

    private volatile MockPluginConfig config;

    public MockPlugin() {
        super(BuiltinPluginConstants.MOCK, "Mock插件", "PRE", 0);
    }

    /**
     * S24 位置模型（ADR-023）：引擎调用入口——状态码 / 头 / 体按本链位置的生效配置行事
     * （无配置 / 空白退回定义配置兜底）。
     */
    @Override
    public Mono<Void> execute(PluginContext ctx, PluginChain chain) {
        MockPluginConfig cfg = PluginConfigs.get(ctx, MockPluginConfig.class, () -> config);
        ServerWebExchange exchange = ctx.exchange();
        if (cfg == null || cfg.getResponseContent() == null) {
            return chain.execute(exchange);
        }

        int statusCode = cfg.getStatusCode() != null ? cfg.getStatusCode() : 200;
        try {
            exchange.getResponse().setStatusCode(HttpStatus.valueOf(statusCode));
        } catch (IllegalArgumentException e) {
            log.warn("Mock plugin invalid status code: {}, defaulting to 200", statusCode);
            exchange.getResponse().setStatusCode(HttpStatus.OK);
        }

        HttpHeaders headers = exchange.getResponse().getHeaders();
        if (cfg.getResponseHeaders() != null) {
            for (Map.Entry<String, String> entry : cfg.getResponseHeaders().entrySet()) {
                headers.add(entry.getKey(), entry.getValue());
            }
        }

        String contentType = cfg.getContentType() != null ? cfg.getContentType() : MediaType.APPLICATION_JSON_VALUE;
        headers.setContentType(MediaType.valueOf(contentType));

        byte[] bytes = cfg.getResponseContent().getBytes(StandardCharsets.UTF_8);
        headers.setContentLength(bytes.length);
        DataBuffer buffer = new DefaultDataBufferFactory().wrap(bytes);

        return exchange.getResponse().writeWith(Mono.just(buffer));
    }

    /** 旧签名：无配置 ctx → 兜底定义配置（既有单测 / 第三方调用方语义不变）。 */
    @Override
    public Mono<Void> execute(ServerWebExchange exchange, PluginChain chain) {
        return execute(new DefaultPluginContext(exchange), chain);
    }

    @Override
    public void onConfigChange(PluginConfig config) {
        this.config = JsonUtils.parseObject(config.config(), MockPluginConfig.class);
    }
}
