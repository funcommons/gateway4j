package fun.commons.gateway4j.gateway;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * gateway-boot 启动冒烟测试（Testcontainers：postgres:17 + redis:7，镜像与
 * {@code AdminBootApplicationSmokeTest} / nightly 回归环境对齐）。
 *
 * <p>覆盖四件事：
 * <ol>
 *   <li>Spring 容器加载成功（reactive/Netty 上下文，主配置类 bean 存在）；</li>
 *   <li>启动完成：随机端口已被监听（裸 socket 探活），/actuator/health 返回
 *       200 且 status=UP；</li>
 *   <li><b>P0-1 护栏</b>：管理面路径 {@code /v1/users}、{@code /v1/routes}
 *       在 9300 数据面必须 404/401（不得 200）——这是「9300 摘除管理面」
 *       （gateway-boot 与 admin 模块解耦）的固化守卫，一旦回归立刻红灯；</li>
 *   <li>未匹配路径 404 兜底存活：{@code GatewayErrorAdvice} 返回 404 + 统一
 *       信封 + {@code X-Trace-Id}（而非被吞成 500）。</li>
 * </ol>
 *
 * <p>与 admin-boot 冒烟测试的两点差异：
 * <ul>
 *   <li>gateway-boot 不内嵌 Flyway（管理面能力），这里以 test 依赖引入 Flyway，
 *       借 {@code @DynamicPropertySource} 回调（发生在上下文 refresh 之前、容器
 *       连接串已就绪之后，先于任何 bean 初始化）对 Testcontainers Postgres 应用
 *       admin-boot 的迁移脚本 —— {@code filesystem:} 直接引用原目录，单一事实
 *       来源，不复制 SQL。之所以必须建 schema：{@code ServerAutoConfiguration}
 *       的 {@code configInitializer} 在 SmartInitializingSingleton 阶段无条件调
 *       {@code ConfigService.loadAllConfig()} 查 gw_route/gw_plugin，表不存在会
 *       直接炸掉启动；</li>
 *   <li>admin-boot 用 TestRestTemplate（Servlet 栈），网关是 reactive，这里显式
 *       构建 {@code WebTestClient.bindToServer()}（不依赖自动装配，更稳）+
 *       裸 socket 探活。</li>
 * </ul>
 *
 * <p>连接串通过 {@code @DynamicPropertySource} 覆盖 framework4j 多数据源/多 Redis
 * 配置（application.yml 默认指向 localhost:5432 / localhost:6379）。网关启动会
 * 订阅 {@code gateway4j:config:changed} pub/sub、写 {@code gateway4j:plugin:runtime}
 * 等键 —— 全部落到 Testcontainers 实例，不碰本机真库。
 *
 * <p>S16-B3-2 起：容器改进程级共享单例 {@link SharedContainers}（每类独享全新库
 * {@code t_<小写类名>} + 独立 Redis db index），不再每类起一对容器/绑宿主端口段；
 * 隔离语义不变。
 *
 * <p>运行方式（需要本机 Docker）：
 * <pre>mvn -pl gateway4j-gateway-boot -am test -Dtest=GatewayBootApplicationSmokeTest</pre>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class GatewayBootApplicationSmokeTest {

    @DynamicPropertySource
    static void overrideFramework4jConnections(DynamicPropertyRegistry registry) {
        // flyway-core 只在 test classpath 上，Boot 的 FlywayAutoConfiguration 会据
        // DataSource bean 自动激活并以 classpath:db/migration 为默认位置，对本测试
        // 的 filesystem 迁移报"resolved 不到"的 ERROR；网关本身不内嵌 Flyway，关掉。
        registry.add("spring.flyway.enabled", () -> false);
        // S19-B5：Boot 的 ObservabilityContextCustomizerFactory 在每个 @SpringBootTest
        // 上下文注入 test 源 management.defaults.metrics.export.enabled=false（仅测试
        // 有效；生产 fat jar 不含 test-scope jar 不受影响）——本类要抓
        // /actuator/prometheus，须在此显式开回
        registry.add("management.defaults.metrics.export.enabled", () -> "true");
        String dbUrl = SharedContainers.freshDatabaseUrl(GatewayBootApplicationSmokeTest.class);
        registry.add("framework4j.datasource.datasources.default.url", () -> dbUrl);
        registry.add("framework4j.datasource.datasources.default.username", SharedContainers::postgresUsername);
        registry.add("framework4j.datasource.datasources.default.password", SharedContainers::postgresPassword);
        registry.add("framework4j.redis.datasources.default.host", SharedContainers::redisHost);
        registry.add("framework4j.redis.datasources.default.port", SharedContainers::redisPort);
        registry.add("framework4j.redis.datasources.default.database",
                () -> SharedContainers.redisDatabase(GatewayBootApplicationSmokeTest.class));

        // schema 必须先于任何 bean 初始化存在（configInitializer 启动即查库）。
        // getJdbcUrl() 会强制容器启动，保证这里执行时 Postgres 已就绪。
        // schema 必须先于任何 bean 初始化存在（configInitializer 启动即查库）——
        // 类专属空库由 holder 按类各跑一遍 admin-boot 迁移（每类一次；空库即全量）
        SharedContainers.migrateSchema(GatewayBootApplicationSmokeTest.class);
    }

    /**
     * 定位 admin-boot 的 Flyway 迁移目录（单一事实来源，按文件系统相对路径解析，
     * 兼容 surefire 模块 basedir 与仓库根两种工作目录）。
     */

    @LocalServerPort
    int port;

    @Autowired
    ApplicationContext context;

    @Autowired
    org.springframework.core.env.ConfigurableEnvironment environment;

    private WebTestClient client;

    @BeforeEach
    void setUpClient() {
        client = WebTestClient.bindToServer()
                .baseUrl("http://127.0.0.1:" + port)
                .responseTimeout(Duration.ofSeconds(10))
                .build();
    }

    @Test
    void contextLoads() {
        assertThat(context).isNotNull();
        assertThat(context.getBean(Gateway4jGatewayApplication.class)).isNotNull();
    }

    /**
     * S20-B2 运维残留清理②：SCG 4.3 旧配置键零遗留运行时钉。
     *
     * <p>SCG 的 {@code GatewayServerWebfluxPropertiesMigrationListener} 在
     * ApplicationPreparedEvent 时把环境里的旧前缀 {@code spring.cloud.gateway.routes} /
     * {@code .default-filters} 键映射进新前缀，映射以名为
     * {@code migrategatewayflux…} 的 property source 落地，并在 ready 时打
     * 「The use of configuration keys that have been renamed…」告警（下次 SCG 升版
     * 该映射即移除）。application.yml 的 {@code routes: []} 已搬进
     * {@code spring.cloud.gateway.server.webflux.routes}——本断言钉住「启动环境中
     * 不存在任何 migrategatewayflux 映射 property source」：有人再往配置/测试属性里
     * 塞旧前缀键时这里立刻红。静态侧契约见 {@code ScgConfigKeyFreshnessPinTest}。</p>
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
    void gatewayPortListeningAndStartupCompleted() throws Exception {
        assertThat(port).isPositive();
        // 裸 socket 探活：Netty 已在随机端口监听并接受 TCP 连接
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", port), 3000);
            assertThat(socket.isConnected()).isTrue();
        }
        // HTTP 已可服务：actuator 健康检查 200 且 UP（隐含 DB/Redis 连接就绪）
        client.get().uri("/actuator/health").exchange()
                .expectStatus().isOk()
                .expectBody(String.class)
                .value(body -> assertThat(body).contains("\"status\":\"UP\""));
    }

    /**
     * P0-1 护栏：9300 数据面不得暴露管理面接口（H4 摘除管理面的固化守卫）。
     * /v1/users、/v1/routes 是 admin-boot 的管理 API，网关上必须 404（或被安全
     * 拦截 401），一旦出现 200 即视为回归。
     */
    @Test
    void adminEndpointsNotExposedOnDataPlane() {
        for (String adminPath : List.of("/v1/users", "/v1/routes")) {
            client.get().uri(adminPath).exchange()
                    .expectStatus()
                    .value(status -> assertThat(status)
                            .as("P0-1 护栏：数据面 %s 应返回 404/401，不得 200（实际 %d）", adminPath, status)
                            .isIn(401, 404));
        }
    }

    @Test
    void unmatchedPathFallsBackTo404Envelope() {
        client.get().uri("/gateway4j-smoke/unmatched-" + UUID.randomUUID()).exchange()
                .expectStatus().isNotFound()
                .expectHeader().exists("X-Trace-Id")
                .expectBody()
                .jsonPath("$.code").isEqualTo(40400)
                .jsonPath("$.message").isEqualTo("无匹配路由")
                .jsonPath("$.success").isEqualTo(false);
    }

    // ==================== S19-B5：优雅停机 + 自观测 gauge ====================

    /**
     * S19-B5 优雅停机钉：yml 配置绑定（server.shutdown=graceful + lifecycle 30s 宽限）
     * 且 GracefulShutdown 相关 bean 真实装配（Netty graceful 在上下文 close 时先等
     * 在途请求完成再关容器；在途完成本身难以在单测等价证明，此处钉住配置与 bean 存在——
     * 缺配置时 Boot 缺省 IMMEDIATE 且不注册该 lifecycle bean，立即红）。
     */
    @Test
    void gracefulShutdownConfiguredAndLifecycleBeanPresent() {
        org.springframework.boot.autoconfigure.web.ServerProperties serverProperties =
                context.getBean(org.springframework.boot.autoconfigure.web.ServerProperties.class);
        assertThat(serverProperties.getShutdown())
                .as("server.shutdown 必须是 graceful（yml 缺省 IMMEDIATE 会掐断在途请求）")
                .isEqualTo(org.springframework.boot.web.server.Shutdown.GRACEFUL);

        org.springframework.boot.autoconfigure.context.LifecycleProperties lifecycleProperties =
                context.getBean(org.springframework.boot.autoconfigure.context.LifecycleProperties.class);
        assertThat(lifecycleProperties.getTimeoutPerShutdownPhase())
                .as("spring.lifecycle.timeout-per-shutdown-phase=30s")
                .isEqualTo(java.time.Duration.ofSeconds(30));

        assertThat(context.getBeanProvider(
                        org.springframework.boot.web.context.WebServerGracefulShutdownLifecycle.class)
                .getIfAvailable())
                .as("graceful 形态下 Boot 必须注册 WebServerGracefulShutdownLifecycle")
                .isNotNull();
    }

    /**
     * S19-B5 自观测 gauge：{@code gateway4j_in_flight} 与配置水位年龄注册在数据面
     * MeterRegistry，且经 /actuator/prometheus 真实可抓（deploy/prometheus.yml 与
     * docs/operations/alerts 的两条 S19-B5 告警规则的序列事实源）。
     */
    @Test
    void observabilityGaugesRegisteredOnMeterRegistry() {
        io.micrometer.core.instrument.MeterRegistry registry = context.getBean(io.micrometer.core.instrument.MeterRegistry.class);
        assertThat(registry.get("gateway4j.in_flight").gauge().value()).isGreaterThanOrEqualTo(0d);
        assertThat(registry.get("gateway4j.config.sync.watermark.seconds").gauge().value())
                .as("启动首载完成 → 水位年龄非负且 < 60s（-1 = 从未装载，不该出现）")
                .isBetween(0d, 60d);
        client.get().uri("/actuator/prometheus").exchange()
                .expectStatus().isOk()
                .expectBody(String.class)
                .value(body -> assertThat(body)
                        .contains("gateway4j_in_flight")
                        .contains("gateway4j_config_sync_watermark_seconds"));
    }
}
