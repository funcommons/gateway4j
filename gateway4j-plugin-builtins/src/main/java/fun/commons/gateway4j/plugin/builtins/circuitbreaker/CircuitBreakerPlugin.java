package fun.commons.gateway4j.plugin.builtins.circuitbreaker;

import fun.commons.gateway4j.common.util.JsonUtils;
import fun.commons.gateway4j.plugin.api.AbstractGatewayPlugin;
import fun.commons.gateway4j.plugin.api.DefaultPluginContext;
import fun.commons.gateway4j.plugin.api.GatewayPlugin;
import fun.commons.gateway4j.plugin.api.PluginChain;
import fun.commons.gateway4j.plugin.api.PluginConfig;
import fun.commons.gateway4j.plugin.api.PluginContext;
import fun.commons.gateway4j.plugin.builtins.BuiltinPluginConstants;
import fun.commons.gateway4j.plugin.builtins.common.BoundedResourcePool;
import fun.commons.gateway4j.plugin.builtins.common.PluginConfigs;
import fun.commons.gateway4j.common.constant.GatewayConstants;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.ratelimiter.RateLimiter;
import io.github.resilience4j.ratelimiter.RateLimiterConfig;
import io.github.resilience4j.ratelimiter.RateLimiterRegistry;
import io.github.resilience4j.ratelimiter.RequestNotPermitted;
import io.github.resilience4j.reactor.circuitbreaker.operator.CircuitBreakerOperator;
import io.github.resilience4j.reactor.ratelimiter.operator.RateLimiterOperator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.time.Duration;

/**
 * 熔断器插件。单链洋葱模型下熔断 / 限流算子包住 {@code chain.execute} 的整条下游
 * （含真转发）：前置段武装算子，后置段记录成功 / 失败并累计熔断计数、打开时直接拒绝
 * （503 / 429）——效果横跨前后两段。
 *
 * <p><b>phase = AROUND（S23-B5 口径对齐）</b>：{@code phase()} 自单链化起只是描述性
 * 元数据（不参与排序，ADR-022），必须如实标注效果所在段——与管理端静态目录
 * （stages=["PRE","POST"]）及运行态目录（Redis gateway4j:plugin:runtime，由 phase()
 * 推导 stages）一致。</p>
 */
public class CircuitBreakerPlugin extends AbstractGatewayPlugin {

    private static final Logger log = LoggerFactory.getLogger(CircuitBreakerPlugin.class);

    private volatile CircuitBreakerPluginConfig config;
    /** 熔断器池：键 = routeId + {@code #} + 生效配置串哈希（旧签名 = routeId#def），上限 64。 */
    private final BoundedResourcePool<CircuitBreaker> circuitBreakers =
            new BoundedResourcePool<>(64, CircuitBreaker::reset);
    /** 限流器池：键同上（RateLimiter 无需关闭，no-op 回收），上限 64。 */
    private final BoundedResourcePool<RateLimiter> rateLimiters =
            new BoundedResourcePool<>(64, rl -> {
                // resilience4j RateLimiter 无关闭资源；no-op
            });

    public CircuitBreakerPlugin() {
        // phase = AROUND（描述性元数据，见类 javadoc S23-B5）；order 10 决定链上位置
        super(BuiltinPluginConstants.CIRCUIT_BREAKER, "熔断器插件", GatewayPlugin.PHASE_AROUND, 10);
    }

    /**
     * S24 位置模型（ADR-023）：执行期取<b>生效配置</b>，注册表键 = routeId + 配置串哈希
     * ——不同配置的位置各有独立熔断 / 限流实例（参数首建即定）。旧签名退回定义配置
     * （键取 {@code def}，定义变更时同样全清）。
     */
    @Override
    public Mono<Void> execute(PluginContext ctx, PluginChain chain) {
        CircuitBreakerPluginConfig cfg = PluginConfigs.get(ctx, CircuitBreakerPluginConfig.class, () -> config);
        ServerWebExchange exchange = ctx.exchange();
        if (cfg == null) {
            return chain.execute(exchange);
        }

        String routeId = exchange.getAttribute(GatewayConstants.ROUTE_ID_KEY);
        String baseId = routeId != null ? routeId : "default";
        String configJson = PluginConfigs.json(ctx);
        String instanceId = baseId + "#" + (configJson != null ? BoundedResourcePool.configHash(configJson) : "def");

        if (Boolean.TRUE.equals(cfg.getCircuitEnable())) {
            return combined(exchange, chain, instanceId, cfg);
        }
        return rateLimiterOnly(exchange, chain, instanceId, cfg);
    }

    /** 旧签名：无配置 ctx → 兜底定义配置（既有单测 / 第三方调用方语义不变）。 */
    @Override
    public Mono<Void> execute(ServerWebExchange exchange, PluginChain chain) {
        return execute(new DefaultPluginContext(exchange), chain);
    }

