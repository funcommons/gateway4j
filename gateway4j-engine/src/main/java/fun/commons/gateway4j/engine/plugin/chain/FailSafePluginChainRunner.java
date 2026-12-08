package fun.commons.gateway4j.engine.plugin.chain;

import fun.commons.gateway4j.common.constant.GatewayConstants;
import fun.commons.gateway4j.engine.plugin.metrics.PluginExecutionStats;
import fun.commons.gateway4j.engine.web.GatewayErrorResponses;
import fun.commons.gateway4j.plugin.api.DefaultPluginContext;
import fun.commons.gateway4j.plugin.api.GatewayPlugin;
import fun.commons.gateway4j.plugin.api.PluginChain;
import fun.commons.gateway4j.plugin.api.PluginContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.function.Function;

/**
 * Executes a plugin list in order with per-plugin fail-open semantics:
 * a plugin that throws (synchronously or asynchronously) is logged and the
 * chain continues with the next plugin, so a broken plugin can never take the
 * whole gateway down.
 *
 * <p>Terminal continuation (S23-B2 单链洋葱)：{@link #executeFn} 的续体就是转发本身，
 * 链的终点。三类错误边界：</p>
 * <ul>
 *   <li><b>续体开始前</b>（continuation-started 标记未置）：fail-open 继续 / on_error=close
 *       短路 503（P1-2 既有口径）。</li>
 *   <li><b>续体已开始未成功</b>（转发进行中/失败了）：错误属于转发，原样传播、不记任何
 *       插件的 ERROR（否则一个委派后看到转发失败的插件会把上游故障记到自己头上），
 *       也绝不触发第二次转发。</li>
 *   <li><b>续体已成功之后</b>（continuation-succeeded 标记置位——转发完成、响应已产出）：
 *       某个插件的后置段（洋葱回程）抛错 → 记一行 WARN 并吞掉（fail-open），响应照常
 *       写回——已产出的响应不可能再改写，也不能把成功请求变成错误。此路径无法归因到
 *       具体插件，不记 ERROR 统计。</li>
 * </ul>
 *
 * <p>on_error policy (P1-2): a plugin whose {@code gw_plugin.config} JSON sets
 * {@code "on_error":"close"} (see {@link ConfiguredPlugin#extractOnError})
 * short-circuits the request with 503 + JSON envelope when it throws — before
 * the continuation has started. After the continuation started the guard rails
 * above win (a rendered response can't be un-rendered). Every plugin (default
 * open) keeps the historical fail-open behavior.</p>
 *
 * <p>Execution metrics (P1-2): every evaluation is recorded into the optional
 * {@link PluginExecutionStats} — {@code ok} / {@code skipped} / {@code error} —
 * feeding the {@code gateway4j_plugin_execution} meter and the Redis runtime
 * catalog's {@code stats} object.</p>
 *
 * <p>Exchange propagation (S11-4d): within the chain every plugin already
 * receives whatever its predecessor handed downstream (a plugin may call
 * {@code chain.execute(mutated)}). {@link #executeFn(ServerWebExchange, Function)}
 * extends that propagation past the chain boundary: the terminal continuation
 * is invoked with the chain's final exchange, so the forward observes the
 * mutated view. The legacy fixed-Mono entry {@link #execute(ServerWebExchange,
 * Mono)} was removed with the two-chain model (S23-B2) — its last production
 * caller (the POST chain in PluginExecutionFilter) is gone.</p>
 */
public class FailSafePluginChainRunner {

    private static final Logger log = LoggerFactory.getLogger(FailSafePluginChainRunner.class);

    /** Exchange attribute: set when the terminal continuation was first subscribed. */
    public static final String CONTINUATION_STARTED_ATTR =
            GatewayConstants.PLUGIN_CONTEXT_PREFIX + "chainContinuationStarted";

    /**
     * Exchange attribute（S23-B2）：终续体（转发）成功完成时置位。之后任何插件后置段
     * 抛错都按「响应已产出」处理——WARN + 吞掉（fail-open），不再传播。
     */
    public static final String CONTINUATION_SUCCEEDED_ATTR =
            GatewayConstants.PLUGIN_CONTEXT_PREFIX + "chainContinuationSucceeded";

