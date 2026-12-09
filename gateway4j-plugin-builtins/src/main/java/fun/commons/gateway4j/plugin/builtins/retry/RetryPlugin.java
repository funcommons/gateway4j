package fun.commons.gateway4j.plugin.builtins.retry;

import fun.commons.gateway4j.common.util.JsonUtils;
import fun.commons.gateway4j.common.constant.GatewayConstants;
import fun.commons.gateway4j.plugin.api.AbstractGatewayPlugin;
import fun.commons.gateway4j.plugin.api.DefaultPluginContext;
import fun.commons.gateway4j.plugin.api.GatewayPlugin;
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
import reactor.util.retry.Retry;

import java.time.Duration;
import java.util.List;

/**
 * 重试插件。S23-B2 单链洋葱模型下 {@code retryWhen} 算子包住 {@code chain.execute}
 * 的整条下游（含真转发）：前置段武装算子（带体请求不武装），后置段在每次重试前复位
 * 路由状态并记日志、重试耗尽时抛出最后一次失败——效果横跨前后两段。
 *
 * <p><b>phase = AROUND（S23-B5 口径对齐）</b>：{@code phase()} 自单链化起只是描述性
 * 元数据（不参与排序，ADR-022），必须如实标注效果所在段——与管理端静态目录
 * （stages=["PRE","POST"]）及运行态目录（Redis gateway4j:plugin:runtime，由 phase()
 * 推导 stages）一致。</p>
 */
public class RetryPlugin extends AbstractGatewayPlugin {

    private static final Logger log = LoggerFactory.getLogger(RetryPlugin.class);

    /**
     * SCG {@code ServerWebExchangeUtils} 路由状态 attr 键（4.3 起经 {@code qualify}
     * 加类名前缀，逐字面量对齐——builtins 无 SCG 依赖不能引常量，改名即静默断链，
     * 升级 SCG 时必须复核；gateway-boot 的 RetryPluginAttrKeysPinTest 把这四个字面量
     * 与 SCG 常量反射比对，键名漂移即红）。
     */
    private static final String GATEWAY_ALREADY_ROUTED_ATTR =
            "org.springframework.cloud.gateway.support.ServerWebExchangeUtils.gatewayAlreadyRouted";
    private static final String CLIENT_RESPONSE_CONN_ATTR =
            "org.springframework.cloud.gateway.support.ServerWebExchangeUtils.gatewayClientResponseConnection";
    private static final String CLIENT_RESPONSE_ATTR =
            "org.springframework.cloud.gateway.support.ServerWebExchangeUtils.gatewayClientResponse";
    private static final String CLIENT_RESPONSE_HEADER_NAMES_ATTR =
            "org.springframework.cloud.gateway.support.ServerWebExchangeUtils.gatewayClientResponseHeaderNames";

    private volatile RetryPluginConfig config;

    public RetryPlugin() {
        // phase = AROUND（描述性元数据，见类 javadoc S23-B5）；order 9 决定链上位置
        super(BuiltinPluginConstants.RETRY, "重试插件", GatewayPlugin.PHASE_AROUND, 9);
    }

    /**
     * S23-B2 洋葱模型：重试算子包住 {@code chain.execute} 的整条下游（含真转发）——
     * 对上游故障可达（F4 修正）。带体请求（POST/PUT 等）不武装重试（见
     * {@link #requestHasBody}）——官方 Retry 同款约束（{@code cacheBody} 默认 false、
     * 默认只重试 GET），带体重试在没有缓存体机制时必然发出残缺的第二次请求。
     *
     * <p>S24 位置模型（ADR-023）：无连接资源类——只迁读点，全部重试参数（retryCount /
     * strategy / backoff / failover / retryStatusCodes）按<b>生效配置</b>行事；{@code cfg}
     * 在入口捕获并穿透重试闭包（重订阅时读的是捕获值，不回读实例字段）。旧签名退回
     * 定义配置兜底。</p>
     */
    @Override
    public Mono<Void> execute(PluginContext ctx, PluginChain chain) {
        RetryPluginConfig cfg = PluginConfigs.get(ctx, RetryPluginConfig.class, () -> config);
        ServerWebExchange exchange = ctx.exchange();
        if (cfg == null || cfg.getRetryCount() <= 0 || requestHasBody(exchange)) {
            return chain.execute(exchange);
        }

        String strategy = cfg.getStrategy() != null ? cfg.getStrategy().toUpperCase(java.util.Locale.ROOT) : "FIXED";

        return switch (strategy) {
            case "EXPONENTIAL" -> executeWithExponentialBackoff(exchange, chain, cfg);
            case "FAILOVER" -> executeWithFailover(exchange, chain, cfg);
            default -> executeWithFixedRetry(exchange, chain, cfg);
        };
    }

