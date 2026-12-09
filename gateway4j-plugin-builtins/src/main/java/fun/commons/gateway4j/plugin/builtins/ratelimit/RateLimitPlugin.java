package fun.commons.gateway4j.plugin.builtins.ratelimit;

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
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.net.InetSocketAddress;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 限流插件（S24-B5 位置模型，ADR-023）：令牌桶与分布式 Redis 键都带生效配置的
 * {@code limit} / {@code periodMs}（及既有 dimension）——不同配置的位置互不借桶
 * （桶参数首建即定，共享键会让严格配置「借走」宽松配置的余量）。桶池有界（64，
 * 超限告警 + 逐出最旧；逐出的桶重建即满额重置，等同一次桶轮换）。
 */
public class RateLimitPlugin extends AbstractGatewayPlugin {

    private static final Logger log = LoggerFactory.getLogger(RateLimitPlugin.class);

    private static final String LUA_SCRIPT = """
            local key = KEYS[1]
            local limit = tonumber(ARGV[1])
            local period = tonumber(ARGV[2])
            local current = tonumber(redis.call('get', key) or '0')
            if current >= limit then
                return 0
            end
            redis.call('incr', key)
            if current == 0 then
                redis.call('pexpire', key, period)
            end
            return 1
            """;

    private volatile RateLimitPluginConfig config;
    /** 本地令牌桶池：键 = dimension 键 + {@code @limit:periodMs}（生效配置），上限 64。 */
    private final BoundedResourcePool<TokenBucket> buckets =
            new BoundedResourcePool<>(64, bucket -> {
                // 令牌桶无需关闭资源；逐出即重建满额桶（等同一次桶轮换），no-op 回收
            });
    private volatile StringRedisTemplate redisTemplate;

    public RateLimitPlugin() {
        super(BuiltinPluginConstants.RATE_LIMITER, "限流插件", "PRE", 3);
    }

    public void setRedisTemplate(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    /** S24 位置模型：执行期取生效配置（限流参数按本链位置行事）；旧签名退回定义配置。 */
    @Override
    public Mono<Void> execute(PluginContext ctx, PluginChain chain) {
        RateLimitPluginConfig cfg = PluginConfigs.get(ctx, RateLimitPluginConfig.class, () -> config);
        ServerWebExchange exchange = ctx.exchange();
        if (cfg == null || cfg.getLimit() <= 0) {
            return chain.execute(exchange);
        }

        String key = resolveKey(exchange, cfg);

        if (cfg.getMode() != null && "DISTRIBUTED".equals(cfg.getMode()) && redisTemplate != null) {
            return distributedLimit(exchange, chain, key, cfg);
        }

        return localLimit(exchange, chain, key, cfg);
    }

    /** 旧签名：无配置 ctx → 兜底定义配置（既有单测 / 第三方调用方语义不变）。 */
    @Override
    public Mono<Void> execute(ServerWebExchange exchange, PluginChain chain) {
        return execute(new DefaultPluginContext(exchange), chain);
    }

    /** 桶键 = dimension 键 + {@code @limit:periodMs}：不同配置的位置互不借桶。 */
    private String bucketKey(String dimensionKey, RateLimitPluginConfig cfg) {
        long periodMs = cfg.getPeriodMs() != null ? cfg.getPeriodMs() : 1000;
        return dimensionKey + "@" + cfg.getLimit() + ":" + periodMs;
    }

    private Mono<Void> localLimit(ServerWebExchange exchange, PluginChain chain,
                                  String dimensionKey, RateLimitPluginConfig cfg) {
        long periodMs = cfg.getPeriodMs() != null ? cfg.getPeriodMs() : 1000;
        TokenBucket bucket = buckets.getOrCreate(bucketKey(dimensionKey, cfg),
                k -> new TokenBucket(cfg.getLimit(), periodMs));

        if (!bucket.tryAcquire()) {
            log.warn("Rate limit exceeded for key: {}", dimensionKey);
            exchange.getResponse().setStatusCode(HttpStatus.TOO_MANY_REQUESTS);
            return exchange.getResponse().setComplete();
        }

        return chain.execute(exchange);
    }

    private Mono<Void> distributedLimit(ServerWebExchange exchange, PluginChain chain,
                                        String dimensionKey, RateLimitPluginConfig cfg) {
        String redisKey = "gateway4j:ratelimit:" + bucketKey(dimensionKey, cfg);
        long periodMs = cfg.getPeriodMs() != null ? cfg.getPeriodMs() : 1000;

        DefaultRedisScript<Long> script = new DefaultRedisScript<>(LUA_SCRIPT, Long.class);
        Long result = redisTemplate.execute(script,
                Collections.singletonList(redisKey),
                String.valueOf(cfg.getLimit()),
                String.valueOf(periodMs));

        if (result == null || result == 0) {
            log.warn("Distributed rate limit exceeded for key: {}", dimensionKey);
            exchange.getResponse().setStatusCode(HttpStatus.TOO_MANY_REQUESTS);
            return exchange.getResponse().setComplete();
        }

        return chain.execute(exchange);
    }

    @Override
    public void onConfigChange(PluginConfig config) {
        this.config = JsonUtils.parseObject(config.config(), RateLimitPluginConfig.class);
        // 定义变更 → 全部桶关闭重建（桶键带生效配置参数，旧键不再被建）
        this.buckets.closeAll();
    }

    @Override
    public void onDestroy() {
        this.buckets.closeAll();
    }

    private String resolveKey(ServerWebExchange exchange, RateLimitPluginConfig cfg) {
        if (cfg == null || cfg.getDimension() == null) {
            return "global";
        }
        return switch (cfg.getDimension()) {
            case "IP" -> resolveClientIp(exchange);
            case "ROUTE" -> exchange.getRequest().getPath().value();
            default -> "global";
        };
    }

    private String resolveClientIp(ServerWebExchange exchange) {
        InetSocketAddress remoteAddress = exchange.getRequest().getRemoteAddress();
        return remoteAddress != null ? remoteAddress.getAddress().getHostAddress() : "unknown";
    }

    static class TokenBucket {
        private final int maxTokens;
        private final long periodMs;
        private final AtomicLong available;
        private volatile long lastRefillTime;

        TokenBucket(int maxTokens, long periodMs) {
            this.maxTokens = maxTokens;
            this.periodMs = periodMs;
            this.available = new AtomicLong(maxTokens);
            this.lastRefillTime = System.currentTimeMillis();
        }

        boolean tryAcquire() {
            refill();
            while (true) {
                long current = available.get();
                if (current <= 0) {
                    return false;
                }
                if (available.compareAndSet(current, current - 1)) {
                    return true;
                }
            }
        }

        private void refill() {
            long now = System.currentTimeMillis();
            long elapsed = now - lastRefillTime;
            if (elapsed >= periodMs) {
                long periodsElapsed = elapsed / periodMs;
                long tokensToAdd = periodsElapsed * maxTokens;
                long current = available.get();
                long newTokens = Math.min(maxTokens, current + tokensToAdd);
                if (available.compareAndSet(current, newTokens)) {
                    lastRefillTime = now;
                }
            }
        }
    }
}
