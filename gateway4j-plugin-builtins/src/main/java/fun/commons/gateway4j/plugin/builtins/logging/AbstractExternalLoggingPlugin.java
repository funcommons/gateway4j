package fun.commons.gateway4j.plugin.builtins.logging;

import fun.commons.gateway4j.common.constant.GatewayConstants;
import fun.commons.gateway4j.plugin.api.AbstractGatewayPlugin;
import fun.commons.gateway4j.plugin.api.DefaultPluginContext;
import fun.commons.gateway4j.plugin.api.PluginChain;
import fun.commons.gateway4j.plugin.api.PluginContext;
import fun.commons.gateway4j.plugin.builtins.common.PluginBodySupport;
import fun.commons.gateway4j.plugin.builtins.common.PluginConfigs;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 外部日志插件（Kafka / Elasticsearch）公共骨架（S23-B3 单链合并 + S24-B5 位置模型）：
 * 单实例一段洋葱——采样 / 启用判断按<b>当前链位置的生效配置</b>（定义 ‖ 位置覆盖浅合并；
 * 无配置 ctx 退回子类的定义配置兜底），转发完成（成功或失败）组装日志并
 * {@link #collectLog(ExternalLogConfig, Map)}（{@code cfg} 沿洋葱后置段闭包捕获，不回读
 * 实例字段，ADR-022）；失败请求也要采集（status 取不到给 null），采集异常吞并（fail-open，
 * 不阻断请求）。资源（Kafka 生产者 / ES 管道）由子类按生效配置串各建一份（契约 §16.7
 * 目标模型 6）。
 */
public abstract class AbstractExternalLoggingPlugin extends AbstractGatewayPlugin {

    private static final Logger log = LoggerFactory.getLogger(AbstractExternalLoggingPlugin.class);

    protected AbstractExternalLoggingPlugin(String pluginId, String pluginName, String phase, int order) {
        super(pluginId, pluginName, phase, order);
    }

    /** 取当前链位置的生效日志配置（子类经 {@link PluginConfigs#get} 解析，定义配置兜底）。 */
    protected abstract ExternalLogConfig getLogConfig(PluginContext ctx);

    /** 采集落点：{@code cfg} = execute 入口解析的生效配置（资源键 / topic / indexName 均由它定）。 */
    protected abstract void collectLog(ExternalLogConfig cfg, Map<String, Object> logData);

    @Override
    public Mono<Void> execute(PluginContext ctx, PluginChain chain) {
        ExternalLogConfig config = getLogConfig(ctx);
        ServerWebExchange exchange = ctx.exchange();
        if (config == null || !config.isEnabled()) {
            return chain.execute(exchange);
        }

        // Sampling check（按生效配置）
        Double sampleRate = config.getSampleRate();
        if (sampleRate != null && sampleRate < 1.0 && sampleRate > 0) {
            if (ThreadLocalRandom.current().nextDouble() >= sampleRate) {
                return chain.execute(exchange);
            }
        }

        long startNanos = System.nanoTime();
        return chain.execute(exchange)
                .doOnSuccess(v -> safeCollect(exchange, startNanos, false, config))
                .doOnError(e -> safeCollect(exchange, startNanos, true, config));
    }

    /** 旧签名：无配置 ctx → 子类退回定义配置（既有单测 / 第三方调用方语义不变）。 */
    @Override
    public Mono<Void> execute(ServerWebExchange exchange, PluginChain chain) {
        return execute(new DefaultPluginContext(exchange), chain);
    }

    /** 组装并采集：采集异常吞并（fail-open）；失败请求 status 取不到给 null。 */
    private void safeCollect(ServerWebExchange exchange, long startNanos, boolean failed, ExternalLogConfig cfg) {
        long durationMs = (System.nanoTime() - startNanos) / 1_000_000;
        Map<String, Object> logData = buildLogData(exchange, durationMs, failed);
        try {
            collectLog(cfg, logData);
        } catch (Exception e) {
            log.warn("Failed to collect external log: {}", e.getMessage());
        }
    }

    private Map<String, Object> buildLogData(ServerWebExchange exchange, long durationMs, boolean failed) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("timestamp", Instant.now().toString());
        data.put("method", exchange.getRequest().getMethod().name());
        data.put("path", exchange.getRequest().getPath().value());
        data.put("query", Objects.toString(exchange.getRequest().getURI().getRawQuery(), ""));
        data.put("clientIp", resolveClientIp(exchange));
        data.put("userAgent", exchange.getRequest().getHeaders().getFirst("User-Agent"));
        data.put("host", exchange.getRequest().getHeaders().getFirst("Host"));
        // 失败路径响应状态未渲染（最外层 UpstreamErrorMappingFilter 之后才写 502/504）
        // → 给 null；成功路径读响应上的状态（未提交时同样可能是 null）
        org.springframework.http.HttpStatusCode responseStatus =
                failed ? null : exchange.getResponse().getStatusCode();
        data.put("status", responseStatus != null ? responseStatus.value() : null);
        data.put("durationMs", durationMs);
        data.put("traceId", exchange.getAttribute(GatewayConstants.TRACE_ID_KEY));
        data.put("routeId", exchange.getAttribute(GatewayConstants.ROUTE_ID_KEY));
        return data;
    }

    private String resolveClientIp(ServerWebExchange exchange) {
        // S20-B3 CPD 提取：与 SecurityPlugin 共用实现（PluginBodySupport）
        return PluginBodySupport.resolveClientIp(exchange);
    }
}
