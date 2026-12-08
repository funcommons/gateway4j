package fun.commons.gateway4j.plugin.api;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.server.MockServerWebExchange;

import static org.junit.jupiter.api.Assertions.*;

class PluginContextTest {

    private MockServerWebExchange createExchange() {
        return MockServerWebExchange.builder(
                org.springframework.mock.http.server.reactive.MockServerHttpRequest.get("/test").build()
        ).build();
    }

    @Test
    void setAndGetString() {
        PluginContext ctx = new DefaultPluginContext(createExchange());
        ctx.set("test-key", "hello");
        assertEquals("hello", ctx.get("test-key", String.class));
    }

    @Test
    void setAndGetObject() {
        PluginContext ctx = new DefaultPluginContext(createExchange());
        ctx.set("num-key", 42);
        assertEquals(42, ctx.get("num-key", Integer.class));
    }

    @Test
    void getMissingKeyReturnsNull() {
        PluginContext ctx = new DefaultPluginContext(createExchange());
        assertNull(ctx.get("nonexistent", String.class));
    }

    @Test
    void typeMismatchThrowsClassCast() {
        PluginContext ctx = new DefaultPluginContext(createExchange());
        ctx.set("string-key", "not-a-number");
        assertThrows(ClassCastException.class, () -> ctx.get("string-key", Integer.class));
    }

    @Test
    void exchange() {
        MockServerWebExchange exchange = createExchange();
        PluginContext ctx = new DefaultPluginContext(exchange);
        assertSame(exchange, ctx.exchange());
    }

    @Test
    void overwritesExistingKey() {
        PluginContext ctx = new DefaultPluginContext(createExchange());
        ctx.set("key", "first");
        ctx.set("key", "second");
        assertEquals("second", ctx.get("key", String.class));
    }

    // ==================== S24 位置模型：每位置生效配置（ctx.config() / withConfig） ====================

    @Test
    void configDefaultsToNull() {
        PluginContext ctx = new DefaultPluginContext(createExchange());
        assertNull(ctx.config(), "请求级 ctx（runner 建的）不带配置：config() 为 null");
    }

    @Test
    void withConfigCarriesConfigAndSharesAttributes() {
        PluginConfig config = new PluginConfig("p", "{\"v\":1}", 3);
        PluginContext base = new DefaultPluginContext(createExchange());
        PluginContext view = base.withConfig(config);

        assertSame(config, view.config(), "withConfig 视图携带给定生效配置");
        assertSame(base.exchange(), view.exchange(), "视图与原 ctx 共享同一 exchange");
        // get/set 语义不变，且两个视图互通（同一 attribute map）
        view.set("k", "v");
        assertEquals("v", base.get("k", String.class));
        base.set("k2", 1);
        assertEquals(1, view.get("k2", Integer.class));
    }

    @Test
    void withConfigDoesNotMutateBaseContext() {
        PluginContext base = new DefaultPluginContext(createExchange());
        PluginContext view = base.withConfig(new PluginConfig("p", "{}", 0));
        assertNull(base.config(), "withConfig 只产生新视图，不得改写原 ctx 的配置");
        assertNotNull(view.config());
    }

    @Test
    void withConfigAcceptsNull() {
        PluginContext base = new DefaultPluginContext(createExchange());
        assertNull(base.withConfig(null).config(), "显式 null 配置合法（config() 仍为 null）");
    }
}
