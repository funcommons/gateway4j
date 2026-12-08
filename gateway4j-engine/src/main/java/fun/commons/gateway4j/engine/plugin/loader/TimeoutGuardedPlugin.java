package fun.commons.gateway4j.engine.plugin.loader;

import fun.commons.gateway4j.plugin.api.GatewayPlugin;
import fun.commons.gateway4j.plugin.api.PluginChain;
import fun.commons.gateway4j.plugin.api.PluginConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.Disposable;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

/**
 * Wrapper installed on every dynamic plugin instance (GROOVY / JAR) by
 * {@link DynamicPluginLoader}. Two jobs:
 *
 * <ul>
 *   <li><b>Row-bound identity</b>: {@code pluginId()} is forced to the
 *       {@code gw_plugin.plugin_id} of the row that loaded the instance, so a
 *       script/jar returning a different id still registers under (and composes
 *       with) the row that owns it.</li>
 *   <li><b>Execution timeout, two-window form</b>（S23-B2 / 契约目标模型 6）——超时只量
 *       插件<b>自身</b>工作，不量下游（委派的 Groovy / JAR 插件不得把 1s 超时压到上游
 *       响应上，F5）：
 *       <ul>
 *         <li><b>窗口一（前置）</b>：插件 Mono 被订阅 → 插件订阅下游
 *             （{@code chain.execute(...)} 返回的 Mono 被 subscribe）为止 ≤ T；</li>
 *         <li><b>窗口二（收尾）</b>：下游终止信号（complete / error / <i>cancel</i>）→
 *             插件返回的 Mono 终止为止 ≤ T。</li>
 *       </ul>
 *       实现：下游探针（doOnSubscribe / doFinally 包一层 PluginChain）+ 插件 Mono 的
 *       doFinally + {@code mergeWith} 一个 {@code Sinks.Empty} 定时器（到点
 *       {@code tryEmitError(TimeoutException)}；插件先终止则定时器全部取消）。定时器跑在
 *       可注入的 {@link Scheduler}（缺省 {@code Schedulers.parallel()}；构造器重载供
 *       虚拟时间测试）。回调可能跨线程 → state 方法全部同步。</li>
 * </ul>
 *
 * <p><b>重订阅不误触发</b>：插件内部重试（下游 cancel/error 后再 subscribe）时，
 * {@code onDownstreamSubscribed} 取消两段定时器——待触发的窗口二随重订阅作废，下游
 * 新一轮终止时重新起算；{@code doFinally(CANCEL)} 视同下游终止（起窗口二）。</p>
 *
 * <p>超时仍是 {@code IllegalStateException("Dynamic plugin '<id>' timed out after
 * <T>ms (before delegating | after downstream completed)")}，消息里区分两段窗口；
 * 超时后的处置照旧交给 chain runner（fail-open continue / on_error=close 503）。
 * 已知边界（保留）：插件脚本在调用线程里死循环无法被 reactive 算子打断（JVM 限制），
 * 需要专职 watchdog 线程，不在本包装能力范围内。</p>
 */
public class TimeoutGuardedPlugin implements GatewayPlugin {

    private static final Logger log = LoggerFactory.getLogger(TimeoutGuardedPlugin.class);

    private final GatewayPlugin delegate;
    private final String rowPluginId;
    private final Duration timeout;
    private final Scheduler timerScheduler;

    public TimeoutGuardedPlugin(GatewayPlugin delegate, String rowPluginId, Duration timeout) {
        this(delegate, rowPluginId, timeout, Schedulers.parallel());
    }

    /**
     * 定时器调度器可注入（测试用虚拟时间 {@code VirtualTimeScheduler}；生产走缺省
     * {@code Schedulers.parallel()}）。
     */
    public TimeoutGuardedPlugin(GatewayPlugin delegate, String rowPluginId, Duration timeout,
                                Scheduler timerScheduler) {
        this.delegate = delegate;
        this.rowPluginId = rowPluginId;
        this.timeout = timeout == null || timeout.isZero() || timeout.isNegative()
                ? Duration.ofMillis(1000)
                : timeout;
        this.timerScheduler = timerScheduler == null ? Schedulers.parallel() : timerScheduler;
    }

    @Override
    public String pluginId() {
        // forced to the OWNING row's id — registry/composition key
        return rowPluginId;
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
        return delegate.order();
    }

    @Override
    public boolean skip(ServerWebExchange exchange) {
        return delegate.skip(exchange);
    }

    /**
     * S24 位置模型：引擎调用入口——把（可能携带链位置生效配置的）ctx <b>原样</b>交给
     * 委托的新重载，动态插件（新重载形态）才能拿到 {@code ctx.config()}；两段窗口
     * 语义不变（探针链照旧包在 chain 外层）。
     */
    @Override
    public Mono<Void> execute(fun.commons.gateway4j.plugin.api.PluginContext ctx, PluginChain chain) {
        return guardedExecution(ctx, chain);
    }

    /** 旧签名入口：包成请求级无配置 ctx 后走同一条守卫路径（行为与 S23 一致）。 */
    @Override
    public Mono<Void> execute(ServerWebExchange exchange, PluginChain chain) {
        return guardedExecution(
                new fun.commons.gateway4j.plugin.api.DefaultPluginContext(exchange), chain);
    }

