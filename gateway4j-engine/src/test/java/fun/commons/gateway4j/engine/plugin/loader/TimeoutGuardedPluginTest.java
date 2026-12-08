package fun.commons.gateway4j.engine.plugin.loader;

import fun.commons.gateway4j.plugin.api.GatewayPlugin;
import fun.commons.gateway4j.plugin.api.PluginChain;
import fun.commons.gateway4j.plugin.api.PluginConfig;
import org.junit.jupiter.api.Test;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;
import reactor.test.scheduler.VirtualTimeScheduler;
import reactor.util.retry.Retry;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * 动态插件超时两段窗口契约（S23-B2 / 契约 §16.6 目标模型 6 / F5 修正）。
 *
 * <p>超时只量插件<b>自身</b>工作，不量下游（委派的 Groovy / JAR 插件不得把 1s 超时
 * 压到上游响应上）：</p>
 * <ul>
 *   <li>窗口一（前置）：execute 被调 → 插件订阅下游（chain.execute 返回的 Mono 被
 *       subscribe）≤ T；</li>
 *   <li>窗口二（收尾）：下游终止信号（complete / error / cancel）→ 插件返回的 Mono
 *       终止 ≤ T。</li>
 * </ul>
 *
 * <p>全部用例走虚拟时间（注入 {@link VirtualTimeScheduler}），T = 200ms。</p>
 */
class TimeoutGuardedPluginTest {

    private static final Duration T = Duration.ofMillis(200);

    private MockServerWebExchange exchange() {
        return MockServerWebExchange.builder(MockServerHttpRequest.get("/dyn/x").build()).build();
    }

    /** 委派型插件：execute 即调 chain.execute（洋葱钩子的标准形态）。 */
    private GatewayPlugin delegating(java.util.function.Function<ServerWebExchange, Mono<Void>> downstream) {
        return new GatewayPlugin() {
            @Override public String pluginId() { return "dyn"; }
            @Override public String pluginName() { return "dyn"; }
            @Override public String phase() { return "PRE"; }
            @Override public int order() { return 0; }
            @Override public Mono<Void> execute(ServerWebExchange ex, PluginChain chain) {
                return chain.execute(ex).then(downstream.apply(ex));
            }
        };
    }

    /** 不委派直接返回给定 Mono 的插件（短路 / 挂起形态）。 */
    private GatewayPlugin nonDelegating(java.util.function.Function<ServerWebExchange, Mono<Void>> body) {
        return new GatewayPlugin() {
            @Override public String pluginId() { return "dyn"; }
            @Override public String pluginName() { return "dyn"; }
            @Override public String phase() { return "PRE"; }
            @Override public int order() { return 0; }
            @Override public Mono<Void> execute(ServerWebExchange ex, PluginChain chain) {
                return body.apply(ex);
            }
        };
    }

    private TimeoutGuardedPlugin guarded(GatewayPlugin delegate, VirtualTimeScheduler vts) {
        return new TimeoutGuardedPlugin(delegate, "dyn", T, vts);
    }

    // ------------------------------------------------------------------
    // 回归钉（本票的 RED 核心）：下游耗时 5×T 但插件及时委派、及时收尾 → 不超时
    // （旧实现 timeout() 包住整个返回 Mono，慢上游必超时——F5）
    // ------------------------------------------------------------------

    @Test
    void slowDownstreamDoesNotTripTheTimeout() {
        VirtualTimeScheduler vts = VirtualTimeScheduler.create();
        // 下游（转发 = chain stub）耗时 5×T；插件及时委派、下游终止后立即收尾 → 不超时
        StepVerifier.withVirtualTime(
                () -> guarded(delegating(ex -> Mono.empty()), vts)
                        .execute(exchange(), ex -> Mono.delay(T.multipliedBy(5)).then()),
                () -> vts, Long.MAX_VALUE)
                .thenAwait(T.multipliedBy(6))
                .verifyComplete();
    }

    // ------------------------------------------------------------------
    // 窗口一：不委派且 2×T 后才完成 → ~T 超时（before delegating）
    // ------------------------------------------------------------------

