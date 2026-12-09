package fun.commons.gateway4j.plugin.builtins.logging.elasticsearch;

import fun.commons.gateway4j.plugin.api.DefaultPluginContext;
import fun.commons.gateway4j.plugin.api.PluginChain;
import fun.commons.gateway4j.plugin.api.PluginConfig;
import fun.commons.gateway4j.plugin.api.PluginContext;
import org.junit.jupiter.api.Test;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.lang.reflect.Field;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * S24-B5 位置模型契约（契约 §16.7 目标模型 6）：logging-es 按<b>生效配置串</b>各建一份
 * 「管道」（WebClient + 调度线程 + 缓冲 + running），定义变更（onConfigChange）→ 停全部
 * 清空懒重建，onDestroy → 停全部；启用/采样门控跟随位置配置（旧签名退回定义配置）。
 * 上游 host 用 127.0.0.1 死端口（同既有测试口径，不连任何真实服务）。
 */
class LoggingEsPipelinePoolTest {

    private static final PluginChain PASS_THROUGH = exchange -> Mono.empty();

    private static PluginConfig esConfig(String json) {
        return new PluginConfig("logging-es", json, 1);
    }

    private static PluginContext ctx(MockServerWebExchange exchange, String effectiveJson) {
        return new DefaultPluginContext(exchange, new PluginConfig("p", effectiveJson, 2));
    }

    private static MockServerWebExchange get(String path) {
        return MockServerWebExchange.builder(MockServerHttpRequest.get(path).build()).build();
    }

    /** 跑一拍：位置配置生效 → 链完成 → 后置段采集（管道被建 / 复用）。 */
    private static void run(LoggingElasticsearchPlugin plugin, String cfg) {
        StepVerifier.create(plugin.execute(ctx(get("/x"), cfg), PASS_THROUGH)).verifyComplete();
    }

    /** 反射读管道池条目数（私有字段经 BoundedResourcePool#size()；缺字段即测试红）。 */
    private static int pipelinesOf(LoggingElasticsearchPlugin plugin) {
        try {
            Field f = LoggingElasticsearchPlugin.class.getDeclaredField("pipelines");
            f.setAccessible(true);
            return ((fun.commons.gateway4j.plugin.builtins.common.BoundedResourcePool<?>) f.get(plugin)).size();
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("缺少按配置串的管道池字段 pipelines（S24-B5 未实现？）", e);
        }
    }

    @Test
    void pipelinesArePooledPerEffectiveConfigAndClosedOnConfigChangeAndDestroy() {
        LoggingElasticsearchPlugin plugin = new LoggingElasticsearchPlugin();
        plugin.onConfigChange(esConfig(
                "{\"enabled\":true,\"host\":\"http://127.0.0.1\",\"port\":1}"));
        String cfgB = "{\"enabled\":true,\"host\":\"http://127.0.0.1\",\"port\":2,\"indexName\":\"b-idx\"}";
        String cfgC = "{\"enabled\":true,\"host\":\"http://127.0.0.1\",\"port\":3,\"indexName\":\"c-idx\"}";

        run(plugin, cfgB);
        run(plugin, cfgC);
        assertEquals(2, pipelinesOf(plugin), "两份生效配置必须各建一份管道");

        // 定义变更 → 停全部清空（懒重建）
        plugin.onConfigChange(esConfig("{\"enabled\":false}"));
        assertEquals(0, pipelinesOf(plugin), "定义变更必须停全部管道");

        // onDestroy → 停全部
        run(plugin, cfgB);
        plugin.onDestroy();
        assertEquals(0, pipelinesOf(plugin), "onDestroy 必须停全部管道");
    }

    /** 门控跟随生效配置：定义 disabled + 位置 enabled → 采集；旧签名退回定义（不采集）。 */
    @Test
    void gatingFollowsEffectiveConfig() {
        LoggingElasticsearchPlugin plugin = new LoggingElasticsearchPlugin();
        plugin.onConfigChange(esConfig("{\"enabled\":false}"));

        run(plugin, "{\"enabled\":true,\"host\":\"http://127.0.0.1\",\"port\":1}");
        assertEquals(1, pipelinesOf(plugin), "位置配置 enabled=true 必须生效（管道被建）");

        StepVerifier.create(plugin.execute(get("/x"), PASS_THROUGH)).verifyComplete();
        assertEquals(1, pipelinesOf(plugin), "旧签名按定义配置 disabled 不采集（不建管道）");
        plugin.onDestroy();
    }
}
