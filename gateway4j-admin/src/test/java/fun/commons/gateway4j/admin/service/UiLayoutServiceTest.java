package fun.commons.gateway4j.admin.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fasterxml.jackson.databind.JsonNode;
import fun.commons.framework4j.web.ApiException;
import fun.commons.gateway4j.admin.service.LayoutPositions;
import fun.commons.gateway4j.common.mapper.UiLayoutMapper;
import fun.commons.gateway4j.common.model.UiLayout;
import fun.commons.gateway4j.common.util.JsonUtils;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

import java.lang.reflect.Field;
import java.time.OffsetDateTime;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * S27-B1 T 步（RED）：UI 布局服务测试——gw_ui_layout 的读 / 合并写 / 重置三操作
 * （票面「Service 测试」段）：GET 空记录默认形状；PATCH 合并（新增 / 覆盖 / null 删除）、
 * version 自增与 updated_by 归因、校验各失败分支（10100 纯入参）、条目上限 1000、
 * 空对象 no-op、DELETE 幂等、坏 JSON 形状不落库、两次连续补丁不同节点双保留
 * （Service 层按「事务串行化后的结果」建模；SQL 层原子性证据在 admin-boot 的
 * UiLayoutMigrationTest#mergePatch* 真库钉）。
 */
class UiLayoutServiceTest {

    @Mock private UiLayoutMapper layoutMapper;
    @Mock private OperatorResolver operatorResolver;

    private UiLayoutService uiLayoutService;

    @BeforeEach
    void setUp() throws Exception {
        MockitoAnnotations.openMocks(this);
        uiLayoutService = new UiLayoutService(operatorResolver);
        setBaseMapper(uiLayoutService, layoutMapper);
        // 纯单测无 MyBatis-Plus 启动流程：手动注册 UiLayout 的 TableInfo（SharedChainServiceTest 同坑同解）
        if (TableInfoHelper.getTableInfo(UiLayout.class) == null) {
            TableInfoHelper.initTableInfo(
                    new MapperBuilderAssistant(new MybatisConfiguration(), ""), UiLayout.class);
        }
    }

    private void setBaseMapper(Object service, Object mapper) throws Exception {
        Field field = findField(service.getClass(), "baseMapper");
        field.setAccessible(true);
        field.set(service, mapper);
    }

    private Field findField(Class<?> clazz, String name) {
        for (Class<?> c = clazz; c != null; c = c.getSuperclass()) {
            try {
                return c.getDeclaredField(name);
            } catch (NoSuchFieldException e) {
                // continue
            }
        }
        throw new RuntimeException("Field not found: " + name);
    }

