package fun.commons.gateway4j.plugin.builtins.oauth2;

import fun.commons.gateway4j.common.util.JsonUtils;
import fun.commons.gateway4j.plugin.api.AbstractGatewayPlugin;
import fun.commons.gateway4j.plugin.api.DefaultPluginContext;
import fun.commons.gateway4j.plugin.api.PluginChain;
import fun.commons.gateway4j.plugin.api.PluginConfig;
import fun.commons.gateway4j.plugin.api.PluginContext;
import fun.commons.gateway4j.plugin.builtins.BuiltinPluginConstants;
import fun.commons.gateway4j.plugin.builtins.common.BoundedResourcePool;
import fun.commons.gateway4j.plugin.builtins.common.PluginConfigs;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;

/**
 * OAuth2 认证插件（S24-B5 位置模型，ADR-023）：WebClient 按生效配置串缓存（有界 LRU
 * 池，上限 64）——不同配置的位置各一份；定义变更（onConfigChange）→ 清空懒重建；
 * onDestroy 清空（WebClient 无需关闭，no-op 回收）。旧签名退回定义配置（键 = def）。
 */
public class OAuth2Plugin extends AbstractGatewayPlugin {

    private static final Logger log = LoggerFactory.getLogger(OAuth2Plugin.class);
    private static final String BEARER_PREFIX = "Bearer ";

    private volatile OAuth2PluginConfig config;
    /** WebClient 池：键 = 生效配置串哈希（旧签名 = def），上限 64。 */
    private final BoundedResourcePool<WebClient> webClients =
            new BoundedResourcePool<>(64, client -> {
                // WebClient 无需关闭资源；no-op
            });

    public OAuth2Plugin() {
        super(BuiltinPluginConstants.OAUTH2, "OAuth2认证插件", "PRE", 2);
    }

