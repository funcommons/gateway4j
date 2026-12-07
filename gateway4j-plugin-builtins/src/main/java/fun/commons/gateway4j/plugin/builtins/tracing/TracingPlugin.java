package fun.commons.gateway4j.plugin.builtins.tracing;

import fun.commons.gateway4j.common.constant.GatewayConstants;
import fun.commons.gateway4j.plugin.api.AbstractGatewayPlugin;
import fun.commons.gateway4j.plugin.api.GatewayPlugin;
import fun.commons.gateway4j.plugin.api.PluginChain;
import fun.commons.gateway4j.plugin.builtins.BuiltinPluginConstants;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.security.SecureRandom;
import java.util.HexFormat;

/**
 * 跟踪插件（S23-B3 单链合并）。S23-B2 引擎换单链洋葱后，成对的
 * {@code tracing-post} 已无存在必要（旧 POST 实例在同一条链里以前置时机空转）——
 * 本类单实例，只剩前置段：继承（traceparent 头）或生成 traceId 放入 exchange 属性。
 *
 * <p>{@code phase()=PRE}（F 步裁决落地：实际只在前置段干活，描述性元数据必须如实——
 * AROUND 会误导运行态目录的 {@code stages} 与统计标签）。</p>
 */
public class TracingPlugin extends AbstractGatewayPlugin {

    private static final Logger log = LoggerFactory.getLogger(TracingPlugin.class);
    private static final SecureRandom RANDOM = new SecureRandom();

    public TracingPlugin() {
        super(BuiltinPluginConstants.TRACING, "跟踪插件", GatewayPlugin.PHASE_PRE, 6);
    }

    @Override
    public Mono<Void> execute(ServerWebExchange exchange, PluginChain chain) {
        String existingTraceId = exchange.getRequest().getHeaders().getFirst("traceparent");
        String traceId;
        if (existingTraceId != null && !existingTraceId.isEmpty()) {
            traceId = extractTraceId(existingTraceId);
        } else {
            traceId = generateTraceId();
        }
        exchange.getAttributes().put(GatewayConstants.TRACE_ID_KEY, traceId);
        log.debug("traceId={}", traceId);
        return chain.execute(exchange);
    }

    private String generateTraceId() {
        byte[] bytes = new byte[16];
        RANDOM.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    private String extractTraceId(String traceparent) {
        String[] parts = traceparent.split("-");
        if (parts.length >= 2) {
            return parts[1];
        }
        return traceparent;
    }
}
