package fun.commons.gateway4j.plugin.builtins.metrics;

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
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.time.Duration;

/**
 * 指标采集插件（S23-B3 单链合并）。S23-B2 引擎换单链洋葱后，成对的
 * {@code metrics-post} 已无存在必要（旧 POST 实例在同一条链里以前置时机执行，
 * 「后置观测」的语义由洋葱后置段承担）——本类单实例一段洋葱：前置段计
 * {@code requests.total} 并记开始时间，转发完成后置段在<b>同一实例</b>上记录
 * 时延 / 最终状态 / 错误。指标名、标签口径、影子早退、转发失败标记读法
 * 与合并前完全一致（契约 §16.6 目标模型 8：观测类任一半启用即启用）。
 */
public class MetricsPlugin extends AbstractGatewayPlugin {

    private static final Logger log = LoggerFactory.getLogger(MetricsPlugin.class);

    /**
     * Set by the engine (PluginExecutionFilter) — the serving route's configured
     * path pattern (e.g. {@code /api/user/**}). Metric {@code path} tags prefer it
     * over the concrete request path: /v1/monitor/routes/status indexes meters by
     * the route's configured path, and per-pattern aggregation avoids unbounded
     * path-tag cardinality. Keep the literal in sync with the engine constant
     * ("gw4j:routePathPattern"); plugin-api cannot carry the shared key.
     */
    public static final String ROUTE_PATH_PATTERN_ATTR = "gw4j:routePathPattern";

    /**
     * Set by the engine at the FORWARD TERMINAL on a forward failure — the simple
     * name of the exception that failed the forward (e.g.
     * {@code AnnotatedConnectException}). The post-section counts it as a request
     * error even though the response status is not yet rendered. Keep the
     * literal in sync with the engine constant ("gw4j:forwardError").
     */
    public static final String FORWARD_ERROR_ATTR = "gw4j:forwardError";

    /**
     * Set by the engine beside {@link #FORWARD_ERROR_ATTR} on a forward failure —
     * an {@link Integer} HTTP status (502/504) mapped by the engine's
     * single-source classifier ({@code UpstreamFailure.classify}; unclassified
     * errors fall back to 502). The post-section tags the {@code request.latency}
     * timer with it: at that point the final status is not rendered onto the
     * response yet (the outermost {@code UpstreamErrorMappingFilter} writes
     * 502/504 only after the plugin chain has run). Keep the literal in sync
     * with the engine constant (GatewayConstants.FORWARD_STATUS_KEY,
     * "gw4j:forwardStatus"); plugin-api cannot carry the shared key.
     */
    public static final String FORWARD_STATUS_ATTR = "gw4j:forwardStatus";

    private volatile MetricsPluginConfig config;
    private volatile MeterRegistry meterRegistry;

    public MetricsPlugin() {
        super(BuiltinPluginConstants.METRICS, "指标采集插件", GatewayPlugin.PHASE_AROUND, 0);
    }

    public void setMeterRegistry(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
    }

    /**
     * S24 位置模型（ADR-023）：引擎调用入口——开关 / 前缀 / 计数项按本链位置的<b>生效配置</b>
     * 行事；生效配置空白 / 解析失败退回定义配置兜底（{@code this.config}，{@code onConfigChange}
     * 对 null / 坏 JSON 的缺省语义保留——fallback 为 null（实例未经 onConfigChange）时照旧
     * 直通）。{@code cfg} 在 execute 入口捕获并穿透洋葱后置段闭包（ADR-022）。
     */
    @Override
    public Mono<Void> execute(PluginContext ctx, PluginChain chain) {
        ServerWebExchange exchange = ctx.exchange();
        // S11a 影子请求早退（契约细则②）：admin 调试回放（X-Gw4j-Shadow 口令匹配，
        // 引擎置 gw4j:shadow attr）直通下游插件链，路由计数/时延/错误全部不记；
        // 早退只是跳过统计，LoggingPlugin 等其余插件照常执行（留痕是特性）。
        if (exchange.getAttribute(GatewayConstants.SHADOW_KEY) != null) {
            return chain.execute(exchange);
        }
        MetricsPluginConfig cfg = PluginConfigs.get(ctx, MetricsPluginConfig.class, () -> config);
        if (cfg == null || !cfg.isEnabled() || meterRegistry == null) {
            return chain.execute(exchange);
        }

        String prefix = cfg.getMetricsPrefix() != null ? cfg.getMetricsPrefix() : "gateway4j";

        // 前置段：请求数（委派前递增）+ 开始时间（单实例自己记，无 PRE/POST 兜底分支）
        if (cfg.isLogRequestCount()) {
            Counter.builder(prefix + ".requests.total")
                    .description("Total requests")
                    .tag("method", exchange.getRequest().getMethod().name())
                    .tag("path", metricPath(exchange))
                    .register(meterRegistry)
                    .increment();
        }
        long startNanos = System.nanoTime();

        // 洋葱后置段：成功与失败都记时延/错误——此刻响应状态已渲染（或转发失败标记在
        // 场，见 statusCodeTag 的 502/504 读法）
        return chain.execute(exchange)
                .doOnSuccess(v -> recordLatency(exchange, cfg, prefix, startNanos, null))
                .doOnError(err -> recordLatency(exchange, cfg, prefix, startNanos, err));
    }

