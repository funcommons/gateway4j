package fun.commons.gateway4j.adminboot;

import fun.commons.gateway4j.admin.service.ConfigSyncStatusService;
import fun.commons.gateway4j.admin.service.MetricsSnapshotReader;
import fun.commons.gateway4j.admin.service.RouteTrafficSummaryService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * S19-B4 多实例一致性（管理面侧）：1 个 admin 上下文（SharedContainers 同库同 Redis db，
 * 与 gateway-boot 的 {@code MultiInstancePublisherConsistencyTest} 按契约对接——两个 boot
 * 模块互不见对方主类，票面的「2 gateway + 1 admin」拆成两个模块各证一半：数据面写入
 * 契约见彼类，管理面合并读见本类）。本类模拟两个数据面实例按写入契约发布的
 * per-instance field，断言 admin 合并读：
 * <ol>
 *   <li>路由流量汇总 total = 两实例之和（修前快照按裸 path 读 field、写侧已是
 *       {@code path#instanceId} → 读不到 → 0，必红）；</li>
 *   <li>{@code gateway4j:config:sync} HASH per-instance field：两实例指纹一致 →
 *       in_sync=true 且 instance_count=2；人为改一个实例的 fingerprint →
 *       in_sync=false 且 instances_out_of_sync 能点名（修前 STRING 后写覆盖，
 *       无多实例概念）；</li>
 *   <li>快照合并口径：hits/errors/active 跨实例求和、avg = Σsum/Σcount。</li>
 * </ol>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class MultiInstanceAdminMergeSmokeTest {

    private static final String METRICS_KEY = "gateway4j:metrics:routes";
    private static final String SYNC_KEY = "gateway4j:config:sync";
    /** V1.1.0__seed_demo_data.sql 的种子后置路由（PUBLISHED，无需本测试造数）。 */
    private static final String SEEDED_PATH = "/api/user/**";
    private static final long NOW = System.currentTimeMillis();

    @DynamicPropertySource
    static void overrideConnections(DynamicPropertyRegistry registry) {
        int redisDb = SharedContainers.redisDatabase(MultiInstanceAdminMergeSmokeTest.class);
        registry.add("framework4j.datasource.datasources.default.url",
                () -> SharedContainers.freshDatabaseUrl(MultiInstanceAdminMergeSmokeTest.class));
        registry.add("framework4j.datasource.datasources.default.username", SharedContainers::postgresUsername);
        registry.add("framework4j.datasource.datasources.default.password", SharedContainers::postgresPassword);
        registry.add("framework4j.redis.datasources.default.host", SharedContainers::redisHost);
        registry.add("framework4j.redis.datasources.default.port", SharedContainers::redisPort);
        registry.add("framework4j.redis.datasources.default.database", () -> redisDb);
        // spring.data.redis.*（Redisson / StringRedisTemplate 读这段）必须与 framework4j
        // 多 Redis 指向同一容器同库——这正是 S19-B1 补的 Redisson 配置缺口：缺这段时
        // spring-data 系客户端落回 localhost:6379，测试里会写进宿主 Redis 假失败
        registry.add("spring.data.redis.host", SharedContainers::redisHost);
        registry.add("spring.data.redis.port", SharedContainers::redisPort);
        registry.add("spring.data.redis.database", () -> redisDb);
    }

    @Autowired
    RouteTrafficSummaryService trafficSummaryService;

    @Autowired
    ConfigSyncStatusService configSyncStatusService;

    @Autowired
    MetricsSnapshotReader snapshotReader;

    @Autowired
    StringRedisTemplate stringRedisTemplate;

    /** 写入侧契约（与 MetricsSnapshotPublisher 的 JSON 契约逐字一致）。 */
    private static String snapshotJson(long total, long errors, long active) {
        return "{\"total\":" + total + ",\"errors\":" + errors + ",\"errors_5xx\":" + errors
                + ",\"latency_ms_sum\":" + total * 10.0 + ",\"latency_count\":" + total
                + ",\"active\":" + active + ",\"updated_at\":" + NOW + "}";
    }

    private static String syncJson(String instance, long version, String fingerprint) {
        return syncJson(instance, version, fingerprint, NOW);
    }

    private static String syncJson(String instance, long version, String fingerprint, long updatedAt) {
        return "{\"version\":" + version + ",\"fingerprint\":\"" + fingerprint
                + "\",\"updated_at\":" + updatedAt + ",\"instance\":\"" + instance + "\"}";
    }

    @Test
    void trafficSummaryMergesBothInstancesAndSyncStatusJudgesAllInstances() {
        HashOperations<String, Object, Object> hash = stringRedisTemplate.opsForHash();
        try {
            // ---- 两实例按契约各写一份 per-instance 指标 field（hits 3 + 7，active 1 + 2）----
            hash.put(METRICS_KEY, SEEDED_PATH + "#it-a", snapshotJson(3, 1, 1));
            hash.put(METRICS_KEY, SEEDED_PATH + "#it-b", snapshotJson(7, 2, 2));

            // ---- 路由流量汇总：total = 两实例之和（修前读裸 path field → 0，必红）----
            List<Map<String, Object>> rows = trafficSummaryService.summary();
            Map<String, Object> row = rows.stream()
                    .filter(r -> SEEDED_PATH.equals(r.get("path")))
                    .findFirst().orElseThrow();
            assertThat(((Number) row.get("hits_24h")).longValue())
                    .as("大盘 total 必须是两实例之和（修前等于后写实例或 0）")
                    .isEqualTo(10L);
            assertThat(((Number) row.get("errors")).longValue()).isEqualTo(3L);

            // ---- 快照直读（合并口径）：hits/errors/active 合计 ----
            MetricsSnapshotReader.SnapshotResult merged = snapshotReader.readByPathDetailed(SEEDED_PATH);
            assertThat(merged.snapshot().total()).isEqualTo(10L);
            assertThat(merged.snapshot().errors()).isEqualTo(3L);
            assertThat(merged.snapshot().active()).as("active 合并口径 = 各实例之和").isEqualTo(3L);

            // ---- 配置水位：db_version 从服务自身取（种子数据 config_version）----
            long dbVersion = ((Number) configSyncStatusService.readSyncStatus().get("db_version")).longValue();
            hash.put(SYNC_KEY, "it-a", syncJson("it-a", dbVersion, "fp-1"));
            hash.put(SYNC_KEY, "it-b", syncJson("it-b", dbVersion, "fp-1"));

            Map<String, Object> inSync = configSyncStatusService.readSyncStatus();
            assertThat(inSync.get("available")).isEqualTo(true);
            assertThat(inSync.get("in_sync"))
                    .as("两实例指纹/版本一致 → 必须判「全部实例 in_sync」").isEqualTo(true);
            assertThat(((Number) inSync.get("instance_count")).intValue()).isEqualTo(2);
            assertThat(inSync.get("instances_out_of_sync"))
                    .as("全部同步时不点名").isNull();
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> instances = (List<Map<String, Object>>) inSync.get("instances");
            assertThat(instances).hasSize(2);

            // ---- 人为改一个实例的 fingerprint（version 相同、updated_at 最新）----
            //     → 内容漂移判掉队：in_sync=false 且能点名 it-a
            hash.put(SYNC_KEY, "it-a", syncJson("it-a", dbVersion, "fp-drifted", NOW + 1));
            Map<String, Object> drifted = configSyncStatusService.readSyncStatus();
            assertThat(drifted.get("in_sync"))
                    .as("任一实例掉队 → 全局不是 in_sync").isEqualTo(false);
            @SuppressWarnings("unchecked")
            List<String> outOfSync = (List<String>) drifted.get("instances_out_of_sync");
            assertThat(outOfSync).containsExactly("it-a");
            // gateway 兼容字段仍是最近写入实例的视图
            @SuppressWarnings("unchecked")
            Map<String, Object> gateway = (Map<String, Object>) drifted.get("gateway");
            assertThat(gateway.get("instance")).isEqualTo("it-a");
        } finally {
            stringRedisTemplate.delete(METRICS_KEY);
            stringRedisTemplate.delete(SYNC_KEY);
        }
    }
}