    /** Exchange attribute: set when an on_error=close plugin short-circuited the request (value = plugin_id). */
    public static final String ABORTED_BY_PLUGIN_ATTR =
            GatewayConstants.PLUGIN_CONTEXT_PREFIX + "chainAbortedByPlugin";

    private final List<GatewayPlugin> plugins;
    private final PluginExecutionStats stats;

    public FailSafePluginChainRunner(List<GatewayPlugin> plugins) {
        this(plugins, null);
    }

    public FailSafePluginChainRunner(List<GatewayPlugin> plugins, PluginExecutionStats stats) {
        this.plugins = plugins == null ? List.of() : List.copyOf(plugins);
        this.stats = stats;
    }

    /**
     * S23-B2 单链入口：终端续体（转发）收到链的最终 exchange——最后一个插件交给下游
     * 的（可能已 mutate 的）视图。续体只在链走到尽头（每个插件都委派）时被订阅——
     * 短路的插件按构造跳过它；续体成功时置 {@link #CONTINUATION_SUCCEEDED_ATTR}
     * （只置一次），供后置段吞错分支判定。
     *
     * <p>标记落在入口 exchange 的 attribute map 上（mutate/decorated 视图共享同一
     * map）。</p>
     *
     * <p>S24 位置模型：这里只建<b>一个请求级 PluginContext</b>（绑定入口 exchange、
     * 无配置，{@code config() == null}）；每个链位置的生效配置由各 {@link ConfiguredPlugin}
     * 以不可变视图（{@code ctx.withConfig(effective)}）绑定给委托——runner 不持任何
     * 「当前配置」。</p>
     *
     * @param continuation function executed after the last plugin (the SCG forward);
     *                     receives the final chain exchange
     */
    public Mono<Void> executeFn(ServerWebExchange exchange,
                                Function<ServerWebExchange, Mono<Void>> continuation) {
        Function<ServerWebExchange, Mono<Void>> guarded = ex -> continuation.apply(ex)
                .doOnSubscribe(s -> exchange.getAttributes().put(CONTINUATION_STARTED_ATTR, Boolean.TRUE))
                .doOnSuccess(v -> exchange.getAttributes().put(CONTINUATION_SUCCEEDED_ATTR, Boolean.TRUE));
        return executeFrom(0, new DefaultPluginContext(exchange), guarded);
    }

    private Mono<Void> executeFrom(int index, PluginContext ctx,
                                   Function<ServerWebExchange, Mono<Void>> continuation) {
        if (index >= plugins.size()) {
            // End of the chain: hand the continuation the exchange this level
            // received — the final (possibly plugin-mutated) view.
            return continuation.apply(ctx.exchange());
        }
        GatewayPlugin plugin = plugins.get(index);
        ServerWebExchange exchange = ctx.exchange();

        Mono<Void> step;
        try {
            if (plugin.skip(exchange)) {
                record(plugin, PluginExecutionStats.Result.SKIPPED);
                step = executeFrom(index + 1, ctx, continuation);
            } else {
                step = plugin.execute(ctx, new RemainingChain(index + 1, ctx, continuation))
                        .doOnSuccess(v -> record(plugin, PluginExecutionStats.Result.OK));
            }
        } catch (Throwable t) { // NOPMD AvoidCatchingThrowable 插件隔离边界：Error 也必须拦下，fail-open 既有语义
            record(plugin, PluginExecutionStats.Result.ERROR);
            log.warn("Plugin {} threw synchronously, fail-open continue: {}",
                    plugin.pluginId(), t.toString());
            if (closeOnError(plugin)) {
                return shortCircuit(exchange, plugin, t);
            }
            step = executeFrom(index + 1, ctx, continuation);
        }

        return step.onErrorResume(t -> {
            boolean started = Boolean.TRUE.equals(exchange.getAttribute(CONTINUATION_STARTED_ATTR));
            boolean succeeded = Boolean.TRUE.equals(exchange.getAttribute(CONTINUATION_SUCCEEDED_ATTR));
            if (started && succeeded) {
                // 转发成功之后某个插件的后置段抛错：响应已产出，不能再改写也不能翻成
                // 错误——WARN 一行 + 吞掉（fail-open，响应照常写回）。不记 ERROR 统计：
                // 此时错误无法归因到具体插件（可能是链上任意一层的后置段）。
                log.warn("Plugin {} failed in its post-forward section after a successful forward, "
                        + "swallowing to keep the rendered response intact: {}", plugin.pluginId(), t.toString());
                return Mono.empty();
            }
            if (started) {
                // The forwarding already ran (and did not succeed); never re-run the chain.
                // NOTE: deliberately NOT recorded as this plugin's ERROR — the failure
                // belongs to the forward (tracked by the request metrics), and the error
                // re-emitted from a deeper level would otherwise be attributed to every
                // outer plugin boundary it passes through.
                log.warn("Plugin {} failed after chain progressed, propagating: {}",
                        plugin.pluginId(), t.toString());
                return Mono.error(t);
            }
            record(plugin, PluginExecutionStats.Result.ERROR);
            log.warn("Plugin {} failed, fail-open continue: {}", plugin.pluginId(), t.toString());
            if (closeOnError(plugin)) {
                return shortCircuit(exchange, plugin, t);
            }
            return executeFrom(index + 1, ctx, continuation);
        });
    }

