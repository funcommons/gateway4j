package fun.commons.gateway4j.admin.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import fun.commons.gateway4j.common.exception.BusinessException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 内置插件类型目录（S23-B4b 视图收口）：
 *
 * <ul>
 *   <li>{@code stages} 取代 {@code plugin_phase}——目录口径 = 插件在哪一段产生效果
 *       （链页徽章用）：AROUND → [PRE,POST]、只改响应 → [POST]、只在前置段 → [PRE]；</li>
 *   <li><b>漂移钉</b>：每个类型的 schema 顶层 properties 键集合与期望表逐项断言——
 *       admin 不依赖 gateway4j-plugin-builtins（无法反射比对 {@code *PluginConfig}），
 *       期望表按各内置配置类的真实键名手写（S23-B4b 逐键核对），以后 Java 配置类加键
 *       而目录没跟上时本测试红。</li>
 * </ul>
 */
class BuiltinPluginTypeServiceTest {

    private BuiltinPluginTypeService service;

    @BeforeEach
    void setUp() {
        service = new BuiltinPluginTypeService(new BuiltinPluginTypeRegistry(), new ObjectMapper());
    }

    /**
     * stages 三组清单（S23-B4b 票面口径，与内置类 {@code phase()} 对应）：
     * AROUND（前后都有）→ [PRE,POST]；只在响应段产生效果 → [POST]；其余 → [PRE]。
     */
    private static final Map<String, List<String>> EXPECTED_STAGES = Map.ofEntries(
            // [PRE,POST]（AROUND）
            Map.entry("cache", List.of("PRE", "POST")),
            Map.entry("logging", List.of("PRE", "POST")),
            Map.entry("logging-kafka", List.of("PRE", "POST")),
            Map.entry("logging-es", List.of("PRE", "POST")),
            Map.entry("metrics", List.of("PRE", "POST")),
            Map.entry("retry", List.of("PRE", "POST")),
            Map.entry("circuit-breaker", List.of("PRE", "POST")),
            // [POST]（只在响应段：转发前注册响应装饰工厂 / beforeCommit，效果在响应上）
            Map.entry("modify-response", List.of("POST")),
            Map.entry("cryptor-response", List.of("POST")),
            Map.entry("watermark", List.of("POST")),
            // [PRE]（其余全部，含 tracing / sharing：只在前置段干活）
            Map.entry("security", List.of("PRE")),
            Map.entry("basic-auth", List.of("PRE")),
            Map.entry("key-auth", List.of("PRE")),
            Map.entry("jwt", List.of("PRE")),
            Map.entry("oauth2", List.of("PRE")),
            Map.entry("sign", List.of("PRE")),
            Map.entry("rate-limiter", List.of("PRE")),
            Map.entry("sentinel", List.of("PRE")),
            Map.entry("rewrite", List.of("PRE")),
            Map.entry("redirect", List.of("PRE")),
            Map.entry("param-mapping", List.of("PRE")),
            Map.entry("context-path", List.of("PRE")),
            Map.entry("request", List.of("PRE")),
            Map.entry("tracing", List.of("PRE")),
            Map.entry("sharing", List.of("PRE")),
            Map.entry("mock", List.of("PRE")),
            Map.entry("dingtalk", List.of("PRE")),
            Map.entry("websocket", List.of("PRE")),
            Map.entry("waf", List.of("PRE")),
            Map.entry("cryptor-request", List.of("PRE")));

    /**
     * 漂移钉期望表：每个类型的 schema 顶层 properties 键集合（与 gateway4j-plugin-builtins
     * 各 {@code *PluginConfig} 的真实键名逐键对齐，S23-B4b 核对后的口径）。
     */
    private static final Map<String, Set<String>> EXPECTED_SCHEMA_KEYS;

