package fun.commons.gateway4j.plugin.builtins.sharing;

import fun.commons.gateway4j.plugin.api.PluginChain;
import org.junit.jupiter.api.Test;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * S23-B3 单链合并 + 死代码修复：{@link SharingPlugin} 单实例，phase=PRE（实际只在
 * 前置段干活，F 步裁决：描述性元数据必须如实）；旧实现
 * {@code mutate().header(...).build()} 的结果被丢弃（死代码）——本批改为真的传播：
 * 有 {@code gw4j:shared:*} 属性时下游请求头带 {@code X-Gw4j-<key>}，无则透传原
 * exchange。旧双实例断言（sharing-post）已随合并有意作废。
 */
class SharingPluginTest {

    @Test
    void pluginIdAndMergedPhase() {
        SharingPlugin plugin = new SharingPlugin();
        assertEquals("sharing", plugin.pluginId());
        assertEquals("PRE", plugin.phase(),
                "只剩前置段：phase 元数据必须如实（F 步裁决，AROUND 误导 stages 与统计标签）");
    }

    @Test
    void setAndGetSharedData() {
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/test").build()).build();

        SharingPlugin.setSharedData(exchange, "userId", "user-123");
        assertEquals("user-123", SharingPlugin.getSharedData(exchange, "userId"));
    }

    @Test
    void getMissingSharedDataReturnsNull() {
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/test").build()).build();

        assertNull(SharingPlugin.getSharedData(exchange, "nonexistent"));
    }

    /** 死代码修复钉：有共享数据 → 下游（转发）请求头带 X-Gw4j-<key>。 */
    @Test
    void sharedDataIsPropagatedAsDownstreamHeaders() {
        SharingPlugin plugin = new SharingPlugin();
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/test").build()).build();
        SharingPlugin.setSharedData(exchange, "userId", "user-123");
        SharingPlugin.setSharedData(exchange, "tenant", "acme");
        AtomicReference<org.springframework.web.server.ServerWebExchange> seen = new AtomicReference<>();

        StepVerifier.create(plugin.execute(exchange, ex -> {
            seen.set(ex);
            return Mono.empty();
        })).verifyComplete();

        assertNotNull(seen.get());
        assertEquals("user-123", seen.get().getRequest().getHeaders().getFirst("X-Gw4j-userId"),
                "共享属性必须真的变成下游请求头（旧实现 mutate 结果被丢弃）");
        assertEquals("acme", seen.get().getRequest().getHeaders().getFirst("X-Gw4j-tenant"));
    }

    /** 无共享数据 → 透传原 exchange（不 mutate，零开销锚）。 */
    @Test
    void noSharedDataPassesOriginalExchangeThrough() {
        SharingPlugin plugin = new SharingPlugin();
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/test").build()).build();
        AtomicReference<org.springframework.web.server.ServerWebExchange> seen = new AtomicReference<>();

        StepVerifier.create(plugin.execute(exchange, ex -> {
            seen.set(ex);
            return Mono.empty();
        })).verifyComplete();

        assertSame(exchange, seen.get());
        assertNull(seen.get().getRequest().getHeaders().getFirst("X-Gw4j-userId"));
    }
}
