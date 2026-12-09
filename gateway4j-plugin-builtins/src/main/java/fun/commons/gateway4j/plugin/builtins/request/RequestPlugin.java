package fun.commons.gateway4j.plugin.builtins.request;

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

import java.util.List;
import java.util.Map;

public class RequestPlugin extends AbstractGatewayPlugin {


    private volatile RequestPluginConfig config;

    public RequestPlugin() {
        super(BuiltinPluginConstants.REQUEST, "请求修改插件", "PRE", 21);
    }

    /**
     * S24 位置模型（ADR-023）：引擎调用入口——头 / 查询参数 / Cookie 改写按本链位置的
     * 生效配置行事（无配置 / 空白退回定义配置兜底）。{@code cfg} 在 execute 入口捕获并
     * 穿透 {@code headers(...)} 回调闭包（ADR-022：不回读实例字段）。
     */
    @Override
    public Mono<Void> execute(PluginContext ctx, PluginChain chain) {
        RequestPluginConfig cfg = PluginConfigs.get(ctx, RequestPluginConfig.class, () -> config);
        ServerWebExchange exchange = ctx.exchange();
        if (cfg == null) {
            return chain.execute(exchange);
        }

        boolean hasOps = (cfg.getAddHeaders() != null && !cfg.getAddHeaders().isEmpty())
                || (cfg.getReplaceHeaders() != null && !cfg.getReplaceHeaders().isEmpty())
                || (cfg.getRemoveHeaders() != null && !cfg.getRemoveHeaders().isEmpty())
                || (cfg.getAddQueryParams() != null && !cfg.getAddQueryParams().isEmpty())
                || (cfg.getRemoveQueryParams() != null && !cfg.getRemoveQueryParams().isEmpty())
                || (cfg.getAddCookies() != null && !cfg.getAddCookies().isEmpty())
                || (cfg.getRemoveCookies() != null && !cfg.getRemoveCookies().isEmpty());

        if (!hasOps) {
            return chain.execute(exchange);
        }

        ServerWebExchange mutated = applyModifications(exchange, cfg);
        return chain.execute(mutated);
    }

    /** 旧签名：无配置 ctx → 兜底定义配置（既有单测 / 第三方调用方语义不变）。 */
    @Override
    public Mono<Void> execute(ServerWebExchange exchange, PluginChain chain) {
        return execute(new DefaultPluginContext(exchange), chain);
    }

    @Override
    public void onConfigChange(PluginConfig config) {
        this.config = JsonUtils.parseObject(config.config(), RequestPluginConfig.class);
    }

    private ServerWebExchange applyModifications(ServerWebExchange exchange, RequestPluginConfig cfg) {
        var requestBuilder = exchange.getRequest().mutate();

        if (cfg.getAddHeaders() != null) {
            for (Map.Entry<String, String> entry : cfg.getAddHeaders().entrySet()) {
                requestBuilder.header(entry.getKey(), entry.getValue());
            }
        }
        if (cfg.getReplaceHeaders() != null) {
            for (Map.Entry<String, String> entry : cfg.getReplaceHeaders().entrySet()) {
                requestBuilder.headers(headers -> headers.set(entry.getKey(), entry.getValue()));
            }
        }
        if (cfg.getRemoveHeaders() != null) {
            requestBuilder.headers(headers -> {
                for (String key : cfg.getRemoveHeaders()) {
                    headers.remove(key);
                }
            });
        }

        if (cfg.getAddCookies() != null) {
            for (Map.Entry<String, String> entry : cfg.getAddCookies().entrySet()) {
                requestBuilder.header("Cookie", entry.getKey() + "=" + entry.getValue());
            }
        }
        if (cfg.getRemoveCookies() != null) {
            requestBuilder.headers(headers -> {
                String cookieHeader = headers.getFirst("Cookie");
                if (cookieHeader != null) {
                    StringBuilder filtered = new StringBuilder();
                    for (String part : cookieHeader.split(";")) {
                        String trimmed = part.trim();
                        String cookieName = trimmed.split("=", 2)[0].trim();
                        if (!cfg.getRemoveCookies().contains(cookieName)) {
                            if (filtered.length() > 0) filtered.append("; ");
                            filtered.append(trimmed);
                        }
                    }
                    headers.set("Cookie", filtered.toString());
                }
            });
        }

        if ((cfg.getAddQueryParams() != null && !cfg.getAddQueryParams().isEmpty())
                || (cfg.getRemoveQueryParams() != null && !cfg.getRemoveQueryParams().isEmpty())) {
            String uri = exchange.getRequest().getURI().toString();
            String modifiedUri = modifyQueryString(uri, cfg);
            requestBuilder.uri(java.net.URI.create(modifiedUri));
        }

        return exchange.mutate().request(requestBuilder.build()).build();
    }

    private String modifyQueryString(String uri, RequestPluginConfig cfg) {
        int queryStart = uri.indexOf('?');
        String baseUri = queryStart >= 0 ? uri.substring(0, queryStart) : uri;
        String queryString = queryStart >= 0 ? uri.substring(queryStart + 1) : "";

        StringBuilder newQuery = new StringBuilder();
        if (!queryString.isEmpty()) {
            for (String param : queryString.split("&")) {
                String[] kv = param.split("=", 2);
                if (cfg.getRemoveQueryParams() != null && cfg.getRemoveQueryParams().contains(kv[0])) {
                    continue;
                }
                if (newQuery.length() > 0) newQuery.append("&");
                newQuery.append(param);
            }
        }

        if (cfg.getAddQueryParams() != null) {
            for (Map.Entry<String, String> entry : cfg.getAddQueryParams().entrySet()) {
                if (newQuery.length() > 0) newQuery.append("&");
                newQuery.append(java.net.URLEncoder.encode(entry.getKey(), java.nio.charset.StandardCharsets.UTF_8))
                        .append("=")
                        .append(java.net.URLEncoder.encode(entry.getValue(), java.nio.charset.StandardCharsets.UTF_8));
            }
        }

        return newQuery.length() > 0 ? baseUri + "?" + newQuery : baseUri;
    }
}
