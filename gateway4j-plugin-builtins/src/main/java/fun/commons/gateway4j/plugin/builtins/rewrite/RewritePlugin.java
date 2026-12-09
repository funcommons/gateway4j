package fun.commons.gateway4j.plugin.builtins.rewrite;

import fun.commons.gateway4j.common.util.JsonUtils;
import fun.commons.gateway4j.plugin.api.AbstractGatewayPlugin;
import fun.commons.gateway4j.plugin.api.DefaultPluginContext;
import fun.commons.gateway4j.plugin.api.PluginChain;
import fun.commons.gateway4j.plugin.api.PluginConfig;
import fun.commons.gateway4j.plugin.api.PluginContext;
import fun.commons.gateway4j.plugin.builtins.BuiltinPluginConstants;
import fun.commons.gateway4j.plugin.builtins.common.PluginConfigs;
import fun.commons.gateway4j.common.constant.GatewayConstants;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * 路径重写插件。S24 位置模型（ADR-023）：预编译 Pattern 不再是单个实例字段——按
 * 生效配置的正则串取（{@link #compileCached}，有界 LRU，同一串只编译一次），同一实例
 * 可同时服务多个位置（A / B 两份配置两份 Pattern 互不污染）。{@code onConfigChange}
 * 只留定义配置兜底 + 正则合法性校验（非法正则不覆盖上一份定义配置的既有口径不变），
 * 旧签名 {@code execute(exchange, chain)} 退回定义配置。
 */
public class RewritePlugin extends AbstractGatewayPlugin {

    private static final Logger log = LoggerFactory.getLogger(RewritePlugin.class);

    /** 预编译 Pattern 缓存上限（正则数量有界——配置串集合有界，防泄漏优先）。 */
    private static final int PATTERN_CACHE_LIMIT = 256;

    /** 正则 → 预编译 Pattern（有界 LRU；Pattern 不可变线程安全，可跨请求共享）。 */
    private static final Map<String, Pattern> PATTERN_CACHE = PluginConfigs.boundedLruMap(PATTERN_CACHE_LIMIT);

    private volatile RewritePluginConfig config;

    public RewritePlugin() {
        super(BuiltinPluginConstants.REWRITE, "路径重写插件", "PRE", 20);
    }

    /**
     * S24 位置模型（ADR-023）：引擎调用入口——按本链位置的生效配置行事（无配置 / 空白
     * 退回定义配置兜底）。
     */
    @Override
    public Mono<Void> execute(PluginContext ctx, PluginChain chain) {
        RewritePluginConfig cfg = PluginConfigs.get(ctx, RewritePluginConfig.class, () -> config);
        ServerWebExchange exchange = ctx.exchange();
        if (cfg == null) {
            return chain.execute(exchange);
        }

        // NOTE: an EMPTY replace is a valid rewrite (prefix strip, e.g. /svc-a/** -> /**),
        // so only null replace disables rewriting. regex==null/blank yields no pattern
        // (compileCached) — rewriting disabled, 与既有 onConfigChange 口径一致.
        Pattern compiledPattern = patternFor(cfg.getRegex());
        if (compiledPattern == null || cfg.getReplace() == null) {
            return chain.execute(exchange);
        }

        int percentage = cfg.getPercentage() != null
                ? Math.max(0, Math.min(100, cfg.getPercentage()))
                : 100;
        if (percentage < 100 && ThreadLocalRandom.current().nextInt(100) >= percentage) {
            return chain.execute(exchange);
        }

        String path = exchange.getRequest().getURI().getRawPath();
        String rewritten = compiledPattern.matcher(path).replaceAll(cfg.getReplace());

        if (!rewritten.equals(path)) {
            log.debug("Rewriting path: {} -> {}", path, rewritten);
            exchange.getAttributes().put(GatewayConstants.PLUGIN_CONTEXT_PREFIX + "rewrite_uri", rewritten);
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
        RewritePluginConfig newConfig = JsonUtils.parseObject(config.config(), RewritePluginConfig.class);
        if (newConfig.getRegex() != null && !newConfig.getRegex().isEmpty()) {
            try {
                // 定义配置的正则预编译进缓存（校验 + 热身）：非法正则不覆盖上一份定义配置
                //（既有口径），compileCached 同时供 execute 路径按串取用
                compileCached(newConfig.getRegex());
            } catch (PatternSyntaxException e) {
                log.warn("Invalid rewrite regex pattern '{}': {}", newConfig.getRegex(), e.getMessage());
                return;
            }
        }
        this.config = newConfig;
    }

    /** 按正则串取预编译 Pattern（有界缓存）；null / 空白 / 非法正则 → null（不重写）。 */
    private static Pattern patternFor(String regex) {
        try {
            return compileCached(regex);
        } catch (PatternSyntaxException e) {
            // 生效配置的非法正则：请求路径上不重写（不炸请求）；告警按串去重（有界）
            PluginConfigs.warnOnce("rewrite-regex\n" + regex,
                    "Invalid rewrite regex pattern '" + regex + "': " + e.getMessage() + " — rewriting disabled");
            return null;
        }
    }

    private static Pattern compileCached(String regex) {
        if (regex == null || regex.isEmpty()) {
            return null;
        }
        Pattern cached = PATTERN_CACHE.get(regex);
        if (cached != null) {
            return cached;
        }
        Pattern compiled = Pattern.compile(regex);
        PATTERN_CACHE.put(regex, compiled);
        return compiled;
    }
}
