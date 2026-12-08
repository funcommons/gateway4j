package fun.commons.gateway4j.plugin.api;

import org.junit.jupiter.api.Test;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import static org.junit.jupiter.api.Assertions.*;

class AbstractGatewayPluginTest {

    static class TestPlugin extends AbstractGatewayPlugin {

        TestPlugin(String pluginId, String pluginName, String phase, int order) {
            super(pluginId, pluginName, phase, order);
        }

        @Override
        public Mono<Void> execute(ServerWebExchange exchange, PluginChain chain) {
            return Mono.empty();
        }
    }

    private final TestPlugin plugin = new TestPlugin("test", "测试插件", "PRE", 10);

    @Test
    void pluginId() {
        assertEquals("test", plugin.pluginId());
    }

    @Test
    void pluginName() {
        assertEquals("测试插件", plugin.pluginName());
    }

    @Test
    void phase() {
        assertEquals("PRE", plugin.phase());
    }

    @Test
    void order() {
        assertEquals(10, plugin.order());
    }

    @Test
    void skipDefaultFalse() {
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/test").build()).build();
        assertFalse(plugin.skip(exchange));
    }

    @Test
    void onConfigChangeNoOp() {
        PluginConfig config = new PluginConfig("test", "{}", 1);
        assertDoesNotThrow(() -> plugin.onConfigChange(config));
    }

    @Test
    void onDestroyNoOp() {
        assertDoesNotThrow(() -> plugin.onDestroy());
    }

    /**
     * S24 位置模型 SPI：只实现旧签名 {@code execute(exchange, chain)} 的插件，被引擎以
     * 新重载 {@code execute(ctx, chain)} 调用时，default 实现落回旧签名并交出
     * {@code ctx.exchange()}——第三方 JAR / Groovy 插件行为不变（拿不到位置配置是设计内边界）。
     */
    @Test
    void defaultContextOverloadFallsBackToExchangeExecute() {
        java.util.concurrent.atomic.AtomicReference<ServerWebExchange> seen =
                new java.util.concurrent.atomic.AtomicReference<>();
        TestPlugin fallback = new TestPlugin("cap", "cap", "PRE", 0) {
            @Override
            public Mono<Void> execute(ServerWebExchange exchange, PluginChain chain) {
                seen.set(exchange);
                return Mono.empty();
            }
        };
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/spi").build()).build();

        fallback.execute(new DefaultPluginContext(exchange), ex -> Mono.empty()).block();

        assertSame(exchange, seen.get(), "default 新重载必须以 ctx.exchange() 落回旧签名");
    }
}
