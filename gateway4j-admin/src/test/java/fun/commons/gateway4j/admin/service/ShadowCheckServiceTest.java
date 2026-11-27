package fun.commons.gateway4j.admin.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import fun.commons.gateway4j.common.exception.BusinessException;
import fun.commons.gateway4j.common.mapper.RouteMapper;
import fun.commons.gateway4j.common.model.Route;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.MockitoAnnotations;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.*;

/**
 * S13-B3：遮蔽诊断服务单测（scg-shadow-check 与列表/详情 shadow_warnings 单源）。
 *
 * <p>契约要点（由本文件断言倒逼实现，口径见 ShadowCheckService 类 javadoc）：</p>
 * <ul>
 *   <li><b>certain</b>：对方在前 + path 相同/超集 + 对方无额外谓词（DISPATCH 恒在前，
 *       BACKEND 按 sort_order；并列按 id，草稿无 id 时库存路由视为在前）。</li>
 *   <li><b>possible</b>：对方在前但额外谓词/路径部分重叠/不限定路径；无重叠或排在我
 *       后面 → 无告警。</li>
 *   <li><b>参与比较</b>：仅同环境 PUBLISHED（DRAFT/OFFLINE 不遮蔽别人但可被查）；
 *       &gt;500 参与者 → 空告警。</li>
 *   <li><b>入参合并</b>：route_id 为底、草稿字段覆盖；只读诊断（不写库、不改仲裁）。</li>
 *   <li><b>SQL 纪律</b>：列表树一次路由查询 + 一次批量定义装载（禁 N+1）。</li>
 * </ul>
 *
 * <p>写法先例：RouteScgServiceTest（TableInfoHelper 手动注册 + 纯 JUnit5+Mockito）。</p>
 */
class ShadowCheckServiceTest {

    @Mock private RouteMapper routeMapper;
    @Mock private RouteScgService routeScgService;

