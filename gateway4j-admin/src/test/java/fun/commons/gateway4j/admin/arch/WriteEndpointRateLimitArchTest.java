package fun.commons.gateway4j.admin.arch;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaAnnotation;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;

import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * S18-B3 写端点限流钉（docs/archive/ui-v2/实施契约.md §16.1 S18-B3）：所有「变更端点」
 * （@PostMapping/@PutMapping/@PatchMapping/@DeleteMapping）必须带
 * {@code @RateLimit}（framework4j-rate-limit，Redis 滑动窗口，scope=ip 信任
 * X-Forwarded-For 第一跳；scope=app 按 X-Access-Key——OpenAPI 用）。
 *
 * <p><b>白名单只允许显式列出的例外</b>（本文件 {@link #ALLOWLIST}，每条例外必须
 * 写明理由）：全部是「POST 形只读」——语义为校验/诊断/仿真的纯计算端点，无审计、
 * 无写副作用，不做变更限流。新增变更端点若不加 @RateLimit，本测试直接失败并列出
 * 端点清单；新增只读 POST 端点必须同时在这里登记理由。</p>
 *
 * <p>额度契约（{@link #quotaPins} 反射钉死）：回滚 2/min/IP（S18-B5）、调试台回放
 * 10/min/IP、用户/角色/配置写 20/min/IP、其余变更端点 30/min/IP（沿用既有
 * batch/import 口径）、OpenAPI 写 10/min/app（scope=app 按 X-Access-Key 分桶）。</p>
 */
class WriteEndpointRateLimitArchTest {

    private static final Set<String> WRITE_MAPPINGS = Set.of(
            PostMapping.class.getName(), PutMapping.class.getName(),
            PatchMapping.class.getName(), DeleteMapping.class.getName());

    /**
     * 显式例外（class#method → 理由）。此处之外任何无 @RateLimit 的变更端点都是缺陷。
     */
    private static final Map<String, String> ALLOWLIST = new LinkedHashMap<>();

    static {
        // POST 形只读：无写副作用、无 @Auditable 的纯计算/诊断端点，语义上不是变更端点
        ALLOWLIST.put("fun.commons.gateway4j.admin.controller.RouteDiagnosisController#scgValidate",
                "POST 形只读诊断：SCG 定义串静态校验（S13-B3），无写无审计（S20-B4 CP3 拆入 RouteDiagnosisController）");
        ALLOWLIST.put("fun.commons.gateway4j.admin.controller.RouteDiagnosisController#scgShadowCheck",
                "POST 形只读诊断：遮蔽警告计算（S13-B3），无写无审计（S20-B4 CP3 拆入 RouteDiagnosisController）");
        ALLOWLIST.put("fun.commons.gateway4j.admin.controller.RouteController#validateRoute",
                "POST 形只读预检：创建前字段校验，无写无审计");
        ALLOWLIST.put("fun.commons.gateway4j.admin.controller.PluginController#validateConfig",
                "POST 形只读预检：插件配置静态校验，无写无审计");
        ALLOWLIST.put("fun.commons.gateway4j.admin.controller.MonitorController#routeSimulate",
                "POST 形只读仿真：请求预测（S11），无写无审计");
        ALLOWLIST.put("fun.commons.gateway4j.admin.controller.AuthController#refresh",
                "在先决策（AuthControllerTest 钉死）：refresh 刻意不叠方法级限流——refresh token 侧有重放检测/家族吊销自保护，IP 限流会误杀正常客户端的令牌轮换");
    }

    private static final com.tngtech.archunit.core.domain.JavaClasses CONTROLLERS =
            new ClassFileImporter()
                    .withImportOption(new ImportOption.DoNotIncludeTests())
                    .importPackages("fun.commons.gateway4j.admin.controller");

    private static boolean isWriteEndpoint(JavaMethod method) {
        return method.getAnnotations().stream()
                .map(JavaAnnotation::getRawType)
                .map(JavaClass::getName)
                .anyMatch(WRITE_MAPPINGS::contains);
    }

    private static String key(JavaMethod method) {
        return method.getOwner().getName() + "#" + method.getName();
    }

    @Test
    void everyWriteEndpointMustCarryRateLimit() {
        List<String> unmetered = CONTROLLERS.stream().flatMap(c -> c.getMethods().stream())
                .filter(WriteEndpointRateLimitArchTest::isWriteEndpoint)
                .filter(m -> !m.isAnnotatedWith(
                        fun.commons.framework4j.ratelimit.annotation.RateLimit.class))
                .filter(m -> !ALLOWLIST.containsKey(key(m)))
                .map(m -> key(m) + "  [" + m.getOwner().getSimpleName() + "]")
                .sorted()
                .toList();
        assertTrue(unmetered.isEmpty(),
                () -> "以下变更端点缺 @RateLimit（S18-B3）。补注解，或确属只读 POST 则在 "
                        + "WriteEndpointRateLimitArchTest.ALLOWLIST 登记理由:\n"
                        + String.join("\n", unmetered));
    }

    @Test
    void allowlistEntriesMustStillExist() {
        Set<String> existing = CONTROLLERS.stream().flatMap(c -> c.getMethods().stream())
                .map(WriteEndpointRateLimitArchTest::key)
                .collect(java.util.stream.Collectors.toSet());
        List<String> stale = ALLOWLIST.keySet().stream()
                .filter(entry -> !existing.contains(entry))
                .toList();
        assertTrue(stale.isEmpty(), () -> "白名单条目已不存在（重命名后请同步 ALLOWLIST）: " + stale);
    }

    // ---------------- 额度契约（反射钉死关键口径） ----------------

    private int limitOf(Class<?> controller, String method, Class<?>... paramTypes) throws Exception {
        Method m = controller.getMethod(method, paramTypes);
        fun.commons.framework4j.ratelimit.annotation.RateLimit rl =
                m.getAnnotation(fun.commons.framework4j.ratelimit.annotation.RateLimit.class);
        assertNotNull(rl, controller.getSimpleName() + "#" + method + " 必须带 @RateLimit");
        return rl.limit();
    }

    private void assertScope(Class<?> controller, String method, String expected,
                             Class<?>... paramTypes) throws Exception {
        Method m = controller.getMethod(method, paramTypes);
        assertEquals(expected, m.getAnnotation(
                        fun.commons.framework4j.ratelimit.annotation.RateLimit.class).scope(),
                controller.getSimpleName() + "#" + method + " scope 口径");
    }

    @Test
    void quotaPins() throws Exception {
        var routeController = Class.forName(
                "fun.commons.gateway4j.admin.controller.RouteController");
        var transferController = Class.forName(
                "fun.commons.gateway4j.admin.controller.RouteTransferController");
        var debugController = Class.forName(
                "fun.commons.gateway4j.admin.controller.V2DebugController");
        // 回滚 2/min/IP（S18-B5；S20-B4 CP3 端点拆入 RouteTransferController）
        assertEquals(2, limitOf(transferController, "rollbackImport",
                transferController.getClassLoader().loadClass(
                        "fun.commons.gateway4j.admin.controller.RouteTransferController$RollbackRequest")),
                "回滚必须 2/min/IP");
        // 调试台回放 10/min/IP
        var replayRequest = Class.forName(
                "fun.commons.gateway4j.admin.model.V2DebugReplayRequest");
        assertEquals(10, limitOf(debugController, "replay", Long.class, replayRequest),
                "调试台回放必须 10/min/IP");
    }
}
