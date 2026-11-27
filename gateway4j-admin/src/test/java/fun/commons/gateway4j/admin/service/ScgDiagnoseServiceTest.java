package fun.commons.gateway4j.admin.service;

import fun.commons.framework4j.web.ApiException;
import fun.commons.gateway4j.engine.route.filter.ScgRouteFilterSupport;
import fun.commons.gateway4j.engine.route.predicate.ScgRoutePredicateSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.ObjectProvider;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;

/**
 * S13-B3：SCG 诊断服务（scg-capabilities / scg-validate）单测。
 *
 * <p>契约要点（由本文件断言倒逼实现）：</p>
 * <ul>
 *   <li><b>capabilities</b>：supported=true 名单取自引擎支持类（单一事实源）；并上
 *       「SCG 自带但本仓不收」的工厂——supported=false + reason + alternative（熔断/
 *       限流等插件指路），无等价物的（JsonToGrpc / ReadBody / Weight 等）不带
 *       alternative。</li>
 *   <li><b>validate</b>：逐条复用引擎 {@code check}（不自研判定），顺序与入参一致；
 *       UNSUPPORTED = 名字命中不收名单（reason 必有，alternative 可无，不给 suggestion）；UNKNOWN =
 *       完全不认识（带 suggestion）；INVALID = 名字支持但参数坏（message 带原因）。
 *       单类 &gt;100 条 → 10100「一次最多校验 100 条」。</li>
 *   <li><b>degraded</b>：本 JVM 无 SCG 支持类 bean（admin-boot 排除 Reactive 依赖且未补
 *       裸 jar）→ degraded=true + 原因 + 空名单/空结果，不假装空数据是事实。</li>
 * </ul>
 *
 * <p>写法先例：RouteScgServiceTest（纯 JUnit5 + Mockito；admin 模块测试 classpath 经
 * gateway4j-engine 传递持有 spring-cloud-gateway，可真实实例化引擎支持类）。</p>
 */
class ScgDiagnoseServiceTest {

    @SuppressWarnings("unchecked")
    private final ObjectProvider<ScgRoutePredicateSupport> predicateProvider =
            Mockito.mock(ObjectProvider.class);
    @SuppressWarnings("unchecked")
    private final ObjectProvider<ScgRouteFilterSupport> filterProvider =
            Mockito.mock(ObjectProvider.class);

    private ScgDiagnoseService service;

    @BeforeEach
    void setUp() {
        when(predicateProvider.getIfAvailable()).thenReturn(new ScgRoutePredicateSupport());
        when(filterProvider.getIfAvailable()).thenReturn(new ScgRouteFilterSupport());
        service = new ScgDiagnoseService(predicateProvider, filterProvider);
    }

    // ==================== 1. capabilities ====================

