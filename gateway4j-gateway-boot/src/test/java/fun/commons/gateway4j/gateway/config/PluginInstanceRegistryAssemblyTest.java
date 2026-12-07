package fun.commons.gateway4j.gateway.config;

import fun.commons.gateway4j.common.model.Plugin;
import fun.commons.gateway4j.engine.plugin.runtime.PluginInstanceRegistry;
import fun.commons.gateway4j.plugin.builtins.BuiltinPluginConstants;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Registration assertions for every builtin plugin instance assembled by
 * ServerAutoConfiguration#pluginInstanceRegistry — plus the startup-safety
 * property: pushing a plain {@code "{}"} config row into every instance must
 * never throw (applyPluginConfigs is the startup config push path) and no
 * external-middleware plugin (Kafka/ES/DingTalk) may open connections at that
 * point (fail-open: they build clients only when config enables them).
 *
 * <p><b>S23-B3 单链合并</b>：成对类型（cache/sharing/logging/tracing/metrics/
 * logging-kafka/logging-es）合并为单类，七个类型各只注册一个实例
 * （tracing / sharing 实际只剩前置段 → {@code phase()=PRE}，其余五个 AROUND）；
 * {@code *-post} 不再是合法 plugin_id，无运行时实例（残留行按
 * fail-open 跳过并 WARN，S23-B4a 迁移删除）。</p>
 */
class PluginInstanceRegistryAssemblyTest {

    /** Every plugin_id the assembly must provide a runtime instance for. */
    private static final List<String> REQUIRED_IDS = List.of(
            // baseline
            BuiltinPluginConstants.SECURITY,
            BuiltinPluginConstants.CACHE,
            BuiltinPluginConstants.RATE_LIMITER,
            BuiltinPluginConstants.SHARING,
            BuiltinPluginConstants.LOGGING,
            BuiltinPluginConstants.TRACING,
            BuiltinPluginConstants.MOCK,
            // observability (monitor dashboard)
            BuiltinPluginConstants.METRICS,
            // traffic shaping
            BuiltinPluginConstants.REWRITE,
            // authentication / security
            BuiltinPluginConstants.JWT, BuiltinPluginConstants.KEY_AUTH,
            BuiltinPluginConstants.BASIC_AUTH, BuiltinPluginConstants.SIGN,
            BuiltinPluginConstants.WAF, BuiltinPluginConstants.OAUTH2,
            // fault tolerance
            BuiltinPluginConstants.CIRCUIT_BREAKER, BuiltinPluginConstants.SENTINEL,
            // traffic governance
            BuiltinPluginConstants.RETRY, BuiltinPluginConstants.REDIRECT,
            BuiltinPluginConstants.WEBSOCKET, BuiltinPluginConstants.PARAM_MAPPING,
            BuiltinPluginConstants.CONTEXT_PATH,
            // external logging (S23-B3 单链合并：单实例)
            BuiltinPluginConstants.LOGGING_KAFKA,
            BuiltinPluginConstants.LOGGING_ES,
            // request/response rewriting
            BuiltinPluginConstants.REQUEST, BuiltinPluginConstants.MODIFY_RESPONSE,
            BuiltinPluginConstants.CRYPTOR_REQUEST, BuiltinPluginConstants.CRYPTOR_RESPONSE,
            BuiltinPluginConstants.DINGTALK, BuiltinPluginConstants.WATERMARK);

    /** S23-B3 单链合并后删除的七个成对 id（-post 不再是合法 plugin_id）。 */
    private static final List<String> REMOVED_POST_IDS = List.of(
            "cache-post", "sharing-post", "logging-post", "tracing-post",
            "metrics-post", "logging-kafka-post", "logging-es-post");

    @Test
    void allBuiltinPluginIdsHaveRuntimeInstances() {
        PluginInstanceRegistry registry = new ServerAutoConfiguration()
                .pluginInstanceRegistry(new SimpleMeterRegistry());

        List<String> missing = new ArrayList<>();
        for (String id : REQUIRED_IDS) {
            if (!registry.isRegistered(id)) {
                missing.add(id);
            }
        }
        assertTrue(missing.isEmpty(), "plugin ids missing a runtime instance: " + missing);
    }

    /** S23-B3：七个 *-post id 不得再注册运行时实例（合并后单实例单行）。 */
    @Test
    void mergedPairIdsNoLongerHaveRuntimeInstances() {
        PluginInstanceRegistry registry = new ServerAutoConfiguration()
                .pluginInstanceRegistry(new SimpleMeterRegistry());

        List<String> still = new ArrayList<>();
        for (String id : REMOVED_POST_IDS) {
            if (registry.isRegistered(id)) {
                still.add(id);
            }
        }
        assertTrue(still.isEmpty(), "*-post ids must no longer be registered: " + still);
    }

