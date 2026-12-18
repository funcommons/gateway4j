package fun.commons.gateway4j.admin.service;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import fun.commons.framework4j.web.ApiException;
import fun.commons.gateway4j.common.exception.BusinessException;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * S18-B4 导入包安全（docs/archive/ui-v2/实施契约.md §16.1 S18-B4）：未知字段拒收
 * （FAIL_ON_UNKNOWN_PROPERTIES，含嵌套 RouteNode）、体积上限 2MB、可选 HMAC 签名头
 * {@code X-Package-Signature: sha256=<hex>}（密钥 {@code gateway4j.import.signing-key}，
 * 配置了就强制，未配置则 WARN 一次不强制）。
 */
class ImportPackageGuardTest {

    /** Spring 全局 mapper（与 admin-boot 注入守卫的同一颗 bean 同构），全类共用一颗。 */
    private static final ObjectMapper SPRING = springGlobalMapper();

    /** 密钥已配置口径：配置了就必须带正确签名（双参构造 = 生产 bean 形态）。 */
    private final ImportPackageGuard keyed = new ImportPackageGuard("unit-test-secret", SPRING);

    /** 密钥未配置口径：不强制签名（WARN 一次）。 */
    private final ImportPackageGuard keyless = new ImportPackageGuard("", SPRING);

