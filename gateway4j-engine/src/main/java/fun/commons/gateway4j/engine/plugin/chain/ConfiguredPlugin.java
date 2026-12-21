package fun.commons.gateway4j.engine.plugin.chain;

import fun.commons.gateway4j.common.util.JsonUtils;
import fun.commons.gateway4j.plugin.api.GatewayPlugin;
import fun.commons.gateway4j.plugin.api.PluginConfig;
import fun.commons.gateway4j.plugin.api.PluginContext;

/**
 * Adapter that pins an execution order (from the binding's sort_order) and the
 * <b>chain position's effective config</b> (S24 位置模型 / ADR-023) onto a shared
 * {@link GatewayPlugin} instance, so chains can be ordered and configured by
 * binding position instead of by the instance's built-in order.
 *
 * <p>The delegate instance is shared between chains (it is a singleton keyed by
 * plugin_id); only ordering and effective config are per-position. The new
 * overload {@link #execute(PluginContext, PluginChain)} hands the delegate
 * {@code ctx.withConfig(effective)} — an <b>immutable view</b> carrying this
 * position's effective config (definition ‖ binding override, shallow-merged by
 * {@link EffectiveConfigs}), so the delegate reads it via {@code ctx.config()}
 * while get/set attributes semantics stay unchanged. Never store the config on
 * a mutable field: the onion post-sections of an outer position run after the
 * inner positions have finished and must still see their own config.</p>
 *
 * <p>on_error policy (P1-2): the generic {@code "on_error"} key is read from the
 * <b>effective</b> config (S24 起：定义配置与位置覆盖合并后的串) — {@code "open"}
 * (default) fail-open continue, {@code "close"} short-circuit the request with
 * 503 (see FailSafePluginChainRunner). Parsed once at chain composition,
 * generically for every plugin.</p>
 *
 * <p>The legacy constructors ({@code (delegate, order)} /
 * {@code (delegate, order, String configJson)}) are kept for existing callers:
 * the raw string becomes a {@link PluginConfig} with version 0 and behaves
 * exactly as before (on_error extraction + raw passthrough on the old overload).</p>
 */
public class ConfiguredPlugin implements GatewayPlugin {

    /** Default policy: fail-open (historical behavior). */
    public static final String ON_ERROR_OPEN = "open";
    /** Strict policy: a throwing plugin short-circuits the request with 503. */
    public static final String ON_ERROR_CLOSE = "close";

    private final GatewayPlugin delegate;
    private final int order;
    /** 本链位置的生效配置（恒非 null；旧构造委托出 config=null 的空配置）。 */
    private final PluginConfig effective;
    private final String onError;
    /** 通用动态放行/跳过规则（链装配期解析一次，未配置时为空列表零开销）。 */
    private final java.util.List<BypassRule> bypassRules;

    public ConfiguredPlugin(GatewayPlugin delegate, int order) {
        this(delegate, order, (PluginConfig) null);
    }

    /**
     * @param configJson 旧口径的配置串（S23 及以前只用于取通用 {@code on_error} 键）；
     *                   包装成 version 0 的生效配置，行为不变
     */
    public ConfiguredPlugin(GatewayPlugin delegate, int order, String configJson) {
        this(delegate, order, configJson == null
                ? null
                : new PluginConfig(delegate.pluginId(), configJson, 0L));
    }

    /**
     * S24 位置模型构造：{@code effective} 为该链位置的生效配置（定义 ‖ 位置覆盖，
     * 由 {@link EffectiveConfigs#merge} 在装载期合并好）——既用于 {@code on_error}
     * 提取，也在每次执行时经 {@code ctx.withConfig(effective)} 绑定给委托。
     */
    public ConfiguredPlugin(GatewayPlugin delegate, int order, PluginConfig effective) {
        this.delegate = delegate;
        this.order = order;
        this.effective = effective != null
                ? effective
                : new PluginConfig(delegate.pluginId(), null, 0L);
        this.onError = extractOnError(this.effective.config());
        this.bypassRules = RequestBypassEvaluator.parseEnabledRules(this.effective.config());
    }

    public GatewayPlugin delegate() {
        return delegate;
    }

    /** 本链位置的生效配置（恒非 null；无配置构造时 config() 为 null）。 */
    public PluginConfig effectiveConfig() {
        return effective;
    }

    /** {@code "open"} (default) or {@code "close"} — see class docs. */
    public String onError() {
        return onError;
    }

    /**
     * Generic extraction of the optional {@code "on_error"} key from a plugin
     * config JSON. Anything absent/unparseable/unknown resolves to
     * {@link #ON_ERROR_OPEN} (fail-open, historical default). Cheap substring
     * gate avoids a JSON parse on the per-request composition hot path.
     */
    public static String extractOnError(String configJson) {
        if (configJson == null || !configJson.contains("on_error")) {
            return ON_ERROR_OPEN;
        }
        try {
            com.fasterxml.jackson.databind.JsonNode node = JsonUtils.mapper().readTree(configJson);
            String value = node.path("on_error").asText(null);
            return ON_ERROR_CLOSE.equalsIgnoreCase(value) ? ON_ERROR_CLOSE : ON_ERROR_OPEN;
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            return ON_ERROR_OPEN;
        }
    }

    @Override
    public String pluginId() {
        return delegate.pluginId();
    }

    @Override
    public String pluginName() {
        return delegate.pluginName();
    }

    @Override
    public String phase() {
        return delegate.phase();
    }

    @Override
    public int order() {
        return order;
    }

    public java.util.List<BypassRule> bypassRules() {
        return bypassRules;
    }

    @Override
    public boolean skip(org.springframework.web.server.ServerWebExchange exchange) {
        if (delegate.skip(exchange)) {
            return true;
        }
        if (bypassRules.isEmpty() || exchange == null) {
            return false;
        }
        // 钉钉 SSO 控制端点（/_dingtalk/login|callback|local-login|logout）不参与通用放行，防止宽泛规则误跳过登录回调
        if ("dingtalk".equals(delegate.pluginId())) {
            String path = exchange.getRequest().getURI().getRawPath();
            if (path != null && (path.contains("/_dingtalk/") || path.endsWith("/logout"))) {
                return false;
            }
        }
        return RequestBypassEvaluator.shouldBypass(exchange, bypassRules);
    }

    /**
     * S24 位置模型：引擎调用入口——把本位置的生效配置以不可变视图绑给委托
     * （视图共享同一 exchange，get/set 语义不变；每次执行各建一份视图）。
     */
    @Override
    public reactor.core.publisher.Mono<Void> execute(PluginContext ctx,
                                                     fun.commons.gateway4j.plugin.api.PluginChain chain) {
        return delegate.execute(ctx.withConfig(effective), chain);
    }

    /** 旧签名照旧透传（不经配置视图；S23 及以前的直接调用方行为不变）。 */
    @Override
    public reactor.core.publisher.Mono<Void> execute(org.springframework.web.server.ServerWebExchange exchange,
                                                     fun.commons.gateway4j.plugin.api.PluginChain chain) {
        return delegate.execute(exchange, chain);
    }

    @Override
    public void onConfigChange(PluginConfig config) {
        delegate.onConfigChange(config);
    }

    @Override
    public void onDestroy() {
        delegate.onDestroy();
    }

    @Override
    public String configSchema() {
        return delegate.configSchema();
    }
}
