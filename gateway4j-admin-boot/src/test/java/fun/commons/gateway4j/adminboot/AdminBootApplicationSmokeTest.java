package fun.commons.gateway4j.adminboot;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * admin-boot 启动冒烟测试（Testcontainers：postgres:17 + redis:7，对齐
 * .github/workflows/nightly-regression.yml 的 service 容器镜像）。
 *
 * <p>覆盖三件事：
 * <ol>
 *   <li>Spring 容器加载成功（context loads）；</li>
 *   <li>SpringApplication 启动完成 —— 内嵌 Tomcat 在随机端口上响应，
 *       /actuator/health 返回 200 且 status=UP，主配置类 bean 存在；</li>
 *   <li>Flyway 全部迁移已 applied —— classpath:db/migration 下解析到的每个
 *       版本都必须出现在 applied 列表中，且没有 pending 迁移。</li>
 * </ol>
 *
 * <p>连接串通过 @DynamicPropertySource 覆盖 framework4j 多数据源配置
 * （application.yml 默认指向 localhost:5432 / localhost:6379），避免与本机
 * 常驻容器/开发库互相污染。
 *
 * <p>S15-B2 起：容器改进程级共享单例 {@link SharedContainers}（postgres:17 +
 * redis:7 各一只，JVM 内只启动一次），本类独享全新库 {@code t_adminbootsapplicationsmoketest}
 * + 独立 Redis db index——Flyway 全链每类各跑一遍，隔离语义不变；旧「每类一对
 * 容器 + 宿主端口段绑定」的碰撞面从 18 个容器收敛为 2 个。
 *
 * <p>运行方式（需要本机 Docker）：
 * <pre>mvn -pl gateway4j-admin-boot -am test -Dtest=AdminBootApplicationSmokeTest -Dsurefire.failIfNoSpecifiedTests=false</pre>
 * 目前未挂入 ci.yml（backend job 只构建 gateway4j-admin -am，不编译 admin-boot），
 * 待 CI 上验证 Testcontainers 稳定后可单独加 job。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AdminBootApplicationSmokeTest {

    @DynamicPropertySource
    static void overrideFramework4jConnections(DynamicPropertyRegistry registry) {
        // S15-B2 共享容器：本类专属全新库 + 独立 Redis db index（值每类不同 → 上下文互不复用）
        registry.add("framework4j.datasource.datasources.default.url",
                () -> SharedContainers.freshDatabaseUrl(AdminBootApplicationSmokeTest.class));
        registry.add("framework4j.datasource.datasources.default.username", SharedContainers::postgresUsername);
        registry.add("framework4j.datasource.datasources.default.password", SharedContainers::postgresPassword);
        registry.add("framework4j.redis.datasources.default.host", SharedContainers::redisHost);
        registry.add("framework4j.redis.datasources.default.port", SharedContainers::redisPort);
        registry.add("framework4j.redis.datasources.default.database",
                () -> SharedContainers.redisDatabase(AdminBootApplicationSmokeTest.class));
        // S19-B5：Boot 的 ObservabilityContextCustomizerFactory 在每个 @SpringBootTest
        // 上下文注入 test 源 management.defaults.metrics.export.enabled=false（测试提速，
        // 仅测试有效，生产 fat jar 不含 test-scope jar 不受影响）——本类要验证
        // /actuator/prometheus，须在此显式开回
        registry.add("management.defaults.metrics.export.enabled", () -> "true");
    }

    @LocalServerPort
    int port;

    @Autowired
    ApplicationContext context;

    @Autowired
    TestRestTemplate restTemplate;

    @Autowired
    Flyway flyway;

    @Autowired
    org.springframework.core.env.ConfigurableEnvironment environment;

    @Test
    void contextLoads() {
        assertThat(context).isNotNull();
        assertThat(context.getBean(Gateway4jAdminBootApplication.class)).isNotNull();
    }

    /**
     * S20-B2 运维残留清理②：SCG 4.3 旧配置键零遗留运行时钉（与 gateway-boot
     * {@code GatewayBootApplicationSmokeTest} 同款）。SCG 的
     * {@code GatewayServerWebfluxPropertiesMigrationListener} 会把环境里的旧前缀
     * {@code spring.cloud.gateway.routes} / {@code .default-filters} 键以名为
     * {@code migrategatewayflux…} 的 property source 临时映射进新前缀——
     * admin-boot 的 yml 与测试属性必须全程用新前缀（SCG 诊断段
     * {@code spring.cloud.gateway.server.webflux.enabled}），本断言钉住零映射。
     */
    @Test
    void environmentCarriesNoLegacyScgMigrationPropertySource() {
        List<String> legacySources = environment.getPropertySources().stream()
                .map(org.springframework.core.env.PropertySource::getName)
                .filter(name -> name.contains("migrategatewayflux"))
                .toList();
        assertThat(legacySources)
                .as("启动环境里不得存在 SCG 旧前缀迁移 property source（存在即说明"
                        + "配置仍用 spring.cloud.gateway.routes / .default-filters 旧键，"
                        + "实际: %s）", legacySources)
                .isEmpty();
    }

    @Test
    void springApplicationStartupCompleted() {
        assertThat(port).isPositive();
        // Tomcat 已监听：actuator 健康检查 200 且 UP（同时隐含 DB/Redis 连接就绪）
        ResponseEntity<String> health = restTemplate.getForEntity("/actuator/health", String.class);
        assertThat(health.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(health.getBody()).isNotNull();
        assertThat(health.getBody()).contains("\"status\":\"UP\"");
    }

    @Test
    void flywayAllMigrationsApplied() throws IOException {
        Set<String> appliedVersions = new HashSet<>();
        List<MigrationInfo> applied = Arrays.asList(flyway.info().applied());
        for (MigrationInfo migration : applied) {
            if (migration.getVersion() != null) {
                appliedVersions.add(migration.getVersion().getVersion());
            }
        }
        assertThat(applied).isNotEmpty();

        // classpath 上声明的每个迁移版本都必须已 applied
        List<String> classpathVersions = listClasspathMigrationVersions();
        assertThat(classpathVersions)
                .as("classpath:db/migration 下必须至少解析到一个迁移脚本")
                .isNotEmpty();
        assertThat(appliedVersions)
                .as("Flyway 已应用的迁移必须覆盖 classpath 上全部版本")
                .containsAll(classpathVersions);

        // 不允许存在未应用的 pending 迁移
        assertThat(flyway.info().pending())
                .as("不允许存在 pending 迁移")
                .isEmpty();
    }

    // ==================== S19-B5：管理面暴露 prometheus ====================

    /**
     * S19-B5：/actuator/prometheus 200 且含 {@code gateway4j_} 前缀指标——此前 admin
     * 未暴露该端点，deploy/prometheus.yml 的 gateway4j-admin target 恒 DOWN、
     * AdminInstanceDown 恒 firing。{@code gateway4j_} 序列来自
     * MonitorSseMetricsConfiguration（SSE 订阅数 gauge）；暴露面与 9300 数据面同口径
     * （health,info,prometheus）。
     */
    @Test
    void prometheusEndpointExposedWithGateway4jMetrics() {
        ResponseEntity<String> prometheus =
                restTemplate.getForEntity("/actuator/prometheus", String.class);
        assertThat(prometheus.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(prometheus.getBody())
                .as("管理面必须暴露 gateway4j_ 前缀业务指标（不能只是裸 JVM 序列）")
                .contains("gateway4j_");
        // 优雅停机同钉（两侧同口径；gateway 侧钉在 GatewayBootApplicationSmokeTest）
        assertThat(context.getBean(org.springframework.boot.autoconfigure.context.LifecycleProperties.class)
                .getTimeoutPerShutdownPhase()).isEqualTo(java.time.Duration.ofSeconds(30));
    }

    private static final Pattern VERSION_PATTERN =
            Pattern.compile("^V(\\d+(?:\\.\\d+)+)__");

    /** 从 classpath 的 db/migration 目录解析全部迁移版本号（形如 V1.0.0__init_schema.sql） */
    private static List<String> listClasspathMigrationVersions() throws IOException {
        ClassLoader cl = AdminBootApplicationSmokeTest.class.getClassLoader();
        URI dir = URI.create(cl.getResource("db/migration").toString());
        // surefire 下 classes 目录在文件系统上，直接目录遍历
        try (Stream<Path> files = Files.list(Path.of(dir))) {
            return files
                    .map(p -> p.getFileName().toString())
                    .filter(name -> name.endsWith(".sql"))
                    .map(name -> {
                        Matcher m = VERSION_PATTERN.matcher(name);
                        return m.find() ? m.group(1) : null;
                    })
                    .filter(v -> v != null)
                    .toList();
        }
    }
}