    @Test
    void neverDelegatingPluginThatFinishesLateTimesOutBeforeDelegating() {
        VirtualTimeScheduler vts = VirtualTimeScheduler.create();
        StepVerifier.withVirtualTime(
                () -> guarded(nonDelegating(ex -> Mono.delay(T.multipliedBy(2)).then()), vts)
                        .execute(exchange(), ex -> Mono.empty()),
                () -> vts, Long.MAX_VALUE)
                .thenAwait(T.multipliedBy(3))
                .expectErrorMessage("Dynamic plugin 'dyn' timed out after 200ms (before delegating)")
                .verify();
    }

    // ------------------------------------------------------------------
    // 窗口二：委派后下游及时完成、插件收尾挂 2×T → 下游终止后 ~T 超时
    // ------------------------------------------------------------------

    @Test
    void pluginThatLingersAfterDownstreamCompletionTimesOutInSecondWindow() {
        VirtualTimeScheduler vts = VirtualTimeScheduler.create();
        StepVerifier.withVirtualTime(
                // delegating：chain.execute（立即完成 → 窗口二起算）.then(挂 2×T 才终止)
                () -> guarded(delegating(ex -> Mono.delay(T.multipliedBy(2)).then()), vts)
                        .execute(exchange(), ex -> Mono.empty()),
                () -> vts, Long.MAX_VALUE)
                .thenAwait(T.multipliedBy(3))
                .expectErrorMessage("Dynamic plugin 'dyn' timed out after 200ms (after downstream completed)")
                .verify();
    }

    // ------------------------------------------------------------------
    // 短路立即完成 → 不超时（窗口一定时器被取消）
    // ------------------------------------------------------------------

    @Test
    void immediateShortCircuitCompletesWithoutTimeout() {
        VirtualTimeScheduler vts = VirtualTimeScheduler.create();
        StepVerifier.withVirtualTime(
                () -> guarded(nonDelegating(ex -> Mono.empty()), vts)
                        .execute(exchange(), ex -> {
                            throw new AssertionError("短路插件不应委派");
                        }),
                () -> vts, Long.MAX_VALUE)
                .thenAwait(T.multipliedBy(3))
                .verifyComplete();
    }

    // ------------------------------------------------------------------
    // 重订阅（插件内部重试）：下游 cancel/error 后再 subscribe 不误触发
    // ------------------------------------------------------------------

    /**
     * 插件内部重试（立即重订阅）：第一次下游失败（窗口二起算）→ 重试立即再订阅 →
     * 待触发的窗口二随重订阅作废（不误触发）；第二次下游 3×T 慢速完成，插件随即收尾
     * → 正常完成、零超时。
     */
    @Test
    void resubscriptionAfterRetryDoesNotMisfireTheSecondWindow() {
        VirtualTimeScheduler vts = VirtualTimeScheduler.create();
        AtomicInteger calls = new AtomicInteger();
        StepVerifier.withVirtualTime(
                () -> guarded(new GatewayPlugin() {
                    @Override public String pluginId() { return "dyn"; }
                    @Override public String pluginName() { return "dyn"; }
                    @Override public String phase() { return "PRE"; }
                    @Override public int order() { return 0; }
                    @Override public Mono<Void> execute(ServerWebExchange ex, PluginChain chain) {
                        return chain.execute(ex)
                                .retryWhen(Retry.maxInARow(1));
                    }
                }, vts)
                        // Mono.defer = 冷链（与真 SCG 链同构：每次订阅重新走下游——
                        // 热缓存的 Mono 会让 retry 重放缓存的错误而不是重发下游）
                        .execute(exchange(), ex -> Mono.defer(() -> {
                            int call = calls.incrementAndGet();
                            if (call == 1) {
                                return Mono.error(new IllegalStateException("first attempt fails"));
                            }
                            return Mono.delay(T.multipliedBy(3)).then();
                        })),
                () -> vts, Long.MAX_VALUE)
                .thenAwait(T.multipliedBy(8))
                .verifyComplete();
        assertEquals(2, calls.get(), "第一次失败 + 一次重试 = 恰好两次下游订阅");
    }

    // ------------------------------------------------------------------
    // 超时后的异常映射与处置（既有口径保留）：IllegalStateException + 窗口信息，
    // 交回 runner（fail-open / on_error=close）
    // ------------------------------------------------------------------