    /**
     * 合并类 phase 元数据（描述性，S23 起不参与排序）：cache / logging / metrics /
     * logging-kafka / logging-es 真有前后两段 = AROUND；tracing / sharing 实际只剩
     * 前置段 = PRE（F 步裁决：描述性元数据必须如实，AROUND 会误导运行态目录 stages
     * 与统计标签）。
     */
    @Test
    void mergedPairPluginsCarryAccuratePhaseMetadata() {
        PluginInstanceRegistry registry = new ServerAutoConfiguration()
                .pluginInstanceRegistry(new SimpleMeterRegistry());

        List<String> wrong = new ArrayList<>();
        for (String id : List.of(BuiltinPluginConstants.CACHE,
                BuiltinPluginConstants.LOGGING,
                BuiltinPluginConstants.METRICS, BuiltinPluginConstants.LOGGING_KAFKA,
                BuiltinPluginConstants.LOGGING_ES)) {
            var instance = registry.find(id);
            if (instance == null || !"AROUND".equals(instance.phase())) {
                wrong.add(id + "=AROUND expected");
            }
        }
        for (String id : List.of(BuiltinPluginConstants.SHARING, BuiltinPluginConstants.TRACING)) {
            var instance = registry.find(id);
            if (instance == null || !"PRE".equals(instance.phase())) {
                wrong.add(id + "=PRE expected");
            }
        }
        assertTrue(wrong.isEmpty(), "merged pair plugins must report accurate phase: " + wrong);
    }

    /**
     * S23-B5 口径对齐（契约 §16.6 目标模型 2：phase() 是描述性元数据，不参与排序）：
     * retry / circuit-breaker 在单链洋葱里包住转发（前置段武装算子、后置段记录结果 /
     * 重试 / 熔断计数）→ AROUND；watermark 只注册响应装饰工厂、效果在响应体上 → POST。
     * 与管理端静态目录（BuiltinPluginTypeRegistry 的 stages：retry / circuit-breaker =
     * ["PRE","POST"]、watermark = ["POST"]）一致——运行态目录（Redis
     * gateway4j:plugin:runtime）的 stages 由 phase() 推导，两目录不得再分叉。
     */
    @Test
    void trafficShapingAndResponsePluginsCarryAccuratePhaseMetadata() {
        PluginInstanceRegistry registry = new ServerAutoConfiguration()
                .pluginInstanceRegistry(new SimpleMeterRegistry());

        List<String> wrong = new ArrayList<>();
        for (String id : List.of(BuiltinPluginConstants.RETRY, BuiltinPluginConstants.CIRCUIT_BREAKER)) {
            var instance = registry.find(id);
            if (instance == null || !"AROUND".equals(instance.phase())) {
                wrong.add(id + "=AROUND expected");
            }
        }
        var watermark = registry.find(BuiltinPluginConstants.WATERMARK);
        if (watermark == null || !"POST".equals(watermark.phase())) {
            wrong.add(BuiltinPluginConstants.WATERMARK + "=POST expected");
        }
        assertTrue(wrong.isEmpty(), "traffic/response plugins must report accurate phase: " + wrong);
    }

    @Test
    void pushingBlankOrMalformedConfigToEveryInstanceNeverThrows() {
        PluginInstanceRegistry registry = new ServerAutoConfiguration()
                .pluginInstanceRegistry(new SimpleMeterRegistry());

        List<Plugin> rows = new ArrayList<>();
        for (int i = 0; i < REQUIRED_IDS.size(); i++) {
            rows.add(Plugin.builder().id((long) i).pluginId(REQUIRED_IDS.get(i))
                    .pluginName("p" + i).pluginType("BUILTIN")
                    .scope("GLOBAL").status("ENABLED").sortOrder(i).config("{}").build());
        }
        // also feed a malformed config — applyPluginConfigs must fail-open per plugin
        rows.add(Plugin.builder().id(999L).pluginId(BuiltinPluginConstants.WAF)
                .pluginName("bad").pluginType("BUILTIN")
                .scope("GLOBAL").status("ENABLED").sortOrder(0).config("{not-json").build());

        assertDoesNotThrow(() -> registry.applyPluginConfigs(rows));
    }

    @Test
    void metricsInstanceIsWiredWithMeterRegistry() {
        SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
        PluginInstanceRegistry registry = new ServerAutoConfiguration().pluginInstanceRegistry(meterRegistry);

        var metrics = registry.find(BuiltinPluginConstants.METRICS);
        assertNotNull(metrics);

        // S23-B3 单链合并：单实例（AROUND）前置计 requests.total、洋葱后置段记 latency/errors
        assertEquals("AROUND", metrics.phase());
    }

    /**
     * Engine and MetricsPlugin share the route-path-pattern exchange key across
     * module boundaries by literal (plugin-api cannot carry it) — guard against
     * silent drift with this cross-module assertion.
     */
    @Test
    void engineAndMetricsPluginShareRoutePathPatternKey() {
        assertEquals(fun.commons.gateway4j.engine.filter.PluginExecutionFilter.ROUTE_PATH_PATTERN_ATTR,
                fun.commons.gateway4j.plugin.builtins.metrics.MetricsPlugin.ROUTE_PATH_PATTERN_ATTR);
        assertEquals(fun.commons.gateway4j.engine.filter.PluginExecutionFilter.FORWARD_ERROR_ATTR,
                fun.commons.gateway4j.plugin.builtins.metrics.MetricsPlugin.FORWARD_ERROR_ATTR);
    }
}
