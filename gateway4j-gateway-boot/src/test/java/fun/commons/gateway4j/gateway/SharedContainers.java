package fun.commons.gateway4j.gateway;

import org.flywaydb.core.Flyway;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * S16-B3-2：gateway-boot 测试共享容器（进程级单例，JVM 内只启动一次）。
 *
 * <p><b>与 admin-boot 的 {@code fun.commons.gateway4j.adminboot.SharedContainers}
 * 同源</b>（两个 boot 模块不共享 test 源码，按票面复制一份；admin-boot 侧为 S15-B2
 * 先落地版，本副本按 gateway-boot 需求补 {@link #migrateSchema}）。改造前 4 个测试类
 * 各自 {@code @Testcontainers} + {@code @Container} 起 postgres:17 + redis:7（宿主端口
 * 段绑定 15432-15531 / 16379-16478 防碰撞）——每轮 8 个业务容器；共享化后每 JVM 恰
 * 一对，Ryuk 在 JVM 退出时回收。</p>
 *
 * <p><b>隔离语义与旧「每类一套容器」等价</b>：PG 每类一个全新库（{@code t_<小写类名>}，
 * Flyway 由 {@link #migrateSchema} 按类跑——gateway-boot 不内嵌 Flyway，各测试类
 * {@code spring.flyway.enabled=false} + 手工跑 admin-boot 迁移目录）；Redis 每类独立
 * db index（0-15 循环）；每类注入的 dynamic properties 值互不相同 → Spring 上下文缓存
 * 键不同 → 互不复用。</p>
 *
 * <p>镜像与凭据不变（postgres:17 / redis:7，admin / test@2026）；不用
 * {@code withReuse(true)}；端口由 Testcontainers 随机映射（每 JVM 一对容器，碰撞面
 * 从 8 收敛为 2）。</p>
 */
public final class SharedContainers {

    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17")
            .withDatabaseName("gateway4j")
            .withUsername("admin")
            .withPassword("test@2026");

    private static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7")
            .withExposedPorts(6379);

    /** 类名 → 已分配的 Redis db index（0-15 循环）。 */
    private static final Map<String, Integer> REDIS_DB_BY_CLASS = new ConcurrentHashMap<>();

    /** 类名 → 该类专属数据库的 JDBC URL（freshDatabaseUrl 幂等）。 */
    private static final Map<String, String> DATABASE_URL_BY_CLASS = new ConcurrentHashMap<>();

    /** 类名 → 已完成的 schema 迁移（每类一次；类专属库必空，跑一遍即全量迁移）。 */
    private static final Map<String, Boolean> SCHEMA_MIGRATED_BY_CLASS = new ConcurrentHashMap<>();

    private static final AtomicInteger REDIS_DB_SEQ = new AtomicInteger(0);

    private SharedContainers() {}

    /** 双检懒启动：进程内第一处调用时拉起一对容器，之后所有类直接复用。 */
    private static void startOnce() {
        if (started) {
            return;
        }
        synchronized (SharedContainers.class) {
            if (started) {
                return;
            }
            POSTGRES.start();
            REDIS.start();
            started = true;
        }
    }

    private static volatile boolean started;

    /**
     * 每个测试类一个全新数据库：单例 PG 上 {@code CREATE DATABASE "t_<小写类名>"}，
     * 返回该库 JDBC URL（同类重复调用返回同一 URL，幂等）。
     */
    public static String freshDatabaseUrl(Class<?> testClass) {
        String key = testClass.getSimpleName();
        return DATABASE_URL_BY_CLASS.computeIfAbsent(key, k -> {
            startOnce();
            String dbName = "t_" + k.toLowerCase(Locale.ROOT);
            // createConnection("") 连容器默认库（gateway4j）；admin 是初始化超管，可建库
            try (Connection connection = POSTGRES.createConnection("")) {
                try (Statement statement = connection.createStatement()) {
                    statement.execute("CREATE DATABASE \"" + dbName + "\"");
                }
            } catch (Exception e) {
                throw new IllegalStateException("共享 PG 建测试库失败：" + dbName, e);
            }
            return "jdbc:postgresql://" + POSTGRES.getHost() + ":" + POSTGRES.getMappedPort(5432)
                    + "/" + dbName;
        });
    }

    /**
     * 在测试类专属库上跑 admin-boot 的 Flyway 迁移（每类恰好一次）。gateway-boot
     * 自身不内嵌 Flyway（网关直读 DB + 事件失效缓存），旧「每类一套容器」形态下靠
     * 类内 {@code SCHEMA_MIGRATED} AtomicBoolean 在容器默认库跑一次；共享化后每类
     * 是独立空库，改为本方法按类各跑一遍（空库 → 全量迁移，约 1-2s）。
     *
     * <p>S24-B1 过渡 shim（B2a 的 V1.9.0 落地后可随之退役）：迁移后即刻
     * {@code ALTER TABLE gw_route_plugin_binding ALTER COLUMN route_id DROP NOT NULL}
     * ——与 V1.9.0 ③ 同一条语句。B1 引擎已按位置模型装载（共享段位置 = route_id
     * IS NULL 的绑定），而现迁移里该列还是 NOT NULL，测试无法表达共享段位置。
     * 列已可空时该语句是空操作（幂等）。</p>
     */
    public static void migrateSchema(Class<?> testClass) {
        SCHEMA_MIGRATED_BY_CLASS.computeIfAbsent(testClass.getSimpleName(), k -> {
            String dbUrl = freshDatabaseUrl(testClass);
            Flyway.configure()
                    .dataSource(dbUrl, postgresUsername(), postgresPassword())
                    .locations("filesystem:" + adminMigrationsDir().toAbsolutePath())
                    .load()
                    .migrate();
            // 注意：必须连「类专属库」（容器默认库上没有业务表）
            try (Connection connection = java.sql.DriverManager.getConnection(
                    dbUrl, postgresUsername(), postgresPassword())) {
                try (Statement statement = connection.createStatement()) {
                    statement.execute("ALTER TABLE gw_route_plugin_binding "
                            + "ALTER COLUMN route_id DROP NOT NULL");
                }
            } catch (Exception e) {
                throw new IllegalStateException("S24-B1 过渡 shim 失败：gw_route_plugin_binding.route_id 放开 NOT NULL", e);
            }
            return true;
        });
    }

    /**
     * 定位 admin-boot 的 Flyway 迁移目录（schema 单一事实来源；按文件系统相对路径
     * 解析，兼容 surefire 模块 basedir 与仓库根两种工作目录——原 4 个测试类各自的
     * resolveAdminMigrationsDir 收敛到此处）。
     */
    public static Path adminMigrationsDir() {
        List<Path> candidates = List.of(
                Path.of("../gateway4j-admin-boot/src/main/resources/db/migration"),
                Path.of("gateway4j-admin-boot/src/main/resources/db/migration"));
        return candidates.stream()
                .filter(Files::isDirectory)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException(
                        "找不到 admin-boot 迁移目录（gateway4j-admin-boot/src/main/resources/db/migration），"
                                + "网关冒烟测试需要它先建 schema"));
    }

    /** 每类一个独立 Redis db index（0-15 循环；4 个测试类不重叠）。 */
    public static int redisDatabase(Class<?> testClass) {
        startOnce();
        return REDIS_DB_BY_CLASS.computeIfAbsent(testClass.getSimpleName(),
                k -> REDIS_DB_SEQ.getAndIncrement() % 16);
    }

    public static String postgresUsername() {
        startOnce();
        return POSTGRES.getUsername();
    }

    public static String postgresPassword() {
        startOnce();
        return POSTGRES.getPassword();
    }

    public static String redisHost() {
        startOnce();
        return REDIS.getHost();
    }

    public static Integer redisPort() {
        startOnce();
        return REDIS.getMappedPort(6379);
    }
}