    /** supported 名单 = 引擎支持类名单（supported=true、无 reason）；本仓不收名单 supported=false。 */
    @Test
    void capabilitiesIncludeEngineNamesAndNotCollectedComplement() {
        Map<String, Object> data = service.capabilities();

        assertEquals(false, data.get("degraded"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> predicates = (List<Map<String, Object>>) data.get("predicates");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> filters = (List<Map<String, Object>>) data.get("filters");

        // 引擎支持的谓词：Host = true
        Map<String, Object> host = entry(predicates, "Host");
        assertEquals(true, host.get("supported"));
        assertFalse(host.containsKey("reason"));
        // Path 是支持的（管理面写路径 = Path= 抽取进 path 字段），带可选 note 说明约束
        Map<String, Object> path = entry(predicates, "Path");
        assertEquals(true, path.get("supported"));
        assertEquals("落在路由的 path 字段：一条路由只能有一个 Path=，不支持 /a,/b 多 pattern",
                path.get("note"));
        assertFalse(path.containsKey("reason"));
        assertFalse(path.containsKey("alternative"));
        // 本仓不收的谓词：ReadBody / Weight / CloudFoundryRouteService = false
        assertNull(entry(predicates, "ReadBody").get("alternative"));
        assertNotNull(entry(predicates, "Weight"));
        assertNotNull(entry(predicates, "CloudFoundryRouteService"));

        // 引擎支持的 filter：RewritePath = true
        assertEquals(true, entry(filters, "RewritePath").get("supported"));
        // 本仓不收的 filter（事实源 = ScgRouteFilterSupport 类 javadoc「不注册」段）
        Map<String, Object> cb = entry(filters, "CircuitBreaker");
        assertEquals(false, cb.get("supported"));
        assertTrue(((String) cb.get("reason")).contains("CircuitBreakerFactory"));
        assertEquals("熔断插件（circuit-breaker）/ Sentinel插件（sentinel）", cb.get("alternative"));
        assertEquals("限流插件（rate-limiter）", entry(filters, "RequestRateLimiter").get("alternative"));
        assertEquals("缓存插件（cache，响应缓存）", entry(filters, "LocalResponseCache").get("alternative"));
        assertEquals("响应改写插件（modify-response）", entry(filters, "ModifyResponseBody").get("alternative"));
        assertEquals("OAuth2插件（oauth2）", entry(filters, "TokenRelay").get("alternative"));
        assertTrue(((String) entry(filters, "ModifyRequestBody").get("reason")).contains("RewriteFunction"));
        // 无等价物 → 不带 alternative
        assertNull(entry(filters, "JsonToGrpc").get("alternative"));
        assertNotNull(entry(filters, "RemoveJsonAttributesResponseBody"));
        assertNotNull(entry(filters, "RequestHeaderToRequestUri"));
    }

    /**
     * S13-B5：Path= 只属于谓词名单——SUPPORTED_NOTES 不能补进 filters（引擎根本没有
     * Path 过滤器，scg-validate 对过滤器 Path=/x 判 UNKNOWN，名单里却出现 supported=true
     * 的 Path = 自相矛盾）。
     */
    @Test
    void pathNoteOnlyAppliesToPredicateList() {
        Map<String, Object> data = service.capabilities();

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> predicates = (List<Map<String, Object>>) data.get("predicates");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> filters = (List<Map<String, Object>>) data.get("filters");

        Map<String, Object> pathPredicate = entry(predicates, "Path");
        assertEquals(true, pathPredicate.get("supported"));
        assertEquals("落在路由的 path 字段：一条路由只能有一个 Path=，不支持 /a,/b 多 pattern",
                pathPredicate.get("note"));
        assertTrue(filters.stream().noneMatch(row -> "Path".equals(row.get("name"))),
                "filters 名单不得含 Path（引擎无此过滤器工厂）: "
                        + filters.stream().map(row -> row.get("name")).toList());
    }

    // ==================== 2. validate ====================

    /** 四种状态 + 顺序与入参一致 + kind 标注（Path= 单 pattern 合法 = OK；filter UNSUPPORTED）。 */
    @Test
    void validateCoversOkUnknownInvalidUnsupportedInRequestOrder() {
        ScgDiagnoseService.ValidateRequest request = new ScgDiagnoseService.ValidateRequest(
                List.of("Method=GET", "Cookie=session", "Hst=**.example.com", "Path=/api/**"),
                List.of("RewritePath=/a/(?<s>.*), /$\\{s}", "CircuitBreaker=cb", "JsonToGrpc=x"));

        Map<String, Object> data = service.validate(request);

        assertEquals(false, data.get("degraded"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> results = (List<Map<String, Object>>) data.get("results");
        assertEquals(7, results.size());

        Map<String, Object> ok = results.get(0);
        assertEquals("predicate", ok.get("kind"));
        assertEquals("Method=GET", ok.get("definition"));
        assertEquals("Method", ok.get("name"));
        assertEquals("OK", ok.get("status"));

        Map<String, Object> invalid = results.get(1);
        assertEquals("INVALID", invalid.get("status"));
        assertTrue(((String) invalid.get("message")).contains("regexp"),
                "INVALID message 带原因：" + invalid.get("message"));

        Map<String, Object> unknown = results.get(2);
        assertEquals("UNKNOWN", unknown.get("status"));
        assertEquals("Host", unknown.get("suggestion"));

        // Path= 单个合法 pattern = OK（管理面写路径的合法形态，不再判 UNSUPPORTED）
        Map<String, Object> pathOk = results.get(3);
        assertEquals("OK", pathOk.get("status"));
        assertEquals("Path", pathOk.get("name"));

        Map<String, Object> filterOk = results.get(4);
        assertEquals("filter", filterOk.get("kind"));
        assertEquals("OK", filterOk.get("status"));

        Map<String, Object> unsupported = results.get(5);
        assertEquals("UNSUPPORTED", unsupported.get("status"));
        assertEquals("CircuitBreaker", unsupported.get("name"));
        assertTrue(((String) unsupported.get("alternative")).contains("熔断插件"));
        assertNull(unsupported.get("suggestion"));

        // 不收名单里没有等价物的名字（JsonToGrpc）也是 UNSUPPORTED（reason 必有，alternative 为 null）
        Map<String, Object> noAlternative = results.get(6);
        assertEquals("UNSUPPORTED", noAlternative.get("status"));
        assertEquals("JsonToGrpc", noAlternative.get("name"));
        assertNotNull(noAlternative.get("message"));
        assertNull(noAlternative.get("alternative"));
    }

    /** Path= 在调引擎 check 前拦截：多 pattern / 非法值 → INVALID（复用既有 Path 规则，单一事实源）。 */
    @Test
    void validatePathPredicateRulesComeFromSharedDefinitionSupport() {
        Map<String, Object> data = service.validate(new ScgDiagnoseService.ValidateRequest(
                List.of("Path=/a,/b", "Path=abc", "Path=", "Path=/a b"),
                List.of()));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> results = (List<Map<String, Object>>) data.get("results");
        assertEquals(4, results.size());
        for (Map<String, Object> row : results) {
            assertEquals("INVALID", row.get("status"), row.toString());
            assertEquals("Path", row.get("name"));
        }
        assertTrue(((String) results.get(0).get("message"))
                .contains("Path= 只支持一个路径模式（/a,/b 多模式请拆成多条路由）：/a,/b"),
                results.get(0).get("message").toString());
        assertTrue(((String) results.get(1).get("message")).contains("须以 / 开头"),
                results.get(1).get("message").toString());
        assertTrue(((String) results.get(2).get("message")).contains("不能为空"),
                results.get(2).get("message").toString());
        assertTrue(((String) results.get(3).get("message")).contains("不能含空白字符"),
                results.get(3).get("message").toString());
    }

    /** 单类超 100 条 → 10100「一次最多校验 100 条」。 */
    @Test
    void validateRejectsMoreThan100DefinitionsPerKind() {
        List<String> tooMany = new ArrayList<>();
        for (int i = 0; i < 101; i++) {
            tooMany.add("Method=GET");
        }
        ApiException error = assertThrows(ApiException.class,
                () -> service.validate(new ScgDiagnoseService.ValidateRequest(tooMany, null)));
        assertEquals(10100, error.getCode());
        assertTrue(error.getMessage().contains("一次最多校验 100 条"), error.getMessage());

        ApiException filterSide = assertThrows(ApiException.class,
                () -> service.validate(new ScgDiagnoseService.ValidateRequest(null, tooMany)));
        assertEquals(10100, filterSide.getCode());
    }

    // ==================== 3. degraded（SCG 支持类缺席） ====================

    /** SCG 支持类 bean 缺席 → degraded=true + 原因 + 空名单/空结果。 */
    @Test
    void degradesWhenScgSupportsAbsent() {
        when(predicateProvider.getIfAvailable()).thenReturn(null);
        when(filterProvider.getIfAvailable()).thenReturn(null);

        Map<String, Object> capabilities = service.capabilities();
        assertEquals(true, capabilities.get("degraded"));
        assertNotNull(capabilities.get("reason"));
        assertEquals(List.of(), capabilities.get("predicates"));
        assertEquals(List.of(), capabilities.get("filters"));

        Map<String, Object> validate = service.validate(
                new ScgDiagnoseService.ValidateRequest(List.of("Method=GET"), List.of()));
        assertEquals(true, validate.get("degraded"));
        assertEquals(List.of(), validate.get("results"));
    }

    // ==================== helpers ====================

    private static Map<String, Object> entry(List<Map<String, Object>> entries, String name) {
        return entries.stream().filter(e -> name.equals(e.get("name"))).findFirst()
                .orElseThrow(() -> new AssertionError("missing capability entry: " + name));
    }
}
