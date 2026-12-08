package fun.commons.gateway4j.engine.plugin.runtime;

import fun.commons.gateway4j.common.model.Plugin;
import fun.commons.gateway4j.plugin.api.GatewayPlugin;
import fun.commons.gateway4j.plugin.api.PluginChain;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class PluginInstanceRegistryTest {

    @Test
    void applyPluginConfigsPushesConfigToInstances() {
        AtomicReference<String> received = new AtomicReference<>();
        GatewayPlugin mock = new GatewayPlugin() {
            @Override public String pluginId() { return "mock"; }
            @Override public String pluginName() { return "mock"; }
            @Override public String phase() { return "PRE"; }
            @Override public int order() { return 0; }
            @Override public Mono<Void> execute(ServerWebExchange exchange, PluginChain chain) {
                return chain.execute(exchange);
            }
            @Override public void onConfigChange(fun.commons.gateway4j.plugin.api.PluginConfig config) {
                received.set(config.config());
            }
        };
        PluginInstanceRegistry registry = new PluginInstanceRegistry();
        registry.register(mock);

        Plugin row = Plugin.builder().id(1L).pluginId("mock").pluginType("BUILTIN")
                .status("ENABLED").config("{\"statusCode\":200}").configVersion(3L).build();
        registry.applyPluginConfigs(List.of(row));

        assertEquals("{\"statusCode\":200}", received.get());
    }

    /**
     * S24-B2a（A2 收口）：推送配置抛异常时不得记住新配置——{@code lastConfigs.put}
     * 必须发生在 {@code onConfigChange} 成功之后。此前顺序反了：推坏配置虽然
     * fail-open 不炸装载，但 {@link PluginInstanceRegistry#lastConfig} 已被改写成
     * 新串，GROUP 成员（B4/B5 起还有内置插件定义配置兜底）会拿到一份
     * 「连定义行自己都没推成功」的配置。
     */
    @Test
    void failedConfigPushKeepsPreviousLastConfig() {
        AtomicReference<String> received = new AtomicReference<>();
        GatewayPlugin picky = new GatewayPlugin() {
            @Override public String pluginId() { return "picky"; }
            @Override public String pluginName() { return "picky"; }
            @Override public String phase() { return "PRE"; }
            @Override public int order() { return 0; }
            @Override public Mono<Void> execute(ServerWebExchange exchange, PluginChain chain) {
                return chain.execute(exchange);
            }
            @Override public void onConfigChange(fun.commons.gateway4j.plugin.api.PluginConfig config) {
                if (config.config().contains("boom")) {
                    throw new RuntimeException("bad config");
                }
                received.set(config.config());
            }
        };
        PluginInstanceRegistry registry = new PluginInstanceRegistry();
        registry.register(picky);

        Plugin good = Plugin.builder().id(1L).pluginId("picky").pluginType("BUILTIN")
                .status("ENABLED").config("{\"ok\":true}").configVersion(1L).build();
        registry.applyPluginConfigs(List.of(good));

        Plugin bad = Plugin.builder().id(1L).pluginId("picky").pluginType("BUILTIN")
                .status("ENABLED").config("{\"boom\":1}").configVersion(2L).build();
        assertDoesNotThrow(() -> registry.applyPluginConfigs(List.of(bad)));

        fun.commons.gateway4j.plugin.api.PluginConfig last = registry.lastConfig("picky");
        assertNotNull(last, "首次成功推送后应有 lastConfig 记录");
        assertEquals("{\"ok\":true}", last.config(),
                "推送失败 → lastConfig 保持上一次成功推送的定义配置，不得被坏配置改写");
        assertEquals("{\"ok\":true}", received.get());
    }

    @Test
    void brokenPluginConfigIsFailOpen() {
        GatewayPlugin boom = new GatewayPlugin() {
            @Override public String pluginId() { return "boom"; }
            @Override public String pluginName() { return "boom"; }
            @Override public String phase() { return "PRE"; }
            @Override public int order() { return 0; }
            @Override public Mono<Void> execute(ServerWebExchange exchange, PluginChain chain) {
                return chain.execute(exchange);
            }
            @Override public void onConfigChange(fun.commons.gateway4j.plugin.api.PluginConfig config) {
                throw new RuntimeException("bad config");
            }
        };
        PluginInstanceRegistry registry = new PluginInstanceRegistry();
        registry.register(boom);

        Plugin row = Plugin.builder().id(1L).pluginId("boom").pluginType("BUILTIN")
                .status("ENABLED").config("{invalid").build();

        assertDoesNotThrow(() -> registry.applyPluginConfigs(List.of(row)));
    }

    @Test
    void unknownPluginIdIsNotRegistered() {
        PluginInstanceRegistry registry = new PluginInstanceRegistry();
        assertFalse(registry.isRegistered("whatever"));
        assertNull(registry.find("whatever"));

        Plugin row = Plugin.builder().id(1L).pluginId("whatever").pluginType("GROOVY")
                .status("ENABLED").config("{}").build();
        assertDoesNotThrow(() -> registry.applyPluginConfigs(List.of(row)));
    }
}