    /** 两段窗口守卫本体（ctx 形态；探针链包在 chain 外层，超时只量插件自身工作）。 */
    private Mono<Void> guardedExecution(fun.commons.gateway4j.plugin.api.PluginContext ctx,
                                        PluginChain chain) {
        return Mono.defer(() -> {
            GuardState state = new GuardState();
            // 窗口一起算：defer 体在订阅时刻执行——插件 Mono 被订阅即开始计时
            state.armFirstWindow();
            // 下游探针链：插件看到的 chain.execute → 记录下游订阅（取消两段定时器，
            // 重订阅重新起算）与下游终止（complete/error/cancel 一律起窗口二）
            PluginChain probeChain = probeExchange ->
                    chain.execute(probeExchange)
                            .doOnSubscribe(s -> state.onDownstreamSubscribed())
                            .doFinally(signal -> state.onDownstreamTerminated());
            Mono<Void> pluginWork = delegate.execute(ctx, probeChain)
                    .doFinally(signal -> state.onPluginTerminated());
            // merge 的是 Mono<Void>×Mono<Void> → Flux<Void>；.then() 收回 Mono 形状，
            // 终止信号（含取消）原样向下游传播
            return pluginWork.mergeWith(state.timeoutMono())
                    .onErrorMap(java.util.concurrent.TimeoutException.class, t -> {
                        log.warn("Dynamic plugin {} timed out after {}ms ({}) (fail via chain policy)",
                                rowPluginId, timeout.toMillis(), t.getMessage());
                        // the plugin "threw" — the chain runner applies on_error semantics
                        return new IllegalStateException(
                                "Dynamic plugin '" + rowPluginId + "' timed out after "
                                        + timeout.toMillis() + "ms (" + t.getMessage() + ")", t);
                    })
                    .then();
        });
    }

    /**
     * 两段窗口守卫状态（每次插件订阅各建一份——插件实例是跨请求共享的单例）。
     * 全部方法 synchronized：doOnSubscribe/doFinally 回调可能来自不同线程。
     */
    private final class GuardState {

        /** Sinks.Empty：定时器到点 emit error（TimeoutException），插件先终止则 emit empty。 */
        private final Sinks.Empty<Void> timeoutSink = Sinks.empty();
        private Disposable window1;
        private Disposable window2;
        private boolean pluginTerminated;
        /** 当前已订阅且未终止的下游探针数（重试重订阅竞态下窗口二到点核对用）。 */
        private int downstreamActive;

        /** 定时器 Mono（与插件工作 merge）：正常路径插件终止时 emit empty 放行。 */
        Mono<Void> timeoutMono() {
            return timeoutSink.asMono();
        }

        /** 窗口一起算（插件 Mono 被订阅即 defer 体内起算）。 */
        synchronized void armFirstWindow() {
            if (pluginTerminated) {
                return;
            }
            cancel(window1);
            window1 = timerScheduler.schedule(this::fireFirstWindow,
                    timeout.toMillis(), TimeUnit.MILLISECONDS);
        }

        /** 下游被订阅：取消两段定时器（窗口一作废——委派已发生；待触发的窗口二随重订阅作废）。
         *  注意 reactor retry 的重订阅可能先于上一轮的 doFinally(TERMINATED) 到达——
         *  此处取消可能扑空，窗口二定时器自身在到点时再核对 {@code downstreamActive}。 */
        synchronized void onDownstreamSubscribed() {
            downstreamActive++;
            cancel(window1);
            window1 = null;
            cancel(window2);
            window2 = null;
        }

        /** 下游终止（complete / error / cancel）：取消旧窗口二，重新起算窗口二（插件收尾窗）。 */
        synchronized void onDownstreamTerminated() {
            if (pluginTerminated) {
                return;
            }
            if (downstreamActive > 0) {
                downstreamActive--;
            }
            cancel(window2);
            window2 = timerScheduler.schedule(this::fireSecondWindow,
                    timeout.toMillis(), TimeUnit.MILLISECONDS);
        }

        /** 插件 Mono 终止（complete / error / cancel）：全部定时器取消、定时器 Mono 放行。 */
        synchronized void onPluginTerminated() {
            if (pluginTerminated) {
                return;
            }
            pluginTerminated = true;
            cancel(window1);
            window1 = null;
            cancel(window2);
            window2 = null;
            timeoutSink.tryEmitEmpty();
        }

        /** 窗口一到点：插件超时未委派（before delegating）。 */
        private void fireFirstWindow() {
            synchronized (this) {
                window1 = null;
                if (pluginTerminated) {
                    return;
                }
            }
            timeoutSink.tryEmitError(new java.util.concurrent.TimeoutException("before delegating"));
        }

        /** 窗口二到点：下游已终止且当前无活跃下游、插件仍未终止 → 插件收尾超时。 */
        private void fireSecondWindow() {
            synchronized (this) {
                window2 = null;
                if (pluginTerminated || downstreamActive > 0) {
                    // 插件已终止（定时器忘了被取消的陈货）或下游新一轮正在跑
                    // （reactor retry 重订阅先于上一轮 doFinally 的竞态）→ 作废不触发
                    return;
                }
            }
            timeoutSink.tryEmitError(new java.util.concurrent.TimeoutException("after downstream completed"));
        }

        private void cancel(Disposable disposable) {
            if (disposable != null && !disposable.isDisposed()) {
                disposable.dispose();
            }
        }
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