    private static String hmac(String body, String key) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(
                    mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    // ---------------- 未知字段拒收 ----------------

    @Test
    void unknownTopLevelFieldIsRejected() {
        ApiException e = assertThrows(ApiException.class, () ->
                keyed.parsePackage("{\"version\":\"1.0\",\"routes\":[],\"bogus\":1}"));
        assertEquals(10100, e.getCode());
    }

    @Test
    void unknownNestedRouteNodeFieldIsRejected() {
        // 键名用全局 snake_case 契约形态（导出包即此形态），只多塞一个未知字段
        String body = """
                {"version":"1.0","routes":[
                  {"route_name":"ok_route","route_type":"BACKEND","path":"/ok",
                   "upstream_url":"http://127.0.0.1:9300","evilField":"x"}
                ]}
                """;
        ApiException e = assertThrows(ApiException.class, () -> keyed.parsePackage(body));
        assertEquals(10100, e.getCode());
        assertTrue(e.getMessage().contains("evilField"), e.getMessage());
    }

    @Test
    void unknownImportRequestFieldIsRejected() {
        ApiException e = assertThrows(ApiException.class, () -> keyed.parseImportRequest(
                "{\"data\":{\"version\":\"1.0\",\"routes\":[]},\"strategy\":\"SKIP\",\"junk\":2}"));
        assertEquals(10100, e.getCode());
    }

    /**
     * S23-B4b 导入兼容钉：行模型去相位（gw_plugin.plugin_phase 已删）后，旧工具 /
     * 第三方导出的包里 plugins[] 项多带的 {@code plugin_phase} 必须被<b>忽略</b>而不是
     * 严格拒收——其余未知字段仍整单拒收（ADR-006 口径只豁免 plugin_phase 一个键）。
     */
    @Test
    void legacyPluginPhaseInsidePluginNodeIsIgnoredNotRejected() {
        String body = """
                {"version":"1.0","exported_at":"1700000000",
                 "routes":[{"route_name":"legacy_route","route_type":"BACKEND","path":"/lg",
                            "upstream_url":"http://127.0.0.1:9300",
                            "plugins":[{"plugin_id":"jwt","plugin_phase":"PRE",
                                        "binding_config":"{}","sort_order":1}]}]}
                """;
        RoutePackage pkg = assertDoesNotThrow(() -> keyed.parsePackage(body),
                "带 plugin_phase 的旧包必须能解析（忽略该键），实际被拒收");
        assertEquals("legacy_route", pkg.routes().get(0).routeName(), "行的其它字段必须正确");
        RoutePackage.PluginNode plugin = pkg.routes().get(0).plugins().get(0);
        assertEquals("jwt", plugin.pluginId());
        assertEquals("{}", plugin.bindingConfig());
        assertEquals(1, plugin.sortOrder());

        // plugin_phase 之外的多余键仍然拒收（豁免仅此一键）
        String evil = body.replace("\"sort_order\":1}", "\"sort_order\":1,\"evil\":0}");
        ApiException e = assertThrows(ApiException.class, () -> keyed.parsePackage(evil));
        assertEquals(10100, e.getCode());
        assertTrue(e.getMessage().contains("evil"), e.getMessage());
    }

    @Test
    void validPackageAndImportRequestParse() {
        // 键名为全局 snake_case 契约形态（GET /v1/routes/export 的真实输出形态）
        String body = """
                {"version":"1.0","exported_at":"1700000000",
                 "routes":[{"route_name":"ok_route","route_type":"BACKEND","path":"/ok",
                            "upstream_url":"http://127.0.0.1:9300","sort_order":1}],
                 "environment":"prod"}
                """;
        RoutePackage pkg = keyed.parsePackage(body);
        assertEquals("1.0", pkg.version());
        assertEquals(1, pkg.routes().size());
        assertEquals("ok_route", pkg.routes().get(0).routeName());

        ImportPackageGuard.ParsedImportRequest request = keyed.parseImportRequest(
                "{\"data\":" + body + ",\"strategy\":\"SKIP\",\"target_environment\":\"prod\"}");
        assertEquals("SKIP", request.strategy());
        assertEquals("prod", request.targetEnvironment());
        assertEquals(1, request.data().routes().size());
    }

    // ---------------- 体积上限 2MB ----------------

    @Test
    void oversizedBodyIsRejectedBeforeParsing() {
        StringBuilder big = new StringBuilder("{\"routes\":[],\"pad\":\"");
        big.append("x".repeat(ImportPackageGuard.MAX_PACKAGE_BYTES));
        big.append("\"}");
        ApiException e = assertThrows(ApiException.class, () -> keyed.checkSize(big.toString()));
        assertTrue(e.getMessage().contains("体积上限"), e.getMessage());
        assertEquals(10100, e.getCode());
    }

    @Test
    void bodyWithinLimitPassesSizeCheck() {
        assertDoesNotThrow(() -> keyed.checkSize("{\"routes\":[]}"));
    }

    // ---------------- 可选 HMAC 签名 ----------------

    @Test
    void validSignaturePassesWhenKeyConfigured() {
        String body = "{\"version\":\"1.0\",\"routes\":[]}";
        assertDoesNotThrow(() -> keyed.verifySignature(body,
                "sha256=" + hmac(body, "unit-test-secret")));
    }

    /**
     * S20-B1 错误码卫生：签名拒绝不再借 PARAM_ERROR(10100)（与「前端按 message
     * 分流」耦合，且与真参数错误同码异义）→ 项目码 IMPORT_PACKAGE_SIGNATURE_DENIED(10610)。
     * message 仍含「签名」——前端 isSignatureDenied 的 message 分支在换码前继续命中。
     */
    @Test
    void wrongSignatureIsRejectedAsSignatureDenied() {
        String body = "{\"version\":\"1.0\",\"routes\":[]}";
        BusinessException e = assertThrows(BusinessException.class, () ->
                keyed.verifySignature(body, "sha256=" + hmac(body, "another-key")));
        assertEquals(10610, e.getCode());
        assertTrue(e.getMessage().contains("签名"), e.getMessage());
        assertTrue(e.getMessage().contains("篡改"), e.getMessage());
    }

    @Test
    void tamperedBodyIsRejected() {
        BusinessException e = assertThrows(BusinessException.class, () ->
                keyed.verifySignature("{\"version\":\"1.0\",\"routes\":[],\"injected\":true}",
                        "sha256=" + hmac("{\"version\":\"1.0\",\"routes\":[]}", "unit-test-secret")));
        assertEquals(10610, e.getCode());
    }

    @Test
    void missingSignatureHeaderIsRejectedWhenKeyConfigured() {
        BusinessException e = assertThrows(BusinessException.class,
                () -> keyed.verifySignature("{\"version\":\"1.0\",\"routes\":[]}", null));
        assertEquals(10610, e.getCode());
        assertTrue(e.getMessage().contains("缺少 X-Package-Signature"), e.getMessage());
    }

    @Test
    void malformedSignatureHeaderIsRejected() {
        // S20-B1：格式错/缺前缀同样落 IMPORT_PACKAGE_SIGNATURE_DENIED(10610)
        assertThrows(BusinessException.class, () ->
                keyed.verifySignature("{\"v\":1}", "not-sha256-prefixed"));
        assertThrows(BusinessException.class, () ->
                keyed.verifySignature("{\"v\":1}", "sha256=zzzz"));
    }

    @Test
    void keyNotConfiguredSkipsSignatureEnforcement() {
        // 未配置密钥：不强制（WARN 一次），有/无签名头都放行——诚实降级，不假装校验过
        assertDoesNotThrow(() -> keyless.verifySignature("{\"v\":1}", null));
        assertDoesNotThrow(() -> keyless.verifySignature("{\"v\":1}", "sha256=abc"));
    }

    // ---------------- 导出 → 导入往返（S18-B4 打回：平台自己的导出包必须过自己的守卫） ----------------

    /**
     * 构建 Spring 全局 {@link ObjectMapper}（framework4j-web WebConfig 的三个
     * Jackson2ObjectMapperBuilderCustomizer + Boot JacksonAutoConfiguration 装配，
     * 与 admin-boot 运行时注入的同一颗 bean 同构）：SNAKE_CASE 命名 + Long→String +
     * 宽松未知字段。导出接口（GET /v1/routes/export 的 RoutePackage 响应）正是它序列化的。
     */
    static ObjectMapper springGlobalMapper() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext(
                JacksonAutoConfiguration.class,
                fun.commons.framework4j.web.config.WebConfig.class)) {
            return context.getBean(ObjectMapper.class);
        }
    }

    /** 嵌套子路由 / conditions / plugins / SCG 谓词过滤器齐全的导出包（真实导出形状）。 */
    static RoutePackage fullExportPackage() {
        return new RoutePackage("1.0", 1700000000L, List.of(
                new RoutePackage.RouteNode("api_gateway", "DISPATCH", "/api/**", null, 1, "分发路由",
                        List.of(new RoutePackage.ConditionNode(
                                "HEADER", "EQUALS", "X-Tenant", "tenant_a", "payment_service", 1)),
                        List.of(new RoutePackage.PluginNode("jwt", "{\"iss\":\"gw\"}", 1)),
                        List.of(new RoutePackage.RouteNode("payment_service", "BACKEND",
                                "/api/pay/**", "http://127.0.0.1:9001", 2, null,
                                null, null, null,
                                List.of("Host=pay.example.com"), List.of("StripPrefix=1"), "{}")),
                        List.of("Host=api.example.com"), List.of(), "{}")),
                "prod");
    }

    @Test
    void exportedPackageJsonRoundTripsThroughGuard() throws Exception {
        String json = SPRING.writeValueAsString(fullExportPackage());
        // 平台导出即全局 snake_case（framework4j.web.jackson.snake-case 缺省 true）
        assertTrue(json.contains("\"route_name\""), "导出键应为 snake_case（route_name），实际: "
                + json.substring(0, Math.min(200, json.length())));
        assertTrue(json.contains("\"upstream_url\""), "导出键应为 snake_case（upstream_url）");
        assertTrue(json.contains("\"exported_at\""), "Long→String + snake_case（exported_at）");
        // S23-B4b：行模型去相位——导出包不得再出现 plugin_phase
        assertFalse(json.contains("plugin_phase"), "导出包不得含 plugin_phase: "
                + json.substring(0, Math.min(200, json.length())));

        RoutePackage reparsed = keyed.parsePackage(json);
        assertEquals("1.0", reparsed.version());
        assertEquals(1700000000L, reparsed.exportedAt(), "Long→String 序列化后必须能原样回读");
        assertEquals("prod", reparsed.environment());
        RoutePackage.RouteNode root = reparsed.routes().get(0);
        assertEquals("api_gateway", root.routeName());
        assertEquals("tenant_a", root.conditions().get(0).conditionValue());
        assertEquals("jwt", root.plugins().get(0).pluginId());
        assertEquals("payment_service", root.children().get(0).routeName());
        assertEquals("Host=pay.example.com", root.children().get(0).predicates().get(0));
    }

    @Test
    void exportedImportRequestJsonRoundTripsThroughGuard() throws Exception {
        String dataJson = SPRING.writeValueAsString(fullExportPackage());
        String requestJson = SPRING.writeValueAsString(
                java.util.Map.of("data", SPRING.readValue(dataJson, java.util.Map.class),
                        "strategy", "SKIP", "target_environment", "prod"));
        ImportPackageGuard.ParsedImportRequest request = keyed.parseImportRequest(requestJson);
        assertEquals("SKIP", request.strategy());
        assertEquals("prod", request.targetEnvironment());
        assertEquals("payment_service",
                request.data().routes().get(0).children().get(0).routeName());
    }

    @Test
    void roundTripJsonWithInjectedUnknownFieldIsStillRejected() throws Exception {
        @SuppressWarnings("unchecked")
        java.util.Map<String, Object> tampered = SPRING.readValue(
                SPRING.writeValueAsString(fullExportPackage()), java.util.Map.class);
        tampered.put("bogus_field", 1);
        ApiException e = assertThrows(ApiException.class,
                () -> keyed.parsePackage(SPRING.writeValueAsString(tampered)));
        assertEquals(10100, e.getCode());
        assertTrue(e.getMessage().contains("bogus_field"), e.getMessage());
    }

    /**
     * 契约钉（S18 打回 1）：守卫用的严格 mapper 必须跟随 Spring 全局 mapper 的命名
     * 策略（SNAKE_CASE）——防止未来又被改回裸 {@code new ObjectMapper()}（camelCase）
     * 重演「平台导出包过不了平台预检」的用户可见回归。同时钉死未知字段收紧仍然在。
     */
    @Test
    void guardMapperMustFollowSpringGlobalNaming() {
        assertEquals(SPRING.getPropertyNamingStrategy(),
                keyed.strictMapper().getPropertyNamingStrategy(),
                "守卫 mapper 命名策略必须与 Spring 全局 mapper 一致（SNAKE_CASE 导出契约）");
        assertTrue(keyed.strictMapper().getDeserializationConfig()
                        .isEnabled(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES),
                "严格解析必须在 copy 后重新收紧 FAIL_ON_UNKNOWN_PROPERTIES");
        assertFalse(SPRING.getDeserializationConfig()
                        .isEnabled(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES),
                "Spring 全局 mapper 本身是宽松未知字段（Boot/framework4j 缺省）——收紧只发生在守卫 copy 上");
    }
}
