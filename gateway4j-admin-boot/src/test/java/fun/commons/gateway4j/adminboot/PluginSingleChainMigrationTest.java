package fun.commons.gateway4j.adminboot;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * V1.8.0__plugin_single_chain.sql 迁移测试（S23-B4a 行模型去相位，Testcontainers
 * postgres:17 临时库，仿 {@link PluginGlobalDeprecationMigrationTest} 先例）。
 *
 * <p>覆盖语义（契约 §16.6 目标模型 7 / 8）：
 * <ol>
 *   <li>全局成对合并（非 cache）：基础 ENABLED + post DISABLED → 合并行 ENABLED、
 *       config 并集且 post 同名键覆盖、config_version +1、post 行物理删除；</li>
 *   <li>合并启用语义：cache 两半都 ENABLED 才 ENABLED（独立库验证另一半）；
 *       基础 ENABLED + post DISABLED 的 cache → DISABLED；</li>
 *   <li>ROUTE 作用域对、同路由双绑定 → 只剩基础行绑定、binding_config 合并
 *       （post 同名键覆盖）、基础绑定 id 与 sort_order 保留；</li>
 *   <li>ROUTE 作用域对、post 绑定了基础行未绑定的路由 → 就地改指、binding id 不变；</li>
 *   <li>GLOBAL 作用域对 + post 行带绑定 → 绑定物理删除（全局行对所有路由生效）；</li>
 *   <li>孤儿 -post 行（无基础行）→ plugin_id / plugin_name 去后缀；改名撞
 *       uk_plugin_name 的孤儿保留原名；status / scope / sort_order / 绑定不动；</li>
 *   <li>分组成员指向 post 行 → 未含基础行时改指、已含时删成员行；</li>
 *   <li>plugin_phase 列 / idx_plugin_scope_phase 已删，idx_plugin_scope_sort 已建；
 *       库里无 %-post 未删除行。</li>
 * </ol>
 *
 * <p>F 步边界补钉（独立测试 agent）：(a) 迁移后同一库重跑整份 SQL 幂等零变更；
 * (b) q 绑定所在路由上 p 只有软删绑定 → 仍就地改指（NOT EXISTS 只看活行）；(c)/(g)
 * config 与 binding_config 两行都是 '{}' → 合并仍 '{}' 且 version+1；(d) 孤儿名字
 * 不含「（后置）」→ 原样保留；(d2) 改名目标只被软删行占用 → 部分唯一索引不挡改名；
 * (e2) 同分组两条 -post 成员都改指、组内 sort_order 允许重复；(f) 基础行软删而 q 活
 * → q 按孤儿改名、绑定原地不动；(h) 空库直迁最新同样收敛。(i) 事务性已由临时探针实证
 * （迁移文件中段注入重复主键 → 整文件回滚：plugin_phase 列仍在 / config 未合并 /
 * post 行未删，无半合并状态——Flyway 对 PostgreSQL 默认单事务执行整个迁移文件，
 * 文件内全部语句均为事务性 DDL/DML，无 CONCURRENTLY 形态），探针代码已移除。</p>
 *
 * <p>手法：Flyway 先 {@code target("1.7.1")}（plugin_phase 列仍在），在其上手工插
 * 存量形态数据（含 V1.0.0 种子 10.2 / V1.3.3 的成对行），再 migrate 到最新。
 * Testcontainers 需要本机 Docker，暂不挂入 CI backend job，单独运行：
 * <pre>mvn -pl gateway4j-admin-boot -am test -Dtest=PluginSingleChainMigrationTest -Dsurefire.failIfNoSpecifiedTests=false</pre>
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PluginSingleChainMigrationTest {

    private Connection connection;

    /** cache「两半都 ENABLED → ENABLED」分支的独立库（主库只有一对 cache 行，只够验一个分支）。 */
    private Connection cacheBothEnabledConnection;

    @BeforeAll
    void migrateAndConnect() throws SQLException, IOException {
        // ---- 主库：全量覆盖面 ----
        String url = SharedContainers.freshDatabaseUrl(PluginSingleChainMigrationTest.class);
        Flyway.configure()
                .dataSource(url, SharedContainers.postgresUsername(), SharedContainers.postgresPassword())
                .locations("classpath:db/migration")
                .target("1.7.1")
                .load()
                .migrate();
        connection = DriverManager.getConnection(
                url, SharedContainers.postgresUsername(), SharedContainers.postgresPassword());
        seedLegacyShape(connection);
        Flyway.configure()
                .dataSource(url, SharedContainers.postgresUsername(), SharedContainers.postgresPassword())
                .locations("classpath:db/migration")
                .load()
                .migrate();

        // ---- 独立库：cache 两半都 ENABLED ----
        String url2 = SharedContainers.freshDatabaseUrl(CacheBothEnabledScenario.class);
        Flyway.configure()
                .dataSource(url2, SharedContainers.postgresUsername(), SharedContainers.postgresPassword())
                .locations("classpath:db/migration")
                .target("1.7.1")
                .load()
                .migrate();
        cacheBothEnabledConnection = DriverManager.getConnection(
                url2, SharedContainers.postgresUsername(), SharedContainers.postgresPassword());
        try (Statement st = cacheBothEnabledConnection.createStatement()) {
            st.execute("UPDATE gw_plugin SET status = 'ENABLED'"
                    + " WHERE plugin_id IN ('cache', 'cache-post') AND is_deleted = 0");
        }
        Flyway.configure()
                .dataSource(url2, SharedContainers.postgresUsername(), SharedContainers.postgresPassword())
                .locations("classpath:db/migration")
                .load()
                .migrate();

        // ---- 独立库：钉在 1.8.0 形态（V1.8.0 幂等重放窗口，见 migrationSqlRerun 测试）----
        // V1.8.0 已删 plugin_phase，seedLegacyShape 按 1.7.1 形态插行——故先 target 1.7.1
        // + 种存量形状，再手工对同一库执行整份 V1.8.0（与 Flyway 应用等价），库即处于
        // 「V1.8.0 刚跑完」状态；重放测试在其上再跑一遍验证幂等。
        String url3 = SharedContainers.freshDatabaseUrl(V180ReplayScenario.class);
        Flyway.configure()
                .dataSource(url3, SharedContainers.postgresUsername(), SharedContainers.postgresPassword())
                .locations("classpath:db/migration")
                .target("1.7.1")
                .load()
                .migrate();
        pinned180Connection = DriverManager.getConnection(
                url3, SharedContainers.postgresUsername(), SharedContainers.postgresPassword());
        seedLegacyShape(pinned180Connection);
        for (String statement : java.util.Arrays.stream(migrationSql().split(";"))
                .map(String::strip)
                .filter(st -> !st.isEmpty())
                .toList()) {
            try (Statement st = pinned180Connection.createStatement()) {
                st.execute(statement);
            }
        }
    }

    /** 独立库占位类型：freshDatabaseUrl 以类名为键建库，借嵌套类名拿第二只全新库。 */
    private static final class CacheBothEnabledScenario {}

    /** 独立库占位类型：V1.8.0 幂等重放窗口库。 */
    private static final class V180ReplayScenario {}

    /** V1.8.0 刚应用完的库连接（1.7.1 + 存量形状 + 手工执行 V1.8.0；幂等重放专用）。 */
    private Connection pinned180Connection;

    // ------------------------------------------------------------------
    // 存量形态数据（V1.0.0 种子 10.2 / V1.3.3 的 14 行已在库，另插覆盖面行）
    // ------------------------------------------------------------------

    private void seedLegacyShape(Connection conn) throws SQLException {
        exec(conn, "UPDATE gw_plugin SET status = 'ENABLED' WHERE plugin_id = 'cache'");
        exec(conn, "UPDATE gw_plugin SET status = 'ENABLED' WHERE plugin_id = 'logging'");
        exec(conn, "UPDATE gw_plugin SET status = 'ENABLED' WHERE plugin_id = 'logging-post'");

        // ① 全局对：基础 ENABLED + post DISABLED（非 cache），config 并集且 post 覆盖
        exec(conn, "INSERT INTO gw_plugin (id, plugin_id, plugin_name, plugin_type, plugin_phase,"
                + " scope, status, sort_order, config, config_version)"
                + " VALUES (910001, 'trace-demo', '追踪演示插件', 'BUILTIN', 'PRE', 'GLOBAL',"
                + " 'ENABLED', 10, '{\"a\": 1, \"keep\": \"base\"}'::jsonb, 5)");
        exec(conn, "INSERT INTO gw_plugin (id, plugin_id, plugin_name, plugin_type, plugin_phase,"
                + " scope, status, sort_order, config)"
                + " VALUES (910002, 'trace-demo-post', '追踪演示插件（后置）', 'BUILTIN', 'POST',"
                + " 'GLOBAL', 'DISABLED', 10, '{\"a\": 2, \"onlyPost\": \"x\"}'::jsonb)");

        // ③④⑤ 路由 / 绑定
        exec(conn, "INSERT INTO gw_route (id, route_name, route_type, path, upstream_url, status)"
                + " VALUES (930001, 'r_s23b4a_first', 'BACKEND', '/first/**', 'http://first:1', 'PUBLISHED')");
        exec(conn, "INSERT INTO gw_route (id, route_name, route_type, path, upstream_url, status)"
                + " VALUES (930002, 'r_s23b4a_second', 'BACKEND', '/second/**', 'http://second:1', 'PUBLISHED')");

        // ROUTE 作用域对：q 与 p 绑定同一路由（930001）→ 合并；q 另绑 p 未绑的路由（930002）→ 改指
        exec(conn, "INSERT INTO gw_plugin (id, plugin_id, plugin_name, plugin_type, plugin_phase,"
                + " scope, status, sort_order, config)"
                + " VALUES (910010, 'routeplug', '路由演示插件', 'BUILTIN', 'PRE', 'ROUTE',"
                + " 'ENABLED', 0, '{}'::jsonb)");
        exec(conn, "INSERT INTO gw_plugin (id, plugin_id, plugin_name, plugin_type, plugin_phase,"
                + " scope, status, sort_order, config)"
                + " VALUES (910011, 'routeplug-post', '路由演示插件（后置）', 'BUILTIN', 'POST',"
                + " 'ROUTE', 'ENABLED', 0, '{}'::jsonb)");
        exec(conn, "INSERT INTO gw_route_plugin_binding (id, route_id, plugin_id, sort_order, binding_config)"
                + " VALUES (920001, 930001, 910011, 3, '{\"x\": 1}'::jsonb)");
        exec(conn, "INSERT INTO gw_route_plugin_binding (id, route_id, plugin_id, sort_order, binding_config)"
                + " VALUES (920002, 930001, 910010, 1, '{\"y\": 2}'::jsonb)");
        exec(conn, "INSERT INTO gw_route_plugin_binding (id, route_id, plugin_id, sort_order, binding_config)"
                + " VALUES (920003, 930002, 910011, 7, '{\"solo\": true}'::jsonb)");

        // GLOBAL 作用域对 + post 行带绑定 → 绑定物理删除
        exec(conn, "INSERT INTO gw_plugin (id, plugin_id, plugin_name, plugin_type, plugin_phase,"
                + " scope, status, sort_order, config)"
                + " VALUES (910020, 'gbound', '全局演示插件', 'BUILTIN', 'PRE', 'GLOBAL',"
                + " 'ENABLED', 20, '{}'::jsonb)");
        exec(conn, "INSERT INTO gw_plugin (id, plugin_id, plugin_name, plugin_type, plugin_phase,"
                + " scope, status, sort_order, config)"
                + " VALUES (910021, 'gbound-post', '全局演示插件（后置）', 'BUILTIN', 'POST',"
                + " 'GLOBAL', 'ENABLED', 20, '{}'::jsonb)");
        exec(conn, "INSERT INTO gw_route_plugin_binding (id, route_id, plugin_id, sort_order, binding_config)"
                + " VALUES (920004, 930001, 910021, 9, '{}'::jsonb)");

        // ⑥ 孤儿 -post 行：改名去后缀（无撞名）
        exec(conn, "INSERT INTO gw_plugin (id, plugin_id, plugin_name, plugin_type, plugin_phase,"
                + " scope, status, sort_order, config)"
                + " VALUES (910040, 'solo-post', '孤儿插件（后置）', 'BUILTIN', 'POST', 'ROUTE',"
                + " 'DISABLED', 4, '{}'::jsonb)");
        exec(conn, "INSERT INTO gw_route_plugin_binding (id, route_id, plugin_id, sort_order, binding_config)"
                + " VALUES (920005, 930002, 910040, 2, '{}'::jsonb)");

        // ⑥ 孤儿 -post 行：改名撞 uk_plugin_name → 保留原名
        exec(conn, "INSERT INTO gw_plugin (id, plugin_id, plugin_name, plugin_type, plugin_phase,"
                + " scope, status, sort_order, config)"
                + " VALUES (910050, 'nameholder', '撞名插件', 'BUILTIN', 'PRE', 'ROUTE',"
                + " 'DISABLED', 0, '{}'::jsonb)");
        exec(conn, "INSERT INTO gw_plugin (id, plugin_id, plugin_name, plugin_type, plugin_phase,"
                + " scope, status, sort_order, config)"
                + " VALUES (910051, 'solo2-post', '撞名插件（后置）', 'BUILTIN', 'POST', 'ROUTE',"
                + " 'DISABLED', 0, '{}'::jsonb)");

        // ⑦ 分组成员指向 post 行：grp1 未含基础行 → 改指；grp2 已含基础行 → 删该成员行
        exec(conn, "INSERT INTO gw_plugin (id, plugin_id, plugin_name, plugin_type, plugin_phase,"
                + " scope, status, sort_order, config)"
                + " VALUES (910060, 'grp1', '分组一', 'GROUP', 'PRE', 'ROUTE', 'DISABLED', 0, '{}'::jsonb)");
        exec(conn, "INSERT INTO gw_plugin (id, plugin_id, plugin_name, plugin_type, plugin_phase,"
                + " scope, status, sort_order, config)"
                + " VALUES (910061, 'grp2', '分组二', 'GROUP', 'PRE', 'ROUTE', 'DISABLED', 0, '{}'::jsonb)");
        exec(conn, "INSERT INTO gw_plugin_group_item (id, group_plugin_id, member_plugin_id, sort_order)"
                + " VALUES (940001, 910060, 910002, 0)");
        exec(conn, "INSERT INTO gw_plugin_group_item (id, group_plugin_id, member_plugin_id, sort_order)"
                + " VALUES (940002, 910061, 910001, 0)");
        exec(conn, "INSERT INTO gw_plugin_group_item (id, group_plugin_id, member_plugin_id, sort_order)"
                + " VALUES (940003, 910061, 910002, 1)");

        // 边界补钉（F 步）：两行 config 都是 '{}' 的成对行 → 合并仍 '{}'、version+1；
        // q 在 p 有软删绑定的路由上独占绑定 → 就地改指（uk 是 is_deleted=0 部分索引）
        exec(conn, "INSERT INTO gw_plugin (id, plugin_id, plugin_name, plugin_type, plugin_phase,"
                + " scope, status, sort_order, config)"
                + " VALUES (910100, 'emptycfg', '空配置插件', 'BUILTIN', 'PRE', 'ROUTE',"
                + " 'ENABLED', 0, '{}'::jsonb)");
        exec(conn, "INSERT INTO gw_plugin (id, plugin_id, plugin_name, plugin_type, plugin_phase,"
                + " scope, status, sort_order, config)"
                + " VALUES (910101, 'emptycfg-post', '空配置插件（后置）', 'BUILTIN', 'POST',"
                + " 'ROUTE', 'ENABLED', 0, '{}'::jsonb)");
        exec(conn, "INSERT INTO gw_route_plugin_binding (id, route_id, plugin_id, sort_order, binding_config)"
                + " VALUES (920007, 930001, 910101, 5, '{}'::jsonb)");
        exec(conn, "INSERT INTO gw_route_plugin_binding (id, route_id, plugin_id, sort_order, binding_config)"
                + " VALUES (920008, 930001, 910100, 5, '{}'::jsonb)");
        // 930002 上 p 只有软删绑定（is_deleted=1）→ ②a 的 NOT EXISTS 只看活行 → q 绑定就地改指
        exec(conn, "INSERT INTO gw_route_plugin_binding (id, route_id, plugin_id, sort_order, binding_config,"
                + " is_deleted) VALUES (920010, 930002, 910100, 9, '{}'::jsonb, 1)");
        exec(conn, "INSERT INTO gw_route_plugin_binding (id, route_id, plugin_id, sort_order, binding_config)"
                + " VALUES (920009, 930002, 910101, 8, '{\"edge\": true}'::jsonb)");

        // 边界补钉（F 步）：孤儿行名字不含「（后置）」→ plugin_id 去后缀、名字原样保留
        exec(conn, "INSERT INTO gw_plugin (id, plugin_id, plugin_name, plugin_type, plugin_phase,"
                + " scope, status, sort_order, config)"
                + " VALUES (910070, 'solo3-post', '普通命名插件', 'BUILTIN', 'POST', 'GLOBAL',"
                + " 'DISABLED', 0, '{}'::jsonb)");

        // 边界补钉（F 步）：改名目标 plugin_id / plugin_name 只被软删行占用 → 部分唯一索引
        // （WHERE is_deleted=0）不挡改名 → 孤儿行照常改名
        exec(conn, "INSERT INTO gw_plugin (id, plugin_id, plugin_name, plugin_type, plugin_phase,"
                + " scope, status, sort_order, config, is_deleted)"
                + " VALUES (910080, 'solo4', '软删占位插件', 'BUILTIN', 'PRE', 'ROUTE',"
                + " 'DISABLED', 0, '{}'::jsonb, 1)");
        exec(conn, "INSERT INTO gw_plugin (id, plugin_id, plugin_name, plugin_type, plugin_phase,"
                + " scope, status, sort_order, config)"
                + " VALUES (910081, 'solo4-post', '软删占位插件（后置）', 'BUILTIN', 'POST', 'ROUTE',"
                + " 'DISABLED', 0, '{}'::jsonb)");

        // 边界补钉（F 步）：基础行软删（is_deleted=1）而 q 活着 → q 不按成对合并（各语句
        // 都要求 p.is_deleted=0），按孤儿改名，绑定原地不动
        exec(conn, "INSERT INTO gw_plugin (id, plugin_id, plugin_name, plugin_type, plugin_phase,"
                + " scope, status, sort_order, config, is_deleted)"
                + " VALUES (910090, 'froze', '冻结插件', 'BUILTIN', 'PRE', 'ROUTE',"
                + " 'DISABLED', 0, '{}'::jsonb, 1)");
        exec(conn, "INSERT INTO gw_plugin (id, plugin_id, plugin_name, plugin_type, plugin_phase,"
                + " scope, status, sort_order, config)"
                + " VALUES (910091, 'froze-post', '冻结插件（后置）', 'BUILTIN', 'POST', 'ROUTE',"
                + " 'ENABLED', 0, '{}'::jsonb)");
        exec(conn, "INSERT INTO gw_route_plugin_binding (id, route_id, plugin_id, sort_order, binding_config)"
                + " VALUES (920006, 930002, 910091, 4, '{\"keep\": \"me\"}'::jsonb)");

        // 边界补钉（F 步）：同一分组第二条 -post 成员 → 两条成员都改指（指向不同基础行），
        // 组内 sort_order 允许重复（UNIQUE 只是 (group_plugin_id, member_plugin_id)）
        exec(conn, "INSERT INTO gw_plugin_group_item (id, group_plugin_id, member_plugin_id, sort_order)"
                + " VALUES (940004, 910060, 910011, 0)");
    }

    private static void exec(Connection conn, String sql) throws SQLException {
        try (Statement st = conn.createStatement()) {
            st.execute(sql);
        }
    }

    private int count(String sql) throws SQLException {
        try (Statement st = connection.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            rs.next();
            return rs.getInt(1);
        }
    }

    private boolean exists(String sql) throws SQLException {
        return count(sql) > 0;
    }

    private String string(String sql) throws SQLException {
        try (Statement st = connection.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            rs.next();
            return rs.getString(1);
        }
    }

    // ==================== ① 全局成对合并（非 cache） ====================

    @Test
    void globalPairMergesConfigUnionWithPostOverrideAndBumpsVersion() throws SQLException {
        assertThat(count("SELECT count(*) FROM gw_plugin WHERE plugin_id = 'trace-demo-post'"))
                .as("post 行已物理删除").isZero();
        try (Statement st = connection.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT status, config::text, config_version FROM gw_plugin"
                             + " WHERE plugin_id = 'trace-demo' AND is_deleted = 0")) {
            assertThat(rs.next()).as("基础行仍在").isTrue();
            assertThat(rs.getString(1)).as("非 cache：任一半 ENABLED → 合并行 ENABLED").isEqualTo("ENABLED");
            assertThat(rs.getString(2))
                    .as("config 并集且 post 同名键覆盖（a=2）")
                    .contains("\"keep\"").contains("\"onlyPost\"").contains("\"a\": 2");
            assertThat(rs.getLong(3)).as("config_version +1（5 → 6）").isEqualTo(6L);
        }
    }

    // ==================== ② 合并启用语义 ====================

    @Test
    void cacheMergedEnabledOnlyWhenBothHalvesEnabled() throws SQLException {
        // 主库形态：cache ENABLED + cache-post DISABLED → DISABLED
        assertThat(string("SELECT status FROM gw_plugin WHERE plugin_id = 'cache' AND is_deleted = 0"))
                .as("cache：两半都 ENABLED 才 ENABLED（基础 ENABLED + post DISABLED → DISABLED）")
                .isEqualTo("DISABLED");
        assertThat(count("SELECT count(*) FROM gw_plugin WHERE plugin_id = 'cache-post'"))
                .as("cache-post 行已物理删除").isZero();

        // 独立库：两半都 ENABLED → ENABLED
        try (Statement st = cacheBothEnabledConnection.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT status FROM gw_plugin WHERE plugin_id = 'cache' AND is_deleted = 0")) {
            assertThat(rs.next()).isTrue();
            assertThat(rs.getString(1)).as("cache 两半都 ENABLED → 合并行 ENABLED").isEqualTo("ENABLED");
        }
    }

    @Test
    void seededPairsFollowMergeSemantics() throws SQLException {
        // 种子行（V1.0.0 10.2 + V1.3.3）也按同一语义合并
        assertThat(string("SELECT status FROM gw_plugin WHERE plugin_id = 'logging' AND is_deleted = 0"))
                .as("logging 两半夹具均 ENABLED → ENABLED").isEqualTo("ENABLED");
        assertThat(string("SELECT status FROM gw_plugin WHERE plugin_id = 'sharing' AND is_deleted = 0"))
                .as("sharing 两半均 DISABLED → DISABLED").isEqualTo("DISABLED");
        assertThat(string("SELECT status FROM gw_plugin WHERE plugin_id = 'tracing' AND is_deleted = 0"))
                .as("tracing 两半均 ENABLED（V1.1.0 演示种子）→ ENABLED").isEqualTo("ENABLED");
        assertThat(string("SELECT status FROM gw_plugin WHERE plugin_id = 'metrics' AND is_deleted = 0"))
                .as("metrics 两半均 ENABLED（V1.3.3 种子）→ ENABLED").isEqualTo("ENABLED");
        assertThat(count("SELECT count(*) FROM gw_plugin WHERE plugin_id IN"
                + " ('logging-post', 'sharing-post', 'tracing-post', 'metrics-post')"))
                .as("四颗种子 -post 行全部物理删除").isZero();
        assertThat(string("SELECT config::text FROM gw_plugin WHERE plugin_id = 'metrics' AND is_deleted = 0"))
                .as("metrics config 并集").contains("metricsPrefix");
    }

    // ==================== ③ ROUTE 对：同路由双绑定合并 ====================

    @Test
    void routePairSameRouteBindingsMergeIntoBaseBinding() throws SQLException {
        assertThat(count("SELECT count(*) FROM gw_route_plugin_binding WHERE id = 920001"))
                .as("q 的绑定被物理删除").isZero();
        try (Statement st = connection.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT plugin_id, sort_order, binding_config::text FROM gw_route_plugin_binding"
                             + " WHERE id = 920002")) {
            assertThat(rs.next()).as("p 的绑定保留（id 不变）").isTrue();
            assertThat(rs.getLong(1)).as("仍指向 p").isEqualTo(910010L);
            assertThat(rs.getInt(2)).as("p 绑定的 sort_order 保留").isEqualTo(1);
            assertThat(rs.getString(3))
                    .as("binding_config 合并且 post 同名键覆盖")
                    .contains("\"y\"").contains("\"x\"");
        }
    }

    // ==================== ④ ROUTE 对：q 独占路由的绑定就地改指 ====================

    @Test
    void routePairBindingOnUnboundRouteRepointedInPlace() throws SQLException {
        try (Statement st = connection.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT plugin_id, route_id, sort_order, binding_config::text"
                             + " FROM gw_route_plugin_binding WHERE id = 920003")) {
            assertThat(rs.next()).as("binding id 不变（就地改指）").isTrue();
            assertThat(rs.getLong(1)).as("plugin_id 改指 p").isEqualTo(910010L);
            assertThat(rs.getLong(2)).as("仍绑在 q 独占的路由 930002").isEqualTo(930002L);
            assertThat(rs.getInt(3)).as("sort_order 保留").isEqualTo(7);
            assertThat(rs.getString(4)).contains("\"solo\"");
        }
    }

    // ==================== ⑤ GLOBAL 对：post 行的绑定物理删除 ====================

    @Test
    void globalPairPostRowBindingsPhysicallyDeleted() throws SQLException {
        assertThat(count("SELECT count(*) FROM gw_route_plugin_binding WHERE id = 920004"))
                .as("GLOBAL 对的 post 绑定物理删除（全局行对所有路由生效）").isZero();
        assertThat(count("SELECT count(*) FROM gw_plugin WHERE plugin_id = 'gbound-post'"))
                .as("gbound-post 行已物理删除").isZero();
        assertThat(string("SELECT status FROM gw_plugin WHERE plugin_id = 'gbound' AND is_deleted = 0"))
                .isEqualTo("ENABLED");
    }

    // ==================== ⑥ 孤儿 -post 行 ====================

    @Test
    void orphanPostRowRenamedWithoutSuffix() throws SQLException {
        try (Statement st = connection.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT plugin_id, plugin_name, status FROM gw_plugin"
                             + " WHERE id = 910040")) {
            assertThat(rs.next()).as("孤儿行保留（未被删除）").isTrue();
            assertThat(rs.getString(1)).as("plugin_id 去掉 -post 后缀").isEqualTo("solo");
            assertThat(rs.getString(2)).as("plugin_name 去掉（后置）后缀").isEqualTo("孤儿插件");
            assertThat(rs.getString(3)).as("status 不动").isEqualTo("DISABLED");
            // S24-B2a：scope / sort_order 列已删（V1.9.0），顺序由其绑定位置承载
        }
        assertThat(count("SELECT count(*) FROM gw_route_plugin_binding WHERE id = 920005"
                + " AND plugin_id = 910040"))
                .as("孤儿行的绑定不动（仍指向原 id）").isEqualTo(1);
    }

    @Test
    void orphanRenameCollisionKeepsOriginalName() throws SQLException {
        try (Statement st = connection.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT plugin_id, plugin_name FROM gw_plugin WHERE id = 910051")) {
            assertThat(rs.next()).isTrue();
            assertThat(rs.getString(1)).as("plugin_id 仍去后缀").isEqualTo("solo2");
            assertThat(rs.getString(2))
                    .as("改名后撞 uk_plugin_name → 保留原名")
                    .isEqualTo("撞名插件（后置）");
        }
    }

    // ==================== ⑦ 分组成员改指 ====================

    @Test
    void groupMembersRepointedOrDropped() throws SQLException {
        assertThat(count("SELECT count(*) FROM gw_plugin_group_item"
                + " WHERE id = 940001 AND member_plugin_id = 910001"))
                .as("grp1 未含基础行 → 成员改指 p").isEqualTo(1);
        assertThat(count("SELECT count(*) FROM gw_plugin_group_item WHERE id = 940003"))
                .as("grp2 已含基础行 → q 成员行删除").isZero();
        assertThat(count("SELECT count(*) FROM gw_plugin_group_item"
                + " WHERE id = 940002 AND member_plugin_id = 910001"))
                .as("grp2 的 p 成员行保留").isEqualTo(1);
    }

    // ==================== ⑧ 列 / 索引 / 残留 ====================

    @Test
    void phaseColumnDroppedAndIndexReplaced() throws SQLException {
        assertThat(count("SELECT count(*) FROM information_schema.columns"
                + " WHERE table_name = 'gw_plugin' AND column_name = 'plugin_phase'"))
                .as("gw_plugin.plugin_phase 列已删除").isZero();
        assertThat(count("SELECT count(*) FROM pg_indexes"
                + " WHERE tablename = 'gw_plugin' AND indexname = 'idx_plugin_scope_phase'"))
                .as("idx_plugin_scope_phase 已删除").isZero();
        // S24-B2a（V1.9.0）：行 = 定义——scope / sort_order 列与 idx_plugin_scope_sort
        // 已随后续迁移删除（本测试跑全量迁移链到最新）
        assertThat(count("SELECT count(*) FROM pg_indexes"
                + " WHERE tablename = 'gw_plugin' AND indexname = 'idx_plugin_scope_sort'"))
                .as("idx_plugin_scope_sort 已随 V1.9.0 删除").isZero();
        assertThat(count("SELECT count(*) FROM information_schema.columns"
                + " WHERE table_name = 'gw_plugin' AND column_name IN ('scope', 'sort_order')"))
                .as("gw_plugin.scope / sort_order 列已随 V1.9.0 删除").isZero();
        assertThat(string("SELECT col_description('gw_route_plugin_binding'::regclass,"
                + " (SELECT attnum FROM pg_attribute WHERE attrelid = 'gw_route_plugin_binding'::regclass"
                + " AND attname = 'route_id'))"))
                .as("绑定表 route_id 注释改为位置口径（V1.9.0）").contains("位置");
    }

    @Test
    void noLivePostRowsRemain() throws SQLException {
        assertThat(count("SELECT count(*) FROM gw_plugin"
                + " WHERE plugin_id LIKE '%-post' AND is_deleted = 0"))
                .as("迁移结束后库里不得残留任何 %-post 未删除行").isZero();
    }

    // ==================== F 步边界补钉 ====================

    // ---- (a) 幂等：Flyway 不会重跑，但人工补救（psql 直接再执行一遍文件）必须
    // 零报错零变更——迁移后把整份 SQL 原文再对同一库执行一次。 ----

    private String migrationSql() throws IOException {
        try (InputStream in = PluginSingleChainMigrationTest.class
                .getResourceAsStream("/db/migration/V1.8.0__plugin_single_chain.sql")) {
            assert in != null : "迁移 SQL 应在 classpath（target/classes）";
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /** 迁移后的库态快照（行数 + 关键行内容 + 索引形态），供幂等重跑前后比对。 */
    private String snapshotForIdempotency(java.sql.Connection conn) throws SQLException {
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT (SELECT count(*) FROM gw_plugin)"
                + " || '/' || (SELECT count(*) FROM gw_route_plugin_binding)"
                + " || '/' || (SELECT count(*) FROM gw_plugin_group_item)"
                + " || '/' || (SELECT config::text || config_version::text FROM gw_plugin"
                + "            WHERE plugin_id = 'trace-demo')"
                + " || '/' || (SELECT status FROM gw_plugin WHERE plugin_id = 'cache')"
                + " || '/' || (SELECT count(*) FROM pg_indexes"
                + "            WHERE tablename = 'gw_plugin'"
                + "            AND indexname IN ('idx_plugin_scope_phase', 'idx_plugin_scope_sort'))")) {
            rs.next();
            return rs.getString(1);
        }
    }

    /**
     * V1.8.0 幂等重放（F 步边界补钉 a，S24-B2a 起钉在<b>它自己的版本窗口</b>）：
     * 独立库为「V1.8.0 刚应用完」形态（1.7.1 + 存量形状 + 手工执行 V1.8.0），
     * 重放整份 SQL 零报错零变更。
     * V1.9.0 删掉 gw_plugin.scope / sort_order 后，V1.8.0 的 UPDATE/DELETE 读 scope 列，
     * 在最新库上不再可重放——可重入语义只在迁移自身的版本窗口内成立（V1.9.0 的
     * 可重入由 {@link PluginPlacementMigrationTest#migrationSqlRerunOnMigratedDbIsZeroChange}
     * 在最新库上钉住）。
     */
    @Test
    void migrationSqlRerunOnMigratedDbIsZeroChange() throws SQLException, IOException {
        String file = migrationSql();
        // 逐句重跑（分号切分；文件内字符串字面量不含 ASCII 分号——注释里的「；」是全角）
        List<String> statements = java.util.Arrays.stream(file.split(";"))
                .map(String::strip)
                .filter(s -> !s.isEmpty())
                .toList();
        assertThat(statements.size())
                .as("文件语句数（UPDATE×5 + DELETE×3 + ALTER/DROP/CREATE/COMMENT）")
                .isGreaterThanOrEqualTo(10);
        String before = snapshotForIdempotency(pinned180Connection);
        for (String statement : statements) {
            try (Statement st = pinned180Connection.createStatement()) {
                st.execute(statement);
            }
        }
        assertThat(snapshotForIdempotency(pinned180Connection))
                .as("1.8.0 库上重跑整份 SQL：行数 / 合并行内容 / config_version / 索引形态零变更")
                .isEqualTo(before);
        try (Statement st = pinned180Connection.createStatement();
             ResultSet rs = st.executeQuery("SELECT count(*) FROM gw_plugin"
                     + " WHERE plugin_id LIKE '%-post' AND is_deleted = 0")) {
            rs.next();
            assertThat(rs.getInt(1)).as("重跑后仍无 %-post 活行").isZero();
        }
    }

    // ---- (b 边界) / (c) / (g)：两行 config 与 binding_config 都是 '{}' → 合并仍 '{}'；
    // q 在 p 只有软删绑定的路由上独占绑定 → 就地改指（NOT EXISTS 只看活行，
    // uk_binding_route_plugin 是 is_deleted=0 部分唯一索引，改指不撞软删行）。 ----

    @Test
    void emptyConfigPairMergesToEmptyAndBumpsVersion() throws SQLException {
        try (Statement st = connection.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT config::text, config_version, status FROM gw_plugin"
                             + " WHERE plugin_id = 'emptycfg' AND is_deleted = 0")) {
            assertThat(rs.next()).as("基础行仍在").isTrue();
            assertThat(rs.getString(1)).as("两行 config 都是 '{}' → 合并仍 '{}'").isEqualTo("{}");
            assertThat(rs.getInt(2)).as("config_version 仍 +1（0 → 1）").isEqualTo(1);
            assertThat(rs.getString(3)).as("两半都 ENABLED（非 cache）→ ENABLED").isEqualTo("ENABLED");
        }
        assertThat(count("SELECT count(*) FROM gw_route_plugin_binding WHERE id = 920007"))
                .as("q 在 p 已有活绑定的路由上的绑定被合并后物理删除").isZero();
        try (Statement st = connection.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT plugin_id, sort_order, binding_config::text FROM gw_route_plugin_binding"
                             + " WHERE id = 920008")) {
            assertThat(rs.next()).isTrue();
            assertThat(rs.getLong(1)).as("p 绑定保留").isEqualTo(910100L);
            assertThat(rs.getInt(2)).as("p 绑定 sort_order 保留").isEqualTo(5);
            assertThat(rs.getString(3)).as("binding_config 合并（'{}' || '{}' = '{}'）").isEqualTo("{}");
        }
    }

    @Test
    void routePairRepointWhenBaseHasOnlySoftDeletedBindingOnThatRoute() throws SQLException {
        try (Statement st = connection.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT plugin_id, route_id, sort_order, binding_config::text, is_deleted"
                             + " FROM gw_route_plugin_binding WHERE id = 920009")) {
            assertThat(rs.next()).as("q 绑定保留（就地改指而非合并删除）").isTrue();
            assertThat(rs.getLong(1)).as("plugin_id 改指 p（p 在该路由只有软删绑定，不挡改指）")
                    .isEqualTo(910100L);
            assertThat(rs.getLong(2)).isEqualTo(930002L);
            assertThat(rs.getInt(3)).as("sort_order 保留").isEqualTo(8);
            assertThat(rs.getString(4)).as("binding_config 原样").contains("\"edge\"");
            assertThat(rs.getInt(5)).as("仍是活行").isZero();
        }
        try (Statement st = connection.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT plugin_id, is_deleted FROM gw_route_plugin_binding WHERE id = 920010")) {
            assertThat(rs.next()).isTrue();
            assertThat(rs.getInt(2)).as("软删 p 绑定不被迁移触碰").isEqualTo(1);
            assertThat(rs.getLong(1)).isEqualTo(910100L);
        }
    }

    // ---- (d 边界) / (d2)：孤儿行名字不含「（后置）」→ 名字原样保留；改名目标只被
    // 软删行占用 → 部分唯一索引（WHERE is_deleted=0）不挡改名。 ----

    @Test
    void orphanWithoutSuffixMarkerKeepsItsName() throws SQLException {
        try (Statement st = connection.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT plugin_id, plugin_name FROM gw_plugin WHERE id = 910070")) {
            assertThat(rs.next()).isTrue();
            assertThat(rs.getString(1)).as("plugin_id 仍去 -post 后缀").isEqualTo("solo3");
            assertThat(rs.getString(2))
                    .as("名字不含「（后置）」→ 原样保留（NOT LIKE 分支）")
                    .isEqualTo("普通命名插件");
        }
    }

    @Test
    void orphanRenameCollidesOnlyWithSoftDeletedRowStillRenames() throws SQLException {
        try (Statement st = connection.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT plugin_id, plugin_name, is_deleted FROM gw_plugin WHERE id = 910081")) {
            assertThat(rs.next()).isTrue();
            assertThat(rs.getInt(3)).as("孤儿行未被删除").isZero();
            assertThat(rs.getString(1))
                    .as("plugin_id 改为 'solo4'：软删行 910080 占用同一 plugin_id，"
                            + "uk_plugin_id 是 is_deleted=0 部分索引 → 不冲突")
                    .isEqualTo("solo4");
            assertThat(rs.getString(2))
                    .as("plugin_name 改为 '软删占位插件'：uk_plugin_name 同为部分索引，"
                            + "④ 的撞名检查只看 is_deleted=0 行")
                    .isEqualTo("软删占位插件");
        }
        try (Statement st = connection.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT is_deleted FROM gw_plugin WHERE id = 910080")) {
            assertThat(rs.next()).isTrue();
            assertThat(rs.getInt(1)).as("软删占位行不被迁移触碰").isEqualTo(1);
        }
    }

    // ---- (f)：基础行软删（is_deleted=1）而 q 活着 → 各合并语句都要求 p.is_deleted=0
    // → q 按孤儿改名，绑定原地不动。 ----

    @Test
    void softDeletedBaseRowMakesQOrphanAndKeepsItsBinding() throws SQLException {
        try (Statement st = connection.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT plugin_id, plugin_name, status FROM gw_plugin WHERE id = 910091")) {
            assertThat(rs.next()).as("q 行保留").isTrue();
            assertThat(rs.getString(1)).as("plugin_id 按孤儿去后缀 → 'froze'").isEqualTo("froze");
            assertThat(rs.getString(2)).as("名字按孤儿去「（后置）」").isEqualTo("冻结插件");
            assertThat(rs.getString(3)).as("status 不动").isEqualTo("ENABLED");
        }
        try (Statement st = connection.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT plugin_id, sort_order, binding_config::text, is_deleted"
                             + " FROM gw_route_plugin_binding WHERE id = 920006")) {
            assertThat(rs.next()).isTrue();
            assertThat(rs.getLong(1)).as("绑定不删不改（p 软删 → ②③ 都不命中）").isEqualTo(910091L);
            assertThat(rs.getInt(2)).isEqualTo(4);
            assertThat(rs.getString(3)).contains("\"keep\"");
            assertThat(rs.getInt(4)).isZero();
        }
        assertThat(count("SELECT count(*) FROM gw_plugin WHERE plugin_id = 'froze-post'"))
                .as("原 -post 行已不存在").isZero();
    }

    // ---- (e2)：同一分组两条 -post 成员都改指（指向不同基础行）→ UNIQUE
    // (group_plugin_id, member_plugin_id) 不挡；组内 sort_order 重复无唯一约束问题。 ----

    @Test
    void groupRepointsSecondMemberWithDuplicateSortOrder() throws SQLException {
        try (Statement st = connection.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT count(*) FROM gw_plugin_group_item WHERE group_plugin_id = 910060"
                             + " AND member_plugin_id IN (910001, 910010)")) {
            assertThat(rs.next()).isTrue();
            assertThat(rs.getInt(1))
                    .as("grp1 两条 -post 成员都改指：940001→910001、940004→910010（不同基础行）")
                    .isEqualTo(2);
        }
        assertThat(count("SELECT count(*) FROM gw_plugin_group_item WHERE id = 940004"
                + " AND member_plugin_id = 910010 AND sort_order = 0"))
                .as("改指保留成员原 sort_order（组内 sort_order 重复无唯一约束）").isEqualTo(1);
        assertThat(count("SELECT count(*) FROM gw_plugin_group_item WHERE group_plugin_id = 910060"
                + " AND member_plugin_id IN (910002, 910011)"))
                .as("-post 成员行不再残留").isZero();
    }

    // ---- (h)：新库全量迁移（空库 → Flyway 直迁最新）同样收敛：无 %-post 活行、
    // plugin_phase 列不存在、idx_plugin_scope_sort 在位。 ----

    @Test
    void freshDatabaseMigratedStraightToLatestConverges() throws SQLException {
        assertThat(count("SELECT count(*) FROM gw_plugin"
                + " WHERE plugin_id LIKE '%-post' AND is_deleted = 0"))
                .as("新库直迁最新后无 %-post 活行").isZero();
        try (Statement st = cacheBothEnabledConnection.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT count(*) FROM information_schema.columns"
                             + " WHERE table_name = 'gw_plugin'"
                             + " AND column_name IN ('plugin_phase', 'scope', 'sort_order')")) {
            rs.next();
            // S24-B2a：V1.9.0 起行 = 定义（plugin_phase / scope / sort_order 三列都不存在）
            assertThat(rs.getInt(1)).as("plugin_phase / scope / sort_order 列均不存在").isZero();
        }
        try (Statement st = cacheBothEnabledConnection.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT (SELECT count(*) FROM pg_indexes WHERE tablename = 'gw_plugin'"
                     + " AND indexname = 'idx_plugin_scope_sort')"
                     + " || '/' || (SELECT count(*) FROM pg_indexes"
                     + "            WHERE tablename = 'gw_route_plugin_binding'"
                     + "            AND indexname = 'uk_binding_shared_plugin')"
                     + " || '/' || (SELECT count(*) FROM gw_route_plugin_binding"
                     + "            WHERE route_id IS NULL AND is_deleted = 0)")) {
            rs.next();
            assertThat(rs.getString(1))
                    .as("新库直迁最新：idx_plugin_scope_sort 已删（0）、uk_binding_shared_plugin 在位（1）、"
                            + "种子 GLOBAL 行自带共享段位置（>0）")
                    .isEqualTo("0/1/"
                            + countSharedPositions(cacheBothEnabledConnection));
        }
    }

    /** 独立库的共享段活位置数（供直迁收敛断言拼接）。 */
    private String countSharedPositions(Connection conn) throws SQLException {
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT count(*) FROM gw_route_plugin_binding"
                             + " WHERE route_id IS NULL AND is_deleted = 0")) {
            rs.next();
            return String.valueOf(rs.getInt(1));
        }
    }
}
