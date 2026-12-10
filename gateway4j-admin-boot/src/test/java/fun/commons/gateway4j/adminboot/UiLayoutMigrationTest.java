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
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * V1.10.0__ui_layout.sql 迁移测试（S27-B1 UI 布局服务端存储，Testcontainers
 * postgres:17 临时库，手法照 {@link PluginPlacementMigrationTest}）。
 *
 * <p>覆盖语义（票面「表 gw_ui_layout」段）：
 * <ol>
 *   <li>空库跑全量迁移后表存在：layout_key VARCHAR(40) 主键、layout_json JSONB
 *       NOT NULL 默认 '{"v":1,"positions":{}}'、version BIGINT NOT NULL 默认 1、
 *       updated_by VARCHAR(64) 可空、updated_at TIMESTAMPTZ NOT NULL 默认 now()；</li>
 *   <li>列注释 / 表注释在位，且写明「不参与配置同步」；</li>
 *   <li>只带 layout_key 的 INSERT 走默认值（layout_json / version / updated_at）；</li>
 *   <li>同主键第二条 INSERT 撞唯一约束；</li>
 *   <li>updated_at 触发器（set_updated_at）在位，UPDATE 自动刷新；</li>
 *   <li>从 V1.9.0 的库状态升级后同样成立（先迁 1.9.0 → 表不存在 → 迁最新 → 成立）；</li>
 *   <li>布局合并 upsert 的 SQL 语义（Service 层 {@code mergePatch} 同款语句在真库上
 *       的行为钉，S27-B1「多用户并发各改不同节点互不覆盖」的 DB 侧证据）：
 *       首写建行 version=1；第二次补不同节点双保留 version=2；带删除键的第三次
 *       只删指定节点 version=3；null 值节点不进 positions（键删除而非 JSON null）；</li>
 *   <li>可重入：迁移后的库直接重放整份 SQL 正文不报错且零变更。</li>
 * </ol>
 *
 * <p>Testcontainers 需要本机 Docker，暂不挂入 CI backend job，单独运行：
 * <pre>mvn -pl gateway4j-admin-boot -am test -Dtest=UiLayoutMigrationTest -Dsurefire.failIfNoSpecifiedTests=false</pre>
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class UiLayoutMigrationTest {

    /** 主库：空库 → 全量迁移到最新（路径一）。 */
    private Connection connection;

    /** 对照库 JDBC URL：先迁 1.9.0（表应不存在）→ 再迁最新（路径二）。 */
    private String upgradeUrl;

    /** 对照库连接（同上路径二）。 */
    private Connection upgradedConnection;

    @BeforeAll
    void migrateAndConnect() throws SQLException {
        // ---- 路径一：空库一路迁到最新 ----
        String url = SharedContainers.freshDatabaseUrl(UiLayoutMigrationTest.class);
        Flyway.configure()
                .dataSource(url, SharedContainers.postgresUsername(), SharedContainers.postgresPassword())
                .locations("classpath:db/migration")
                .load()
                .migrate();
        connection = DriverManager.getConnection(
                url, SharedContainers.postgresUsername(), SharedContainers.postgresPassword());

        // ---- 路径二：停在 1.9.0 → 断言表尚不存在 → 迁到最新 ----
        // freshDatabaseUrl 只取类简名建库，用占位类型拿第二个独立库名（不与主库同库）
        upgradeUrl = SharedContainers.freshDatabaseUrl(UpgradePathDb.class);
        Flyway.configure()
                .dataSource(upgradeUrl, SharedContainers.postgresUsername(), SharedContainers.postgresPassword())
                .locations("classpath:db/migration")
                .target("1.9.0")
                .load()
                .migrate();
        upgradedConnection = DriverManager.getConnection(
                upgradeUrl, SharedContainers.postgresUsername(), SharedContainers.postgresPassword());
    }

    private int count(Connection conn, String sql) throws SQLException {
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            rs.next();
            return rs.getInt(1);
        }
    }

    private String string(Connection conn, String sql) throws SQLException {
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            rs.next();
            return rs.getString(1);
        }
    }

    private static void exec(Connection conn, String sql) throws SQLException {
        try (Statement st = conn.createStatement()) {
            st.execute(sql);
        }
    }

    // ==================== ① 表 / 列 / 默认值形态 ====================

    @Test
    void tableAndColumnsExistWithTicketShape() throws SQLException {
        assertThat(count(connection, "SELECT count(*) FROM information_schema.tables"
                + " WHERE table_name = 'gw_ui_layout'"))
                .as("gw_ui_layout 表存在").isEqualTo(1);
        assertThat(string(connection, "SELECT column_name || ':' || data_type"
                + " FROM information_schema.columns WHERE table_name = 'gw_ui_layout'"
                + " AND column_name = 'layout_key'"))
                .as("layout_key = VARCHAR(40)（character varying）").isEqualTo("layout_key:character varying");
        assertThat(string(connection, "SELECT character_maximum_length FROM information_schema.columns"
                + " WHERE table_name = 'gw_ui_layout' AND column_name = 'layout_key'"))
                .as("layout_key 长度 40").isEqualTo("40");
        assertThat(string(connection, "SELECT data_type FROM information_schema.columns"
                + " WHERE table_name = 'gw_ui_layout' AND column_name IN ('layout_json')"))
                .as("layout_json = JSONB").isEqualTo("jsonb");
        assertThat(string(connection, "SELECT data_type FROM information_schema.columns"
                + " WHERE table_name = 'gw_ui_layout' AND column_name = 'version'"))
                .as("version = BIGINT").isEqualTo("bigint");
        assertThat(string(connection, "SELECT data_type FROM information_schema.columns"
                + " WHERE table_name = 'gw_ui_layout' AND column_name = 'updated_at'"))
                .as("updated_at = TIMESTAMPTZ").isEqualTo("timestamp with time zone");
        assertThat(string(connection, "SELECT character_maximum_length FROM information_schema.columns"
                + " WHERE table_name = 'gw_ui_layout' AND column_name = 'updated_by'"))
                .as("updated_by = VARCHAR(64)").isEqualTo("64");
    }

    @Test
    void primaryKeyAndNullabilityAndDefaultsAsTicketed() throws SQLException {
        // 主键 = layout_key（单列主键，非自增 BIGSERIAL）
        assertThat(string(connection, "SELECT pg_get_constraintdef(oid) FROM pg_constraint"
                + " WHERE conrelid = 'gw_ui_layout'::regclass AND contype = 'p'"))
                .as("主键 = layout_key 单列").contains("layout_key");
        // 默认值
        assertThat(string(connection, "SELECT column_default FROM information_schema.columns"
                + " WHERE table_name = 'gw_ui_layout' AND column_name = 'layout_json'"))
                .as("layout_json 默认 '{\"v\":1,\"positions\":{}}'").contains("v")
                .contains("positions");
        assertThat(string(connection, "SELECT column_default FROM information_schema.columns"
                + " WHERE table_name = 'gw_ui_layout' AND column_name = 'version'"))
                .as("version 默认 1").contains("1");
        // NOT NULL 口径：layout_json / version / updated_at 必填，updated_by 可空
        assertThat(count(connection, "SELECT count(*) FROM information_schema.columns"
                + " WHERE table_name = 'gw_ui_layout' AND column_name IN"
                + " ('layout_json', 'version', 'updated_at') AND is_nullable = 'NO'"))
                .as("layout_json / version / updated_at 三列 NOT NULL").isEqualTo(3);
        assertThat(string(connection, "SELECT is_nullable FROM information_schema.columns"
                + " WHERE table_name = 'gw_ui_layout' AND column_name = 'updated_by'"))
                .as("updated_by 可空（缺操作人归 anonymous 前的历史空态）").isEqualTo("YES");
    }

    @Test
    void insertWithKeyOnlyUsesDefaults() throws SQLException {
        exec(connection, "INSERT INTO gw_ui_layout (layout_key) VALUES ('defaults-probe')");
        try (Statement st = connection.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT layout_json::text, version, updated_by, updated_at IS NOT NULL"
                             + " FROM gw_ui_layout WHERE layout_key = 'defaults-probe'")) {
            assertThat(rs.next()).isTrue();
            assertThat(rs.getString(1))
                    .as("layout_json 走默认 {\"v\":1,\"positions\":{}}")
                    .isEqualTo("{\"v\": 1, \"positions\": {}}");
            assertThat(rs.getLong(2)).as("version 走默认 1").isEqualTo(1L);
            assertThat(rs.getString(3)).as("updated_by 无默认（NULL）").isNull();
            assertThat(rs.getBoolean(4)).as("updated_at 走默认 now()（非空）").isTrue();
        }
        exec(connection, "DELETE FROM gw_ui_layout WHERE layout_key = 'defaults-probe'");
    }

    @Test
    void duplicateLayoutKeyViolatesPrimaryKey() throws SQLException {
        exec(connection, "INSERT INTO gw_ui_layout (layout_key) VALUES ('dup-probe')");
        assertThatThrownBy(() -> exec(connection,
                "INSERT INTO gw_ui_layout (layout_key) VALUES ('dup-probe')"))
                .as("同 layout_key 第二条 INSERT → 主键唯一冲突")
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("gw_ui_layout_pkey");
        exec(connection, "DELETE FROM gw_ui_layout WHERE layout_key = 'dup-probe'");
    }

    // ==================== ② 注释（含「不参与配置同步」声明） ====================

    @Test
    void commentsExistAndDeclareNotPartOfConfigSync() throws SQLException {
        String tableComment = string(connection, "SELECT obj_description('gw_ui_layout'::regclass)");
        assertThat(tableComment).as("表注释在位且声明视图状态属性").isNotBlank();

        int commentedColumns = 0;
        for (String column : List.of("layout_key", "layout_json", "version", "updated_by", "updated_at")) {
            String comment = string(connection, "SELECT col_description('gw_ui_layout'::regclass,"
                    + " (SELECT attnum FROM pg_attribute WHERE attrelid = 'gw_ui_layout'::regclass"
                    + "   AND attname = '" + column + "'))");
            if (comment != null && !comment.isBlank()) {
                commentedColumns++;
            }
        }
        assertThat(commentedColumns)
                .as("五列注释全部在位（票面：列注释写清用途与「不参与配置同步」）")
                .isEqualTo(5);
        String layoutJsonComment = string(connection, "SELECT col_description('gw_ui_layout'::regclass,"
                + " (SELECT attnum FROM pg_attribute WHERE attrelid = 'gw_ui_layout'::regclass"
                + "   AND attname = 'layout_json'))");
        assertThat(layoutJsonComment)
                .as("layout_json 注释声明「不参与配置同步」")
                .contains("不参与配置同步");
    }

    // ==================== ③ updated_at 触发器 ====================

    @Test
    void updatedAtTriggerRefreshesOnUpdate() throws SQLException {
        assertThat(count(connection, "SELECT count(*) FROM pg_trigger"
                + " WHERE tgrelid = 'gw_ui_layout'::regclass AND NOT tgisinternal"
                + " AND tgname = 'trg_gw_ui_layout_updated_at'"))
                .as("set_updated_at 触发器在位（V1.7.0 同款组织方式）").isEqualTo(1);
        exec(connection, "INSERT INTO gw_ui_layout (layout_key, updated_at)"
                + " VALUES ('trigger-probe', '2020-01-01T00:00:00+00:00'::timestamptz)");
        exec(connection, "UPDATE gw_ui_layout SET version = 9 WHERE layout_key = 'trigger-probe'");
        try (Statement st = connection.createStatement();
             ResultSet rs = st.executeQuery("SELECT updated_at FROM gw_ui_layout"
                     + " WHERE layout_key = 'trigger-probe'")) {
            assertThat(rs.next()).isTrue();
            assertThat(rs.getTimestamp(1).toInstant().isAfter(java.time.Instant.parse("2020-01-01T00:00:00Z")))
                    .as("UPDATE 后 updated_at 被触发器刷新（不再停留 2020）").isTrue();
        }
        exec(connection, "DELETE FROM gw_ui_layout WHERE layout_key = 'trigger-probe'");
    }

    // ==================== ④ 从 V1.9.0 升级路径 ====================

    @Test
    void upgradeFromV190LandsSameShape() throws SQLException {
        assertThat(count(upgradedConnection, "SELECT count(*) FROM information_schema.tables"
                + " WHERE table_name = 'gw_ui_layout'"))
                .as("停在 1.9.0 时表尚不存在").isZero();
        Flyway.configure()
                .dataSource(upgradeUrl, SharedContainers.postgresUsername(), SharedContainers.postgresPassword())
                .locations("classpath:db/migration")
                .load()
                .migrate();
        assertThat(count(upgradedConnection, "SELECT count(*) FROM information_schema.tables"
                + " WHERE table_name = 'gw_ui_layout'"))
                .as("从 1.9.0 迁到最新后表落地").isEqualTo(1);
        assertThat(string(upgradedConnection, "SELECT data_type FROM information_schema.columns"
                + " WHERE table_name = 'gw_ui_layout' AND column_name = 'layout_json'"))
                .as("升级路径下 layout_json 同为 JSONB").isEqualTo("jsonb");
    }

    /** 占位类型：只为 SharedContainers 派生第二个独立测试库名（不参与任何断言）。 */
    static class UpgradePathDb {
    }

    // ==================== ⑤ 合并 upsert 的 SQL 语义（Service 同款语句） ====================

    /** gw_ui_layout.mergePatch（UiLayoutMapper 同款语句）：首写建行 / 冲突分支段内合并。 */
    private static final String MERGE_PATCH_SQL = ""
            + "INSERT INTO gw_ui_layout (layout_key, layout_json, version, updated_by)"
            + " VALUES (?, jsonb_build_object('v', 1, 'positions', CAST(? AS jsonb)), 1, ?)"
            + " ON CONFLICT (layout_key) DO UPDATE SET"
            + " layout_json = jsonb_set(gw_ui_layout.layout_json, '{positions}',"
            + "   COALESCE(gw_ui_layout.layout_json->'positions', '{}'::jsonb)"
            + "   - CAST(? AS text[]) || CAST(? AS jsonb)),"
            + " version = gw_ui_layout.version + 1,"
            + " updated_by = EXCLUDED.updated_by";

    private void mergePatch(Connection conn, String key, String positionsPatch,
                            String deletedKeys, String updatedBy) throws SQLException {
        try (var ps = conn.prepareStatement(MERGE_PATCH_SQL)) {
            ps.setString(1, key);
            ps.setString(2, positionsPatch);
            ps.setString(3, updatedBy);
            ps.setString(4, deletedKeys);
            ps.setString(5, positionsPatch);
            ps.executeUpdate();
        }
    }

    private String layoutJsonOf(Connection conn, String key) throws SQLException {
        return string(conn, "SELECT layout_json::text || '/' || version || '/'"
                + " || COALESCE(updated_by, 'null') FROM gw_ui_layout WHERE layout_key = '" + key + "'");
    }

    @Test
    void mergePatchUpsertFirstWriteCreatesRowAtVersionOne() throws SQLException {
        mergePatch(connection, "mp-first", "{\"route:1\":{\"x\":10,\"y\":20}}", "{}", "alice");
        assertThat(layoutJsonOf(connection, "mp-first"))
                .as("首写建行：positions 只含补丁节点、version=1、updated_by 归因")
                .isEqualTo("{\"v\": 1, \"positions\": {\"route:1\": {\"x\": 10, \"y\": 20}}}/1/alice");
        exec(connection, "DELETE FROM gw_ui_layout WHERE layout_key = 'mp-first'");
    }

    @Test
    void mergePatchSecondWriterWithDifferentNodeKeepsBoth() throws SQLException {
        // 票面「多用户并发各改不同节点互不覆盖」的 DB 侧证据：两个会话各补不同节点，
        // 冲突分支在已存值上做段内合并——后写不整行覆盖前写
        mergePatch(connection, "mp-both", "{\"route:1\":{\"x\":1,\"y\":1}}", "{}", "alice");
        mergePatch(connection, "mp-both", "{\"route:2\":{\"x\":2,\"y\":2}}", "{}", "bob");
        String stored = layoutJsonOf(connection, "mp-both");
        assertThat(stored).as("两个节点都保留（先写的 route:1 未被后写覆盖）")
                .contains("\"route:1\"").contains("\"route:2\"");
        assertThat(stored).as("第二次写 version=2").endsWith("/2/bob");
        assertThat(stored).as("updated_by 取最近一次操作人").contains("bob");
        exec(connection, "DELETE FROM gw_ui_layout WHERE layout_key = 'mp-both'");
    }

    @Test
    void mergePatchSameNodeSecondWriterOverridesCoordinate() throws SQLException {
        mergePatch(connection, "mp-over", "{\"route:1\":{\"x\":1,\"y\":1}}", "{}", "alice");
        mergePatch(connection, "mp-over", "{\"route:1\":{\"x\":9,\"y\":9}}", "{}", "bob");
        String stored = layoutJsonOf(connection, "mp-over");
        assertThat(stored).as("同键补丁覆盖旧坐标（合并语义：给出的节点位置覆盖同键旧值）")
                .contains("\"x\": 9").doesNotContain("\"x\": 1");
        exec(connection, "DELETE FROM gw_ui_layout WHERE layout_key = 'mp-over'");
    }

    @Test
    void mergePatchDeletedKeyRemovesNodeInsteadOfJsonNull() throws SQLException {
        // 第一次写：两个节点（version 1）
        mergePatch(connection, "mp-del", "{\"route:1\":{\"x\":1,\"y\":1},\"route:2\":{\"x\":2,\"y\":2}}",
                "{}", "alice");
        // 第二次写（带删除键）：删 route:1（PG text[] 字面量带引号），保留 route:2 → version 2
        mergePatch(connection, "mp-del", "{}", "{\"route:1\"}", "bob");
        String stored = layoutJsonOf(connection, "mp-del");
        assertThat(stored).as("被删节点从 positions 消失").doesNotContain("\"route:1\"");
        assertThat(stored).as("未删节点保留").contains("\"route:2\"");
        assertThat(stored).as("JSON null 语义不出现（键删除而非置 null）").doesNotContain("null,");
        assertThat(stored).as("第二次写 version=2").endsWith("/2/bob");
        exec(connection, "DELETE FROM gw_ui_layout WHERE layout_key = 'mp-del'");
    }

    @Test
    void mergePatchEmptyDeletedArrayIsNoOpOnDeletion() throws SQLException {
        mergePatch(connection, "mp-noop", "{\"route:1\":{\"x\":1,\"y\":1}}", "{}", "alice");
        // 空 text[] 的 - 运算不删任何键；补丁 {} 也不改坐标——只 version+1 / 归因刷新
        mergePatch(connection, "mp-noop", "{}", "{}", "bob");
        String stored = layoutJsonOf(connection, "mp-noop");
        assertThat(stored).as("空补丁仍保留原节点").contains("\"route:1\"");
        assertThat(stored).as("version +1（空 positions 补丁在 Service 层短路，真到 SQL 必 +1）")
                .endsWith("/2/bob");
        exec(connection, "DELETE FROM gw_ui_layout WHERE layout_key = 'mp-noop'");
    }

    // ==================== ⑥ 可重入：迁移后重放 SQL 正文零报错零变更 ====================

    private String migrationSql() throws IOException {
        try (InputStream in = UiLayoutMigrationTest.class
                .getResourceAsStream("/db/migration/V1.10.0__ui_layout.sql")) {
            assert in != null : "迁移 SQL 应在 classpath（target/classes）";
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /** 迁移后的库态快照（行数 + 触发器在位 + 列数），供重放前后比对。 */
    private String snapshotForIdempotency() throws SQLException {
        return string(connection, "SELECT (SELECT count(*) FROM gw_ui_layout)"
                + " || '/' || (SELECT count(*) FROM pg_trigger"
                + "   WHERE tgrelid = 'gw_ui_layout'::regclass AND NOT tgisinternal)"
                + " || '/' || (SELECT count(*) FROM information_schema.columns"
                + "   WHERE table_name = 'gw_ui_layout')");
    }

    @Test
    void migrationSqlRerunOnMigratedDbIsZeroChange() throws SQLException, IOException {
        String file = migrationSql();
        List<String> statements = splitStatements(file);
        assertThat(statements.size())
                .as("文件语句数（CREATE TABLE + 触发器 DO 块 + COMMENT 若干）")
                .isGreaterThanOrEqualTo(6);
        String before = snapshotForIdempotency();
        for (String statement : statements) {
            try (Statement st = connection.createStatement()) {
                st.execute(statement);
            }
        }
        assertThat(snapshotForIdempotency())
                .as("迁移后的库上重放整份 SQL：行数 / 触发器 / 列形态零变更")
                .isEqualTo(before);
    }

    /**
     * 语句切分（触发器守卫是 {@code DO $$…$$} 块，块内含分号，不能裸 split(";")）：
     * 扫描字符流，进入 / 离开 {@code $$} 美元引号区时不再切分。
     */
    private List<String> splitStatements(String file) {
        List<String> statements = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inDollar = false;
        for (int i = 0; i < file.length(); i++) {
            if (!inDollar && i < file.length() - 1 && file.charAt(i) == '$' && file.charAt(i + 1) == '$') {
                inDollar = true;
                current.append("$$");
                i++;
                continue;
            }
            if (inDollar && file.charAt(i) == '$' && i < file.length() - 1
                    && file.charAt(i + 1) == '$') {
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
}