    static {
        Map<String, Set<String>> m = new LinkedHashMap<>();
        m.put("security", Set.of("ipWhitelist", "ipBlacklist", "requiredHeaders"));
        m.put("basic-auth", Set.of("accounts"));
        m.put("key-auth", Set.of("keyName", "key"));
        m.put("jwt", Set.of("secretKey", "publicKey", "algorithm", "tokenHeader", "converter"));
        m.put("oauth2", Set.of("clientId", "clientSecret", "authorizationUri", "tokenUri",
                "redirectUri", "userInfoUri", "tokenHeader", "tokenQuery"));
        m.put("sign", Set.of("appKey", "appSecret", "delayMinutes", "algorithm", "signRequestBody",
                "appKeyHeader", "timestampHeader", "signHeader"));
        m.put("rate-limiter", Set.of("limit", "window", "dimension", "mode", "periodMs"));
        m.put("circuit-breaker", Set.of("circuitEnable", "failureRateThreshold", "waitDurationMs",
                "permittedCallsInHalfOpen", "slidingWindowSize", "minimumNumberOfCalls",
                "timeoutDurationMs", "limitForPeriod", "limitRefreshPeriodMs", "fallbackUri"));
        m.put("sentinel", Set.of("resourceMode", "flowRules", "degradeRules"));
        m.put("rewrite", Set.of("regex", "replace", "percentage"));
        m.put("redirect", Set.of("redirectURI", "httpStatusCode"));
        m.put("param-mapping", Set.of("removeParameterKeys", "replaceParameterKeys", "addParameterKeys"));
        m.put("context-path", Set.of("addPrefix", "stripPrefix", "rewriteContextPath"));
        m.put("request", Set.of("addHeaders", "replaceHeaders", "removeHeaders",
                "addQueryParams", "removeQueryParams", "addCookies", "removeCookies"));
        m.put("logging", Set.of("logRequestBody", "logResponseBody", "maxBodySize", "desensitizeRules"));
        m.put("logging-kafka", Set.of("enabled", "sampleRate", "maxBodySize",
                "bootstrapServer", "topic", "producerGroup", "compressAlg"));
        m.put("logging-es", Set.of("enabled", "sampleRate", "maxBodySize", "host", "port",
                "username", "password", "indexName", "desensitizeRules"));
        m.put("tracing", Set.of("enabled"));
        m.put("metrics", Set.of("enabled", "metricsPrefix", "logRequestCount", "logLatency", "logErrorCount"));
        m.put("cache", Set.of("ttlSeconds", "maxBodySize", "mode", "cacheKeyTemplate", "methods",
                "statusCodes", "keyHeaders", "respectCacheHeaders", "maxEntries"));
        m.put("retry", Set.of("retryCount", "strategy", "waitDurationMs", "multiplier",
                "maxWaitDurationMs", "retryStatusCodes", "failoverUpstream"));
        m.put("websocket", Set.of("upstreamUrl", "maxFrameSize", "proxyHeaders"));
        m.put("waf", Set.of("model", "permission", "statusCode"));
        m.put("modify-response", Set.of("addHeaders", "replaceHeaders", "removeHeaders",
                "statusCode", "addBodyKeys", "replaceBodyKeys", "removeBodyKeys"));
        m.put("cryptor-request", Set.of("algorithm", "secretKey", "decryptFields"));
        m.put("cryptor-response", Set.of("algorithm", "secretKey", "encryptFields"));
        m.put("sharing", Set.of("enabled"));
        m.put("mock", Set.of("statusCode", "responseContent", "contentType", "responseHeaders"));
        m.put("dingtalk", Set.of("enabled", "corpId", "appKey", "appSecret", "loginServer",
                "cookieName", "excludePaths", "excludeFileExt", "stateSecret", "stateTimeout",
                "jwtSecret", "tokenTimeout", "basePath", "logoutRedirect", "apiBaseUrl",
                "stripGatewayCookies"));
        m.put("watermark", Set.of("enabled", "org", "textTemplate", "subTextTemplate", "color",
                "width", "height", "fontSize", "rotate", "maxBodyLength", "scriptUrl",
                "sessionCookieName", "stripCsp", "blindEnabled", "blindTemplate", "blindColor",
                "blindAlpha", "blindFontSize", "blindWidth", "blindHeight", "blindRotate"));
        EXPECTED_SCHEMA_KEYS = m;
    }

    private static Map<String, List<String>> stagesByType(List<Map<String, Object>> types) {
        Map<String, List<String>> result = new TreeMap<>();
        for (Map<String, Object> t : types) {
            @SuppressWarnings("unchecked")
            List<String> stages = (List<String>) t.get("stages");
            result.put((String) t.get("plugin_id"), stages);
        }
        return result;
    }

    @Test
    void listTypesReturns20Plus() {
        List<Map<String, Object>> types = service.listTypes();
        assertTrue(types.size() >= 20);
    }

