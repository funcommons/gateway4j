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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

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

    /** 反射读管道池本体（取在途管道引用用）。 */
    private static fun.commons.gateway4j.plugin.builtins.common.BoundedResourcePool<?> poolOf(
            LoggingElasticsearchPlugin plugin) {
        try {
            Field f = LoggingElasticsearchPlugin.class.getDeclaredField("pipelines");
            f.setAccessible(true);
            return (fun.commons.gateway4j.plugin.builtins.common.BoundedResourcePool<?>) f.get(plugin);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("缺少按配置串的管道池字段 pipelines（S24-B5 未实现？）", e);
        }
    }

    /**
     * 停运管道不得借在途 offer 复活（S24-F 复核补钉）：请求 A 的 getOrCreate 已拿到管道 P，
     * 定义变更（closeAll → P.stop）先到，随后 A 的后置段采集（collectLog → P.offer）才到——
     * 若 offer 仍走 ensureStarted（running CAS false→true），P 的调度线程会被重新拉起，
     * 而 P 已不在池里、永远无人再 stop = 线程 + 定时器泄漏。stop 后 offer 必须直接丢弃。
     */
    @Test
    void stoppedPipelineIsNotResurrectedByLateOffer() throws Exception {
        LoggingElasticsearchPlugin plugin = new LoggingElasticsearchPlugin();
        String cfgB = "{\"enabled\":true,\"host\":\"http://127.0.0.1\",\"port\":1}";
        plugin.onConfigChange(esConfig(cfgB));
        run(plugin, cfgB);

        // 在途引用：closeAll 前请求已从池里拿到的管道 P
        java.util.concurrent.atomic.AtomicReference<Object> stale = new java.util.concurrent.atomic.AtomicReference<>();
        poolOf(plugin).forEachValue(stale::set);
        assertNotNull(stale.get(), "前提：管道已被建出");

        // 定义变更 → closeAll 停全部清空（P 已不在池）
        plugin.onConfigChange(esConfig("{\"enabled\":false}"));
        assertEquals(0, pipelinesOf(plugin), "前提：定义变更已清空管道池");

        // 在途采集迟到：对已停的 P offer（EsPipeline 包内可见，直调同 collectLog 内路径；
        // logData 与生产一致用可变 Map——offer 会对 String 值原地脱敏改写）
        Object pipeline = stale.get();
        java.lang.reflect.Method offer =
                pipeline.getClass().getDeclaredMethod("offer", java.util.Map.class);
        offer.setAccessible(true);
        offer.invoke(pipeline, new java.util.LinkedHashMap<>(java.util.Map.of("path", "/late")));

        // 复活即泄漏：调度线程不得被重新拉起
        Field schedulerField = pipeline.getClass().getDeclaredField("scheduler");
        schedulerField.setAccessible(true);
        assertNull(schedulerField.get(pipeline), "已停管道被在途 offer 复活 = 调度线程泄漏");
        Field runningField = pipeline.getClass().getDeclaredField("running");
        runningField.setAccessible(true);
        assertFalse(((java.util.concurrent.atomic.AtomicBoolean) runningField.get(pipeline)).get(),
                "已停管道的 running 闸不得被在途 offer 重开");
        plugin.onDestroy();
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
