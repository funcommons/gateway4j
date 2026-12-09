package fun.commons.gateway4j.plugin.builtins.jwt;

import fun.commons.gateway4j.common.util.JsonUtils;
import com.auth0.jwt.JWT;
import com.auth0.jwt.JWTVerifier;
import com.auth0.jwt.algorithms.Algorithm;
import com.auth0.jwt.exceptions.JWTVerificationException;
import com.auth0.jwt.interfaces.Claim;
import com.auth0.jwt.interfaces.DecodedJWT;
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

import java.security.KeyFactory;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class JwtPlugin extends AbstractGatewayPlugin {

    private static final Logger log = LoggerFactory.getLogger(JwtPlugin.class);
    private static final String DEFAULT_TOKEN_HEADER = "Authorization";
    private static final String BEARER_PREFIX = "Bearer ";

    private volatile JwtPluginConfig config;

    public JwtPlugin() {
        super(BuiltinPluginConstants.JWT, "JWT认证插件", "PRE", 2);
    }

    /**
     * S24 位置模型（ADR-023）：引擎调用入口——按本链位置的生效配置行事
     * （{@link PluginConfigs#get}，无配置 / 空白退回 {@code onConfigChange} 推来的定义配置）。
     */
    @Override
    public Mono<Void> execute(PluginContext ctx, PluginChain chain) {
        JwtPluginConfig cfg = PluginConfigs.get(ctx, JwtPluginConfig.class, () -> config);
        ServerWebExchange exchange = ctx.exchange();
        if (cfg == null) {
            return chain.execute(exchange);
        }

        String algo = cfg.getAlgorithm() != null ? cfg.getAlgorithm().toUpperCase(java.util.Locale.ROOT) : "HS256";
        boolean isHmac = algo.startsWith("HS");
        boolean isAsymmetric = algo.startsWith("RS") || algo.startsWith("ES");
        if (isHmac && (cfg.getSecretKey() == null || cfg.getSecretKey().isEmpty())) {
            log.warn("JWT secretKey is not configured, rejecting request");
            exchange.getResponse().setStatusCode(HttpStatus.UNAUTHORIZED);
            return exchange.getResponse().setComplete();
        }
        if (isAsymmetric && (cfg.getPublicKey() == null || cfg.getPublicKey().isEmpty())) {
            log.warn("JWT publicKey is not configured for algorithm {}, rejecting request", algo);
            exchange.getResponse().setStatusCode(HttpStatus.UNAUTHORIZED);
            return exchange.getResponse().setComplete();
        }

        String token = resolveToken(exchange, cfg);
        if (token == null || token.isEmpty()) {
            log.warn("JWT token not found in request");
            exchange.getResponse().setStatusCode(HttpStatus.UNAUTHORIZED);
            return exchange.getResponse().setComplete();
        }

        Map<String, Object> claims = verifyAndParse(token, cfg);
        if (claims == null) {
            log.warn("JWT token verification failed");
            exchange.getResponse().setStatusCode(HttpStatus.UNAUTHORIZED);
            return exchange.getResponse().setComplete();
        }

        if (cfg.getConverter() != null && !cfg.getConverter().isEmpty()) {
            ServerWebExchange mutated = applyClaimToHeaders(exchange, claims, cfg);
            return chain.execute(mutated);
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
        this.config = JsonUtils.parseObject(config.config(), JwtPluginConfig.class);
    }

    private String resolveToken(ServerWebExchange exchange, JwtPluginConfig cfg) {
        String headerName = cfg.getTokenHeader() != null ? cfg.getTokenHeader() : DEFAULT_TOKEN_HEADER;

        String value = exchange.getRequest().getHeaders().getFirst(headerName);
        if (value == null && DEFAULT_TOKEN_HEADER.equals(headerName)) {
            value = exchange.getRequest().getHeaders().getFirst("token");
        }

        if (value == null) {
            return null;
        }

        if (value.startsWith(BEARER_PREFIX)) {
            return value.substring(BEARER_PREFIX.length()).trim();
        }
        return value.trim();
    }

    private Map<String, Object> verifyAndParse(String token, JwtPluginConfig cfg) {
        try {
            Algorithm algorithm = resolveAlgorithm(cfg);
            if (algorithm == null) {
                log.warn("JWT algorithm could not be resolved from config");
                return null;
            }
            JWTVerifier verifier = JWT.require(algorithm).build();
            verifier.verify(token);
            DecodedJWT jwt = JWT.decode(token);
            Map<String, Object> result = new HashMap<>();
            jwt.getClaims().forEach((key, claim) -> {
                if (claim.isNull()) return;
                Object value = extractClaimValue(claim);
                if (value != null) {
                    result.put(key, value);
                }
            });
            return result;
        } catch (JWTVerificationException e) {
            log.debug("JWT verification failed: {}", e.getMessage());
            return null;
        }
    }

    private Algorithm resolveAlgorithm(JwtPluginConfig cfg) {
        String algo = cfg.getAlgorithm() != null ? cfg.getAlgorithm().toUpperCase(java.util.Locale.ROOT) : "HS256";
        try {
            return switch (algo) {
                case "HS256" -> {
                    if (cfg.getSecretKey() == null || cfg.getSecretKey().isEmpty()) yield null;
                    yield Algorithm.HMAC256(cfg.getSecretKey());
                }
                case "HS384" -> {
                    if (cfg.getSecretKey() == null || cfg.getSecretKey().isEmpty()) yield null;
                    yield Algorithm.HMAC384(cfg.getSecretKey());
                }
                case "HS512" -> {
                    if (cfg.getSecretKey() == null || cfg.getSecretKey().isEmpty()) yield null;
                    yield Algorithm.HMAC512(cfg.getSecretKey());
                }
                case "RS256" -> Algorithm.RSA256(resolveRsaPublicKey(cfg), resolveRsaPrivateKey(cfg));
                case "RS384" -> Algorithm.RSA384(resolveRsaPublicKey(cfg), resolveRsaPrivateKey(cfg));
                case "RS512" -> Algorithm.RSA512(resolveRsaPublicKey(cfg), resolveRsaPrivateKey(cfg));
                case "ES256" -> Algorithm.ECDSA256(resolveEcPublicKey(cfg), resolveEcPrivateKey(cfg));
                case "ES384" -> Algorithm.ECDSA384(resolveEcPublicKey(cfg), resolveEcPrivateKey(cfg));
                case "ES512" -> Algorithm.ECDSA512(resolveEcPublicKey(cfg), resolveEcPrivateKey(cfg));
                default -> {
                    log.warn("Unsupported JWT algorithm: {}, falling back to HS256", algo);
                    if (cfg.getSecretKey() == null || cfg.getSecretKey().isEmpty()) yield null;
                    yield Algorithm.HMAC256(cfg.getSecretKey());
                }
            };
        } catch (Exception e) {
            log.warn("Failed to create JWT algorithm: {}", e.getMessage());
            return null;
        }
    }

    private RSAPublicKey resolveRsaPublicKey(JwtPluginConfig cfg) throws Exception {
        if (cfg.getPublicKey() == null || cfg.getPublicKey().isEmpty()) {
            throw new IllegalStateException("RSA public key not configured");
        }
        byte[] keyBytes = java.util.Base64.getDecoder().decode(cfg.getPublicKey());
        X509EncodedKeySpec spec = new X509EncodedKeySpec(keyBytes);
        return (RSAPublicKey) KeyFactory.getInstance("RSA").generatePublic(spec);
    }

    private RSAPrivateKey resolveRsaPrivateKey(JwtPluginConfig cfg) throws Exception {
        if (cfg.getSecretKey() == null || cfg.getSecretKey().isEmpty()) {
            return null;
        }
        byte[] keyBytes = java.util.Base64.getDecoder().decode(cfg.getSecretKey());
        PKCS8EncodedKeySpec spec = new PKCS8EncodedKeySpec(keyBytes);
        return (RSAPrivateKey) KeyFactory.getInstance("RSA").generatePrivate(spec);
    }

    private ECPublicKey resolveEcPublicKey(JwtPluginConfig cfg) throws Exception {
        if (cfg.getPublicKey() == null || cfg.getPublicKey().isEmpty()) {
            throw new IllegalStateException("EC public key not configured");
        }
        byte[] keyBytes = java.util.Base64.getDecoder().decode(cfg.getPublicKey());
        X509EncodedKeySpec spec = new X509EncodedKeySpec(keyBytes);
        return (ECPublicKey) KeyFactory.getInstance("EC").generatePublic(spec);
    }

    private ECPrivateKey resolveEcPrivateKey(JwtPluginConfig cfg) throws Exception {
        if (cfg.getSecretKey() == null || cfg.getSecretKey().isEmpty()) {
            return null;
        }
        byte[] keyBytes = java.util.Base64.getDecoder().decode(cfg.getSecretKey());
        PKCS8EncodedKeySpec spec = new PKCS8EncodedKeySpec(keyBytes);
        return (ECPrivateKey) KeyFactory.getInstance("EC").generatePrivate(spec);
    }

    private Object extractClaimValue(Claim claim) {
        try { return claim.asString(); } catch (Exception ignored) {}
        try { return claim.asInt(); } catch (Exception ignored) {}
        try { return claim.asLong(); } catch (Exception ignored) {}
        try { return claim.asDouble(); } catch (Exception ignored) {}
        try { return claim.asBoolean(); } catch (Exception ignored) {}
        try { return claim.asList(String.class); } catch (Exception ignored) {}
        try { return claim.asMap(); } catch (Exception ignored) {}
        return claim.toString();
    }

    @SuppressWarnings("unchecked")
    private ServerWebExchange applyClaimToHeaders(ServerWebExchange exchange, Map<String, Object> claims,
                                                  JwtPluginConfig cfg) {
        var requestBuilder = exchange.getRequest().mutate();
        for (JwtClaimConverter converter : cfg.getConverter()) {
            Object value = resolveNestedClaim(claims, converter.getJwtVal());
            if (value != null) {
                requestBuilder.header(converter.getHeaderVal(), String.valueOf(value));
            }
        }
        return exchange.mutate().request(requestBuilder.build()).build();
    }

    private Object resolveNestedClaim(Map<String, Object> claims, String path) {
        if (path == null || path.isEmpty()) return null;
        String[] parts = path.split("\\.");
        Object current = claims;
        for (String part : parts) {
            if (current instanceof Map<?, ?> map) {
                current = map.get(part);
            } else {
                return null;
            }
        }
        return current;
    }
}