    /** 旧签名：无配置 ctx → 兜底定义配置（既有单测 / 第三方调用方语义不变）。 */
    @Override
    public Mono<Void> execute(ServerWebExchange exchange, PluginChain chain) {
        return execute(new DefaultPluginContext(exchange), chain);
    }

    @Override
    public void onConfigChange(PluginConfig pluginConfig) {
        MetricsPluginConfig newConfig = null;
        try {
            newConfig = JsonUtils.parseObject(pluginConfig.config(), MetricsPluginConfig.class);
        } catch (Exception e) {
            log.warn("Failed to parse metrics plugin config (using defaults): {}", e.getMessage());
        }
        // null/blank config → defaults (enabled, prefix gateway4j, all counters on),
        // so a plain ENABLED gw_plugin row without config JSON already lights up the monitor dashboard.
        this.config = newConfig != null ? newConfig : new MetricsPluginConfig();
    }

    private void recordLatency(ServerWebExchange exchange, MetricsPluginConfig cfg, String prefix,
                               long startNanos, Throwable error) {
        long durationNanos = System.nanoTime() - startNanos;
        String path = metricPath(exchange);
        String method = exchange.getRequest().getMethod().name();

        boolean forwardFailed = exchange.getAttribute(FORWARD_ERROR_ATTR) != null;
        String statusCode = statusCodeTag(exchange, forwardFailed);
        HttpStatus status = exchange.getResponse().getStatusCode() instanceof HttpStatus hs ? hs : null;

        // S17-B1 D-1: the timer fires on BOTH outcomes — a forward failure (the
        // engine marked it via FORWARD_ERROR_ATTR) is recorded exactly like a
        // success, tagged with the engine-mapped 502/504, so failed traffic shows
        // up in the monitor's hit counts and status-code distribution.
        if (cfg.isLogLatency()) {
            Timer.builder(prefix + ".request.latency")
                    .description("Request latency")
                    .publishPercentiles(0.5, 0.95, 0.99)
                    .tag("method", method)
                    .tag("path", path)
                    .tag("status", statusCode)
                    .register(meterRegistry)
                    .record(Duration.ofNanos(durationNanos));
        }

        if (cfg.isLogErrorCount() && (error != null || forwardFailed
                || (status != null && status.is5xxServerError()))) {
            Counter.builder(prefix + ".requests.errors")
                    .description("Request errors")
                    .tag("method", method)
                    .tag("path", path)
                    .tag("status", statusCode)
                    .register(meterRegistry)
                    .increment();
        }
    }

    /**
     * S17-B1 D-1 状态标签口径。转发失败（引擎置 {@link #FORWARD_ERROR_ATTR}）时，
     * 最终状态由最外层 {@code UpstreamErrorMappingFilter} 在插件链之后才渲染，
     * 此刻响应上还没有——改取引擎按单一分类源给出的 {@link #FORWARD_STATUS_ATTR}
     * （502/504），缺失兜底 502（兼容旧引擎，也是未分类失败的安全默认值）。
     * 正常路径维持既有口径：status = 响应码，未渲染（半途失败等）时 "unknown"。
     */
    private String statusCodeTag(ServerWebExchange exchange, boolean forwardFailed) {
        if (forwardFailed) {
            Object mapped = exchange.getAttribute(FORWARD_STATUS_ATTR);
            return String.valueOf(mapped instanceof Integer mappedStatus && mappedStatus > 0
                    ? mappedStatus.intValue() : 502);
        }
        HttpStatus status = exchange.getResponse().getStatusCode() instanceof HttpStatus hs ? hs : null;
        return status != null ? String.valueOf(status.value()) : "unknown";
    }

    /**
     * Metric {@code path} tag: the serving route's configured path pattern when
     * the engine exposed one (preferred — matches the monitor dashboard's route
     * indexing), else the normalized concrete request path.
     */
    private String metricPath(ServerWebExchange exchange) {
        Object pattern = exchange.getAttribute(ROUTE_PATH_PATTERN_ATTR);
        return normalizePath(pattern instanceof String p && !p.isBlank() ? p : exchange.getRequest().getPath().value());
    }

    private String normalizePath(String path) {
        if (path == null) return "unknown";
        String normalized = path.replaceAll("/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}", "/{id}");
        normalized = normalized.replaceAll("/\\d+", "/{id}");
        if (normalized.length() > 100) {
            normalized = normalized.substring(0, 100);
        }
        return normalized;
    }
}
