package fun.commons.gateway4j.adminboot;

import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;

import java.sql.Connection;
import java.sql.Statement;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * S15-B2：admin-boot 测试共享容器（进程级单例，JVM 内只启动一次）。
 *
 * <p><b>背景</b>：改造前 9 个测试类各自 {@code @Testcontainers} + {@code @Container}
 * 起 postgres:17 + redis:7（并用宿主端口段绑定 15432-15531 / 16379-16478 防碰撞）
 * ——每轮 {@code mvn test} 创建 18 个业务容器，把 Docker VM 打满（9301 间歇 stall
 * 的诱因之一）。本 holder 让全部测试类共用一对容器：静态字段 + 懒启动 +
 * {@code started} 双检，<b>不显式 stop</b>——Ryuk（Testcontainers 守护进程）在
 * JVM 退出时回收。</p>
 *
 * <p><b>隔离语义与旧「每类一套容器」等价</b>：</p>
 * <ul>
 *   <li><b>PG</b>：每个测试类在单例实例上 {@code CREATE DATABASE t_<小写类名>}
 *       （凭据 admin 是容器初始化超管，可建库），返回该库 JDBC URL——Flyway 每类
 *       各跑一遍、数据互不可见；</li>
 *   <li><b>Redis</b>：每个测试类分到独立的 db index（0-15 循环），经
 *       {@code framework4j.redis.datasources.default.database} 注入；</li>
 *   <li><b>Spring 上下文</b>：每类注入的 dynamic properties 值（库 URL / db index）
 *       互不相同 → 上下文缓存键不同 → 每类独立上下文，杜绝 Caffeine 等本地缓存
 *       跨类串味的假绿/假红。</li>
 * </ul>
 *
 * <p>镜像与凭据不变（postgres:17 / redis:7，admin / test@2026）；不用
 * {@code withReuse(true)}（依赖 ~/.testcontainers.properties，机器相关）。
 * 端口由 Testcontainers 随机映射（旧宿主端口段 hack 随共享化一并移除——每 JVM
 * 只有一对容器，碰撞面从 18 降到 2）。</p>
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

    private static final AtomicInteger REDIS_DB_SEQ = new AtomicInteger(0);

    private static volatile boolean started;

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

    /** 每类一个独立 Redis db index（0-15 循环；9 个测试类不重叠）。 */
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
