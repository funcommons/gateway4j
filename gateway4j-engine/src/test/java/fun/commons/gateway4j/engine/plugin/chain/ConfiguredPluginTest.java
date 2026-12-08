package fun.commons.gateway4j.engine.plugin.chain;

import fun.commons.gateway4j.plugin.api.DefaultPluginContext;
import fun.commons.gateway4j.plugin.api.GatewayPlugin;
import fun.commons.gateway4j.plugin.api.PluginChain;
import fun.commons.gateway4j.plugin.api.PluginConfig;
import fun.commons.gateway4j.plugin.api.PluginContext;
import org.junit.jupiter.api.Test;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * S24 位置模型：{@link ConfiguredPlugin} 携带链位置的生效配置。
 *
 * <ul>
 *   <li>新重载 {@code execute(ctx, chain)} 把 {@code ctx.withConfig(effective)} 交给委托——
 *       委托（含内置插件 B4/B5 迁移后）经 {@code ctx.config()} 拿到<b>当前链位置</b>的生效配置；</li>
 *   <li>{@code on_error} 通用键同样取自生效配置（定义 ‖ 位置覆盖）；</li>
 *   <li>旧构造（{@code (delegate, order)} / {@code (delegate, order, configJson)}）仍可用，
 *       行为与 S23 一致；</li>
 *   <li>旧签名 {@code execute(exchange, chain)} 仍原样透传（不经配置视图）。</li>
 * </ul>
 */
class ConfiguredPluginTest {

    /** 捕获引擎交给自己的 ctx 的最小插件（新、旧两个签名各记一笔）。 */
    private GatewayPlugin capturing(AtomicReference<PluginContext> ctxSeen,
                                    AtomicReference<ServerWebExchange> exchangeSeen) {
        return new GatewayPlugin() {
            @Override public String pluginId() { return "cap"; }
            @Override public String pluginName() { return "cap"; }
            @Override public String phase() { return "PRE"; }
            @Override public int order() { return 0; }

            @Override
            public Mono<Void> execute(PluginContext ctx, PluginChain chain) {
                ctxSeen.set(ctx);
                return chain.execute(ctx.exchange());
            }

            @Override
            public Mono<Void> execute(ServerWebExchange exchange, PluginChain chain) {
                exchangeSeen.set(exchange);
                return chain.execute(exchange);
            }
        };
    }

    private MockServerWebExchange exchange() {
        return MockServerWebExchange.builder(MockServerHttpRequest.get("/cap").build()).build();
    }

    @Test
    void newOverloadBindsEffectiveConfigIntoContext() {
        AtomicReference<PluginContext> ctxSeen = new AtomicReference<>();
        AtomicReference<ServerWebExchange> exchangeSeen = new AtomicReference<>();
        PluginConfig effective = new PluginConfig("cap", "{\"v\":9}", 7);
        ConfiguredPlugin configured = new ConfiguredPlugin(capturing(ctxSeen, exchangeSeen), 3, effective);

        MockServerWebExchange exchange = exchange();
        configured.execute(new DefaultPluginContext(exchange), ex -> Mono.empty()).block();

        assertSame(effective, ctxSeen.get().config(),
                "委托拿到的是本位置的生效配置（同一 PluginConfig 实例）");
        assertSame(exchange, ctxSeen.get().exchange(), "配置视图共享同一 exchange（get/set 语义不变）");
        assertNull(exchangeSeen.get(), "新重载路径不得落回旧签名");
        assertEquals(3, configured.order(), "order 仍由链位置决定（转发不变）");
    }

    @Test
    void eachExecutionGetsAFreshView() {
        AtomicReference<PluginContext> ctxSeen = new AtomicReference<>();
        AtomicReference<ServerWebExchange> exchangeSeen = new AtomicReference<>();
        ConfiguredPlugin configured = new ConfiguredPlugin(capturing(ctxSeen, exchangeSeen), 0,
                new PluginConfig("cap", "{}", 1));
        MockServerWebExchange exchange = exchange();
        PluginContext requestCtx = new DefaultPluginContext(exchange);

        configured.execute(requestCtx, ex -> Mono.empty()).block();
        PluginContext firstView = ctxSeen.get();
        configured.execute(requestCtx, ex -> Mono.empty()).block();

        assertNotSame(firstView, ctxSeen.get(),
                "每次执行各建自己的配置视图（不可变视图，无共享可变「当前配置」字段）");
        assertSame(firstView.config(), ctxSeen.get().config(), "生效配置本体不变");
    }