    /** 旧签名：无配置 ctx → 兜底定义配置（既有单测 / 第三方调用方语义不变）。 */
    @Override
    public Mono<Void> execute(ServerWebExchange exchange, PluginChain chain) {
        return execute(new DefaultPluginContext(exchange), chain);
    }

    @Override
    public void onConfigChange(PluginConfig pluginConfig) {
        this.config = JsonUtils.parseObject(pluginConfig.config(), RetryPluginConfig.class);
    }

    /**
     * S23-B2 洋葱模型下重试算子包住真转发：SCG NettyRoutingFilter 第一次尝试就会把
     * {@code gateway_already_routed} 标记与 Netty 连接状态属性写进 exchange attributes
     * （跨重订阅共享）——不清掉的话后续尝试会被 {@code isAlreadyRouted} 守卫跳过路由，
     * 直接落成 200 + 空 body（实测）。每次尝试前复位，语义与 SCG 官方 Retry filter 的
     * {@code reset} 对齐（dispose 连接 + 摘 {@code gatewayAlreadyRouted} + 摘上一轮
     * 已复制到下游 response 的上游响应头）。
     *
     * <p>属性名是 SCG {@code ServerWebExchangeUtils} 常量的字面量（builtins 无 SCG
     * 依赖，字符串对齐；改名即断链，键名漂移由 gateway-boot 的 RetryPluginAttrKeysPinTest
     * 反射比对钉住）。连接 dispose 不走反射：SCG 放进来的是 {@code reactor.netty.Connection}，
     * 它经 {@code DisposableChannel} 继承 {@code reactor.core.Disposable}（builtins 的
     * compile classpath 已有 reactor-core），instanceof 后直接 dispose。</p>
     */
    private static void resetRoutedState(ServerWebExchange exchange) {
        // 上一次尝试的 Netty 连接可能还挂在 exchange 上（池中脏连接、对端未回话）——
        // SCG 官方 Retry filter 同款处置：先 dispose 再摘属性。dispose 幂等（连接已关闭
        // 时 no-op），连接缺失（如转发在连上之前就失败）时直接跳过。
        Object connection = exchange.getAttributes().get(CLIENT_RESPONSE_CONN_ATTR);
        if (connection instanceof reactor.core.Disposable disposable) {
            disposable.dispose();
        }
        // 官方 reset 同款：摘掉上一轮已 addAll 到下游 response 的上游响应头——
        // NettyRoutingFilter 的头复制是 addAll（追加），不复位的话重试成功后
        // Content-Type 等头会成双份。
        Object headerNames = exchange.getAttributes().get(CLIENT_RESPONSE_HEADER_NAMES_ATTR);
        if (headerNames instanceof java.util.Set<?> names) {
            for (Object name : names) {
                if (name instanceof String header) {
                    exchange.getResponse().getHeaders().remove(header);
                }
            }
        }
        exchange.getAttributes().remove(GATEWAY_ALREADY_ROUTED_ATTR);
        exchange.getAttributes().remove(CLIENT_RESPONSE_CONN_ATTR);
        exchange.getAttributes().remove(CLIENT_RESPONSE_ATTR);
        exchange.getAttributes().remove(CLIENT_RESPONSE_HEADER_NAMES_ATTR);
    }

    /**
     * 请求带体时不得武装重试算子（S23-B2 复核结论）：SCG 官方 Retry filter 对带体请求
     * 的做法是 {@code cacheBody=true}（默认 false，且默认只重试 GET）——请求体 publisher
     * （socket receive）不可重订阅，第一次尝试已消费/占用后，第二次尝试要么报
     * 「Only one connection receive subscriber allowed」、要么发出<b>空/残缺 body</b> 的
     * 错误请求到上游（数据正确性雷）。本插件不引入缓存体机制（那是官方
     * {@code AdaptCachedBody} 一族的能力，属新配置键，留待裁决），带体请求一律单次委派。
     */
    private boolean requestHasBody(ServerWebExchange exchange) {
        String contentLength = exchange.getRequest().getHeaders().getFirst("Content-Length");
        if (contentLength != null && !contentLength.isBlank()) {
            try {
                if (Long.parseLong(contentLength.trim()) > 0) {
                    return true;
                }
            } catch (NumberFormatException ignored) {
                // 非法 Content-Length 按有体处理（保守不重试）
                return true;
            }
        }
        String transferEncoding = exchange.getRequest().getHeaders().getFirst("Transfer-Encoding");
        return transferEncoding != null && transferEncoding.toLowerCase(java.util.Locale.ROOT).contains("chunked");
    }

