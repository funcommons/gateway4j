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

import static org.assertj.core.api.Assertions.assertThat;

/**
 * V1.9.0__plugin_placement.sql 迁移测试（S24-B2a 位置模型，Testcontainers
 * postgres:17 临时库，手法照 {@link PluginSingleChainMigrationTest}）。
 *
 * <p>覆盖语义（契约 §16.7「迁移 V1.9.0」段）：
 * <ol>
 *   <li>绑定表 id 序列先校准到 max(id)：种子小 id 与应用写的雪花大 id 并存时，
 *       默认值（nextval）不再撞 id；</li>
 *   <li>每个 GLOBAL 活行 → 一条共享段位置（route_id NULL、sort_order 承接行值、
 *       binding_config '{}'；NOT EXISTS 防重）；</li>
 *   <li>历史上绑到 GLOBAL 行的绑定：binding_config 为空对象 → 物理删除；非空 →
 *       保留为路由段覆盖位置（升级后即生效）；</li>
 *   <li>gw_plugin 的 scope / sort_order 列与 idx_plugin_scope_sort 删除；
 *       route_id 放开 NOT NULL；uk_binding_route_plugin 拆成两条部分唯一索引
 *       （route_id IS NULL 按 plugin_id、IS NOT NULL 按 (route_id, plugin_id)）；</li>
 *   <li>种子行未被破坏（种子 GLOBAL 行同样获得共享段位置）；</li>
 *   <li>可重入：迁移后的库直接重放整份 SQL 正文不报错且零变更。</li>
 * </ol>
 *
 * <p>Testcontainers 需要本机 Docker，暂不挂入 CI backend job，单独运行：
 * <pre>mvn -pl gateway4j-admin-boot -am test -Dtest=PluginPlacementMigrationTest -Dsurefire.failIfNoSpecifiedTests=false</pre>
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PluginPlacementMigrationTest {

    /** 雪花量级大 id（比种子/夹具小 id 高若干数量级，校准序列的探针）。 */
    private static final long BIG_ID = 1_940_000_000_000_000_001L;

    private Connection connection;

    @BeforeAll
    void migrateAndConnect() throws SQLException {
        // ---- 主库：1.8.0 形态（scope / sort_order / route_id NOT NULL 仍在）→ 插旧形状 → 迁最新 ----
        String url = SharedContainers.freshDatabaseUrl(PluginPlacementMigrationTest.class);
        Flyway.configure()
                .dataSource(url, SharedContainers.postgresUsername(), SharedContainers.postgresPassword())
                .locations("classpath:db/migration")
                .target("1.8.0")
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
    }

    // ------------------------------------------------------------------
    // 存量（1.8.0）形状：两个 GLOBAL 行不同 sort_order、一个 ROUTE 行、
    // GLOBAL 行的三种绑定形态、小 id 与雪花大 id 并存
    // ------------------------------------------------------------------

    private void seedLegacyShape(Connection conn) throws SQLException {
        exec(conn, "INSERT INTO gw_route (id, route_name, route_type, path, upstream_url, status)"
                + " VALUES (930101, 'r_b2a_first', 'BACKEND', '/b2a/first/**', 'http://first:1', 'PUBLISHED')");
        exec(conn, "INSERT INTO gw_route (id, route_name, route_type, path, upstream_url, status)"
                + " VALUES (930102, 'r_b2a_second', 'BACKEND', '/b2a/second/**', 'http://second:1', 'PUBLISHED')");

        // 1.8.0 形态：plugin_phase 已随 S23-B4a 删除，行还有 scope / sort_order
        exec(conn, "INSERT INTO gw_plugin (id, plugin_id, plugin_name, plugin_type,"
                + " scope, status, sort_order, config)"
                + " VALUES (911001, 'place-global-a', '全局甲', 'BUILTIN',"
                + " 'GLOBAL', 'ENABLED', 5, '{}'::jsonb)");
        exec(conn, "INSERT INTO gw_plugin (id, plugin_id, plugin_name, plugin_type,"
                + " scope, status, sort_order, config)"
                + " VALUES (911002, 'place-global-b', '全局乙', 'BUILTIN',"
                + " 'GLOBAL', 'ENABLED', 2, '{}'::jsonb)");
        exec(conn, "INSERT INTO gw_plugin (id, plugin_id, plugin_name, plugin_type,"
                + " scope, status, sort_order, config)"
                + " VALUES (911003, 'place-route-c', '路由丙', 'BUILTIN',"
                + " 'ROUTE', 'ENABLED', 7, '{}'::jsonb)");

        // GLOBAL 行的空配置绑定（小 id=5，兼作 setval 探针的低端侧）→ 迁移后物理删除
        exec(conn, "INSERT INTO gw_route_plugin_binding (id, route_id, plugin_id, sort_order, binding_config)"
                + " VALUES (5, 930101, 911001, 3, '{}'::jsonb)");
        // GLOBAL 行的非空配置绑定 → 保留为路由段覆盖位置
        exec(conn, "INSERT INTO gw_route_plugin_binding (id, route_id, plugin_id, sort_order, binding_config)"
                + " VALUES (921102, 930102, 911001, 4, '{\"keepMe\": true}'::jsonb)");
        // ROUTE 行的普通绑定 → 不动
        exec(conn, "INSERT INTO gw_route_plugin_binding (id, route_id, plugin_id, sort_order, binding_config)"
                + " VALUES (921103, 930101, 911003, 1, '{}'::jsonb)");
        // 雪花大 id 绑定（ROUTE 行）→ 不动，序列校准以它为 max
        exec(conn, "INSERT INTO gw_route_plugin_binding (id, route_id, plugin_id, sort_order, binding_config)"
                + " VALUES (" + BIG_ID + ", 930102, 911003, 9, '{}'::jsonb)");
        // 软删 GLOBAL 行（is_deleted=1）→ 迁移①（p.is_deleted=0 过滤）不得给它生成共享段位置
        exec(conn, "INSERT INTO gw_plugin (id, plugin_id, plugin_name, plugin_type,"
                + " scope, status, sort_order, config, is_deleted)"
                + " VALUES (911004, 'place-global-dead', '全局丁（软删）', 'BUILTIN',"
                + " 'GLOBAL', 'DISABLED', 9, '{}'::jsonb, 1)");
        // 软删的历史 GLOBAL 空配置绑定（is_deleted=1）→ 迁移②（b.is_deleted=0 过滤）
        // 不做物理删除：软删数据不复活、不清理（两侧都不可见，留待数据治理）
        exec(conn, "INSERT INTO gw_route_plugin_binding (id, route_id, plugin_id, sort_order,"
                + " binding_config, is_deleted)"
                + " VALUES (7, 930101, 911001, 6, '{}'::jsonb, 1)");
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

    private String string(String sql) throws SQLException {
        try (Statement st = connection.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            rs.next();
            return rs.getString(1);
        }
    }

    // ==================== ② GLOBAL 行 → 共享段位置 ====================

    @Test
    void globalRowsGetSharedPositionsCarryingRowSortOrderAndEmptyConfig() throws SQLException {
        try (Statement st = connection.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT sort_order, binding_config::text FROM gw_route_plugin_binding"
                             + " WHERE route_id IS NULL AND plugin_id = 911001 AND is_deleted = 0")) {
            assertThat(rs.next()).as("全局甲（911001）有一条共享段位置").isTrue();
            assertThat(rs.getInt(1)).as("共享段位置 sort_order 承接行 sort_order（5）").isEqualTo(5);
            assertThat(rs.getString(2)).as("共享段位置 binding_config = '{}'").isEqualTo("{}");
            assertThat(rs.next()).as("共享段位置每个定义至多一条（NOT EXISTS 防重）").isFalse();
        }
        try (Statement st = connection.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT sort_order FROM gw_route_plugin_binding"
                             + " WHERE route_id IS NULL AND plugin_id = 911002 AND is_deleted = 0")) {
            assertThat(rs.next()).as("全局乙（911002）有一条共享段位置").isTrue();
            assertThat(rs.getInt(1)).as("不同 GLOBAL 行的 sort_order 各自承接（2）").isEqualTo(2);
        }
        assertThat(count("SELECT count(*) FROM gw_route_plugin_binding"
                + " WHERE route_id IS NULL AND plugin_id = 911003 AND is_deleted = 0"))
                .as("ROUTE 行（911003）不产生共享段位置").isZero();
    }

    // ==================== ③ 历史GLOBAL 绑定：空删 / 非空留 ====================

    @Test
    void emptyConfigGlobalRouteBindingDeletedNonEmptyKept() throws SQLException {
        assertThat(count("SELECT count(*) FROM gw_route_plugin_binding WHERE id = 5"))
                .as("绑到 GLOBAL 行且 binding_config='{}' 的绑定被物理删除（无配置意图）").isZero();
        try (Statement st = connection.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT route_id, plugin_id, sort_order, binding_config::text"
                             + " FROM gw_route_plugin_binding WHERE id = 921102")) {
            assertThat(rs.next()).as("非空配置的 GLOBAL 绑定保留（升级后即路由段覆盖位置）").isTrue();
            assertThat(rs.getLong(1)).as("保留行的 route_id 原样").isEqualTo(930102L);
            assertThat(rs.getLong(2)).as("保留行的 plugin_id 原样").isEqualTo(911001L);
            assertThat(rs.getInt(3)).as("保留行的 sort_order 原样").isEqualTo(4);
            assertThat(rs.getString(4)).as("保留行的 binding_config 原样").contains("keepMe");
        }
        assertThat(count("SELECT count(*) FROM gw_route_plugin_binding WHERE id = 921103"))
                .as("ROUTE 行的普通绑定不动").isEqualTo(1);
        assertThat(count("SELECT count(*) FROM gw_route_plugin_binding WHERE id = " + BIG_ID))
                .as("雪花大 id 的普通绑定不动").isEqualTo(1);
    }

    // ==================== ④ 列 / 索引形态 ====================

    @Test
    void pluginScopeAndSortOrderColumnsDropped() throws SQLException {
        assertThat(count("SELECT count(*) FROM information_schema.columns"
                + " WHERE table_name = 'gw_plugin' AND column_name IN ('scope', 'sort_order')"))
                .as("gw_plugin.scope / sort_order 列已删除").isZero();
        assertThat(count("SELECT count(*) FROM pg_indexes"
                + " WHERE tablename = 'gw_plugin' AND indexname = 'idx_plugin_scope_sort'"))
                .as("idx_plugin_scope_sort 已删除").isZero();
    }

    @Test
    void routeIdColumnIsNullable() throws SQLException {
        assertThat(string("SELECT is_nullable FROM information_schema.columns"
                + " WHERE table_name = 'gw_route_plugin_binding' AND column_name = 'route_id'"))
                .as("gw_route_plugin_binding.route_id 放开 NOT NULL").isEqualTo("YES");
        // 行为验证：给没有共享段位置的定义（911003，ROUTE 行）插 NULL 路由位置能落库（随后清理）
        try (Statement st = connection.createStatement()) {
            st.execute("INSERT INTO gw_route_plugin_binding (id, route_id, plugin_id, sort_order,"
                    + " binding_config) VALUES (921301, NULL, 911003, 0, '{}'::jsonb)");
        }
        assertThat(count("SELECT count(*) FROM gw_route_plugin_binding WHERE id = 921301"
                + " AND route_id IS NULL")).as("route_id NULL 行可正常落库").isEqualTo(1);
        exec(connection, "DELETE FROM gw_route_plugin_binding WHERE id = 921301");
    }

    @Test
    void partialUniqueIndexesExistWithPlacementSemantics() throws SQLException {
        String sharedDef = string("SELECT indexdef FROM pg_indexes"
                + " WHERE tablename = 'gw_route_plugin_binding' AND indexname = 'uk_binding_shared_plugin'");
        assertThat(sharedDef).as("共享段部分唯一索引在位").isNotNull();
        assertThat(sharedDef).as("共享段索引条件 = route_id IS NULL ∧ is_deleted = 0")
                .contains("route_id IS NULL").contains("is_deleted = 0");
        assertThat(sharedDef).as("共享段索引键 = plugin_id").contains("(plugin_id)");

        String routeDef = string("SELECT indexdef FROM pg_indexes"
                + " WHERE tablename = 'gw_route_plugin_binding' AND indexname = 'uk_binding_route_plugin'");
        assertThat(routeDef).as("路由段部分唯一索引在位（同名重建为部分索引）").isNotNull();
        assertThat(routeDef).as("路由段索引条件 = route_id IS NOT NULL ∧ is_deleted = 0")
                .contains("route_id IS NOT NULL").contains("is_deleted = 0");
    }

    @Test
    void duplicateSharedPositionViolatesUniqueIndex() throws SQLException {
        // 911001 已有共享段位置（迁移生成）→ 再插一条 NULL 路由位置必须撞唯一索引
        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                        exec(connection, "INSERT INTO gw_route_plugin_binding (id, route_id, plugin_id,"
                                + " sort_order, binding_config) VALUES (921302, NULL, 911001, 9, '{}'::jsonb)"))
                .as("同定义第二条共享段位置 → uk_binding_shared_plugin 唯一冲突")
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("uk_binding_shared_plugin");
    }

    @Test
    void routeSegmentUniqueSemanticsIgnoreNullRouteRows() throws SQLException {
        connection.setAutoCommit(false);
        try {
            // 语义一：同 (route_id, plugin_id) 活行重复 → 唯一冲突（911002 只有共享段位置，
            // (930101, 911002) 首插不冲突、再插必撞）
            exec(connection, "INSERT INTO gw_route_plugin_binding (id, route_id, plugin_id,"
                    + " sort_order, binding_config) VALUES (921303, 930101, 911002, 2, '{}'::jsonb)");
            org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                            exec(connection, "INSERT INTO gw_route_plugin_binding (id, route_id, plugin_id,"
                                    + " sort_order, binding_config) VALUES (921304, 930101, 911002, 3, '{}'::jsonb)"))
                    .as("同路由同定义第二条活位置 → uk_binding_route_plugin 唯一冲突")
                    .isInstanceOf(SQLException.class)
                    .hasMessageContaining("uk_binding_route_plugin");
            connection.rollback();

            // 语义二：软删行不占索引（is_deleted=0 部分索引）→ 同键活行可再插
            exec(connection, "INSERT INTO gw_route_plugin_binding (id, route_id, plugin_id,"
                    + " sort_order, binding_config, is_deleted) VALUES (921305, 930101, 911002, 2, '{}'::jsonb, 1)");
            exec(connection, "INSERT INTO gw_route_plugin_binding (id, route_id, plugin_id,"
                    + " sort_order, binding_config) VALUES (921306, 930101, 911002, 2, '{}'::jsonb)");
            connection.rollback();
        } finally {
            connection.setAutoCommit(true);
        }
        assertThat(count("SELECT count(*) FROM gw_route_plugin_binding"
                + " WHERE id IN (921303, 921304, 921305, 921306)"))
                .as("事务回滚后探针行不残留").isZero();
    }

    // ==================== ①② 软删口径：软删行不迁、软删绑定不清 ====================

    /** F 步补钉：软删 GLOBAL 行不得生成共享段位置；软删历史绑定不被物理删除。 */
    @Test
    void softDeletedRowsExcludedFromBothRules() throws SQLException {
        assertThat(count("SELECT count(*) FROM gw_route_plugin_binding"
                + " WHERE route_id IS NULL AND plugin_id = 911004 AND is_deleted = 0"))
                .as("软删 GLOBAL 行（911004）不得生成共享段位置（规则① p.is_deleted=0）").isZero();
        assertThat(count("SELECT count(*) FROM gw_route_plugin_binding WHERE id = 7"))
                .as("软删历史绑定（id=7，空配置）不被物理删除（规则②只清活行）").isEqualTo(1);
        assertThat(count("SELECT count(*) FROM gw_route_plugin_binding WHERE id = 7 AND is_deleted = 1"))
                .as("软删历史绑定保持软删态（不复活）").isEqualTo(1);
        // 软删绑定也不占唯一索引（is_deleted=0 部分索引）：它绑的是 (930101, 911001)
        // 路由段——软删后同键活行可再插（此处只验证迁移未把它变活，语义钉在
        // routeSegmentUniqueSemanticsIgnoreNullRouteRows 语义二）
    }

    // ==================== ⓪ setval：默认值不再撞雪花大 id ====================

    @Test
    void sequenceCalibratedFromMaxIdSoDefaultsDoNotCollide() throws SQLException {
        try (Statement st = connection.createStatement();
             ResultSet rs = st.executeQuery(
                     "INSERT INTO gw_route_plugin_binding (route_id, plugin_id, sort_order, binding_config)"
                             + " VALUES (930101, 911002, 8, '{}'::jsonb) RETURNING id")) {
            assertThat(rs.next()).isTrue();
            long allocated = rs.getLong(1);
            assertThat(allocated)
                    .as("默认值分配的 id 必须大于既有雪花大 id（setval 已校准到 max(id)）")
                    .isGreaterThan(BIG_ID);
            exec(connection, "DELETE FROM gw_route_plugin_binding WHERE id = " + allocated);
        }
    }

    // ==================== 种子行不被破坏 ====================

    @Test
    void seedRowsUntouchedAndSeededGlobalRowsGotSharedPositions() throws SQLException {
        assertThat(count("SELECT count(*) FROM gw_plugin WHERE plugin_id = 'metrics' AND is_deleted = 0"))
                .as("种子行 metrics 未被迁移破坏").isEqualTo(1);
        assertThat(count("SELECT count(*) FROM gw_route_plugin_binding b"
                + " JOIN gw_plugin p ON p.id = b.plugin_id"
                + " WHERE b.route_id IS NULL AND b.is_deleted = 0 AND p.plugin_id = 'metrics'"))
                .as("种子 GLOBAL 行 metrics 经迁移自带共享段位置").isEqualTo(1);
        assertThat(string("SELECT status FROM gw_plugin WHERE plugin_id = 'metrics' AND is_deleted = 0"))
                .as("种子行 status 不动").isEqualTo("ENABLED");
    }

    // ==================== 可重入：迁移后重放 SQL 正文零报错零变更 ====================

    /**
     * 语句切分（{@code DO $$…$$} 块内含分号，不能照 V1.8.0 测试裸 split(";")）：
     * 扫描字符流，进入 / 离开 {@code $$} 美元引号区时不再切分。
     */
    private java.util.List<String> splitStatements(String file) {
        java.util.List<String> statements = new java.util.ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inDollar = false;
        for (int i = 0; i < file.length(); i++) {
            if (!inDollar && i < file.length() - 1 && file.charAt(i) == '$' && file.charAt(i + 1) == '$') {
                inDollar = true;
                current.append("$$");
                i++;
                continue;
            }
            if (inDollar && file.charAt(i) == '$' && i < file.length() - 1 && file.charAt(i + 1) == '$') {
                inDollar = false;
                current.append("$$");
                i++;
                continue;
            }
            if (file.charAt(i) == ';' && !inDollar) {
                String statement = current.toString().strip();
                if (!statement.isEmpty()) {
                    statements.add(statement);
                }
                current.setLength(0);
                continue;
            }
            current.append(file.charAt(i));
        }
        String tail = current.toString().strip();
        if (!tail.isEmpty()) {
            statements.add(tail);
        }
        return statements;
    }

    private String migrationSql() throws IOException {
        try (InputStream in = PluginPlacementMigrationTest.class
                .getResourceAsStream("/db/migration/V1.9.0__plugin_placement.sql")) {
            assert in != null : "迁移 SQL 应在 classpath（target/classes）";
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /** 迁移后的库态快照（两表行数 + 关键行 + 共享段位置数 + 索引数），供重放前后比对。 */
    private String snapshotForIdempotency() throws SQLException {
        return string("SELECT (SELECT count(*) FROM gw_plugin)"
                + " || '/' || (SELECT count(*) FROM gw_route_plugin_binding)"
                + " || '/' || (SELECT count(*) FROM gw_route_plugin_binding WHERE route_id IS NULL)"
                + " || '/' || (SELECT binding_config::text FROM gw_route_plugin_binding WHERE id = 921102)"
                + " || '/' || (SELECT count(*) FROM pg_indexes"
                + "            WHERE tablename = 'gw_route_plugin_binding'"
                + "            AND indexname IN ('uk_binding_shared_plugin', 'uk_binding_route_plugin'))"
                + " || '/' || (SELECT count(*) FROM information_schema.columns"
                + "            WHERE table_name = 'gw_plugin'"
                + "            AND column_name IN ('scope', 'sort_order'))");
    }

    @Test
    void migrationSqlRerunOnMigratedDbIsZeroChange() throws SQLException, IOException {
        String file = migrationSql();
        java.util.List<String> statements = splitStatements(file);
        assertThat(statements.size())
                .as("文件语句数（setval + DO 块 + ALTER/DROP/CREATE/COMMENT）")
                .isGreaterThanOrEqualTo(8);
        String before = snapshotForIdempotency();
        for (String statement : statements) {
            try (Statement st = connection.createStatement()) {
                st.execute(statement);
            }
        }
        assertThat(snapshotForIdempotency())
                .as("迁移后的库上重放整份 SQL：行数 / 保留行 / 共享段数 / 索引形态 / 列形态零变更")
                .isEqualTo(before);
        // 重放后再插默认 id 仍不撞（setval 重放幂等）
        try (Statement st = connection.createStatement();
             ResultSet rs = st.executeQuery(
                     "INSERT INTO gw_route_plugin_binding (route_id, plugin_id, sort_order, binding_config)"
                             + " VALUES (930101, 911002, 8, '{}'::jsonb) RETURNING id")) {
            assertThat(rs.next()).isTrue();
            assertThat(rs.getLong(1)).as("重放后默认 id 仍大于雪花大 id").isGreaterThan(BIG_ID);
            exec(connection, "DELETE FROM gw_route_plugin_binding WHERE id = " + rs.getLong(1));
        }
    }
}