    @Test
    void onErrorComesFromTheEffectiveConfig() {
        GatewayPlugin delegate = capturing(new AtomicReference<>(), new AtomicReference<>());
        assertEquals(ConfiguredPlugin.ON_ERROR_CLOSE,
                new ConfiguredPlugin(delegate, 0,
                        new PluginConfig("cap", "{\"on_error\":\"close\"}", 1)).onError(),
                "on_error 取自生效配置");
        assertEquals(ConfiguredPlugin.ON_ERROR_OPEN,
                new ConfiguredPlugin(delegate, 0,
                        new PluginConfig("cap", "{\"on_error\":\"open\"}", 1)).onError(),
                "构造期只读生效配置——生效配置 open → 不短路（无定义串参与）");
    }

    @Test
    void legacyStringConstructorStillWorks() {
        GatewayPlugin delegate = capturing(new AtomicReference<>(), new AtomicReference<>());
        ConfiguredPlugin configured = new ConfiguredPlugin(delegate, 0, "{\"on_error\":\"close\"}");
        assertEquals(ConfiguredPlugin.ON_ERROR_CLOSE, configured.onError(),
                "旧 String 构造的 on_error 口径不变");
        assertEquals("{\"on_error\":\"close\"}", configured.effectiveConfig().config(),
                "effectiveConfig() 可访问，配置串即构造入参");
        assertEquals(0L, configured.effectiveConfig().configVersion());
    }

    @Test
    void legacyTwoArgConstructorStillWorks() {
        GatewayPlugin delegate = capturing(new AtomicReference<>(), new AtomicReference<>());
        ConfiguredPlugin configured = new ConfiguredPlugin(delegate, 2);
        assertEquals(ConfiguredPlugin.ON_ERROR_OPEN, configured.onError(), "无配置 → fail-open 默认");
        assertNotNull(configured.effectiveConfig(), "effectiveConfig() 恒非 null");
        assertNull(configured.effectiveConfig().config(), "无配置构造 → 配置串为 null");
    }

    @Test
    void oldSignatureStillDelegatesRawExchange() {
        AtomicReference<PluginContext> ctxSeen = new AtomicReference<>();
        AtomicReference<ServerWebExchange> exchangeSeen = new AtomicReference<>();
        ConfiguredPlugin configured = new ConfiguredPlugin(capturing(ctxSeen, exchangeSeen), 0,
                new PluginConfig("cap", "{\"v\":1}", 1));
        MockServerWebExchange exchange = exchange();

        configured.execute(exchange, ex -> Mono.empty()).block();

        assertSame(exchange, exchangeSeen.get(), "旧签名照旧透传（不经配置视图，S23 口径）");
        assertNull(ctxSeen.get(), "旧签名路径不触碰 ctx");
    }

    @Test
    void metadataAndLifecycleForwardToDelegate() {
        AtomicReference<PluginConfig> configSeen = new AtomicReference<>();
        AtomicReference<Boolean> destroyed = new AtomicReference<>(false);
        GatewayPlugin delegate = new GatewayPlugin() {
            @Override public String pluginId() { return "dep-id"; }
            @Override public String pluginName() { return "dep-name"; }
            @Override public String phase() { return "POST"; }
            @Override public int order() { return 99; }
            @Override public boolean skip(ServerWebExchange ex) { return true; }
            @Override public void onConfigChange(PluginConfig config) { configSeen.set(config); }
            @Override public void onDestroy() { destroyed.set(true); }
            @Override public Mono<Void> execute(ServerWebExchange ex, PluginChain chain) {
                return Mono.empty();
            }
        };
        ConfiguredPlugin configured = new ConfiguredPlugin(delegate, 0);

        assertEquals("dep-id", configured.pluginId());
        assertEquals("dep-name", configured.pluginName());
        assertEquals("POST", configured.phase());
        assertEquals(0, configured.order(), "order = 链位置给的顺序（不再取委托内置 order）");
        assertTrue(configured.skip(exchange()), "skip 转发给委托");
        PluginConfig pushed = new PluginConfig("dep-id", "{}", 5);
        configured.onConfigChange(pushed);
        assertSame(pushed, configSeen.get(), "onConfigChange 转发给委托");
        configured.onDestroy();
        assertEquals(Boolean.TRUE, destroyed.get(), "onDestroy 转发给委托");
    }
}