    private Mono<Void> executeWithFixedRetry(ServerWebExchange exchange, PluginChain chain, RetryPluginConfig cfg) {
        Duration fixedDelay = cfg.getWaitDurationMs() != null
                ? Duration.ofMillis(cfg.getWaitDurationMs()) : Duration.ofMillis(100);

        return chain.execute(exchange)
                .retryWhen(Retry.fixedDelay(cfg.getRetryCount(), fixedDelay)
                        .filter(error -> shouldRetry(error, cfg))
                        .doBeforeRetry(signal -> {
                            resetRoutedState(exchange);
                            log.debug("Retry attempt {} for path {}",
                                    signal.totalRetries() + 1,
                                    exchange.getRequest().getPath().value());
                        })
                        .onRetryExhaustedThrow((spec, signal) -> {
                            log.warn("Retry exhausted after {} attempts for path {}",
                                    signal.totalRetries(),
                                    exchange.getRequest().getPath().value());
                            return signal.failure();
                        }));
    }

    private Mono<Void> executeWithExponentialBackoff(ServerWebExchange exchange, PluginChain chain, RetryPluginConfig cfg) {
        Duration initialDelay = cfg.getWaitDurationMs() != null
                ? Duration.ofMillis(cfg.getWaitDurationMs()) : Duration.ofMillis(100);
        double multiplier = cfg.getMultiplier() != null ? cfg.getMultiplier() : 2.0;
        Duration maxDelay = cfg.getMaxWaitDurationMs() != null
                ? Duration.ofMillis(cfg.getMaxWaitDurationMs()) : Duration.ofSeconds(10);

        return chain.execute(exchange)
                .retryWhen(Retry.backoff(cfg.getRetryCount(), initialDelay)
                        .maxBackoff(maxDelay)
                        .multiplier(multiplier)
                        .filter(error -> shouldRetry(error, cfg))
                        .doBeforeRetry(signal -> {
                            resetRoutedState(exchange);
                            log.debug("Exponential retry attempt {} for path {}",
                                    signal.totalRetries() + 1,
                                    exchange.getRequest().getPath().value());
                        })
                        .onRetryExhaustedThrow((spec, signal) -> {
                            log.warn("Exponential retry exhausted after {} attempts for path {}",
                                    signal.totalRetries(),
                                    exchange.getRequest().getPath().value());
                            return signal.failure();
                        }));
    }

    private Mono<Void> executeWithFailover(ServerWebExchange exchange, PluginChain chain, RetryPluginConfig cfg) {
        if (cfg.getFailoverUpstream() == null || cfg.getFailoverUpstream().isEmpty()) {
            return executeWithFixedRetry(exchange, chain, cfg);
        }

        Duration fixedDelay = cfg.getWaitDurationMs() != null
                ? Duration.ofMillis(cfg.getWaitDurationMs()) : Duration.ofMillis(100);

        return chain.execute(exchange)
                .retryWhen(Retry.fixedDelay(cfg.getRetryCount(), fixedDelay)
                        .filter(error -> shouldRetry(error, cfg))
                        .doBeforeRetry(signal -> {
                            resetRoutedState(exchange);
                            if (signal.totalRetries() >= 1) {
                                log.debug("Failover: switching to upstream {} for path {}",
                                        cfg.getFailoverUpstream(),
                                        exchange.getRequest().getPath().value());
                                exchange.getAttributes().put(
                                        GatewayConstants.PLUGIN_CONTEXT_PREFIX + "failover_upstream",
                                        cfg.getFailoverUpstream());
                            }
                        }));
    }

    private boolean shouldRetry(Throwable error, RetryPluginConfig cfg) {
        if (error instanceof java.net.ConnectException) return true;
        if (error instanceof java.util.concurrent.TimeoutException) return true;
        if (error instanceof java.io.IOException) return true;

        List<Integer> retryCodes = cfg.getRetryStatusCodes();
        if (retryCodes != null && !retryCodes.isEmpty()) {
            String message = error.getMessage();
            if (message != null) {
                for (int code : retryCodes) {
                    if (message.contains(String.valueOf(code))) return true;
                }
            }
        }

        return false;
    }
}
