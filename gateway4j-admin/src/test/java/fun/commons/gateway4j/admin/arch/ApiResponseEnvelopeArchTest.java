package fun.commons.gateway4j.admin.arch;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaAnnotation;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.domain.JavaParameterizedType;
import com.tngtech.archunit.core.domain.JavaType;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import fun.commons.framework4j.web.ApiResponse;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * S20-B1 信封统一钉（docs/API_CONTRACT.md §2.5 信封口径的代码侧锚）：管理后台
 * {@code fun.commons.gateway4j.admin.controller..} 下所有 {@code @RestController} 的
 * {@code @XxxMapping} 端点，返回类型必须是 {@link ApiResponse}（含
 * {@code ResponseEntity<ApiResponse<…>>} 包装形态）——<b>例外只允许走显式 allowlist</b>
 * （每条带一行理由；条目必须仍存在，防止陈旧）。本钉<b>只钉不改</b>：现存裸端点
 * 已全部登记（「刻意裸」/「待转信封」两类），任何<b>新增</b>裸端点直接红。
 *
 * <p>背景：本管理面历史上有两种 wire 形态并存——显式 {@code ApiResponse} 信封端点
 * 与裸对象端点（e2e 03-routes 钉过「成功=裸数据（HTTP 200 无包裹）」）。信封统一是
 * 后续票（每个裸端点都要前端联动改造），本钉先把现状固化：</p>
 * <ul>
 *   <li><b>新增裸端点</b> = 缺陷（不在 allowlist → 红）；</li>
 *   <li><b>allowlist 陈旧</b>（方法/类删了没清条目）= 红；</li>
 *   <li><b>反向验证</b>：{@link #rogueStringControllerMustBeFlagged} 用返回
 *       {@code String} 的临时控制器证明规则真实咬人。</li>
 * </ul>
 */
class ApiResponseEnvelopeArchTest {

    private static final Set<String> MAPPINGS = Set.of(
            RequestMapping.class.getName(), GetMapping.class.getName(), PostMapping.class.getName(),
            PutMapping.class.getName(), PatchMapping.class.getName(), DeleteMapping.class.getName());

    private static final String API_RESPONSE = "fun.commons.framework4j.web.ApiResponse";
    private static final String RESPONSE_ENTITY = "org.springframework.http.ResponseEntity";

    /** 主规则只扫 main classes（test-classes 里的反向验证控制器不进来）。 */
    private static final com.tngtech.archunit.core.domain.JavaClasses CONTROLLERS =
            new ClassFileImporter()
                    .withImportOption(new ImportOption.DoNotIncludeTests())
                    .importPackages("fun.commons.gateway4j.admin.controller");

    /**
     * 显式例外（类简名#方法 → 理由）。两类前缀：
     * 「刻意裸」= 设计如此（SSE / 文件下载·裸包导出 / 登录契约 / 裸 List 树 / dry-run…）；
     * 「待转信封」= 应统一为 ApiResponse 但前端依赖现 wire，转信封是后续票（须前后端联动）。
     */
    private static final Map<String, String> ALLOWLIST = new LinkedHashMap<>();

    static {
        // ---- AuthController：登录/刷新是跨 agent 登录契约（返回 token 字段裸对象，非资源信封） ----
        put("AuthController#login", "刻意裸：登录契约返回 {access_token,refresh_token,…} 裸对象（framework4j accesstoken 跨 agent 契约，e2e 登录链路依赖）");
        put("AuthController#refresh", "刻意裸：刷新令牌与 login 同一契约族（裸 token 对象）");

        // ---- MonitorStreamController：SSE 流不进 JSON 信封 ----
        put("MonitorStreamController#stream", "刻意裸：SSE（SseEmitter 事件流），信封不适用于事件流协议");

        // ---- 文件下载 / 裸包导出：客户端拿的是导出包本体 ----
        put("RouteTransferController#exportRoutes", "刻意裸：路由包导出（RoutePackage 本体即交付物，前端下载为文件）");
        put("OpenApiController#exportRoutes", "刻意裸：OpenAPI 路由包导出（同上，裸包契约）");

        // ---- /v1/routes 裸 List 树（S12 起树形列表即裸 List，前端路由树直接消费） ----
        put("RouteController#listRoutes", "刻意裸：/v1/routes 裸 List 树（前端路由树直接消费，S12 既有契约）");

        // ---- route-simulate 裸 Map（S11/S13-B4 模拟器契约：matched/route/truth_table 裸结构） ----
        put("MonitorController#routeSimulate", "刻意裸：route-simulate 裸 Map（模拟器结构契约，v2 调试台直接消费）");

        // ---- 单资源动作的裸对象（下线/复制/删除/回滚 dry-run：S13 既定 wire） ----
        put("RouteController#offlineRoute", "刻意裸：/{id}/offline 返回裸 Route 对象（下线后对象直显）");
        put("RouteController#deleteRoute", "刻意裸：DELETE /{id} 无 body 返回（void=成功即空）");
        put("RouteController#duplicateRoute", "刻意裸：/{id}/duplicate 返回裸 Route 对象（复制后直接跳转编辑）");
        put("RouteTransferController#rollbackImport", "刻意裸：回滚/dry-run 裸 Map（ADR-007 回滚安全契约：dry-run 预览与 confirm 回滚同端点）");
        put("RouteTransferController#createImportSnapshot", "刻意裸：快照创建返回 {snapshot_id,route_count} 裸 Map（§20.7 契约）");

        // ---- OpenAPI（§15 自有契约：X-Access-Key 鉴权，导出外的端点返回裸 Map） ----
        put("OpenApiController#publishRoute", "待转信封：OpenAPI 发布路由返回裸 Map（§15 OpenAPI 契约自有 wire，转信封须同步 OpenAPI 消费方）");
        put("OpenApiController#offlineRoute", "待转信封：OpenAPI 下线路由返回裸 Map（同上）");
        put("OpenApiController#importRoutes", "待转信封：OpenAPI 导入返回 {total,created,…} 裸 Map（与 /v1/routes/import 同形）");
        put("OpenApiController#validateImport", "待转信封：OpenAPI 导入预检返回裸 Map（与 /v1/routes/import/validate 同形）");

        // ---- 待转信封（后续票，前后端联动改造；此处只登记现状防止新增混入） ----
        put("ChangeController#listChanges", "待转信封：变更记录列表裸 List");
        put("ConfigController#syncStatus", "待转信封：配置同步状态裸 Map");
        put("ConfigController#getConfig", "待转信封：配置读取裸 Map");
        put("ConfigController#saveConfig", "待转信封：配置保存返回裸 Map");
        put("DictController#getDict", "待转信封：字典查询裸 List（前端下拉选项源）");
        put("EnvironmentController#listEnvironments", "待转信封：环境清单裸 Map");
        put("MonitorController#listRouteStatus", "待转信封：监控路由状态裸 List（S16-B3 降级键钉在行内，转信封须同步前端）");
        put("MonitorController#routeMetrics", "待转信封：路由指标裸 Map（兼容端点 /v1/monitor/routes/{id}/metrics）");
        put("MonitorController#timeseries", "待转信封：时序指标裸 Map（S16 时序契约）");
        put("MonitorController#getTopology", "待转信封：拓扑图裸 Map（v2 拓扑直接消费）");
        put("PluginController#getPlugin", "待转信封：插件详情裸 Plugin 对象");
        put("PluginController#createPlugin", "待转信封：创建插件返回裸 Plugin 对象");
        put("PluginController#updatePlugin", "待转信封：更新插件返回裸 Plugin 对象");
        put("PluginController#deletePlugin", "待转信封：删除插件 void（成功即空）");
        put("PluginController#enablePlugin", "待转信封：启用插件返回裸 Plugin 对象");
        put("PluginController#disablePlugin", "待转信封：禁用插件返回裸 Plugin 对象");
        put("PluginController#listGlobalChainAlias", "待转信封：全局插件别名列表裸 List（S24-B3 方法改名，端点 /global 不变）");
        put("PluginController#sortGlobalPlugins", "待转信封：全局插件排序 void");
        put("PluginController#listBuiltinTypes", "待转信封：内置插件类型裸 List");
        put("PluginController#getBuiltinSchema", "待转信封：内置插件 schema 裸 Map");
        put("PluginController#validateConfig", "待转信封：插件配置校验裸 Map（{is_valid,…} 校验器契约）");
        put("PluginController#validateGroovy", "待转信封：Groovy 校验裸 Map（{is_valid,violations} 校验器契约）");
        put("PluginController#uploadJar", "待转信封：JAR 上传返回裸 Plugin 对象（multipart 表单端点）");
        put("RbacController#listRoles", "待转信封：角色列表裸 List");
        put("RbacController#listPermissions", "待转信封：权限列表裸 List");
        put("RbacController#createRole", "待转信封：创建角色返回裸 Role 对象");
        put("RbacController#updateRole", "待转信封：更新角色返回裸 Role 对象");
        put("RbacController#deleteRole", "待转信封：删除角色 void");
        put("RbacController#listRolePermissions", "待转信封：角色权限编码裸 List<String>");
        put("RbacController#replaceRolePermissions", "待转信封：替换角色权限返回裸 List<String>");
        put("RbacController#listRoleUsers", "待转信封：角色用户列表裸 List");
        put("RbacController#replaceRoleUsers", "待转信封：替换角色用户返回裸 Map");
        put("UserController#createUser", "待转信封：创建用户返回裸 User 对象");
        put("UserController#updateUser", "待转信封：更新用户返回裸 User 对象");
        put("UserController#deleteUser", "待转信封：删除用户 void");
        put("UserController#resetPassword", "待转信封：重置密码 void");
        put("RouteController#getRoute", "待转信封：路由详情裸 Route 对象");
        put("RouteController#createRoute", "待转信封：创建路由返回裸 Route 对象");
        put("RouteController#updateRoute", "待转信封：PATCH 路由返回裸 Route 对象（乐观锁 10402 信封错误码已钉，成功形态待转）");
        put("RouteController#publishRoute", "待转信封：发布路由返回裸 Route 对象");
        put("RouteController#environmentDiff", "待转信封：环境差异裸 Map（S12-B2 契约）");
        put("RouteController#getCanvas", "待转信封：画布读取裸 RouteCanvas 对象");
        put("RouteController#saveCanvas", "待转信封：画布保存 void");
        put("RouteController#applyCanvas", "待转信封：画布应用返回裸 Map（S12-4 契约）");
        put("RouteController#validateRoute", "待转信封：创建前校验裸 Map（{is_valid,errors} 校验器契约）");
        put("RouteTransferController#importRoutes", "待转信封：导入返回 {total,created,updated,skipped,errors} 裸 Map（部分成功结构；S20-B4 CP3 端点拆入 RouteTransferController，条目随迁）");
        put("RouteTransferController#validateImport", "待转信封：导入预检裸 Map（{is_valid,conflicts,…}；同上随迁）");
        put("RouteBulkController#bulkPublish", "待转信封：批量发布 {succeeded,failed} 裸 Map（部分成功结构；S20-B4 CP3 端点拆入 RouteBulkController，条目随迁）");
        put("RouteBulkController#bulkOffline", "待转信封：批量下线 {succeeded,failed} 裸 Map（同上随迁）");
        put("RouteBulkController#bulkDelete", "待转信封：批量删除 {succeeded,failed} 裸 Map（同上随迁）");
        put("RouteController#addCondition", "待转信封：新增分发条件返回裸 RouteCondition 对象");
        put("RouteController#updateCondition", "待转信封：更新分发条件返回裸 RouteCondition 对象");
        put("RouteController#deleteCondition", "待转信封：删除分发条件 void");
        put("RouteController#listChildren", "待转信封：子路由列表裸 List<Route>");
        put("RouteController#sortRoutes", "待转信封：路由排序 void");
        put("RouteController#listBindings", "待转信封：绑定列表裸 List");
        put("RouteController#bindPlugin", "待转信封：绑定插件返回裸 RoutePluginBinding 对象");
        put("RouteController#updateBinding", "待转信封：更新绑定返回裸 RoutePluginBinding 对象");
        put("RouteController#unbindPlugin", "待转信封：解绑插件 void");
        put("RouteController#sortRoutePlugins", "待转信封：路由插件排序 void");
        put("RouteController#getPluginChain", "待转信封：插件链预览裸 Map（{pre_chain,post_chain}）");
    }

    private static void put(String key, String reason) {
        ALLOWLIST.put(key, reason);
    }

    /** @XxxMapping 端点判定。 */
    private static boolean isEndpoint(JavaMethod method) {
        return method.getAnnotations().stream()
                .map(JavaAnnotation::getRawType)
                .map(JavaClass::getName)
                .anyMatch(MAPPINGS::contains);
    }

    /** 信封 OK：返回 ApiResponse，或 ResponseEntity<ApiResponse<…>>。 */
    private static boolean returnsEnvelope(JavaMethod method) {
        JavaType generic = method.getReturnType();
        String raw = method.getRawReturnType().getName();
        if (API_RESPONSE.equals(raw)) {
            return true;
        }
        if (RESPONSE_ENTITY.equals(raw) && generic instanceof JavaParameterizedType parameterized) {
            List<JavaType> args = parameterized.getActualTypeArguments();
            return !args.isEmpty()
                    && API_RESPONSE.equals(args.get(0).toErasure().getName());
        }
        return false;
    }

    /** 类简名#方法 键（allowlist 口径，与类简名唯一对应：本包内无重名控制器）。 */
    private static String key(JavaMethod method) {
        return method.getOwner().getSimpleName() + "#" + method.getName();
    }

    /** 违规清单：裸返回且不在 allowlist 的端点（含定位信息，直接可读）。 */
    private static List<String> violationsOf(
            Iterable<com.tngtech.archunit.core.domain.JavaClass> classes) {
        List<String> violations = new ArrayList<>();
        for (com.tngtech.archunit.core.domain.JavaClass clazz : classes) {
            if (!clazz.isAnnotatedWith(RestController.class)) {
                continue;
            }
            for (JavaMethod method : clazz.getMethods()) {
                if (!isEndpoint(method) || returnsEnvelope(method)) {
                    continue;
                }
                String reason = ALLOWLIST.get(key(method));
                if (reason == null) {
                    violations.add(key(method) + " 返回 " + method.getRawReturnType().getName()
                            + "（非 ApiResponse 信封，且未登记 allowlist）");
                }
            }
        }
        return violations;
    }

    /** 主钉：管理后台全部 @RestController 端点必须回 ApiResponse 信封，例外仅限 allowlist。 */
    @Test
    void envelopeEndpointsMustReturnApiResponse() {
        List<String> violations = violationsOf(CONTROLLERS);
        assertTrue(violations.isEmpty(),
                "发现未登记的裸端点（新增端点必须回 ApiResponse 信封；如确属刻意裸，"
                        + "请在 ALLOWLIST 登记并写明理由）:\n" + String.join("\n", violations));
    }

    /** allowlist 陈旧钉：每个登记条目必须仍对应一个现存端点（类删/方法改名后必须清条目）。 */
    @Test
    void allowlistEntriesMustStillExist() {
        Set<String> existing = new java.util.HashSet<>();
        for (com.tngtech.archunit.core.domain.JavaClass clazz : CONTROLLERS) {
            for (JavaMethod method : clazz.getMethods()) {
                if (isEndpoint(method)) {
                    existing.add(key(method));
                }
            }
        }
        List<String> stale = ALLOWLIST.keySet().stream()
                .filter(k -> !existing.contains(k))
                .toList();
        assertTrue(stale.isEmpty(), "ALLOWLIST 存在陈旧条目（对应端点已不存在，请删除）: " + stale);
    }

    /** allowlist 理由钉：每条例外必须写明理由（防「先登记后补理由」流于形式）。 */
    @Test
    void allowlistEntriesMustCarryReason() {
        List<String> empty = ALLOWLIST.entrySet().stream()
                .filter(e -> e.getValue() == null || e.getValue().isBlank())
                .map(Map.Entry::getKey)
                .toList();
        assertTrue(empty.isEmpty(), "ALLOWLIST 条目缺少理由: " + empty);
    }

    /**
     * 反向验证：返回 {@code String} 的裸 controller 必须被规则咬住（否则规则形同虚设）。
     * 探针类是 test 类，不会被主规则的 main-classes 扫描波及。
     */
    @Test
    void rogueStringControllerMustBeFlagged() {
        com.tngtech.archunit.core.domain.JavaClasses rogue =
                new ClassFileImporter().importClasses(RogueStringController.class);
        List<String> violations = violationsOf(rogue);
        assertTrue(violations.stream().anyMatch(v -> v.contains("RogueStringController#bare")),
                "反向验证失败：返回 String 的裸端点竟未被规则咬住 —— 规则已失效。violations=" + violations);
    }

    /** 探针（仅测试内引用）：刻意违规的裸端点。 */
    @RestController
    static class RogueStringController {
        @org.springframework.web.bind.annotation.GetMapping("/rogue")
        public String bare() {
            return "not-an-envelope";
        }
    }
}