    /** on_error=close (from the row's config JSON) → 503 short-circuit instead of fail-open. */
    private boolean closeOnError(GatewayPlugin plugin) {
        return plugin instanceof ConfiguredPlugin configured
                && ConfiguredPlugin.ON_ERROR_CLOSE.equals(configured.onError());
    }

    /**
     * Renders 503 + JSON envelope and terminates the chain (no further plugins,
     * no forward). The written response commits it, which PluginExecutionFilter's
     * forward terminal guard turns into "skip forward". Fail-safe: an
     * already-committed response can't be rewritten — the original error
     * propagates instead.
     */
    private Mono<Void> shortCircuit(ServerWebExchange exchange, GatewayPlugin plugin, Throwable t) {
        log.warn("Plugin {} failed with on_error=close, short-circuiting request with 503: {}",
                plugin.pluginId(), t.toString());
        exchange.getAttributes().put(ABORTED_BY_PLUGIN_ATTR, String.valueOf(plugin.pluginId()));
        if (exchange.getResponse().isCommitted()) {
            return Mono.error(t);
        }
        return GatewayErrorResponses.respond(exchange, HttpStatus.SERVICE_UNAVAILABLE,
                "Service Unavailable: plugin '" + plugin.pluginId() + "' failed (on_error=close)");
    }

    private void record(GatewayPlugin plugin, PluginExecutionStats.Result result) {
        if (stats != null) {
            stats.record(plugin.pluginId(), plugin.pluginName(), plugin.phase(), result);
        }
    }

    /**
     * PluginChain view over the plugins after {@code index}。下游交给本段的可能是
     * mutate 后的 exchange——与请求级 ctx 绑定的 exchange 不是同一实例时重建一个
     * 视图（S11-4d 语义：插件经旧签名默认落回时拿到的 exchange 与单链模型一致）。
     */
    private final class RemainingChain implements PluginChain {

        private final int index;
        private final PluginContext ctx;
        private final Function<ServerWebExchange, Mono<Void>> continuation;

        private RemainingChain(int index, PluginContext ctx,
                               Function<ServerWebExchange, Mono<Void>> continuation) {
            this.index = index;
            this.ctx = ctx;
            this.continuation = continuation;
        }

        @Override
        public Mono<Void> execute(ServerWebExchange chainExchange) {
            // 身份比较（同一 exchange 实例 → 复用请求级 ctx 视图；mutate 后的新实例才重建）
            // ——exchange 没有 equals 语义，比较的就是引用
            PluginContext next = chainExchange == ctx.exchange() // NOPMD CompareObjectsWithEquals 身份比较是有意为之
                    ? ctx
                    : new DefaultPluginContext(chainExchange);
            return executeFrom(index, next, continuation);
        }
    }
}
