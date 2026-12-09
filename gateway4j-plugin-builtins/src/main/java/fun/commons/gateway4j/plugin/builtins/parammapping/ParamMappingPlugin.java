package fun.commons.gateway4j.plugin.builtins.parammapping;

import fun.commons.gateway4j.common.util.JsonUtils;
import com.jayway.jsonpath.DocumentContext;
import com.jayway.jsonpath.JsonPath;
import com.jayway.jsonpath.Option;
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
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.MediaType;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.util.LinkedHashMap;
import java.util.Map;

public class ParamMappingPlugin extends AbstractGatewayPlugin {

    private static final Logger log = LoggerFactory.getLogger(ParamMappingPlugin.class);
    private static final int MAX_BODY_SIZE = 1024 * 1024; // 1MB

    private volatile ParamMappingPluginConfig config;

    public ParamMappingPlugin() {
        super(BuiltinPluginConstants.PARAM_MAPPING, "参数映射插件", "PRE", 22);
    }

    /**
     * S24 位置模型（ADR-023）：引擎调用入口——增 / 删 / 改参数键按本链位置的<b>生效配置</b>
     * 行事（无配置 / 空白退回定义配置兜底）。{@code cfg} 在 execute 入口捕获并穿透体改写
     * 闭包（ADR-022：不回读实例字段）。
     */
    @Override
    public Mono<Void> execute(PluginContext ctx, PluginChain chain) {
        ParamMappingPluginConfig cfg = PluginConfigs.get(ctx, ParamMappingPluginConfig.class, () -> config);
        ServerWebExchange exchange = ctx.exchange();
        if (cfg == null) {
            return chain.execute(exchange);
        }

        MediaType contentType = exchange.getRequest().getHeaders().getContentType();
        if (contentType == null) {
            return chain.execute(exchange);
        }

        if (contentType.isCompatibleWith(MediaType.APPLICATION_JSON)) {
            return handleJson(exchange, chain, cfg);
        }

        if (contentType.isCompatibleWith(MediaType.APPLICATION_FORM_URLENCODED)) {
            return handleFormUrlencoded(exchange, chain, cfg);
        }

        return chain.execute(exchange);
    }

    /** 旧签名：无配置 ctx → 兜底定义配置（既有单测 / 第三方调用方语义不变）。 */
    @Override
    public Mono<Void> execute(ServerWebExchange exchange, PluginChain chain) {
        return execute(new DefaultPluginContext(exchange), chain);
    }

    private Mono<Void> handleJson(ServerWebExchange exchange, PluginChain chain, ParamMappingPluginConfig cfg) {
        if (!hasOperations(cfg)) {
            return chain.execute(exchange);
        }

        // S20-B3 CPD 提取：请求体改写骨架入 PluginBodySupport
        return PluginBodySupport.rewriteRequestBody(exchange, chain, body -> applyMappings(body, cfg), MAX_BODY_SIZE);
    }

    private Mono<Void> handleFormUrlencoded(ServerWebExchange exchange, PluginChain chain,
                                            ParamMappingPluginConfig cfg) {
        if (!hasOperations(cfg)) {
            return chain.execute(exchange);
        }

        // S20-B3 CPD 提取：请求体改写骨架入 PluginBodySupport
        return PluginBodySupport.rewriteRequestBody(exchange, chain, body -> applyFormMappings(body, cfg),
                MAX_BODY_SIZE);
    }

    /** 增 / 删 / 改任一键存在即有操作（两个 handler 共用，S24-B4 起 cfg 化后提取）。 */
    private boolean hasOperations(ParamMappingPluginConfig cfg) {
        return (cfg.getAddParameterKeys() != null && !cfg.getAddParameterKeys().isEmpty())
                || (cfg.getRemoveParameterKeys() != null && !cfg.getRemoveParameterKeys().isEmpty())
                || (cfg.getReplaceParameterKeys() != null && !cfg.getReplaceParameterKeys().isEmpty());
    }

    @Override
    public void onConfigChange(PluginConfig config) {
        this.config = JsonUtils.parseObject(config.config(), ParamMappingPluginConfig.class);
    }

    private String applyMappings(String jsonBody, ParamMappingPluginConfig cfg) {
        try {
            com.jayway.jsonpath.Configuration conf = com.jayway.jsonpath.Configuration.builder()
                    .options(Option.SUPPRESS_EXCEPTIONS)
                    .build();
            DocumentContext context = JsonPath.using(conf).parse(jsonBody);

            if (cfg.getAddParameterKeys() != null) {
                for (ParamMapInfo info : cfg.getAddParameterKeys()) {
                    String path = info.getPath() != null ? info.getPath() : "$";
                    context.put(path, info.getKey(), info.getValue());
                }
            }

            if (cfg.getReplaceParameterKeys() != null) {
                for (ParamMapInfo info : cfg.getReplaceParameterKeys()) {
                    String path = info.getPath() != null ? info.getPath() : "$";
                    context.renameKey(path, info.getKey(), info.getValue());
                }
            }

            if (cfg.getRemoveParameterKeys() != null) {
                for (String path : cfg.getRemoveParameterKeys()) {
                    context.delete(path);
                }
            }

            return context.jsonString();
        } catch (Exception e) {
            log.warn("Param mapping failed, passing through original body: {}", e.getMessage());
            return jsonBody;
        }
    }

    private String applyFormMappings(String formBody, ParamMappingPluginConfig cfg) {
        try {
            Map<String, String> params = new LinkedHashMap<>();
            if (!formBody.isEmpty()) {
                for (String pair : formBody.split("&")) {
                    String[] kv = pair.split("=", 2);
                    String key = URLDecoder.decode(kv[0], StandardCharsets.UTF_8);
                    String value = kv.length > 1 ? URLDecoder.decode(kv[1], StandardCharsets.UTF_8) : "";
                    params.put(key, value);
                }
            }

            if (cfg.getAddParameterKeys() != null) {
                for (ParamMapInfo info : cfg.getAddParameterKeys()) {
                    params.put(info.getKey(), info.getValue() != null ? info.getValue() : "");
                }
            }
            if (cfg.getReplaceParameterKeys() != null) {
                for (ParamMapInfo info : cfg.getReplaceParameterKeys()) {
                    String oldKey = info.getKey();
                    String newKey = info.getValue();
                    if (params.containsKey(oldKey) && newKey != null) {
                        String val = params.remove(oldKey);
                        params.put(newKey, val);
                    }
                }
            }
            if (cfg.getRemoveParameterKeys() != null) {
                for (String key : cfg.getRemoveParameterKeys()) {
                    params.remove(key);
                }
            }

            StringBuilder sb = new StringBuilder();
            for (Map.Entry<String, String> entry : params.entrySet()) {
                if (sb.length() > 0) sb.append("&");
                sb.append(URLEncoder.encode(entry.getKey(), StandardCharsets.UTF_8))
                        .append("=")
                        .append(URLEncoder.encode(entry.getValue(), StandardCharsets.UTF_8));
            }
            return sb.toString();
        } catch (Exception e) {
            log.warn("Form param mapping failed, passing through original body: {}", e.getMessage());
            return formBody;
        }
    }
}