    /** S23-B4b：视图带 stages、无 plugin_phase（stages = JSON 数组）。 */
    @Test
    void viewsExposeStagesInsteadOfPhase() {
        List<Map<String, Object>> types = service.listTypes();
        assertFalse(types.isEmpty());
        for (Map<String, Object> t : types) {
            assertFalse(t.containsKey("plugin_phase"),
                    t.get("plugin_id") + " 不得再输出 plugin_phase，实际键: " + t.keySet());
            assertTrue(t.containsKey("stages"), t.get("plugin_id") + " 缺 stages 键");
            assertInstanceOf(List.class, t.get("stages"),
                    t.get("plugin_id") + " 的 stages 必须是数组");
        }
    }

    /** S23-B4b：每个类型的 stages 符合三组清单（AROUND / 只响应 / 只前置）。 */
    @Test
    void stagesMatchSingleChainCatalog() {
        Map<String, List<String>> actual = stagesByType(service.listTypes());
        assertEquals(EXPECTED_STAGES.keySet(), actual.keySet(),
                "目录类型集合与期望表必须一致（漂移钉覆盖每个类型）");
        assertEquals(EXPECTED_STAGES, actual);
    }

    /**
     * 漂移钉：schema 顶层 properties 键集合与期望表（= builtins 各配置类真实键名）
     * 逐类型断言——Java 配置类加键而目录没跟上时在此红。
     */
    @Test
    void schemaTopLevelKeysFollowJavaConfigClasses() {
        for (Map<String, Object> t : service.listTypes()) {
            String id = (String) t.get("plugin_id");
            JsonNode schema = (JsonNode) t.get("config_schema");
            assertNotNull(schema, id + " 缺 config_schema");
            assertTrue(schema.has("properties"), id + " schema 缺 properties");
            Set<String> actual = new TreeSet<>();
            schema.get("properties").fieldNames().forEachRemaining(actual::add);
            assertEquals(EXPECTED_SCHEMA_KEYS.get(id), actual,
                    id + " 的 schema 键与配置类漂移（期望按 Java 配置类逐键对齐）");
        }
        // 覆盖齐全性：期望表必须盖住目录里每个类型（新注册类型不进表即红）
        assertEquals(EXPECTED_SCHEMA_KEYS.keySet(),
                new TreeSet<>(service.listTypes().stream()
                        .map(t -> (String) t.get("plugin_id")).toList()),
                "漂移钉期望表未覆盖全部目录类型");
    }

    /** S23-B4b 具体漂移修正钉：cryptor 以 Java 为准（decryptFields / encryptFields）。 */
    @Test
    void cryptorSchemaKeysFollowJavaConfigRename() {
        JsonNode request = (JsonNode) service.getSchema("cryptor-request").get("config_schema");
        assertTrue(request.get("properties").has("decryptFields"),
                "目录应为 decryptFields（CryptorPluginConfig 真实键名）");
        assertFalse(request.get("properties").has("decryptFieldPaths"),
                "decryptFieldPaths 是旧目录漂移键，必须移除");

        JsonNode response = (JsonNode) service.getSchema("cryptor-response").get("config_schema");
        assertTrue(response.get("properties").has("encryptFields"));
        assertFalse(response.get("properties").has("encryptFieldPaths"));
    }

    /** S23-B4b 具体漂移修正钉：cache 补 S23-B3 护栏键 + modify-response 补 body/replace 键。 */
    @Test
    void cacheAndModifyResponseSchemaKeysFollowJavaConfig() {
        JsonNode cache = (JsonNode) service.getSchema("cache").get("config_schema");
        for (String key : List.of("methods", "statusCodes", "keyHeaders", "respectCacheHeaders", "maxEntries")) {
            assertTrue(cache.get("properties").has(key), "cache 缺配置类键: " + key);
        }

        JsonNode modify = (JsonNode) service.getSchema("modify-response").get("config_schema");
        for (String key : List.of("replaceHeaders", "addBodyKeys", "replaceBodyKeys", "removeBodyKeys")) {
            assertTrue(modify.get("properties").has(key), "modify-response 缺配置类键: " + key);
        }
    }