    @Test
    void timeoutErrorIsIllegalStateWithWindowInfoInMessage() {
        VirtualTimeScheduler vts = VirtualTimeScheduler.create();
        StepVerifier.withVirtualTime(
                () -> guarded(nonDelegating(ex -> Mono.delay(T.multipliedBy(5)).then()), vts)
                        .execute(exchange(), ex -> Mono.empty()),
                () -> vts, Long.MAX_VALUE)
                .thenAwait(T.multipliedBy(6))
                .expectErrorSatisfies(t -> {
                    if (t instanceof IllegalStateException ise) {
                        org.junit.jupiter.api.Assertions.assertTrue(
                                ise.getMessage().contains("timed out after 200ms"),
                                "消息须含超时时长：" + ise.getMessage());
                        org.junit.jupiter.api.Assertions.assertTrue(
                                ise.getMessage().contains("before delegating"),
                                "消息须含窗口信息：" + ise.getMessage());
                        org.junit.jupiter.api.Assertions.assertTrue(
                                ise.getCause() instanceof java.util.concurrent.TimeoutException,
                                "cause 保留 TimeoutException");
                    } else {
                        org.junit.jupiter.api.Assertions.fail("期望 IllegalStateException，实际：" + t);
                    }
                })
                .verify();
    }

    // ------------------------------------------------------------------
    // 元数据透传锚（行绑定 id 等）
    // ------------------------------------------------------------------

    @Test
    void rowBoundIdentityAndDelegateMetadataCarriedThrough() {
        GatewayPlugin delegate = nonDelegating(ex -> Mono.empty());
        TimeoutGuardedPlugin plugin = new TimeoutGuardedPlugin(delegate, "row-id", T);
        assertEquals("row-id", plugin.pluginId());
        assertEquals(delegate.pluginName(), plugin.pluginName());
        assertEquals(delegate.phase(), plugin.phase());
        plugin.onConfigChange(new PluginConfig("row-id", "{}", 1L));
        plugin.onDestroy();
    }

    // ------------------------------------------------------------------
    // S24 位置模型：新重载把（携带位置配置的）ctx 原样交给委托的新重载——
    // 动态插件（新重载形态）才能拿到链位置生效配置；两段窗口语义不变
    // ------------------------------------------------------------------

    @Test
    void contextOverloadForwardsToDelegateWithSameContext() {
        java.util.concurrent.atomic.AtomicReference<fun.commons.gateway4j.plugin.api.PluginContext> seen =
                new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.atomic.AtomicBoolean oldSignatureCalled =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        GatewayPlugin delegate = new GatewayPlugin() {
            @Override public String pluginId() { return "dyn"; }
            @Override public String pluginName() { return "dyn"; }
            @Override public String phase() { return "PRE"; }
            @Override public int order() { return 0; }

            @Override
            public Mono<Void> execute(fun.commons.gateway4j.plugin.api.PluginContext ctx, PluginChain chain) {
                seen.set(ctx);
                return chain.execute(ctx.exchange());
            }

            @Override
            public Mono<Void> execute(ServerWebExchange ex, PluginChain chain) {
                oldSignatureCalled.set(true);
                return chain.execute(ex);
            }
        };
        PluginConfig effective = new PluginConfig("dyn", "{\"t\":1}", 1);
        // 生产调度器 + 宽松超时：及时委派 → 两段定时器全部取消，不超时
        TimeoutGuardedPlugin plugin = new TimeoutGuardedPlugin(delegate, "dyn", Duration.ofSeconds(30));
        fun.commons.gateway4j.plugin.api.PluginContext ctx =
                new fun.commons.gateway4j.plugin.api.DefaultPluginContext(exchange()).withConfig(effective);

        StepVerifier.create(plugin.execute(ctx, ex -> Mono.empty())).verifyComplete();

        assertSame(ctx, seen.get(), "包装器必须把 ctx 原样交给委托的新重载");
        assertSame(effective, seen.get().config(), "位置配置穿透超时包装器");
        assertFalse(oldSignatureCalled.get(), "新重载路径不得落回旧签名");
    }
}
