package fun.commons.gateway4j.gateway;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * S19-B4 多实例一致性（数据面侧）：同一 PG 库 + 同一 Redis db 上起 2 个真实 gateway
 * 上下文（不同 instanceId），断言
 * <ol>
 *   <li>{@code MetricsSnapshotPublisher} 每实例写自己的 field {@code path#instanceId}，
 *       后写不覆盖先写（修前整键 HASH putAll 后写覆盖 → 本测必红）；</li>
 *   <li>{@code ConfigSyncStatusPublisher} 写 HASH {@code gateway4j:config:sync} 的
 *       per-instance field，两实例指纹/版本一致时 admin 才能判「全部实例 in_sync」
 *       （修前 STRING key 后写覆盖 → 只剩最后一个实例）。</li>
 * </ol>
 *
 * <p>admin 侧合并读（hits 求和 / in_sync 全实例判定）在 admin-boot 的
 * {@code MultiInstanceAdminMergeSmokeTest}（两个 boot 模块不互见对方主类，按票面拆两半：
 * 本类证明数据面写入契约，彼类证明管理面读取合并）。</p>
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class MultiInstancePublisherConsistencyTest {

    private static final String INSTANCE_A = "it-a";
    private static final String INSTANCE_B = "it-b";
    private static final String PATH = "/it/b4/**";

    private ConfigurableApplicationContext contextA;
    private ConfigurableApplicationContext contextB;

    private ConfigurableApplicationContext startGateway(String instanceId) {
        // schema 先于 refresh（configInitializer 启动即查表）；两个上下文同库同 Redis db
        SharedContainers.migrateSchema(MultiInstancePublisherConsistencyTest.class);
        String dbUrl = SharedContainers.freshDatabaseUrl(MultiInstancePublisherConsistencyTest.class);
        return new SpringApplicationBuilder(Gateway4jGatewayApplication.class)
                .initializers(ctx -> ctx.getEnvironment().getPropertySources().addFirst(
                        new MapPropertySource("s19b4-testcontainers-connections", Map.of(
                                "spring.flyway.enabled", false,
                                "framework4j.datasource.datasources.default.url", dbUrl,
                                "framework4j.datasource.datasources.default.username",
                                SharedContainers.postgresUsername(),
                                "framework4j.datasource.datasources.default.password",
                                SharedContainers.postgresPassword(),
                                "framework4j.redis.datasources.default.host", SharedContainers.redisHost(),
                                "framework4j.redis.datasources.default.port", SharedContainers.redisPort(),
                                "framework4j.redis.datasources.default.database",
                                SharedContainers.redisDatabase(MultiInstancePublisherConsistencyTest.class)))))
                .run("--server.port=0", "--gateway4j.instance-id=" + instanceId);
    }

    @AfterAll
    void closeContexts() {
        if (contextA != null) {
            contextA.close();
        }
        if (contextB != null) {
            contextB.close();
        }
    }

    @Test
    void twoInstancesPublishDisjointPerInstanceFieldsAndSyncWatermarks() {
        contextA = startGateway(INSTANCE_A);
        contextB = startGateway(INSTANCE_B);

        // 两实例各自在自己的 MeterRegistry 上记同一 path 的流量（hits 不同），手动触发快照发布
        Counter.builder("gateway4j.requests.total").tag("method", "GET").tag("path", PATH)
                .register(contextA.getBean(MeterRegistry.class)).increment(3);
        Counter.builder("gateway4j.requests.total").tag("method", "GET").tag("path", PATH)
                .register(contextB.getBean(MeterRegistry.class)).increment(7);
        contextA.getBean(fun.commons.gateway4j.gateway.config.MetricsSnapshotPublisher.class).publishSnapshot();
        contextB.getBean(fun.commons.gateway4j.gateway.config.MetricsSnapshotPublisher.class).publishSnapshot();

        StringRedisTemplate template = contextA.getBean(StringRedisTemplate.class);
        HashOperations<String, Object, Object> hash = template.opsForHash();

        // ① 指标快照：field = path#instanceId，两实例互不覆盖
        Map<Object, Object> snapshotFields = hash
                .entries(fun.commons.gateway4j.gateway.config.MetricsSnapshotPublisher.METRICS_SNAPSHOT_KEY);
        assertThat(snapshotFields.keySet())
                .as("两实例必须各写各的 per-instance field（修前后写整键覆盖，只剩一个 field）")
                .contains(PATH + "#" + INSTANCE_A, PATH + "#" + INSTANCE_B);
        assertThat(snapshotFields.get(PATH + "#" + INSTANCE_A)).asString().contains("\"total\":3");
        assertThat(snapshotFields.get(PATH + "#" + INSTANCE_B)).asString().contains("\"total\":7");

        // ② 配置水位：HASH gateway4j:config:sync 有两个 per-instance field，
        //    两实例装载同一 DB → version 与 fingerprint 一致（admin 判「全部 in_sync」的前提）
        Map<Object, Object> syncFields = hash
                .entries(fun.commons.gateway4j.gateway.config.ConfigSyncStatusPublisher.CONFIG_SYNC_KEY);
        Set<Object> instanceFields = syncFields.keySet();
        assertThat(instanceFields)
                .as("两实例的水位 field（instanceId）必须并存（修前 STRING 后写覆盖）")
                .contains(INSTANCE_A, INSTANCE_B);
        String jsonA = String.valueOf(syncFields.get(INSTANCE_A));
        String jsonB = String.valueOf(syncFields.get(INSTANCE_B));
        assertThat(jsonA).contains("\"instance\":\"" + INSTANCE_A + "\"");
        assertThat(jsonB).contains("\"instance\":\"" + INSTANCE_B + "\"");
        String fingerprintA = extract(jsonA, "fingerprint");
        String fingerprintB = extract(jsonB, "fingerprint");
        assertThat(fingerprintA)
                .as("同一 DB 装载出的两实例指纹必须一致")
                .isEqualTo(fingerprintB);
        assertThat(extract(jsonA, "version")).isEqualTo(extract(jsonB, "version"));
    }

    /** 从快照 JSON 里取字段值（字符串或数字，测试专用轻量解析，不引 Jackson）。 */
    private static String extract(String json, String field) {
        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile("\"" + field + "\":\"?([^\",}]*)\"?").matcher(json);
        assertThat(matcher.find()).as("JSON 缺字段 " + field + ": " + json).isTrue();
        return matcher.group(1);
    }
}