    /** S24 位置模型：执行期取生效配置；旧签名退回定义配置。 */
    @Override
    public Mono<Void> execute(PluginContext ctx, PluginChain chain) {
        OAuth2PluginConfig cfg = PluginConfigs.get(ctx, OAuth2PluginConfig.class, () -> config);
        ServerWebExchange exchange = ctx.exchange();
        if (cfg == null) {
            return chain.execute(exchange);
        }

        String configJson = PluginConfigs.json(ctx);
        String resourceKey = configJson != null ? BoundedResourcePool.configHash(configJson) : "def";

        String token = resolveToken(exchange, cfg);
        if (token == null || token.isEmpty()) {
            return redirectToAuthServer(exchange, cfg);
        }

        if (cfg.getTokenUri() != null && !cfg.getTokenUri().isEmpty()) {
            return validateToken(exchange, chain, token, cfg, resourceKey);
        }

        if (cfg.getUserInfoUri() != null && !cfg.getUserInfoUri().isEmpty()) {
            return fetchUserInfo(exchange, chain, token, cfg, resourceKey);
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
        this.config = JsonUtils.parseObject(config.config(), OAuth2PluginConfig.class);
        // 定义变更 → 清空 WebClient 池（懒重建；no-op 回收）
        this.webClients.closeAll();
    }

    @Override
    public void onDestroy() {
        this.webClients.closeAll();
    }

    private WebClient webClientFor(String resourceKey) {
        return webClients.getOrCreate(resourceKey, key -> WebClient.create());
    }

    private String resolveToken(ServerWebExchange exchange, OAuth2PluginConfig cfg) {
        if (cfg.getTokenHeader() != null) {
            String value = exchange.getRequest().getHeaders().getFirst(cfg.getTokenHeader());
            if (value != null) {
                if (value.startsWith(BEARER_PREFIX)) {
                    return value.substring(BEARER_PREFIX.length()).trim();
                }
                return value.trim();
            }
        }

        if (cfg.getTokenQuery() != null) {
            String value = exchange.getRequest().getQueryParams().getFirst(cfg.getTokenQuery());
            if (value != null) return value.trim();
        }

        String authHeader = exchange.getRequest().getHeaders().getFirst("Authorization");
        if (authHeader != null && authHeader.startsWith(BEARER_PREFIX)) {
            return authHeader.substring(BEARER_PREFIX.length()).trim();
        }

        return null;
    }

    private Mono<Void> validateToken(ServerWebExchange exchange, PluginChain chain, String token,
                                     OAuth2PluginConfig cfg, String resourceKey) {
        return introspectToken(token, cfg, resourceKey)
                .flatMap(response -> {
                    if (response == null) {
                        log.debug("OAuth2 token introspection returned null");
                        exchange.getResponse().setStatusCode(HttpStatus.UNAUTHORIZED);
                        return exchange.getResponse().setComplete();
                    }

                    Boolean active = (Boolean) response.get("active");
                    if (active == null || !active) {
                        log.debug("OAuth2 token is not active");
                        exchange.getResponse().setStatusCode(HttpStatus.UNAUTHORIZED);
                        return exchange.getResponse().setComplete();
                    }

                    injectUserHeaders(exchange, response);
                    return chain.execute(exchange);
                })
                .onErrorResume(Exception.class, e -> {
                    log.warn("OAuth2 token validation failed: {}", e.getMessage());
                    exchange.getResponse().setStatusCode(HttpStatus.UNAUTHORIZED);
                    return exchange.getResponse().setComplete();
                });
    }

    private Mono<Void> fetchUserInfo(ServerWebExchange exchange, PluginChain chain, String token,
                                     OAuth2PluginConfig cfg, String resourceKey) {
        return webClientFor(resourceKey).get()
                .uri(cfg.getUserInfoUri())
                .header(HttpHeaders.AUTHORIZATION, BEARER_PREFIX + token)
                .retrieve()
                .bodyToMono(new org.springframework.core.ParameterizedTypeReference<Map<String, Object>>() {})
                .flatMap(userInfo -> {
                    if (userInfo == null) {
                        exchange.getResponse().setStatusCode(HttpStatus.UNAUTHORIZED);
                        return exchange.getResponse().setComplete();
                    }
                    injectUserHeaders(exchange, userInfo);
                    return chain.execute(exchange);
                })
                .onErrorResume(Exception.class, e -> {
                    log.warn("OAuth2 user info fetch failed: {}", e.getMessage());
                    exchange.getResponse().setStatusCode(HttpStatus.UNAUTHORIZED);
                    return exchange.getResponse().setComplete();
                });
    }

    @SuppressWarnings("unchecked")
    private Mono<Map<String, Object>> introspectToken(String token, OAuth2PluginConfig cfg, String resourceKey) {
        String clientId = cfg.getClientId();
        String clientSecret = cfg.getClientSecret();

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
        if (clientId != null && clientSecret != null) {
            String credentials = Base64.getEncoder().encodeToString(
                    (clientId + ":" + clientSecret).getBytes(StandardCharsets.UTF_8));
            headers.set(HttpHeaders.AUTHORIZATION, "Basic " + credentials);
        }

        String body = "token=" + URLEncoder.encode(token, StandardCharsets.UTF_8);

        return webClientFor(resourceKey).post()
                .uri(cfg.getTokenUri())
                .headers(h -> h.addAll(headers))
                .bodyValue(body)
                .retrieve()
                .bodyToMono(new org.springframework.core.ParameterizedTypeReference<Map<String, Object>>() {});
    }

    @SuppressWarnings("unchecked")
    private void injectUserHeaders(ServerWebExchange exchange, Map<String, Object> userInfo) {
        var requestBuilder = exchange.getRequest().mutate();
        Object sub = userInfo.get("sub");
        if (sub != null) requestBuilder.header("X-User", String.valueOf(sub));
        Object username = userInfo.get("username");
        if (username == null) username = userInfo.get("preferred_username");
        if (username != null) requestBuilder.header("X-Username", String.valueOf(username));
        Object scope = userInfo.get("scope");
        if (scope != null) requestBuilder.header("X-OAuth2-Scope", String.valueOf(scope));
    }

    private Mono<Void> redirectToAuthServer(ServerWebExchange exchange, OAuth2PluginConfig cfg) {
        if (cfg.getAuthorizationUri() == null) {
            log.warn("OAuth2 authorization URI not configured, rejecting request");
            exchange.getResponse().setStatusCode(HttpStatus.UNAUTHORIZED);
            return exchange.getResponse().setComplete();
        }

        String callbackUrl = cfg.getRedirectUri();
        if (callbackUrl == null || callbackUrl.isEmpty()) {
            String scheme = exchange.getRequest().getURI().getScheme();
            String host = exchange.getRequest().getURI().getHost();
            int port = exchange.getRequest().getURI().getPort();
            callbackUrl = scheme + "://" + host + (port > 0 && port != 80 && port != 443 ? ":" + port : "") + "/oauth2/callback";
        }

        String state = java.util.UUID.randomUUID().toString();
        String redirectUri = cfg.getAuthorizationUri()
                + "?response_type=code"
                + "&client_id=" + URLEncoder.encode(cfg.getClientId() != null ? cfg.getClientId() : "", StandardCharsets.UTF_8)
                + "&redirect_uri=" + URLEncoder.encode(callbackUrl, StandardCharsets.UTF_8)
                + "&state=" + state;

        exchange.getResponse().setStatusCode(HttpStatus.FOUND);
        exchange.getResponse().getHeaders().setLocation(URI.create(redirectUri));
        return exchange.getResponse().setComplete();
    }
}