    @Override
    public void onConfigChange(PluginConfig pluginConfig) {
        CircuitBreakerPluginConfig newConfig = JsonUtils.parseObject(pluginConfig.config(), CircuitBreakerPluginConfig.class);

        // 定义变更 → 全部实例关闭重建（reset 熔断状态 + 清空，懒重建）
        circuitBreakers.closeAll();
        rateLimiters.closeAll();

        this.config = newConfig;
    }

    @Override
    public void onDestroy() {
        circuitBreakers.closeAll();
        rateLimiters.closeAll();
    }

    void forceCircuitOpenForTest() {
        circuitBreakers.forEachValue(cb -> cb.transitionToOpenState());
    }

    private CircuitBreaker getOrCreateCircuitBreaker(String instanceId, CircuitBreakerPluginConfig cfg) {
        return circuitBreakers.getOrCreate(instanceId, id -> {
            CircuitBreakerConfig cbConfig = CircuitBreakerConfig.custom()
                    .failureRateThreshold(cfg.getFailureRateThreshold() != null ? cfg.getFailureRateThreshold() : 50)
                    .waitDurationInOpenState(Duration.ofMillis(cfg.getWaitDurationMs() != null ? cfg.getWaitDurationMs() : 60000))
                    .permittedNumberOfCallsInHalfOpenState(cfg.getPermittedCallsInHalfOpen() != null ? cfg.getPermittedCallsInHalfOpen() : 10)
                    .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
                    .slidingWindowSize(cfg.getSlidingWindowSize() != null ? cfg.getSlidingWindowSize() : 100)
                    .minimumNumberOfCalls(cfg.getMinimumNumberOfCalls() != null ? cfg.getMinimumNumberOfCalls() : 10)
                    .build();
            return CircuitBreakerRegistry.of(cbConfig).circuitBreaker("cb-" + id, cbConfig);
        });
    }

    private RateLimiter getOrCreateRateLimiter(String instanceId, CircuitBreakerPluginConfig cfg) {
        return rateLimiters.getOrCreate(instanceId, id -> {
            RateLimiterConfig rlConfig = RateLimiterConfig.custom()
                    .limitForPeriod(cfg.getLimitForPeriod() != null ? cfg.getLimitForPeriod() : 100)
                    .limitRefreshPeriod(Duration.ofMillis(cfg.getLimitRefreshPeriodMs() != null ? cfg.getLimitRefreshPeriodMs() : 1000))
                    .timeoutDuration(Duration.ofMillis(cfg.getTimeoutDurationMs() != null ? cfg.getTimeoutDurationMs() : 5000))
                    .build();
            return RateLimiterRegistry.of(rlConfig).rateLimiter("rl-" + id, rlConfig);
        });
    }

    private Mono<Void> combined(ServerWebExchange exchange, PluginChain chain,
                                String instanceId, CircuitBreakerPluginConfig cfg) {
        Mono<Void> result = chain.execute(exchange);

        // Rate limiter first so rate-limited requests don't pollute CB metrics
        RateLimiter rl = cfg.getLimitForPeriod() != null && cfg.getLimitForPeriod() > 0
                ? getOrCreateRateLimiter(instanceId, cfg) : null;
        if (rl != null) {
            result = result.transformDeferred(RateLimiterOperator.of(rl));
        }

        CircuitBreaker cb = getOrCreateCircuitBreaker(instanceId, cfg);
        result = result.transformDeferred(CircuitBreakerOperator.of(cb));

        return result.onErrorResume(CallNotPermittedException.class, e -> {
            log.warn("Circuit breaker open for {}, rejecting request", instanceId);
            exchange.getResponse().setStatusCode(HttpStatus.SERVICE_UNAVAILABLE);
            return exchange.getResponse().setComplete();
        }).onErrorResume(RequestNotPermitted.class, e -> {
            log.warn("Rate limit exceeded for {}", instanceId);
            exchange.getResponse().setStatusCode(HttpStatus.TOO_MANY_REQUESTS);
            return exchange.getResponse().setComplete();
        });
    }

    private Mono<Void> rateLimiterOnly(ServerWebExchange exchange, PluginChain chain,
                                       String instanceId, CircuitBreakerPluginConfig cfg) {
        if (cfg.getLimitForPeriod() == null || cfg.getLimitForPeriod() <= 0) {
            return chain.execute(exchange);
        }

        RateLimiter rl = getOrCreateRateLimiter(instanceId, cfg);
        return chain.execute(exchange)
                .transformDeferred(RateLimiterOperator.of(rl))
                .onErrorResume(RequestNotPermitted.class, e -> {
                    log.warn("Rate limit exceeded for {}", instanceId);
                    exchange.getResponse().setStatusCode(HttpStatus.TOO_MANY_REQUESTS);
                    return exchange.getResponse().setComplete();
                });
    }
}