    private static JsonNode json(String body) {
        try {
            return JsonUtils.mapper().readTree(body);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * mergePatch 写入成功（返回 1）桩：S27-B1-F 起返回值有语义——0 = SQL 侧条目上限
     * 守卫跳过了整条 UPDATE（转 10100），成功路径必须显式钉「1」而不是 Mockito 缺省 0。
     */
    private void stubMergePatchApplied() {
        when(layoutMapper.mergePatch(anyString(), anyString(), anyString(), anyString(),
                org.mockito.ArgumentMatchers.anyInt())).thenReturn(1);
    }

    private static UiLayout row(String layoutJson, long version, String updatedBy) {
        return UiLayout.builder()
                .layoutKey("route-topology")
                .layoutJson(layoutJson)
                .version(version)
                .updatedBy(updatedBy)
                .updatedAt(OffsetDateTime.parse("2026-12-10T10:00:00+08:00"))
                .build();
    }

    /** 构造含 n 个节点的 layout_json（条目上限用例的行夹具）。 */
    private static String layoutJsonWithKeys(int n) {
        StringBuilder sb = new StringBuilder("{\"v\":1,\"positions\":{");
        for (int i = 0; i < n; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append("\"n").append(i).append("\":{\"x\":").append(i).append(",\"y\":").append(i).append("}");
        }
        return sb.append("}}").toString();
    }

    private static String patchJsonWithKeys(int from, int count) {
        StringBuilder sb = new StringBuilder("{");
        for (int i = 0; i < count; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append("\"n").append(from + i).append("\":{\"x\":1,\"y\":2}");
        }
        return sb.append('}').toString();
    }

    // ------------------------------------------------------------------
    // GET：缺行 = 空记录（version 0），不报错；有行 = 解析 positions + version 字符串化
    // ------------------------------------------------------------------

    @Test
    void getMissingKeyReturnsDefaultEmptyRecord() {
        when(layoutMapper.selectById("route-topology")).thenReturn(null);

        Map<String, Object> data = uiLayoutService.get("route-topology");

        assertEquals("route-topology", data.get("layout_key"), "layout_key 原样回显");
        assertEquals(json("{\"v\":1,\"positions\":{}}"), data.get("layout"),
                "缺行 = 默认布局 {v:1, positions:{}}");
        assertEquals("0", data.get("version"), "缺行 version = 0（字符串化，Long→String 防 JS 精度）");
        assertNull(data.get("updated_by"), "缺行 updated_by = null");
        assertNull(data.get("updated_at"), "缺行 updated_at = null");
    }

    @Test
    void getExistingRowParsesPositionsAndStringifiesVersion() {
        when(layoutMapper.selectById("route-topology")).thenReturn(row(
                "{\"v\":1,\"positions\":{\"route:1\":{\"x\":10,\"y\":-20}}}", 3L, "alice"));

        Map<String, Object> data = uiLayoutService.get("route-topology");

        assertEquals(json("{\"v\":1,\"positions\":{\"route:1\":{\"x\":10,\"y\":-20}}}"),
                data.get("layout"), "positions 原样解析回显（数值字面量保持）");
        assertEquals("3", data.get("version"), "version 字符串化");
        assertEquals("alice", data.get("updated_by"), "updated_by 透传");
        assertEquals(OffsetDateTime.parse("2026-12-10T10:00:00+08:00"), data.get("updated_at"),
                "updated_at 透传（OffsetDateTime，序列化交给全局 Jackson）");
    }

    // ------------------------------------------------------------------
    // PATCH：合并（新增 / 覆盖 / null 删除）、version 自增与 updated_by
    // ------------------------------------------------------------------

    @Test
    void patchMergesNewNodeAndReturnsFreshRecord() {
        when(operatorResolver.resolve()).thenReturn("alice");
        stubMergePatchApplied();
        UiLayout merged = row("{\"v\":1,\"positions\":{\"route:1\":{\"x\":1,\"y\":2}}}", 1L, "alice");
        // 第一次读（条目上限检查）缺行；第二次读（响应组装）拿到合并后记录
        when(layoutMapper.selectById("route-topology")).thenReturn(null, merged);

        Map<String, Object> data = uiLayoutService.patch("route-topology",
                json("{\"positions\":{\"route:1\":{\"x\":1,\"y\":2}}}"));

        verify(layoutMapper).mergePatch(eq("route-topology"),
                eq("{\"route:1\":{\"x\":1,\"y\":2}}"), eq("{}"), eq("alice"),
                eq(LayoutPositions.MAX_ENTRIES));
        assertEquals(json("{\"v\":1,\"positions\":{\"route:1\":{\"x\":1,\"y\":2}}}"),
                data.get("layout"), "响应 = 合并后的完整记录（重新读取）");
        assertEquals("1", data.get("version"), "首写后 version = 1");
        assertEquals("alice", data.get("updated_by"), "updated_by = 当前操作人");
    }

    @Test
    void patchOverwriteSameKeyPassesNewCoordinates() {
        when(operatorResolver.resolve()).thenReturn("bob");
        stubMergePatchApplied();
        when(layoutMapper.selectById(anyString())).thenReturn(null);

        uiLayoutService.patch("route-topology", json("{\"positions\":{\"route:1\":{\"x\":9,\"y\":9}}}"));

        verify(layoutMapper).mergePatch(eq("route-topology"),
                eq("{\"route:1\":{\"x\":9,\"y\":9}}"), eq("{}"), eq("bob"),
                eq(LayoutPositions.MAX_ENTRIES));
    }

    @Test
    void patchNullEntryBecomesDeletedKeyNotJsonNull() {
        when(operatorResolver.resolve()).thenReturn("alice");
        stubMergePatchApplied();
        when(layoutMapper.selectById(anyString())).thenReturn(null);

        uiLayoutService.patch("route-topology",
                json("{\"positions\":{\"route:2\":null,\"route:3\":{\"x\":0,\"y\":0}}}"));

        // null 项 → PG text[] 删除键；非 null 项 → 补丁 JSON
        verify(layoutMapper).mergePatch(eq("route-topology"),
                eq("{\"route:3\":{\"x\":0,\"y\":0}}"), eq("{\"route:2\"}"), eq("alice"),
                eq(LayoutPositions.MAX_ENTRIES));
    }

    @Test
    void patchMultipleDeletesAreSortedInPgArray() {
        when(operatorResolver.resolve()).thenReturn("alice");
        stubMergePatchApplied();
        when(layoutMapper.selectById(anyString())).thenReturn(null);

        uiLayoutService.patch("route-topology",
                json("{\"positions\":{\"b:2\":null,\"a:1\":null,\"c:3\":null}}"));

        verify(layoutMapper).mergePatch(eq("route-topology"), eq("{}"),
                eq("{\"a:1\",\"b:2\",\"c:3\"}"), eq("alice"), eq(LayoutPositions.MAX_ENTRIES));
    }

    @Test
    void patchEmptyPositionsIsNoOpReturningCurrentRecord() {
        when(layoutMapper.selectById("route-topology")).thenReturn(
                row("{\"v\":1,\"positions\":{\"route:1\":{\"x\":5,\"y\":6}}}", 7L, "alice"));

        Map<String, Object> data = uiLayoutService.patch("route-topology", json("{\"positions\":{}}"));

        verify(layoutMapper, never()).mergePatch(anyString(), anyString(), anyString(), anyString(),
                org.mockito.ArgumentMatchers.anyInt());
        assertEquals("7", data.get("version"), "空对象 = 无操作，version 不自增");
        assertEquals(json("{\"v\":1,\"positions\":{\"route:1\":{\"x\":5,\"y\":6}}}"),
                data.get("layout"), "空对象直接返回当前记录");
    }

    @Test
    void consecutivePatchesOnDifferentNodesKeepBoth() {
        // 「多用户并发各改不同节点互不覆盖」的 Service 层建模：两个事务串行执行，
        // 各自的补丁只含自己的节点；最终记录两个节点都在（SQL 层原子合并证据在
        // UiLayoutMigrationTest#mergePatchSecondWriterWithDifferentNodeKeepsBoth）
        when(operatorResolver.resolve()).thenReturn("alice", "bob");
        stubMergePatchApplied();
        UiLayout afterAlice = row("{\"v\":1,\"positions\":{\"route:1\":{\"x\":1,\"y\":1}}}", 1L, "alice");
        UiLayout afterBob = row("{\"v\":1,\"positions\":{\"route:1\":{\"x\":1,\"y\":1},"
                + "\"route:2\":{\"x\":2,\"y\":2}}}", 2L, "bob");
        when(layoutMapper.selectById(anyString())).thenReturn(null, afterAlice, afterAlice, afterBob);

        uiLayoutService.patch("route-topology", json("{\"positions\":{\"route:1\":{\"x\":1,\"y\":1}}}"));
        Map<String, Object> second = uiLayoutService.patch("route-topology",
                json("{\"positions\":{\"route:2\":{\"x\":2,\"y\":2}}}"));

        verify(layoutMapper).mergePatch("route-topology", "{\"route:1\":{\"x\":1,\"y\":1}}", "{}",
                "alice", LayoutPositions.MAX_ENTRIES);
        verify(layoutMapper).mergePatch("route-topology", "{\"route:2\":{\"x\":2,\"y\":2}}", "{}",
                "bob", LayoutPositions.MAX_ENTRIES);
        assertEquals(json("{\"v\":1,\"positions\":{\"route:1\":{\"x\":1,\"y\":1},"
                        + "\"route:2\":{\"x\":2,\"y\":2}}}"),
                second.get("layout"), "第二次补丁后两节点都在（互不覆盖）");
        assertEquals("2", second.get("version"));
    }

    // ------------------------------------------------------------------
    // PATCH 校验失败分支（纯入参 → 10100，零写库）
    // ------------------------------------------------------------------

    private void assertRejected(JsonNode positionsNode, String expectedFragment) {
        try {
            uiLayoutService.patch("route-topology", positionsNode);
            fail("应当被 10100 拒收：" + expectedFragment);
        } catch (ApiException e) {
            assertEquals(10100, e.getCode(), "纯入参校验 = PARAM_ERROR(10100)：" + expectedFragment);
            assertTrue(e.getMessage().contains(expectedFragment),
                    "文案含定位信息，实际=" + e.getMessage());
        }
        verify(layoutMapper, never()).mergePatch(anyString(), anyString(), anyString(), anyString(),
                org.mockito.ArgumentMatchers.anyInt());
    }

    @Test
    void patchRejectsMissingPositions() {
        assertRejected(json("{}"), "positions");
    }

    @Test
    void patchRejectsNullPositions() {
        assertRejected(json("{\"positions\":null}"), "positions");
    }

    @Test
    void patchRejectsArrayPositions() {
        assertRejected(json("{\"positions\":[]}"), "positions");
    }

    @Test
    void patchRejectsStringPositions() {
        assertRejected(json("{\"positions\":\"x\"}"), "positions");
    }

    @Test
    void patchRejectsIllegalNodeKey() {
        assertRejected(json("{\"positions\":{\"route/1\":{\"x\":1,\"y\":2}}}"), "nodeKey");
    }

    @Test
    void patchRejectsOversizedNodeKey() {
        assertRejected(json("{\"positions\":{\"" + "a".repeat(65) + "\":{\"x\":1,\"y\":2}}}"), "nodeKey");
    }

    @Test
    void patchRejectsNonObjectPositionValue() {
        assertRejected(json("{\"positions\":{\"route:1\":[1,2]}}"), "位置");
    }

    @Test
    void patchRejectsMissingX() {
        assertRejected(json("{\"positions\":{\"route:1\":{\"y\":2}}}"), "x");
    }

    @Test
    void patchRejectsNonNumericY() {
        assertRejected(json("{\"positions\":{\"route:1\":{\"x\":1,\"y\":\"2\"}}}"), "y");
    }

    @Test
    void patchRejectsInfiniteCoordinate() {
        // 1e400 溢出为 Double.Infinity（Jackson 允许解析），有限数校验必须咬住
        assertRejected(json("{\"positions\":{\"route:1\":{\"x\":1e400,\"y\":2}}}"), "x");
    }

    @Test
    void patchRejectsCoordinateBeyondMillion() {
        assertRejected(json("{\"positions\":{\"route:1\":{\"x\":1000001,\"y\":2}}}"), "x");
        assertRejected(json("{\"positions\":{\"route:1\":{\"x\":-1000000.5,\"y\":2}}}"), "x");
    }

    @Test
    void patchAcceptsCoordinateBoundaries() {
        when(operatorResolver.resolve()).thenReturn("alice");
        stubMergePatchApplied();
        when(layoutMapper.selectById(anyString())).thenReturn(null);

        uiLayoutService.patch("route-topology",
                json("{\"positions\":{\"route:1\":{\"x\":-1000000,\"y\":1000000}}}"));

        verify(layoutMapper).mergePatch(eq("route-topology"),
                eq("{\"route:1\":{\"x\":-1000000,\"y\":1000000}}"), eq("{}"), eq("alice"),
                eq(LayoutPositions.MAX_ENTRIES));
    }

    // ------------------------------------------------------------------
    // 条目上限：合并后 > 1000 → 10100；恰好 1000（覆盖 / 删一添一）→ 放行
    // ------------------------------------------------------------------

    @Test
    void patchRejectsWhenMergedEntriesExceedLimit() {
        when(layoutMapper.selectById("route-topology")).thenReturn(
                row(layoutJsonWithKeys(1000), 5L, "alice"));

        assertRejected(json("{\"positions\":{\"n9999\":{\"x\":1,\"y\":2}}}"), "1000");
    }

    @Test
    void patchRejectsFreshRecordBeyondLimit() {
        when(layoutMapper.selectById("route-topology")).thenReturn(null);

        assertRejected(json("{\"positions\":" + patchJsonWithKeys(0, 1001) + "}"), "1000");
    }

    @Test
    void patchAllowsOverwriteOnlyOnFullRecord() {
        when(operatorResolver.resolve()).thenReturn("alice");
        stubMergePatchApplied();
        UiLayout full = row(layoutJsonWithKeys(1000), 5L, "alice");
        when(layoutMapper.selectById("route-topology")).thenReturn(full, full);

        // 覆盖既有键 n0：合并后仍 1000 → 放行
        uiLayoutService.patch("route-topology", json("{\"positions\":{\"n0\":{\"x\":7,\"y\":8}}}"));

        verify(layoutMapper).mergePatch(eq("route-topology"),
                eq("{\"n0\":{\"x\":7,\"y\":8}}"), eq("{}"), eq("alice"),
                eq(LayoutPositions.MAX_ENTRIES));
    }

    @Test
    void patchAllowsDeleteOneAddOneOnFullRecord() {
        when(operatorResolver.resolve()).thenReturn("alice");
        stubMergePatchApplied();
        UiLayout full = row(layoutJsonWithKeys(1000), 5L, "alice");
        when(layoutMapper.selectById("route-topology")).thenReturn(full, full);

        // 删 n0 + 添新键 n9999：1000 - 1 + 1 = 1000 → 放行
        uiLayoutService.patch("route-topology",
                json("{\"positions\":{\"n0\":null,\"n9999\":{\"x\":1,\"y\":2}}}"));

        verify(layoutMapper).mergePatch(eq("route-topology"),
                eq("{\"n9999\":{\"x\":1,\"y\":2}}"), eq("{\"n0\"}"), eq("alice"),
                eq(LayoutPositions.MAX_ENTRIES));
    }

    // ------------------------------------------------------------------
    // SQL 侧条目上限守卫的竞窗回包（S27-B1-F）：mergePatch 返回 0 = 守卫跳过整条
    // UPDATE → 10100，且不再回读
    // ------------------------------------------------------------------

    @Test
    void patchWhenSqlLimitGuardSkipsUpdateBecomes10100() {
        when(operatorResolver.resolve()).thenReturn("alice");
        when(layoutMapper.selectById("route-topology")).thenReturn(
                row(layoutJsonWithKeys(999), 5L, "alice"));
        // 应用层预检看到 999 条（999 - 0 + 1 = 1000 ≤ 上限，放行）；真库在竞窗里已被
        // 并发写到 1000 条 → upsert 的 WHERE 复核合并后 1001 > 1000 → 返回 0
        when(layoutMapper.mergePatch(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyInt())).thenReturn(0);

        try {
            uiLayoutService.patch("route-topology",
                    json("{\"positions\":{\"n9999\":{\"x\":1,\"y\":2}}}"));
            fail("SQL 侧守卫拦下应当 10100");
        } catch (ApiException e) {
            assertEquals(10100, e.getCode(), "竞窗超限 = PARAM_ERROR(10100)");
            assertTrue(e.getMessage().contains("1000"), "文案含上限数值，实际=" + e.getMessage());
        }
    }

    // ------------------------------------------------------------------
    // DELETE（重置）：幂等；缺行也成功
    // ------------------------------------------------------------------

    @Test
    void resetDeletesRowAndReturnsEmptyRecord() {
        when(layoutMapper.selectById("route-topology")).thenReturn(null);

        Map<String, Object> data = uiLayoutService.reset("route-topology");

        verify(layoutMapper).deleteById("route-topology");
        assertEquals("0", data.get("version"), "重置后回空记录（version 0）");
        assertEquals(json("{\"v\":1,\"positions\":{}}"), data.get("layout"), "重置后位置清空");
        assertNull(data.get("updated_by"));
    }

    @Test
    void resetIsIdempotentWhenRecordAbsent() {
        when(layoutMapper.selectById("route-topology")).thenReturn(null);

        Map<String, Object> data = uiLayoutService.reset("route-topology");

        verify(layoutMapper).deleteById("route-topology");
        assertEquals("route-topology", data.get("layout_key"), "缺行重置同样返回成功形状");
        assertEquals("0", data.get("version"));
    }

    // ------------------------------------------------------------------
    // 坏 JSON 形状不落库（各 reject 用例已 verify never，此处再钉混合形态）
    // ------------------------------------------------------------------

    @Test
    void malformedPositionValueNeverTouchesDatabase() {
        when(layoutMapper.selectById(anyString())).thenReturn(
                row(layoutJsonWithKeys(2), 1L, "alice"));

        // 第一个节点合法、第二个节点 x 缺失 → 整个补丁拒收，mergePatch 不发生
        assertRejected(json("{\"positions\":{\"route:1\":{\"x\":1,\"y\":2},\"route:2\":{}}}"), "x");
    }
}
