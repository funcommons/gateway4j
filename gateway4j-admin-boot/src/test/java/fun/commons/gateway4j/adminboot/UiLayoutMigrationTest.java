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
 *       只删指定节点 version=3；null 值节点不进 positions（键删除而非 JSON null）；
 *       白名单全部特殊字符键（`. - _ :`）往返无损；<b>真并发</b>双连接双写不同节点
 *       双保留（S27-B1-F 评审钉）；</li>
 *   <li>S27-B1-F 评审钉：存量行 layout_json 顶层 / positions 段损坏（非对象）时
 *       PATCH 收敛回合法形状不抛 SQL 错；条目上限 1000 在 upsert 的 WHERE 内复核
 *       （合并后 1001 → 0 行零变更、恰好 1000 → 放行）；</li>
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

    /** 主库 JDBC URL（并发用例的第二个连接从这里再开一条）。 */
    private String mainUrl;

    /** 对照库 JDBC URL：先迁 1.9.0（表应不存在）→ 再迁最新（路径二）。 */
    private String upgradeUrl;

    /** 对照库连接（同上路径二）。 */
    private Connection upgradedConnection;

    @BeforeAll
    void migrateAndConnect() throws SQLException {
        // ---- 路径一：空库一路迁到最新 ----
        String url = SharedContainers.freshDatabaseUrl(UiLayoutMigrationTest.class);
        mainUrl = url;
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

    /**
     * S27-B1-F 评审钉：本类的 MERGE_PATCH_SQL 是 {@code UiLayoutMapper#mergePatch} 的
     * 手抄副本——两者一旦漂移，真库钉会对着一份生产不再使用的语句「绿」。这里直接从
     * mapper 的 {@code @Insert} 注解读出真身，占位符 {@code #{…}} 归一成 {@code ?}、
     * 去掉全部空白后逐字比对，杜绝手抄漂移。
     */
    @Test
    void mergePatchSqlReplicaMatchesMapperAnnotation() throws NoSuchMethodException {
        java.lang.reflect.Method mergePatch = fun.commons.gateway4j.common.mapper.UiLayoutMapper.class
                .getMethod("mergePatch", String.class, String.class, String.class, String.class, int.class);
        org.apache.ibatis.annotations.Insert insert =
                mergePatch.getAnnotation(org.apache.ibatis.annotations.Insert.class);
        assertThat(insert).as("UiLayoutMapper#mergePatch 应带 @Insert 注解").isNotNull();
        String mapperSql = String.join("", insert.value());
        assertThat(normalizeSql(mapperSql))
                .as("MERGE_PATCH_SQL 必须与 UiLayoutMapper#mergePatch 的 @Insert 语句逐字一致"
                        + "（#{…}→? 归一后）")
                .isEqualTo(normalizeSql(MERGE_PATCH_SQL));
    }

    /** SQL 归一：#{…} 占位符 → ?，去掉全部空白（手抄换行 / 缩进不参与比对）。 */
    private static String normalizeSql(String sql) {
        return sql.replaceAll("#\\{[^}]+\\}", "?").replaceAll("\\s+", "");
    }

    /**
     * gw_ui_layout.mergePatch（UiLayoutMapper 同款语句）：首写建行 / 冲突分支段内合并 /
     * 损坏形状收敛（jsonb_typeof 守卫）/ 条目上限 SQL 侧守卫（WHERE 复核合并后 ≤ 1000）。
     * 参数序：key, patch, updatedBy, deletedKeys, patch, patch, deletedKeys, patch, maxEntries。
     */
    private static final String MERGE_PATCH_SQL = ""
            + "INSERT INTO gw_ui_layout (layout_key, layout_json, version, updated_by)"
            + " VALUES (?, jsonb_build_object('v', 1, 'positions', CAST(? AS jsonb)), 1, ?)"
            + " ON CONFLICT (layout_key) DO UPDATE SET"
            + " layout_json = CASE"
            + "   WHEN jsonb_typeof(gw_ui_layout.layout_json) = 'object'"
            + "   THEN jsonb_set(gw_ui_layout.layout_json, '{positions}',"
            + "     COALESCE(CASE WHEN jsonb_typeof(gw_ui_layout.layout_json->'positions') = 'object'"
            + "                   THEN gw_ui_layout.layout_json->'positions' END, '{}'::jsonb)"
            + "     - CAST(? AS text[]) || CAST(? AS jsonb))"
            + "   ELSE jsonb_build_object('v', 1, 'positions', CAST(? AS jsonb))"
            + " END,"
            + " version = gw_ui_layout.version + 1,"
            + " updated_by = EXCLUDED.updated_by"
            + " WHERE (SELECT count(*) FROM jsonb_object_keys("
            + "   COALESCE(CASE WHEN jsonb_typeof(gw_ui_layout.layout_json->'positions') = 'object'"
            + "                 THEN gw_ui_layout.layout_json->'positions' END, '{}'::jsonb)"
            + "   - CAST(? AS text[]) || CAST(? AS jsonb))) <= ?";

    private void mergePatch(Connection conn, String key, String positionsPatch,
                            String deletedKeys, String updatedBy) throws SQLException {
        mergePatchCount(conn, key, positionsPatch, deletedKeys, updatedBy);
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

    /** S27-B1-F 评审钉：nodeKey 白名单放行的全部特殊字符（`. - _ :`）经 mergePatch 往返无损。 */
    @Test
    void mergePatchNodeKeysWithEveryWhitelistedSpecialCharSurvive() throws SQLException {
        // jsonb_set 的路径是固定字面量 '{positions}'，nodeKey 只活在「值」里——
        // 这里钉住：`. - _ :` 四类字符的键不破坏 JSON、可按原键回删
        mergePatch(connection, "mp-chars",
                "{\"a.b\":{\"x\":1,\"y\":1},\"c-d\":{\"x\":2,\"y\":2},\"e:f\":{\"x\":3,\"y\":3},\"g_h\":{\"x\":4,\"y\":4}}",
                "{}", "alice");
        assertThat(layoutJsonOf(connection, "mp-chars"))
                .as("四类特殊字符键全部原样入库")
                .contains("\"a.b\"").contains("\"c-d\"").contains("\"e:f\"").contains("\"g_h\"");
        // 按含 `.` 的键回删（text[] 字面量带引号形态），其余键不受牵连
        mergePatch(connection, "mp-chars", "{}", "{\"a.b\"}", "bob");
        String stored = layoutJsonOf(connection, "mp-chars");
        assertThat(stored).as("含点键被精确删除").doesNotContain("\"a.b\"");
        assertThat(stored).as("其余三键保留").contains("\"c-d\"").contains("\"e:f\"").contains("\"g_h\"");
        assertThat(stored).as("第二次写 version=2").endsWith("/2/bob");
        exec(connection, "DELETE FROM gw_ui_layout WHERE layout_key = 'mp-chars'");
    }

    /**
     * S27-B1-F 评审钉：存量行 positions 段损坏（非对象——手工改库 / 未来写入缺陷的唯一
     * 入口）时 PATCH 必须把内容<b>收敛回合法形状</b>（与 LayoutPositions.storedKeys 的
     * 「损坏按空集计」同口径），而不是报错或把补丁对象追加进数组。
     */
    @Test
    void mergePatchOnCorruptPositionsConvergesToLegalShape() throws SQLException {
        exec(connection, "INSERT INTO gw_ui_layout (layout_key, layout_json)"
                + " VALUES ('mp-corrupt-arr', '{\"v\":1,\"positions\":[1,2]}'::jsonb)");
        exec(connection, "INSERT INTO gw_ui_layout (layout_key, layout_json)"
                + " VALUES ('mp-corrupt-scalar', '{\"v\":1,\"positions\":\"corrupt\"}'::jsonb)");
        // 旧语句在数组形态下会把补丁对象「追加」进数组（[1,2,{"route:1":…}]——静默垃圾），
        // 在标量形态下直接报「cannot delete from scalar」——都必须收敛为对象形状
        mergePatch(connection, "mp-corrupt-arr", "{\"route:1\":{\"x\":1,\"y\":1}}", "{}", "alice");
        mergePatch(connection, "mp-corrupt-scalar", "{\"route:1\":{\"x\":2,\"y\":2}}", "{}", "bob");
        assertThat(layoutJsonOf(connection, "mp-corrupt-arr"))
                .as("数组形态 positions 收敛回对象形状（v 保留原值 1）")
                .isEqualTo("{\"v\": 1, \"positions\": {\"route:1\": {\"x\": 1, \"y\": 1}}}/2/alice");
        assertThat(layoutJsonOf(connection, "mp-corrupt-scalar"))
                .as("标量形态 positions 同样收敛回对象形状")
                .isEqualTo("{\"v\": 1, \"positions\": {\"route:1\": {\"x\": 2, \"y\": 2}}}/2/bob");
        exec(connection, "DELETE FROM gw_ui_layout WHERE layout_key IN ('mp-corrupt-arr','mp-corrupt-scalar')");
    }

    /** S27-B1-F 评审钉：顶层 layout_json 损坏（非对象）时 PATCH 收敛为合法布局对象，不抛 SQL 错。 */
    @Test
    void mergePatchOnCorruptRootJsonConvergesToLegalShape() throws SQLException {
        // 旧语句在标量根上 jsonb_set 直接报「cannot set path in scalar」→ PATCH 500
        exec(connection, "INSERT INTO gw_ui_layout (layout_key, layout_json)"
                + " VALUES ('mp-corrupt-root', '3'::jsonb)");
        mergePatch(connection, "mp-corrupt-root", "{\"route:1\":{\"x\":5,\"y\":6}}", "{}", "alice");
        assertThat(layoutJsonOf(connection, "mp-corrupt-root"))
                .as("顶层损坏收敛为 {v:1, positions:{…}} 合法布局")
                .isEqualTo("{\"v\": 1, \"positions\": {\"route:1\": {\"x\": 5, \"y\": 6}}}/2/alice");
        exec(connection, "DELETE FROM gw_ui_layout WHERE layout_key = 'mp-corrupt-root'");
    }

    /**
     * S27-B1-F 评审钉：条目上限 1000 的<b> SQL 侧守卫</b>——应用层预检是「读-算-写」三步，
     * 同 key 并发过检有窄竞窗；守卫在 ON CONFLICT DO UPDATE 的 WHERE 里对<b>合并后</b>
     * positions 复核，超限整条 UPDATE 跳过（返回 0 行、内容与 version 都不动）。
     */
    @Test
    void mergePatchEntryLimitGuardRejectsMergedOverThousandInSql() throws SQLException {
        seedRowWithEntries("mp-limit", 1000);
        exec(connection, "UPDATE gw_ui_layout SET version = 7 WHERE layout_key = 'mp-limit'");
        int affected = mergePatchCount(connection, "mp-limit",
                "{\"n9999\":{\"x\":1,\"y\":2}}", "{}", "bob");
        assertThat(affected).as("合并后 1001 > 1000：守卫整条跳过（UPDATE 0 行）").isZero();
        String stored = layoutJsonOf(connection, "mp-limit");
        assertThat(stored).as("version 零变更（仍 7）").contains("/7/");
        assertThat(count(connection, "SELECT count(*) FROM jsonb_object_keys("
                + "(SELECT layout_json->'positions' FROM gw_ui_layout WHERE layout_key = 'mp-limit'))"))
                .as("内容零变更（条目数仍 1000，未混入补丁节点）").isEqualTo(1000);
        exec(connection, "DELETE FROM gw_ui_layout WHERE layout_key = 'mp-limit'");
    }

    /** 守卫边界：999 + 1 = 恰好 1000 → 正常写入（version +1、条目数 1000）。 */
    @Test
    void mergePatchEntryLimitAllowsBoundaryThousand() throws SQLException {
        seedRowWithEntries("mp-boundary", 999);
        int affected = mergePatchCount(connection, "mp-boundary",
                "{\"n9999\":{\"x\":1,\"y\":2}}", "{}", "bob");
        assertThat(affected).as("恰好 1000 → 放行（1 行）").isEqualTo(1);
        String stored = layoutJsonOf(connection, "mp-boundary");
        assertThat(stored).as("version +1").endsWith("/2/bob");
        assertThat(count(connection, "SELECT count(*) FROM jsonb_object_keys("
                + "(SELECT layout_json->'positions' FROM gw_ui_layout WHERE layout_key = 'mp-boundary'))"))
                .as("合并后条目数恰 1000").isEqualTo(1000);
        exec(connection, "DELETE FROM gw_ui_layout WHERE layout_key = 'mp-boundary'");
    }

    /**
     * S27-B1-F 评审钉：契约文档（API_CONTRACT §22.7）声称的「并发双写不同节点双保留」
     * 用<b>真并发</b>钉住——两条独立连接、CyclicBarrier 对齐后各自 autocommit 单语句
     * mergePatch 同一 key：单条 upsert 的行锁串行化保证两个节点都在、version 恰 2
     * （此前只有串行双写，不能证明并发安全）。
     */
    @Test
    void concurrentMergePatchOnDifferentNodesKeepsBoth() throws Exception {
        java.util.concurrent.CyclicBarrier barrier = new java.util.concurrent.CyclicBarrier(2);
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var aliceDone = pool.submit(() -> {
                barrier.await();
                doMergePatch(mainUrl, "mp-conc", "{\"route:1\":{\"x\":1,\"y\":1}}", "{}", "alice");
                return null;
            });
            var bobDone = pool.submit(() -> {
                barrier.await();
                doMergePatch(mainUrl, "mp-conc", "{\"route:2\":{\"x\":2,\"y\":2}}", "{}", "bob");
                return null;
            });
            aliceDone.get(30, java.util.concurrent.TimeUnit.SECONDS);
            bobDone.get(30, java.util.concurrent.TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
        String stored = layoutJsonOf(connection, "mp-conc");
        assertThat(stored).as("并发双写：两个节点都保留").contains("\"route:1\"").contains("\"route:2\"");
        assertThat(stored).as("version 恰 +2（insert 臂 1 + 冲突臂 1；操作人=后写者）").contains("/2/");
        exec(connection, "DELETE FROM gw_ui_layout WHERE layout_key = 'mp-conc'");
    }

    /** mergePatch 的行数返回形态（条目上限守卫用例：0 = 守卫跳过整条 UPDATE）。 */
    private int mergePatchCount(Connection conn, String key, String positionsPatch,
                                String deletedKeys, String updatedBy) throws SQLException {
        try (var ps = conn.prepareStatement(MERGE_PATCH_SQL)) {
            ps.setString(1, key);
            ps.setString(2, positionsPatch);
            ps.setString(3, updatedBy);
            ps.setString(4, deletedKeys);
            ps.setString(5, positionsPatch);
            ps.setString(6, positionsPatch);
            ps.setString(7, deletedKeys);
            ps.setString(8, positionsPatch);
            ps.setInt(9, 1000);
            return ps.executeUpdate();
        }
    }

    /** 独立连接跑一次 mergePatch（并发用例：两条连接各自 autocommit 单语句）。 */
    private void doMergePatch(String url, String key, String positionsPatch,
                              String deletedKeys, String updatedBy) {
        try (Connection conn = DriverManager.getConnection(
                url, SharedContainers.postgresUsername(), SharedContainers.postgresPassword())) {
            mergePatchCount(conn, key, positionsPatch, deletedKeys, updatedBy);
        } catch (SQLException e) {
            throw new RuntimeException("并发 mergePatch 失败", e);
        }
    }

    /** 建一行 positions 恰含 n 个节点（条目上限用例的行夹具，键 n0…n{n-1}）。 */
    private void seedRowWithEntries(String key, int entries) throws SQLException {
        exec(connection, "INSERT INTO gw_ui_layout (layout_key, layout_json) VALUES ('" + key + "',"
                + " (SELECT jsonb_build_object('v', 1, 'positions', jsonb_object_agg("
                + "   'n' || i, jsonb_build_object('x', i, 'y', i)))"
                + " FROM generate_series(0, " + (entries - 1) + ") i))");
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
