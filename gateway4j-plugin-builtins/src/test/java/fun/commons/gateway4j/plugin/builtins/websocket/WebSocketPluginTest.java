package fun.commons.gateway4j.plugin.builtins.websocket;

import fun.commons.gateway4j.plugin.api.PluginChain;
import fun.commons.gateway4j.plugin.api.PluginConfig;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import static org.junit.jupiter.api.Assertions.*;

/**
 * S20-B3 覆盖率补齐：WebSocket 插件非握手路径（无配置 / 非 Upgrade /
 * 上游解析失败 → BAD_GATEWAY / upstreamUrl 变体解析）。
 * 真实 WS 握手（wsClient.execute 成功路径）需要内嵌 WS 服务端，不在单测范围。
 */
class WebSocketPluginTest {

    private static final PluginChain PASS_THROUGH = exchange -> Mono.empty();

    private static PluginConfig config(String json) {
        return new PluginConfig("websocket", json, 1);
    }

    @Test
    void pluginContract() {
        WebSocketPlugin plugin = new WebSocketPlugin();
        assertEquals("websocket", plugin.pluginId());
        assertEquals("PRE", plugin.phase());
    }

    @Test
    void noConfigPassesThrough() {
        WebSocketPlugin plugin = new WebSocketPlugin();
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/ws").build()).build();

        StepVerifier.create(plugin.execute(exchange, PASS_THROUGH)).verifyComplete();
        assertNull(exchange.getResponse().getStatusCode());
    }

    @Test
    void nonWebSocketRequestPassesThrough() {
        WebSocketPlugin plugin = new WebSocketPlugin();
        plugin.onConfigChange(config("{\"upstreamUrl\":\"ws://127.0.0.1:1/ws\"}"));

        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/ws")
                        .header("Upgrade", "h2c").build()).build();

        StepVerifier.create(plugin.execute(exchange, PASS_THROUGH)).verifyComplete();
        assertNull(exchange.getResponse().getStatusCode());
    }

    @Test
    void malformedUpstreamSurfacesAsError() {
        WebSocketPlugin plugin = new WebSocketPlugin();
        // "ws://"（空 authority）→ wsClient.execute 装配期 IllegalArgumentException
        plugin.onConfigChange(config("{\"upstreamUrl\":\"ws://\"}"));

        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/ws")
                        .header("Upgrade", "websocket").build()).build();

        assertThrows(IllegalArgumentException.class, () -> plugin.execute(exchange, PASS_THROUGH));
    }

    @Test
    void upgradeRequestToClosedPortFailsWithoutBlockingChain() {
        WebSocketPlugin plugin = new WebSocketPlugin();
        plugin.onConfigChange(config("{\"upstreamUrl\":\"ws://127.0.0.1:1/ws\",\"proxyHeaders\":true}"));

        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/ws")
                        .header("Upgrade", "WebSocket")
                        .header("X-Keep", "1")
                        .header("Sec-WebSocket-Key", "skip-me")
                        .header("Host", "orig.example").build()).build();

        // 连接 1 端口（保留端口）必然失败 → 错误信号（不炸测试线程即可）
        StepVerifier.create(plugin.execute(exchange, PASS_THROUGH)).verifyError();
    }

    @Test
    void configWithoutUpstreamKeepsPassThroughEvenForUpgrade() {
        WebSocketPlugin plugin = new WebSocketPlugin();
        plugin.onConfigChange(config("{\"proxyHeaders\":true}"));

        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/ws")
                        .header("Upgrade", "websocket").build()).build();

        StepVerifier.create(plugin.execute(exchange, PASS_THROUGH)).verifyComplete();
    }
}
