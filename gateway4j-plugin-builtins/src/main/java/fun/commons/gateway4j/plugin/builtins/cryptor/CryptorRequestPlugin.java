package fun.commons.gateway4j.plugin.builtins.cryptor;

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

import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;

public class CryptorRequestPlugin extends AbstractGatewayPlugin {

    private static final Logger log = LoggerFactory.getLogger(CryptorRequestPlugin.class);
    private static final int MAX_BODY_SIZE = 1024 * 1024;

    private volatile CryptorPluginConfig config;

    public CryptorRequestPlugin() {
        super(BuiltinPluginConstants.CRYPTOR_REQUEST, "请求加解密插件", "PRE", 23);
    }

    /**
     * S24 位置模型（ADR-023）：引擎调用入口——解密字段与密钥按本链位置的<b>生效配置</b>
     * 行事（无配置 / 空白退回定义配置兜底）。{@code cfg} 在 execute 入口捕获并穿透体改写
     * 闭包（ADR-022：不回读实例字段）。
     */
    @Override
    public Mono<Void> execute(PluginContext ctx, PluginChain chain) {
        CryptorPluginConfig cfg = PluginConfigs.get(ctx, CryptorPluginConfig.class, () -> config);
        ServerWebExchange exchange = ctx.exchange();
        if (cfg == null || cfg.getDecryptFields() == null || cfg.getDecryptFields().isEmpty()) {
            return chain.execute(exchange);
        }

        MediaType contentType = exchange.getRequest().getHeaders().getContentType();
        if (contentType == null || !contentType.isCompatibleWith(MediaType.APPLICATION_JSON)) {
            return chain.execute(exchange);
        }

        // S20-B3 CPD 提取：请求体改写骨架入 PluginBodySupport
        return PluginBodySupport.rewriteRequestBody(exchange, chain, body -> decryptFields(body, cfg), MAX_BODY_SIZE);
    }

    /** 旧签名：无配置 ctx → 兜底定义配置（既有单测 / 第三方调用方语义不变）。 */
    @Override
    public Mono<Void> execute(ServerWebExchange exchange, PluginChain chain) {
        return execute(new DefaultPluginContext(exchange), chain);
    }

    @Override
    public void onConfigChange(PluginConfig config) {
        this.config = JsonUtils.parseObject(config.config(), CryptorPluginConfig.class);
    }

    private String decryptFields(String jsonBody, CryptorPluginConfig cfg) {
        try {
            com.jayway.jsonpath.Configuration conf = com.jayway.jsonpath.Configuration.builder()
                    .options(Option.SUPPRESS_EXCEPTIONS)
                    .build();
            DocumentContext context = JsonPath.using(conf).parse(jsonBody);

            for (String fieldPath : cfg.getDecryptFields()) {
                Object value = context.read(fieldPath);
                if (value instanceof String strValue) {
                    String decrypted = decrypt(strValue, cfg);
                    if (decrypted != null) {
                        context.set(fieldPath, decrypted);
                    }
                }
            }
            return context.jsonString();
        } catch (Exception e) {
            log.warn("Request decrypt failed: {}", e.getMessage());
            return jsonBody;
        }
    }

    private String decrypt(String encrypted, CryptorPluginConfig cfg) {
        try {
            String algorithm = cfg.getAlgorithm() != null ? cfg.getAlgorithm() : "AES";
            SecretKeySpec keySpec = new SecretKeySpec(cfg.getSecretKey().getBytes(StandardCharsets.UTF_8), algorithm);
            Cipher cipher = Cipher.getInstance(algorithm);
            cipher.init(Cipher.DECRYPT_MODE, keySpec);
            byte[] decoded = Base64.getDecoder().decode(encrypted);
            byte[] decrypted = cipher.doFinal(decoded);
            return new String(decrypted, StandardCharsets.UTF_8);
        } catch (Exception e) {
            log.debug("Decrypt failed for field: {}", e.getMessage());
            return null;
        }
    }
}
