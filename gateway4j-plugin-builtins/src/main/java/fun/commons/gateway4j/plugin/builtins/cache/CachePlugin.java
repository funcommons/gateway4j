package fun.commons.gateway4j.plugin.builtins.cache;

import fun.commons.gateway4j.common.util.JsonUtils;
import fun.commons.gateway4j.common.constant.GatewayConstants;
import fun.commons.gateway4j.plugin.api.AbstractGatewayPlugin;
import fun.commons.gateway4j.plugin.api.DefaultPluginContext;
import fun.commons.gateway4j.plugin.api.GatewayPlugin;
import fun.commons.gateway4j.plugin.api.PluginChain;
import fun.commons.gateway4j.plugin.api.PluginConfig;
import fun.commons.gateway4j.plugin.api.PluginContext;
import fun.commons.gateway4j.plugin.api.ResponseDecoration;
import fun.commons.gateway4j.plugin.builtins.BuiltinPluginConstants;
import fun.commons.gateway4j.plugin.builtins.common.BoundedResourcePool;
import fun.commons.gateway4j.plugin.builtins.common.PluginConfigs;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.core.io.buffer.DefaultDataBufferFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.http.server.reactive.ServerHttpResponseDecorator;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 缓存插件（S23-B3 单链合并 + 安全护栏）。S23-B2 引擎换单链洋葱后，成对的
 * {@code cache-post} 已无存在必要——本类单实例一段洋葱：前置查缓存（命中短路），
 * 未命中经晚绑定桥注册捕获装饰器并透传，转发产出的响应在写回时被聚合写入缓存。
 *
 * <p><b>安全护栏（S23-B3，缓存自本批起才真正会写入条目，护栏必须同票）</b>：</p>
 * <ul>
 *   <li>只缓存 {@code methods}（缺省 GET）——非可缓存方法直接透传不查不存；</li>
 *   <li>只缓存 {@code statusCodes}（缺省 200）的响应；</li>
 *   <li>cache key 默认带凭据指纹（{@code keyHeaders} 缺省 Authorization/Cookie——
 *       实际存在的头按「小写头名=值」排序拼接做 SHA-256 后追加 {@code #<hex>}，
 *       一个都没有则无后缀）：匿名请求共享、带凭据按凭据隔离；显式 {@code []}
 *       关闭身份隔离；</li>
 *   <li>{@code respectCacheHeaders}（缺省 true）：响应带 Set-Cookie，或
 *       Cache-Control 含 no-store/no-cache/private 时不写缓存；</li>
 *   <li>流式响应（{@code text/event-stream}）与非 Flux 体（如缓存命中回写）不聚合；</li>
 *   <li>本地模式 {@code maxEntries}（缺省 10000）条目上限：超出先清过期项，仍超则
 *       整体清空（旧实现本地 map 只增不删）。</li>
 * </ul>
 */
public class CachePlugin extends AbstractGatewayPlugin {

    private static final Logger log = LoggerFactory.getLogger(CachePlugin.class);
    private static final String CACHE_KEY_PREFIX = "gw4j:cache:";
    private static final String CACHE_HIT_ATTR = GatewayConstants.PLUGIN_CONTEXT_PREFIX + "cache_hit";
    private static final String CACHE_KEY_ATTR = GatewayConstants.PLUGIN_CONTEXT_PREFIX + "cache_key";

    /**
     * 每请求一次闸（exchange attribute）：重试算子重订阅下游时本插件 execute 会被再次
     * 调用——再注册一次工厂会让捕获装饰器叠加两层（缓存写入照常但聚合两次、白占内存）。
     * 同链不会出现两行同 plugin_id（S14-B4 已排除 GLOBAL 行进绑定），按插件类型命名不串行。
     */
    private static final String REGISTERED_ONCE_ATTR =
            GatewayConstants.PLUGIN_CONTEXT_PREFIX + "cacheCaptureRegistered";

    /** 流式内容类型：逐事件 flush 语义，聚合缓存会破坏 SSE 并占内存。 */
    private static final MediaType TEXT_EVENT_STREAM = MediaType.TEXT_EVENT_STREAM;

    private final Map<String, CachedResponse> localCache = new ConcurrentHashMap<>();
    private volatile CachePluginConfig config;
    private volatile StringRedisTemplate redisTemplate;

    public CachePlugin() {
        super(BuiltinPluginConstants.CACHE, "缓存插件", GatewayPlugin.PHASE_AROUND, 2);
    }

    public void setRedisTemplate(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    /**
     * S24 位置模型（ADR-023）：执行期取<b>生效配置</b>——条目键带生效配置串的稳定哈希后缀
     * （{@code @<sha256 前 16 位 hex>}），不同配置的位置互不共享条目（路由段覆盖了
     * {@code ttl} / {@code statusCodes} 的位置不会命中共享段的旧条目）。旧签名（无配置
     * ctx）无后缀 = 旧条目格式。{@code cfg} 在入口捕获并穿透捕获装饰器（ADR-022 后置段
     * 不回读实例字段）；本地存储仍一个类型一份，{@code maxEntries} 按当前位置 cfg 读。
     */
    @Override
    public Mono<Void> execute(PluginContext ctx, PluginChain chain) {
        CachePluginConfig cfg = PluginConfigs.get(ctx, CachePluginConfig.class, () -> config);
        ServerWebExchange exchange = ctx.exchange();
        if (cfg == null) {
            return chain.execute(exchange);
        }

        // 护栏①：只缓存允许的方法（缺省 GET）——其余直接透传，不查不存
        if (!cfg.getMethods().contains(exchange.getRequest().getMethod().name())) {
            return chain.execute(exchange);
        }

        // 生效配置串哈希后缀：位置路径才有（旧签名 = 无配置 ctx → 无后缀，旧格式兼容）
        String configJson = PluginConfigs.json(ctx);
        String configSuffix = configJson != null ? "@" + BoundedResourcePool.configHash(configJson) : "";
        String cacheKey = buildCacheKey(exchange, cfg, configSuffix);
        exchange.getAttributes().put(CACHE_KEY_ATTR, cacheKey);

        CachedResponse cached = resolveCachedResponse(cacheKey, cfg);
        if (cached != null && !cached.isExpired()) {
            log.debug("cache hit: key={}", cacheKey);
            exchange.getAttributes().put(CACHE_HIT_ATTR, Boolean.TRUE);
            return writeCachedResponse(exchange, cached);
        }

        log.debug("cache miss: key={}", cacheKey);
        // S23-B3：捕获装饰统一走晚绑定桥——经 ResponseDecoration.decorate 注册捕获工厂
        // （可叠加）并透传原 exchange；mutate().response() 结构上不可达（S11-4e）。
        // 重试重订阅经 REGISTERED_ONCE_ATTR 收口（只注册一次）。
        if (exchange.getAttributes().putIfAbsent(REGISTERED_ONCE_ATTR, Boolean.TRUE) == null) {
            ResponseDecoration.decorate(exchange, resp -> new CacheCaptureDecorator(resp, cacheKey, cfg));
        }
        return chain.execute(exchange);
    }

    /** 旧签名：无配置 ctx → 兜底定义配置（既有单测 / 第三方调用方语义不变，键无哈希后缀）。 */
    @Override
    public Mono<Void> execute(ServerWebExchange exchange, PluginChain chain) {
        return execute(new DefaultPluginContext(exchange), chain);
    }

    /**
     * S24 位置模型：只更新定义配置兜底，<b>不清缓存</b>——条目键按生效配置串哈希隔离，
     * 定义变更后旧条目自然成为孤儿（本地随 {@code maxEntries} 驱逐、Redis 随 TTL 到期），
     * 不做主动清理（契约 §16.7 目标模型 6 的 cache 例外口径）。
     */
    @Override
    public void onConfigChange(PluginConfig pluginConfig) {
        this.config = JsonUtils.parseObject(pluginConfig.config(), CachePluginConfig.class);
    }

    @Override
    public void onDestroy() {
        localCache.clear();
    }

    /**
     * cache key = {@code method:path?query} + 凭据指纹后缀 {@code #<sha256hex>} + 生效配置
     * 哈希后缀 {@code @<hash16>}（仅位置路径）：{@code keyHeaders} 里<b>实际存在</b>的头按
     * 「小写头名=值」排序拼接后做 SHA-256 hex——一个都没有（匿名请求）则不加凭据后缀
     * （匿名共享同一条目）；显式 {@code keyHeaders: []} 关闭身份隔离（所有请求共享）。
     * {@code cacheKeyTemplate} 保留字段，不实现。
     */
    private String buildCacheKey(ServerWebExchange exchange, CachePluginConfig cfg, String configSuffix) {
        String method = exchange.getRequest().getMethod().name();
        String path = exchange.getRequest().getPath().value();
        String query = exchange.getRequest().getURI().getRawQuery();
        String base = method + ":" + path + (query != null ? "?" + query : "");
        String fingerprint = credentialFingerprint(exchange.getRequest().getHeaders(), cfg.getKeyHeaders());
        String baseWithFingerprint = fingerprint.isEmpty() ? base : base + "#" + fingerprint;
        return baseWithFingerprint + configSuffix;
    }

    /** 凭据指纹：实际存在的 keyHeaders 按「小写头名=值」排序拼接 → SHA-256 hex。 */
    private static String credentialFingerprint(HttpHeaders headers, List<String> keyHeaders) {
        if (keyHeaders == null || keyHeaders.isEmpty()) {
            return "";
        }
        List<String> parts = new ArrayList<>();
        for (String name : keyHeaders) {
            if (name == null || name.isBlank()) {
                continue;
            }
            List<String> values = headers.get(name);
            if (values == null || values.isEmpty()) {
                continue;
            }
            parts.add(name.toLowerCase(Locale.ROOT) + "=" + String.join(",", values));
        }
        if (parts.isEmpty()) {
            return "";
        }
        Collections.sort(parts);
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(String.join(";", parts).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            // JVM 必有 SHA-256；理论不可达分支：降级为无凭据后缀（护栏退化为旧行为而非拒服务）
            log.warn("SHA-256 unavailable, cache key loses credential isolation: {}", e.getMessage());
            return "";
        }
    }

    private CachedResponse resolveCachedResponse(String cacheKey, CachePluginConfig cfg) {
        if (isDistributed(cfg)) {
            return getFromRedis(cacheKey);
        }
        return localCache.get(cacheKey);
    }

    private void storeCachedResponse(String cacheKey, CachedResponse response, CachePluginConfig cfg) {
        if (isDistributed(cfg)) {
            storeToRedis(cacheKey, response);
            return;
        }
        evictLocalIfNeeded(cfg);
        localCache.put(cacheKey, response);
    }

    /** 本地条目上限（护栏⑥）：上限按当前执行位置的生效配置读；超出先清过期项，仍超则整体清空。 */
    private void evictLocalIfNeeded(CachePluginConfig cfg) {
        int maxEntries = cfg.getMaxEntries();
        if (maxEntries <= 0 || localCache.size() < maxEntries) {
            return;
        }
        localCache.values().removeIf(CachedResponse::isExpired);
        if (localCache.size() >= maxEntries) {
            log.warn("Local cache reached maxEntries={} after expiry sweep — clearing all entries", maxEntries);
            localCache.clear();
        }
    }

    private boolean isDistributed(CachePluginConfig cfg) {
        return "DISTRIBUTED".equals(cfg.getMode()) && redisTemplate != null;
    }

    private CachedResponse getFromRedis(String cacheKey) {
        try {
            String redisKey = CACHE_KEY_PREFIX + cacheKey;
            String raw = redisTemplate.opsForValue().get(redisKey);
            if (raw == null) return null;

            // 第 5 段 = 响应头 JSON（S23-B3 F 步修复：缓存激活前 Redis 路径从未真正执行过，
            // 原格式只有 4 段、命中回写丢全部响应头——Content-Type 等对客户端解析至关重要）；
            // 4 段旧条目（无头）兼容读，随 TTL 过期自然淘汰。
            String[] parts = raw.split("\\|", 5);
            if (parts.length < 4) return null;

            long createdAt = Long.parseLong(parts[0]);
            int ttlSeconds = Integer.parseInt(parts[1]);
            int statusCode = Integer.parseInt(parts[2]);
            byte[] body = Base64.getDecoder().decode(parts[3]);

            HttpHeaders headers = new HttpHeaders();
            if (parts.length >= 5) {
                Map<String, List<String>> headerMap =
                        JsonUtils.parseObject(parts[4], Map.class);
                if (headerMap != null) {
                    headerMap.forEach(headers::put);
                }
            }
            return new CachedResponse(createdAt, ttlSeconds, body, headers, HttpStatus.valueOf(statusCode));
        } catch (Exception e) {
            log.debug("Redis cache read failed: {}", e.getMessage());
            return null;
        }
    }

    private void storeToRedis(String cacheKey, CachedResponse response) {
        try {
            String redisKey = CACHE_KEY_PREFIX + cacheKey;
            String headersJson = "[]";
            if (response.getHeaders() != null && !response.getHeaders().isEmpty()) {
                headersJson = JsonUtils.toJson(new LinkedHashMap<>(response.getHeaders()));
            }
            String encoded = response.getCreatedAt() + "|"
                    + response.getTtlSeconds() + "|"
                    + (response.getStatusCode() != null ? response.getStatusCode().value() : 200) + "|"
                    + Base64.getEncoder().encodeToString(response.getBody()) + "|"
                    + headersJson;
            redisTemplate.opsForValue().set(redisKey, encoded, java.time.Duration.ofSeconds(response.getTtlSeconds()));
        } catch (Exception e) {
            log.warn("Redis cache write failed: {}", e.getMessage());
        }
    }

    private Mono<Void> writeCachedResponse(ServerWebExchange exchange, CachedResponse cached) {
        if (cached.getStatusCode() != null) {
            exchange.getResponse().setStatusCode(cached.getStatusCode());
        }
        if (cached.getHeaders() != null && !cached.getHeaders().isEmpty()) {
            cached.getHeaders().forEach((name, values) -> values.forEach(v -> exchange.getResponse().getHeaders().add(name, v)));
        }
        byte[] body = cached.getBody();
        if (body != null && body.length > 0) {
            exchange.getResponse().getHeaders().setContentLength(body.length);
            DataBuffer buffer = new DefaultDataBufferFactory().wrap(body);
            return exchange.getResponse().writeWith(Mono.just(buffer));
        }
        return exchange.getResponse().setComplete();
    }

    /**
     * 捕获装饰器（晚绑定桥工厂形态）：只在「响应可缓存」时聚合写回体并写入缓存——
     * 状态码 ∈ {@code statusCodes}、（respectCacheHeaders 时）头允许缓存、体是 Flux、
     * 非流式（text/event-stream 不聚合）。其余一律原 publisher 透传。
     */
    private class CacheCaptureDecorator extends ServerHttpResponseDecorator {

        private final String cacheKey;
        /** execute 入口捕获的生效配置（ADR-022：后置段不回读实例字段）。 */
        private final CachePluginConfig cfg;

        CacheCaptureDecorator(ServerHttpResponse delegate, String cacheKey, CachePluginConfig cfg) {
            super(delegate);
            this.cacheKey = cacheKey;
            this.cfg = cfg;
        }

        @Override
        public Mono<Void> writeWith(org.reactivestreams.Publisher<? extends DataBuffer> body) {
            // 非 Flux 体（如缓存命中回写的 Mono）原样透传
            if (!(body instanceof Flux<? extends DataBuffer> flux) || !isCacheableResponse()) {
                return super.writeWith(body);
            }
            // S23-B3 F 步内存纪律（与 PluginBodySupport.transformResponseBody 同款）：
            // 源 buffer 是 SCG 写回链（connection.inbound().receive().retain()）交给消费方的
            // Netty 池化内存——聚合路径读完即 release，不释放等于每个缓存未命中请求泄漏一份
            // 响应体；release 先于聚合拼接（读出字节已是拷贝），取消路径经 doOnDiscard 兜底。
            return super.writeWith(flux.reduce(new byte[0],
                            (acc, buf) -> {
                                try {
                                    byte[] bytes = new byte[buf.readableByteCount()];
                                    buf.read(bytes);
                                    return concat(acc, bytes);
                                } finally {
                                    DataBufferUtils.release(buf);
                                }
                            })

                    .doOnNext(bodyBytes -> {
                        if (bodyBytes.length <= cfg.getMaxBodySize()) {
                            int ttl = cfg.getTtlSeconds();
                            HttpStatus status = getStatusCode() instanceof HttpStatus hs ? hs : HttpStatus.OK;
                            HttpHeaders headers = new HttpHeaders();
                            getHeaders().forEach((name, values) -> {
                                if (!"content-length".equalsIgnoreCase(name) && !"transfer-encoding".equalsIgnoreCase(name)) {
                                    headers.addAll(name, values);
                                }
                            });
                            CachedResponse cached = new CachedResponse(
                                    System.currentTimeMillis(), ttl, bodyBytes, headers, status);
                            storeCachedResponse(cacheKey, cached, cfg);
                            log.debug("cache store: key={}, size={}bytes", cacheKey, bodyBytes.length);
                        }
                    })
                    .map(bodyBytes -> new DefaultDataBufferFactory().wrap(bodyBytes)));
        }

        /** 写回时刻的可缓存判定：状态码闸 + 头闸（Set-Cookie / Cache-Control）+ 非流式。 */
        private boolean isCacheableResponse() {
            org.springframework.http.HttpStatusCode status = getStatusCode();
            if (status == null || !cfg.getStatusCodes().contains(status.value())) {
                return false;
            }
            MediaType contentType = getHeaders().getContentType();
            if (contentType != null && contentType.isCompatibleWith(TEXT_EVENT_STREAM)) {
                return false;
            }
            return !cfg.isRespectCacheHeaders() || responseHeadersAllowCaching(getHeaders());
        }

        /** 头闸：Set-Cookie 在场，或 Cache-Control 含 no-store/no-cache/private → 不可缓存。 */
        private boolean responseHeadersAllowCaching(HttpHeaders headers) {
            if (!headers.getOrEmpty(HttpHeaders.SET_COOKIE).isEmpty()) {
                return false;
            }
            for (String value : headers.getOrEmpty(HttpHeaders.CACHE_CONTROL)) {
                String lower = value.toLowerCase(Locale.ROOT);
                if (lower.contains("no-store") || lower.contains("no-cache") || lower.contains("private")) {
                    return false;
                }
            }
            return true;
        }

        private byte[] concat(byte[] a, byte[] b) {
            byte[] result = new byte[a.length + b.length];
            System.arraycopy(a, 0, result, 0, a.length);
            System.arraycopy(b, 0, result, a.length, b.length);
            return result;
        }
    }
}
