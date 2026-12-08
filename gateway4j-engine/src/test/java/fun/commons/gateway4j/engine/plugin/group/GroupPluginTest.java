package fun.commons.gateway4j.engine.plugin.group;

import fun.commons.gateway4j.plugin.api.GatewayPlugin;
import fun.commons.gateway4j.plugin.api.PluginChain;
import org.junit.jupiter.api.Test;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class GroupPluginTest {

    private MockServerWebExchange createExchange() {
        return MockServerWebExchange.builder(MockServerHttpRequest.get("/test").build()).build();
    }

    static class TrackingPlugin implements GatewayPlugin {
        private final String id;
        private final List<String> log;

        TrackingPlugin(String id, List<String> log) {
            this.id = id;
            this.log = log;
        }

        @Override public String pluginId() { return id; }
        @Override public String pluginName() { return id; }
        @Override public String phase() { return "PRE"; }
        @Override public int order() { return 0; }

        @Override
        public Mono<Void> execute(ServerWebExchange exchange, PluginChain chain) {
            log.add(id);
            return chain.execute(exchange);
        }
    }

    @Test
    void groupExecutesMembersThenContinuesParent() {
        List<String> log = new ArrayList<>();

        GatewayPlugin member1 = new TrackingPlugin("member1", log);
        GatewayPlugin member2 = new TrackingPlugin("member2", log);
        GroupPlugin group = new GroupPlugin("group", "组插件", "PRE", 0, List.of(member1, member2));

        GatewayPlugin afterGroup = new TrackingPlugin("after", log);

        PluginChain parentChain = new PluginChain() {
            private boolean groupCalled = false;

            @Override
            public Mono<Void> execute(ServerWebExchange exchange) {
                if (!groupCalled) {
                    groupCalled = true;
                    return group.execute(exchange, this);
                }
                return afterGroup.execute(exchange, new PluginChain() {
                    @Override
                    public Mono<Void> execute(ServerWebExchange exchange) {
                        return Mono.empty();
                    }
                });
            }
        };

        StepVerifier.create(parentChain.execute(createExchange())).verifyComplete();
        assertEquals(List.of("member1", "member2", "after"), log);
    }

    @Test
    void membersReturnsList() {
        TrackingPlugin m1 = new TrackingPlugin("m1", new ArrayList<>());
        TrackingPlugin m2 = new TrackingPlugin("m2", new ArrayList<>());
        GroupPlugin group = new GroupPlugin("g", "组", "PRE", 0, List.of(m1, m2));
        assertEquals(2, group.members().size());
    }

    // ==================== S24 位置模型：组经新重载执行、成员各取自己定义行的配置 ====================

    /** 捕获引擎交进来的 ctx 的成员插件（新重载形态，B4/B5 之后内置插件的口径）。 */
    static class CtxCapturingPlugin implements GatewayPlugin {
        private final String id;
        private final List<String> log;
        final java.util.concurrent.atomic.AtomicReference<fun.commons.gateway4j.plugin.api.PluginContext> seen =
                new java.util.concurrent.atomic.AtomicReference<>();

        CtxCapturingPlugin(String id, List<String> log) {
            this.id = id;
            this.log = log;
        }

        @Override public String pluginId() { return id; }
        @Override public String pluginName() { return id; }
        @Override public String phase() { return "PRE"; }
        @Override public int order() { return 0; }

        @Override
        public Mono<Void> execute(fun.commons.gateway4j.plugin.api.PluginContext ctx, PluginChain chain) {
            seen.set(ctx);
            log.add(id);
            return chain.execute(ctx.exchange());
        }

        @Override
        public Mono<Void> execute(ServerWebExchange ex, PluginChain chain) {
            // 旧签名兜底（与接口 default 同口径：经 ctx.exchange() 落回；仅为满足接口）
            return execute(new fun.commons.gateway4j.plugin.api.DefaultPluginContext(ex), chain);
        }
    }

    private fun.commons.gateway4j.common.model.Plugin defRow(long id, String pluginId, String config) {
        return fun.commons.gateway4j.common.model.Plugin.builder()
                .id(id).pluginId(pluginId).pluginName(pluginId)
                .pluginType("BUILTIN").status("ENABLED").config(config).build();
    }

    /** 组成员各自绑定自己定义行的最近一次配置（契约目标模型 7；组的位置配置只作用于组本身）。 */
    @Test
    void membersReceiveTheirOwnDefinitionConfigFromRegistry() {
        List<String> log = new ArrayList<>();
        fun.commons.gateway4j.engine.plugin.runtime.PluginInstanceRegistry registry =
                new fun.commons.gateway4j.engine.plugin.runtime.PluginInstanceRegistry();
        CtxCapturingPlugin member1 = new CtxCapturingPlugin("member1", log);
        CtxCapturingPlugin member2 = new CtxCapturingPlugin("member2", log);
        registry.register(member1);
        registry.register(member2);
        // 推配置（装载路径）→ registry 顺手记住每个 plugin_id 最近一次 PluginConfig
        registry.applyPluginConfigs(List.of(
                defRow(1L, "member1", "{\"v\":\"one\"}"),
                defRow(2L, "member2", "{\"v\":\"two\"}")));

        GroupPlugin group = new GroupPlugin("g", "组", "PRE", 0, List.of(member1, member2), registry);
        MockServerWebExchange exchange = createExchange();
        StepVerifier.create(group.execute(
                        new fun.commons.gateway4j.plugin.api.DefaultPluginContext(exchange),
                        ex -> Mono.empty()))
                .verifyComplete();

        assertEquals(List.of("member1", "member2"), log);
        assertEquals("{\"v\":\"one\"}", member1.seen.get().config().config(),
                "成员 1 拿自己定义行的配置");
        assertEquals("{\"v\":\"two\"}", member2.seen.get().config().config(),
                "成员 2 拿自己定义行的配置（不是组的、也不是别人的）");
    }

    /** 组 ctx 原样透传给成员（registry 取不到成员配置 / 无 registry 形态）。 */
    @Test
    void groupContextPassesThroughWhenMemberHasNoConfig() {
        List<String> log = new ArrayList<>();
        CtxCapturingPlugin member = new CtxCapturingPlugin("member", log);
        // 旧构造形态（无 registry）：成员原样拿组 ctx（无配置）
        GroupPlugin group = new GroupPlugin("g", "组", "PRE", 0, List.of(member));
        fun.commons.gateway4j.plugin.api.PluginContext groupCtx =
                new fun.commons.gateway4j.plugin.api.DefaultPluginContext(createExchange());

        StepVerifier.create(group.execute(groupCtx, ex -> Mono.empty())).verifyComplete();

        assertSame(groupCtx, member.seen.get(), "无成员配置时组 ctx 原样透传");
        assertNull(member.seen.get().config());
    }

    /** 旧签名调组（不经 runner）：成员照样执行、拿到的 exchange 是入口那个。 */
    @Test
    void oldSignatureGroupExecutionStillWorks() {
        List<String> log = new ArrayList<>();
        CtxCapturingPlugin member = new CtxCapturingPlugin("member", log);
        GroupPlugin group = new GroupPlugin("g", "组", "PRE", 0, List.of(member));
        MockServerWebExchange exchange = createExchange();

        StepVerifier.create(group.execute(exchange, ex -> Mono.empty())).verifyComplete();

        assertEquals(List.of("member"), log);
        assertSame(exchange, member.seen.get().exchange(), "旧签名入口下成员看到的 exchange 不变");
    }
}
