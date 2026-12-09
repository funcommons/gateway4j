package fun.commons.gateway4j.plugin.builtins.cryptor;

import fun.commons.gateway4j.common.util.JsonUtils;
import fun.commons.gateway4j.common.constant.GatewayConstants;
import com.jayway.jsonpath.DocumentContext;
import com.jayway.jsonpath.JsonPath;
import com.jayway.jsonpath.Option;
import fun.commons.gateway4j.plugin.api.AbstractGatewayPlugin;
import fun.commons.gateway4j.plugin.api.DefaultPluginContext;
import fun.commons.gateway4j.plugin.api.PluginChain;
import fun.commons.gateway4j.plugin.api.PluginConfig;
import fun.commons.gateway4j.plugin.api.PluginContext;
import fun.commons.gateway4j.plugin.api.ResponseDecoration;
import fun.commons.gateway4j.plugin.builtins.common.PluginBodySupport;
import fun.commons.gateway4j.plugin.builtins.common.PluginConfigs;
import fun.commons.gateway4j.plugin.builtins.BuiltinPluginConstants;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.http.server.reactive.ServerHttpResponseDecorator;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;

/**
 * 响应加解密插件（S23-B2 单链洋葱化）：响应<b>体</b>加密改写统一走晚绑定桥——
 * 经 {@link ResponseDecoration#decorate} 注册装饰工厂（可叠加）并<b>透传原
 * exchange</b>；{@code mutate().response()} 在本引擎任何相位都不可达（S11-4e），
 * 禁止再用。
 *
 * <p>S24 位置模型（ADR-023）：加密字段与密钥按本链位置的<b>生效配置</b>行事
 * （无配置 / 空白退回定义配置兜底）；{@code cfg} 在 execute 入口捕获进装饰器——
 * 写回时不再回读实例字段（ADR-022 洋葱后置段语义）。</p>
 */
public class CryptorResponsePlugin extends AbstractGatewayPlugin {

    private static final Logger log = LoggerFactory.getLogger(CryptorResponsePlugin.class);

    /**
     * 每请求一次闸（exchange attribute）：重试算子重订阅下游时本插件 execute 会被再次
     * 调用——再注册一次工厂会让写回链出现<b>两层加密装饰器</b>（第二层加密的输入是第一层
     * 的密文 → 客户端解一层得到的是密文）。同链不会出现两行同 plugin_id（S14-B4 已排除
     * GLOBAL 行进绑定），按插件类型命名不串行。
     */
    private static final String REGISTERED_ONCE_ATTR =
            GatewayConstants.PLUGIN_CONTEXT_PREFIX + "cryptorResponseRegistered";

    private volatile CryptorPluginConfig config;

    public CryptorResponsePlugin() {
        super(BuiltinPluginConstants.CRYPTOR_RESPONSE, "响应加解密插件", "POST", 23);
    }

    /**
     * S23-B2 单链洋葱化：响应<b>体</b>加密改写统一走晚绑定桥——经
     * {@link ResponseDecoration#decorate} 注册装饰工厂（可叠加）并<b>透传原
     * exchange</b>；{@code mutate().response()} 在本引擎任何相位都不可达（S11-4e），
     * 禁止再用。重试重订阅经 {@link #REGISTERED_ONCE_ATTR} 收口（只注册一次）。
     */
    @Override
    public Mono<Void> execute(PluginContext ctx, PluginChain chain) {
        CryptorPluginConfig cfg = PluginConfigs.get(ctx, CryptorPluginConfig.class, () -> config);
        ServerWebExchange exchange = ctx.exchange();
        if (cfg == null || cfg.getEncryptFields() == null || cfg.getEncryptFields().isEmpty()) {
            return chain.execute(exchange);
        }

        if (exchange.getAttributes().putIfAbsent(REGISTERED_ONCE_ATTR, Boolean.TRUE) == null) {
            ResponseDecoration.decorate(exchange, response -> new EncryptingDecorator(response, cfg));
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
        this.config = JsonUtils.parseObject(config.config(), CryptorPluginConfig.class);
    }

    private String encryptFields(String jsonBody, CryptorPluginConfig cfg) {
        try {
            com.jayway.jsonpath.Configuration conf = com.jayway.jsonpath.Configuration.builder()
                    .options(Option.SUPPRESS_EXCEPTIONS)
                    .build();
            DocumentContext context = JsonPath.using(conf).parse(jsonBody);

            for (String fieldPath : cfg.getEncryptFields()) {
                Object value = context.read(fieldPath);
                if (value instanceof String strValue) {
                    String encrypted = encrypt(strValue, cfg);
                    if (encrypted != null) {
                        context.set(fieldPath, encrypted);
                    }
                }
            }
            return context.jsonString();
        } catch (Exception e) {
            log.warn("Response encrypt failed: {}", e.getMessage());
            return jsonBody;
        }
    }

    private String encrypt(String plainText, CryptorPluginConfig cfg) {
        try {
            String algorithm = cfg.getAlgorithm() != null ? cfg.getAlgorithm() : "AES";
            SecretKeySpec keySpec = new SecretKeySpec(cfg.getSecretKey().getBytes(StandardCharsets.UTF_8), algorithm);
            Cipher cipher = Cipher.getInstance(algorithm);
            cipher.init(Cipher.ENCRYPT_MODE, keySpec);
            byte[] encrypted = cipher.doFinal(plainText.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(encrypted);
        } catch (Exception e) {
            log.debug("Encrypt failed for field: {}", e.getMessage());
            return null;
        }
    }

    private class EncryptingDecorator extends ServerHttpResponseDecorator {

        private final CryptorPluginConfig cfg;

        EncryptingDecorator(ServerHttpResponse delegate, CryptorPluginConfig cfg) {
            super(delegate);
            this.cfg = cfg;
        }

        @Override
        public Mono<Void> writeWith(org.reactivestreams.Publisher<? extends DataBuffer> body) {
            // S20-B3 CPD 提取：响应体装饰骨架入 PluginBodySupport
            return super.writeWith(PluginBodySupport.transformedBodyOrSame(body,
                    jsonBody -> encryptFields(jsonBody, cfg), getHeaders()));
        }
    }
}