    /**
     * 类型钉（F 步补强，键集合之外的 type 轴）：Java 侧 {@code Double / Float} 的键
     * 必须 {@code number}（前端表单步进 0.01，采样率 0.1 / 退避倍数 1.5 这类小数
     * 落 {@code integer} 会被按整数口径渲染）——对应
     * CircuitBreakerPluginConfig.failureRateThreshold(Float)、RetryPluginConfig.multiplier(Double)、
     * ExternalLogConfig.sampleRate(Double，kafka/es 继承)。
     */
    @Test
    void decimalKeysDeclareNumberType() {
        Map<String, List<String>> decimalKeys = Map.of(
                "circuit-breaker", List.of("failureRateThreshold"),
                "retry", List.of("multiplier"),
                "logging-kafka", List.of("sampleRate"),
                "logging-es", List.of("sampleRate"));
        for (Map.Entry<String, List<String>> e : decimalKeys.entrySet()) {
            JsonNode props = ((JsonNode) service.getSchema(e.getKey()).get("config_schema")).get("properties");
            for (String key : e.getValue()) {
                assertEquals("number", props.get(key).path("type").asText(""),
                        e.getKey() + "." + key + " 是 Java 小数（Double/Float），schema 必须是 number");
            }
        }
    }

    /**
     * 枚举值钉：{@code en} 键的取值集合与 Java 侧实际分支一致——
     * RateLimitPlugin dimension(IP/ROUTE/兜底 global)、mode(LOCAL/DISTRIBUTED)、
     * CachePlugin mode(DISTRIBUTED 与否)、RetryPlugin strategy(FIXED/EXPONENTIAL/FAILOVER)、
     * SentinelPlugin resourceMode(ROUTE/IP)、WafPlugin model(black/mixed) 与 permission(reject/allow)。
     */
    @Test
    void enumKeysDeclareJavaBranchValues() {
        Map<String, Map<String, List<String>>> expected = Map.of(
                "rate-limiter", Map.of("dimension", List.of("IP", "ROUTE", "GLOBAL"),
                        "mode", List.of("LOCAL", "DISTRIBUTED")),
                "cache", Map.of("mode", List.of("LOCAL", "DISTRIBUTED")),
                "retry", Map.of("strategy", List.of("FIXED", "EXPONENTIAL", "FAILOVER")),
                "sentinel", Map.of("resourceMode", List.of("ROUTE", "IP")),
                "waf", Map.of("model", List.of("black", "mixed"),
                        "permission", List.of("reject", "allow")));
        for (Map.Entry<String, Map<String, List<String>>> t : expected.entrySet()) {
            JsonNode props = ((JsonNode) service.getSchema(t.getKey()).get("config_schema")).get("properties");
            for (Map.Entry<String, List<String>> e : t.getValue().entrySet()) {
                JsonNode values = props.get(e.getKey()).path("enum");
                List<String> actual = new java.util.ArrayList<>();
                values.forEach(v -> actual.add(v.asText()));
                assertEquals(e.getValue(), actual,
                        t.getKey() + "." + e.getKey() + " 的枚举值与 Java 分支漂移");
            }
        }
    }

    @Test
    void listTypesContainsSchema() {
        List<Map<String, Object>> types = service.listTypes();
        Map<String, Object> jwt = types.stream()
                .filter(t -> "jwt".equals(t.get("plugin_id")))
                .findFirst().orElseThrow();
        assertNotNull(jwt.get("config_schema"));
        assertEquals(List.of("PRE"), jwt.get("stages"));
        // D21：config_schema 必须是 JSON 对象（前端按 .properties 读），不能是字符串
        assertInstanceOf(JsonNode.class, jwt.get("config_schema"));
        JsonNode schema = (JsonNode) jwt.get("config_schema");
        assertTrue(schema.has("type"));
        assertTrue(schema.has("properties"));
    }

    @Test
    void getSchemaKnown() {
        Map<String, Object> schema = service.getSchema("rate-limiter");
        assertEquals("rate-limiter", schema.get("plugin_id"));
        assertNotNull(schema.get("config_schema"));
        assertEquals(List.of("PRE"), schema.get("stages"));
    }

    @Test
    void getSchemaUnknownThrows() {
        assertThrows(BusinessException.class, () -> service.getSchema("nope"));
    }

    @Test
    void validateConfigValid() {
        Map<String, Object> result = service.validateConfig("jwt", "{\"secretKey\":\"x\"}");
        assertEquals(true, result.get("is_valid"));
    }

    @Test
    void validateConfigInvalidJson() {
        Map<String, Object> result = service.validateConfig("jwt", "{bad json");
        assertEquals(false, result.get("is_valid"));
        assertFalse(((List<?>) result.get("errors")).isEmpty());
    }

    @Test
    void validateConfigUnknownPlugin() {
        Map<String, Object> result = service.validateConfig("nope", "{}");
        assertEquals(false, result.get("is_valid"));
    }
}