    private ShadowCheckService service;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        if (TableInfoHelper.getTableInfo(Route.class) == null) {
            TableInfoHelper.initTableInfo(
                    new MapperBuilderAssistant(new MybatisConfiguration(), ""), Route.class);
        }
        service = new ShadowCheckService(routeMapper, routeScgService);
        when(routeScgService.loadDefinitionsByRoute(anyList())).thenReturn(Map.of());
    }

    // ==================== 1. certain 口径 ====================

    /** DISPATCH 恒在前：path 超集 + 无额外谓词 → certain（巡检缺陷④的复盘口径）。 */
    @Test
    void dispatchAheadWithSupersetPathIsCertain() {
        when(routeMapper.selectList(any())).thenReturn(List.of(
                route(3L, "网关入口", "DISPATCH", "/api/**", 1, "PUBLISHED", "default")));

        List<Map<String, Object>> warnings = service.check(
                null, "/api/user/vip/**", "BACKEND", 1, null, null);

        assertEquals(1, warnings.size());
        Map<String, Object> warning = warnings.get(0);
        assertEquals("3", warning.get("route_id"));
        assertEquals("DISPATCH", warning.get("route_type"));
        assertEquals("/api/**", warning.get("path"));
        assertEquals("certain", warning.get("level"));
        assertTrue(((String) warning.get("message")).contains("分发路由"),
                "message 点明对方是分发路由：" + warning.get("message"));
        assertTrue(((String) warning.get("message")).contains("/api/user/vip/**"),
                "message 点明本路由 path：" + warning.get("message"));
    }

    /** 已发布 BACKEND 等路径且 sort_order 更小 → certain，message 带对方上游。 */
    @Test
    void backendAheadWithEqualPathIsCertain() {
        when(routeMapper.selectById(10L)).thenReturn(
                route(10L, "新接口", "BACKEND", "/a/b", 5, "PUBLISHED", "default"));
        when(routeMapper.selectList(any())).thenReturn(List.of(
                route(2L, "旧接口", "BACKEND", "/a/b", 1, "PUBLISHED", "default")));

        List<Map<String, Object>> warnings = service.check(10L, null, null, null, null, null);

        assertEquals(1, warnings.size());
        assertEquals("certain", warnings.get(0).get("level"));
        assertTrue(((String) warnings.get(0).get("message")).contains("http://old:8080"),
                "message 点明对方上游：" + warnings.get(0).get("message"));
    }

    /** 同 sort_order、id 更小的库存路由视为在前（草稿无 id 时同理）。 */
    @Test
    void sameOrderSmallerIdIsAhead() {
        when(routeMapper.selectById(10L)).thenReturn(
                route(10L, "新接口", "BACKEND", "/a/b", 2, "PUBLISHED", "default"));
        when(routeMapper.selectList(any())).thenReturn(List.of(
                route(4L, "同序旧路由", "BACKEND", "/a/b", 2, "PUBLISHED", "default")));

        List<Map<String, Object>> warnings = service.check(10L, null, null, null, null, null);
        assertEquals(1, warnings.size());
        assertEquals("certain", warnings.get(0).get("level"));
    }

    // ==================== 2. possible / 无告警口径 ====================

    /** 对方路径覆盖但带额外谓词 → possible（是否全遮取决于谓词）。 */
    @Test
    void supersetWithExtraPredicatesIsOnlyPossible() {
        when(routeMapper.selectList(any())).thenReturn(List.of(
                route(2L, "带谓词的路由", "BACKEND", "/a/**", 1, "PUBLISHED", "default")));
        when(routeScgService.loadDefinitionsByRoute(anyList())).thenReturn(Map.of(
                2L, new RouteScgService.ScgDefinitions(List.of("Host=**.example.com"), List.of())));

        List<Map<String, Object>> warnings = service.check(
                null, "/a/b", "BACKEND", 5, null, null);

        assertEquals(1, warnings.size());
        assertEquals("possible", warnings.get(0).get("level"));
        assertTrue(((String) warnings.get(0).get("message")).contains("额外谓词"),
                warnings.get(0).get("message").toString());
    }

    /** 路径部分重叠（非超集）→ possible，message 带双方都命中的示例路径。 */
    @Test
    void partialOverlapIsPossibleWithExamplePath() {
        when(routeMapper.selectList(any())).thenReturn(List.of(
                route(2L, "重叠路由", "BACKEND", "/api/v1/**", 1, "PUBLISHED", "default")));

        List<Map<String, Object>> warnings = service.check(
                null, "/api/*/detail", "BACKEND", 5, null, null);

        assertEquals(1, warnings.size());
        assertEquals("possible", warnings.get(0).get("level"));
        assertTrue(((String) warnings.get(0).get("message")).contains("/api/v1/detail"),
                "message 带示例路径：" + warnings.get(0).get("message"));
    }

    /** 排在我后面 / 路径无重叠 → 无告警。 */
    @Test
    void behindOrDisjointRoutesProduceNoWarning() {
        when(routeMapper.selectList(any())).thenReturn(List.of(
                route(2L, "更靠后", "BACKEND", "/a/b", 9, "PUBLISHED", "default"),
                route(3L, "不相交", "BACKEND", "/other/**", 1, "PUBLISHED", "default")));

        assertTrue(service.check(null, "/a/b", "BACKEND", 5, null, null).isEmpty());
    }

    /** 对方无 path（不按路径限制）→ possible。 */
    @Test
    void participantWithoutPathIsPossible() {
        when(routeMapper.selectList(any())).thenReturn(List.of(
                route(2L, "无路径路由", "BACKEND", null, 1, "PUBLISHED", "default")));

        List<Map<String, Object>> warnings = service.check(
                null, "/a/b", "BACKEND", 5, null, null);

        assertEquals(1, warnings.size());
        assertEquals("possible", warnings.get(0).get("level"));
    }

    // ==================== 3. 参与比较口径 ====================

    /** DRAFT / OFFLINE 不遮蔽别人；异环境不参与比较（内存兜底过滤）。 */
    @Test
    void draftOfflineAndForeignEnvironmentDoNotShadow() {
        when(routeMapper.selectList(any())).thenReturn(List.of(
                route(2L, "草稿", "BACKEND", "/a/**", 1, "DRAFT", "default"),
                route(3L, "已下线", "BACKEND", "/a/**", 1, "OFFLINE", "default"),
                route(4L, "别的环境", "BACKEND", "/a/**", 1, "PUBLISHED", "prod")));

        assertTrue(service.check(null, "/a/b", "BACKEND", 5, null, null).isEmpty());
    }

    // ==================== 3b. 祖先分发路由不判遮蔽（V 审读修正 3） ====================

    /** 待查路由（route_id）的祖先链（parent_route_id 闭包）不参与：父分发路由不告警，
     *  非祖先的同前缀 DISPATCH 仍 certain。 */
    @Test
    void ancestorDispatchDoesNotShadowItsOwnChild() {
        Route child = route(5L, "user_service", "BACKEND", "/api/user/**", 2, "PUBLISHED", "default");
        child.setParentRouteId(3L);
        when(routeMapper.selectById(5L)).thenReturn(child);
        // 祖先链上溯：selectById(3L) → 父分发路由（其 parent 为 null，链到此为止）
        when(routeMapper.selectById(3L)).thenReturn(
                route(3L, "api_gateway", "DISPATCH", "/api/**", 1, "PUBLISHED", "default"));
        when(routeMapper.selectList(any())).thenReturn(List.of(
                route(3L, "api_gateway", "DISPATCH", "/api/**", 1, "PUBLISHED", "default"),
                route(9L, "别的分发", "DISPATCH", "/api/**", 2, "PUBLISHED", "default")));

        List<Map<String, Object>> warnings = service.check(5L, null, null, null, null, null);

        assertEquals(1, warnings.size());
        assertEquals("9", warnings.get(0).get("route_id"));
        assertEquals("certain", warnings.get(0).get("level"));
    }

    /** 未保存草稿带 parent_route_id：该分发路由及其祖先不参与（非祖先 DISPATCH 仍告警）。 */
    @Test
    void draftParentRouteIdExcludesThatDispatchChain() {
        when(routeMapper.selectById(3L)).thenReturn(
                route(3L, "api_gateway", "DISPATCH", "/api/**", 1, "PUBLISHED", "default"));
        when(routeMapper.selectList(any())).thenReturn(List.of(
                route(3L, "api_gateway", "DISPATCH", "/api/**", 1, "PUBLISHED", "default"),
                route(9L, "别的分发", "DISPATCH", "/api/**", 2, "PUBLISHED", "default")));

        List<Map<String, Object>> warnings = service.check(
                null, "/api/user/**", "BACKEND", 2, null, 3L);

        assertEquals(1, warnings.size());
        assertEquals("9", warnings.get(0).get("route_id"));
    }

    /** 列表树嵌套：父分发节点不告警自己的子路由（祖先来自树形嵌套，零额外 SQL），
     *  非祖先 DISPATCH 仍 certain。 */
    @Test
    void attachToTreeExcludesAncestorsFromNesting() {
        when(routeMapper.selectList(any())).thenReturn(List.of(
                route(3L, "api_gateway", "DISPATCH", "/api/**", 1, "PUBLISHED", "default"),
                route(9L, "别的分发", "DISPATCH", "/api/**", 2, "PUBLISHED", "default")));

        Map<String, Object> child = node(5L, "user_service", "BACKEND", "/api/user/**", 2, "PUBLISHED", "default");
        Map<String, Object> parent = node(3L, "api_gateway", "DISPATCH", "/api/**", 1, "PUBLISHED", "default");
        parent.put("children", List.of(child));

        service.attachToTree(new ArrayList<>(List.of(parent)));

        List<?> childWarnings = (List<?>) child.get("shadow_warnings");
        assertEquals(1, childWarnings.size(), "祖先路由 3 不告警，非祖先分发 9 仍 certain");
        @SuppressWarnings("unchecked")
        Map<String, Object> warning = (Map<String, Object>) childWarnings.get(0);
        assertEquals("9", warning.get("route_id"));
        assertTrue(((List<?>) parent.get("shadow_warnings")).isEmpty());
    }

    /** 列表树每环境预算：参与者 > 500 → 该环境节点全空告警，且不批量装载定义。 */
    @Test
    void attachToTreeSkipsEnvironmentsOverBudget() {
        List<Route> crowd = new ArrayList<>();
        for (long id = 1; id <= ShadowCheckService.MAX_PARTICIPANTS + 1; id++) {
            crowd.add(route(id, "c" + id, "DISPATCH", "/**", 1, "PUBLISHED", "default"));
        }
        when(routeMapper.selectList(any())).thenReturn(crowd);
        Map<String, Object> child = node(5L, "user_service", "BACKEND", "/api/user/**", 2, "PUBLISHED", "default");
        Map<String, Object> parent = node(3L, "api_gateway", "DISPATCH", "/**", 1, "PUBLISHED", "default");
        parent.put("children", List.of(child));

        service.attachToTree(new ArrayList<>(List.of(parent)));

        assertTrue(((List<?>) child.get("shadow_warnings")).isEmpty());
        verify(routeScgService, never()).loadDefinitionsByRoute(anyList());
    }

    /** 参与比较的已发布路由 > 500 → 跳过判定返回空告警。 */
    @Test
    void overParticipantBudgetSkipsWithNoWarnings() {
        List<Route> crowd = new ArrayList<>();
        for (long id = 1; id <= ShadowCheckService.MAX_PARTICIPANTS + 1; id++) {
            crowd.add(route(id, "c" + id, "BACKEND", "/**", 1, "PUBLISHED", "default"));
        }
        when(routeMapper.selectList(any())).thenReturn(crowd);

        assertTrue(service.check(null, "/a/b", "BACKEND", 5, null, null).isEmpty());
        // 超限即短路：不装载任何谓词/过滤器
        verify(routeScgService, never()).loadDefinitionsByRoute(anyList());
    }

    // ==================== 4. 入参合并与守卫 ====================

    /** route_id 为底、草稿字段覆盖：path 覆盖后按 /new 判定（/old 的覆盖者不算）。 */
    @Test
    void draftFieldsOverrideInventoryRoute() {
        when(routeMapper.selectById(10L)).thenReturn(
                route(10L, "改路径中的路由", "BACKEND", "/old", 5, "DRAFT", "default"));
        when(routeMapper.selectList(any())).thenReturn(List.of(
                route(2L, "新路径的占有者", "BACKEND", "/new/**", 1, "PUBLISHED", "default"),
                route(3L, "旧路径的占有者", "BACKEND", "/old/**", 1, "PUBLISHED", "default")));

        List<Map<String, Object>> warnings = service.check(10L, "/new", null, null, null, null);

        assertEquals(1, warnings.size());
        assertEquals("2", warnings.get(0).get("route_id"));
    }

    /** 不存在的 route_id → ROUTE_NOT_FOUND。 */
    @Test
    void unknownRouteIdIsRejected() {
        when(routeMapper.selectById(999L)).thenReturn(null);
        assertThrows(BusinessException.class,
                () -> service.check(999L, null, null, null, null, null));
    }

    /** 无 path 的待查路由不做遮蔽判定（草稿未填 path / 库存无 path 同口径）。 */
    @Test
    void subjectWithoutPathYieldsNoWarnings() {
        assertTrue(service.check(null, null, "BACKEND", 1, null, null).isEmpty());
        assertTrue(service.check(null, "  ", null, null, null, null).isEmpty());
        when(routeMapper.selectById(10L)).thenReturn(
                route(10L, "无路径", "BACKEND", null, 1, "PUBLISHED", "default"));
        assertTrue(service.check(10L, null, null, null, null, null).isEmpty());
        verify(routeMapper, never()).selectList(any());
    }

    // ==================== 5. 列表树 shadow_warnings（禁 N+1） ====================

    /** 树节点 shadow_warnings 键恒存在；仅已发布 BACKEND 非空；全树一次批量装载。 */
    @Test
    void attachToTreeFillsEveryNodeWithSingleBatchLoad() {
        when(routeMapper.selectList(any())).thenReturn(List.of(
                route(3L, "网关入口", "DISPATCH", "/api/**", 1, "PUBLISHED", "default")));

        List<Map<String, Object>> tree = List.of(
                node(3L, "网关入口", "DISPATCH", "/api/**", 1, "PUBLISHED", "default"),
                node(5L, "用户接口", "BACKEND", "/api/user/**", 2, "PUBLISHED", "default"),
                node(6L, "草稿接口", "BACKEND", "/api/draft/**", 2, "DRAFT", "default"));

        service.attachToTree(new ArrayList<>(tree));

        Map<String, Object> dispatchNode = tree.get(0);
        Map<String, Object> backendNode = tree.get(1);
        Map<String, Object> draftNode = tree.get(2);
        assertTrue(dispatchNode.containsKey("shadow_warnings"));
        assertTrue(((List<?>) dispatchNode.get("shadow_warnings")).isEmpty());
        assertTrue(draftNode.containsKey("shadow_warnings"));
        assertTrue(((List<?>) draftNode.get("shadow_warnings")).isEmpty());

        List<?> backendWarnings = (List<?>) backendNode.get("shadow_warnings");
        assertEquals(1, backendWarnings.size());
        @SuppressWarnings("unchecked")
        Map<String, Object> warning = (Map<String, Object>) backendWarnings.get(0);
        assertEquals("certain", warning.get("level"));

        // SQL 纪律：路由一次查询（attachToTree 内）+ 定义恰好一次批量装载（两条 IN）
        verify(routeScgService, times(1)).loadDefinitionsByRoute(anyList());
        verify(routeMapper, times(1)).selectList(any());
    }

    // ==================== helpers ====================

    private static Route route(Long id, String name, String type, String path, int sortOrder,
                               String status, String environment) {
        return Route.builder()
                .id(id)
                .routeName(name)
                .routeType(type)
                .path(path)
                .upstreamUrl("http://old:8080")
                .status(status)
                .sortOrder(sortOrder)
                .environment(environment)
                .build();
    }

    /** 与 RouteService.toTreeNode 输出 schema 同形的最小节点。 */
    private static Map<String, Object> node(Long id, String name, String type, String path,
                                            int sortOrder, String status, String environment) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", String.valueOf(id));
        map.put("route_name", name);
        map.put("route_type", type);
        map.put("path", path);
        map.put("status", status);
        map.put("sort_order", sortOrder);
        map.put("environment", environment);
        map.put("children", List.of());
        return map;
    }
}
