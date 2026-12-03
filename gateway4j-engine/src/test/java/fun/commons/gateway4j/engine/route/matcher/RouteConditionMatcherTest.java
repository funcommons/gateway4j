package fun.commons.gateway4j.engine.route.matcher;

import fun.commons.gateway4j.common.model.RouteCondition;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;

import static org.junit.jupiter.api.Assertions.*;

class RouteConditionMatcherTest {

    private RouteConditionMatcher matcher;

    @BeforeEach
    void setUp() {
        matcher = new RouteConditionMatcher();
    }

    private MockServerWebExchange exchangeWithHeader(String key, String value) {
        return MockServerWebExchange.builder(
                MockServerHttpRequest.get("/test").header(key, value).build()
        ).build();
    }

    private MockServerWebExchange exchangeWithQuery(String key, String value) {
        return MockServerWebExchange.builder(
                MockServerHttpRequest.get("/test?" + key + "=" + value).build()
        ).build();
    }

    @Test
    void headerEq() {
        RouteCondition cond = RouteCondition.builder()
                .conditionType("HEADER").operator("EQ")
                .conditionKey("X-Version").conditionValue("v2").build();
        assertTrue(matcher.match(exchangeWithHeader("X-Version", "v2"), cond));
        assertFalse(matcher.match(exchangeWithHeader("X-Version", "v1"), cond));
    }

    @Test
    void headerNe() {
        RouteCondition cond = RouteCondition.builder()
                .conditionType("HEADER").operator("NE")
                .conditionKey("X-Version").conditionValue("v2").build();
        assertTrue(matcher.match(exchangeWithHeader("X-Version", "v1"), cond));
        assertFalse(matcher.match(exchangeWithHeader("X-Version", "v2"), cond));
    }

    @Test
    void headerContains() {
        RouteCondition cond = RouteCondition.builder()
                .conditionType("HEADER").operator("CONTAINS")
                .conditionKey("X-Tag").conditionValue("beta").build();
        assertTrue(matcher.match(exchangeWithHeader("X-Tag", "alpha-beta-gamma"), cond));
        assertFalse(matcher.match(exchangeWithHeader("X-Tag", "alpha-gamma"), cond));
    }

    @Test
    void headerRegex() {
        RouteCondition cond = RouteCondition.builder()
                .conditionType("HEADER").operator("REGEX")
                .conditionKey("X-Id").conditionValue("^\\d{4}$").build();
        assertTrue(matcher.match(exchangeWithHeader("X-Id", "1234"), cond));
        assertFalse(matcher.match(exchangeWithHeader("X-Id", "abc"), cond));
    }

    @Test
    void headerExists() {
        RouteCondition cond = RouteCondition.builder()
                .conditionType("HEADER").operator("EXISTS")
                .conditionKey("X-Custom").conditionValue(null).build();
        assertTrue(matcher.match(exchangeWithHeader("X-Custom", "any"), cond));
        assertFalse(matcher.match(MockServerWebExchange.builder(
                MockServerHttpRequest.get("/test").build()).build(), cond));
    }

    @Test
    void queryEq() {
        RouteCondition cond = RouteCondition.builder()
                .conditionType("QUERY").operator("EQ")
                .conditionKey("version").conditionValue("2").build();
        assertTrue(matcher.match(exchangeWithQuery("version", "2"), cond));
        assertFalse(matcher.match(exchangeWithQuery("version", "1"), cond));
    }

    @Test
    void headerGt() {
        RouteCondition cond = RouteCondition.builder()
                .conditionType("HEADER").operator("GT")
                .conditionKey("X-Score").conditionValue("50").build();
        assertTrue(matcher.match(exchangeWithHeader("X-Score", "100"), cond));
        assertFalse(matcher.match(exchangeWithHeader("X-Score", "30"), cond));
    }

    @Test
    void headerLt() {
        RouteCondition cond = RouteCondition.builder()
                .conditionType("HEADER").operator("LT")
                .conditionKey("X-Score").conditionValue("50").build();
        assertTrue(matcher.match(exchangeWithHeader("X-Score", "30"), cond));
        assertFalse(matcher.match(exchangeWithHeader("X-Score", "100"), cond));
    }

    private MockServerWebExchange exchangeWithBody(String body) {
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.post("/test").build()
        ).build();
        exchange.getAttributes().put(
                fun.commons.gateway4j.common.constant.GatewayConstants.CACHED_REQUEST_BODY_KEY, body);
        return exchange;
    }

    @Test
    void bodyEq() {
        RouteCondition cond = RouteCondition.builder()
                .conditionType("BODY").operator("EQ")
                .conditionKey("user.role").conditionValue("admin").build();
        assertTrue(matcher.match(exchangeWithBody("{\"user\":{\"role\":\"admin\"}}"), cond));
        assertFalse(matcher.match(exchangeWithBody("{\"user\":{\"role\":\"guest\"}}"), cond));
    }

    @Test
    void bodyExists() {
        RouteCondition cond = RouteCondition.builder()
                .conditionType("BODY").operator("EXISTS")
                .conditionKey("token").build();
        assertTrue(matcher.match(exchangeWithBody("{\"token\":\"abc\"}"), cond));
        assertFalse(matcher.match(exchangeWithBody("{\"other\":1}"), cond));
    }

    @Test
    void bodyNoCacheReturnsFalse() {
        RouteCondition cond = RouteCondition.builder()
                .conditionType("BODY").operator("EQ")
                .conditionKey("x").conditionValue("1").build();
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.post("/test").build()).build();
        assertFalse(matcher.match(exchange, cond));
    }

    @Test
    void bodyJsonPathDollarPrefix() {
        RouteCondition cond = RouteCondition.builder()
                .conditionType("BODY").operator("EQ")
                .conditionKey("$.a.b").conditionValue("2").build();
        assertTrue(matcher.match(exchangeWithBody("{\"a\":{\"b\":2}}"), cond));
    }

    @Test
    void groovyTrue() {
        RouteCondition cond = RouteCondition.builder()
                .conditionType("GROOVY").operator("EQ")
                .conditionValue("headers.getFirst('X-Env') == 'prod'").build();
        assertTrue(matcher.match(exchangeWithHeader("X-Env", "prod"), cond));
        assertFalse(matcher.match(exchangeWithHeader("X-Env", "dev"), cond));
    }

    @Test
    void groovyUsesPath() {
        RouteCondition cond = RouteCondition.builder()
                .conditionType("GROOVY").operator("EQ")
                .conditionValue("path.startsWith('/test')").build();
        assertTrue(matcher.match(exchangeWithHeader("X-A", "1"), cond));
    }

    @Test
    void groovyBlankReturnsFalse() {
        RouteCondition cond = RouteCondition.builder()
                .conditionType("GROOVY").operator("EQ").conditionValue("  ").build();
        assertFalse(matcher.match(exchangeWithHeader("X-A", "1"), cond));
    }

    @Test
    void groovyErrorReturnsFalse() {
        RouteCondition cond = RouteCondition.builder()
                .conditionType("GROOVY").operator("EQ")
                .conditionValue("throw new RuntimeException('boom')").build();
        assertFalse(matcher.match(exchangeWithHeader("X-A", "1"), cond));
    }

    // ---------------- S20-B3 覆盖率补齐：键缺失分支（EXISTS=false / NE=true 语义） ----------------

    @Test
    void headerMissingExistsFalseAndOtherOperatorsFalse() {
        RouteCondition exists = RouteCondition.builder()
                .conditionType("HEADER").operator("EXISTS").conditionKey("X-Absent").build();
        assertFalse(matcher.match(exchangeWithHeader("X-Other", "1"), exists));

        RouteCondition ne = RouteCondition.builder()
                .conditionType("HEADER").operator("NE").conditionKey("X-Absent").conditionValue("v").build();
        assertTrue(matcher.match(exchangeWithHeader("X-Other", "1"), ne), "键缺失 + NE → true");

        RouteCondition eq = RouteCondition.builder()
                .conditionType("HEADER").operator("EQ").conditionKey("X-Absent").conditionValue("v").build();
        assertFalse(matcher.match(exchangeWithHeader("X-Other", "1"), eq));
    }

    @Test
    void queryMissingBranchesAlignWithHeaderSemantics() {
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/test").build()).build();

        RouteCondition exists = RouteCondition.builder()
                .conditionType("QUERY").operator("EXISTS").conditionKey("absent").build();
        assertFalse(matcher.match(exchange, exists));

        RouteCondition ne = RouteCondition.builder()
                .conditionType("QUERY").operator("NE").conditionKey("absent").conditionValue("v").build();
        assertTrue(matcher.match(exchange, ne));
    }

    @Test
    void bodyExistsAndNeNeedCachedBodyAttribute() {
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.post("/test").build()).build();
        // matchBody 从缓存 body 属性读（生产上由 body 缓存 filter 置入）
        exchange.getAttributes().put(
                fun.commons.gateway4j.common.constant.GatewayConstants.CACHED_REQUEST_BODY_KEY,
                "{\"user\":{\"role\":\"admin\"}}");

        RouteCondition exists = RouteCondition.builder()
                .conditionType("BODY").operator("EXISTS")
                .conditionKey("$.user.role").build();
        assertTrue(matcher.match(exchange, exists), "有缓存 body 且 JSON path 命中 → EXISTS true");

        RouteCondition ne = RouteCondition.builder()
                .conditionType("BODY").operator("NE")
                .conditionKey("$.user.missing").conditionValue("x").build();
        assertTrue(matcher.match(exchange, ne), "JSON path 提不到值 → NE true");

        RouteCondition neHit = RouteCondition.builder()
                .conditionType("BODY").operator("NE")
                .conditionKey("$.user.role").conditionValue("admin").build();
        assertFalse(matcher.match(exchange, neHit));
    }

    @Test
    void cookieMissingBranchAlignsWithHeaderSemantics() {
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/test").build()).build();

        RouteCondition exists = RouteCondition.builder()
                .conditionType("COOKIE").operator("EXISTS").conditionKey("session").build();
        assertFalse(matcher.match(exchange, exists));

        RouteCondition ne = RouteCondition.builder()
                .conditionType("COOKIE").operator("NE").conditionKey("session").conditionValue("v").build();
        assertTrue(matcher.match(exchange, ne));
    }

    // ---------------- S20-B3 覆盖率补齐：CIDR / 时间 / HOST pattern / Groovy 绑定 ----------------

    private MockServerWebExchange exchangeWithRemote(String ip) {
        java.net.InetSocketAddress addr = ip == null ? null
                : new java.net.InetSocketAddress(ip, 0);
        return MockServerWebExchange.builder(
                MockServerHttpRequest.get("/test").remoteAddress(addr).build()).build();
    }

    private RouteCondition remote(String value) {
        return RouteCondition.builder().conditionType("REMOTE_ADDR")
                .operator("EQ").conditionValue(value).build();
    }

    @Test
    void remoteAddrCidrVariants() {
        assertTrue(matcher.match(exchangeWithRemote("10.1.2.3"), remote("10.0.0.0/8")));
        assertFalse(matcher.match(exchangeWithRemote("11.1.2.3"), remote("10.0.0.0/8")));
        // 无斜杠 = 全长精确匹配
        assertTrue(matcher.match(exchangeWithRemote("10.1.2.3"), remote("10.1.2.3")));
        assertFalse(matcher.match(exchangeWithRemote("10.1.2.4"), remote("10.1.2.3")));
        // 余数位段掩码（/12 落在第三字节前 4 位）
        assertTrue(matcher.match(exchangeWithRemote("10.15.9.9"), remote("10.12.0.0/12")));
        assertFalse(matcher.match(exchangeWithRemote("10.16.0.1"), remote("10.12.0.0/12")));
        // IPv4/IPv6 字节数不等 → false；前缀长度越界 → false；畸形 → false
        assertFalse(matcher.match(exchangeWithRemote("10.1.2.3"), remote("::/0")));
        assertFalse(matcher.match(exchangeWithRemote("10.1.2.3"), remote("10.0.0.0/33")));
        assertFalse(matcher.match(exchangeWithRemote("10.1.2.3"), remote("not-a-cidr")));
        assertFalse(matcher.match(exchangeWithRemote("10.1.2.3"), remote("  ")));
        assertFalse(matcher.match(exchangeWithRemote(null), remote("10.0.0.0/8")));
    }

    @Test
    void timeConditionMalformedValueReturnsFalse() {
        assertFalse(matcher.match(exchangeWithHeader("X-A", "1"), RouteCondition.builder()
                .conditionType("AFTER").operator("EQ").conditionValue("not-a-time").build()));
        assertFalse(matcher.match(exchangeWithHeader("X-A", "1"), RouteCondition.builder()
                .conditionType("BEFORE").operator("EQ").conditionValue(" ").build()));
        assertFalse(matcher.match(exchangeWithHeader("X-A", "1"), RouteCondition.builder()
                .conditionType("BETWEEN").operator("EQ").conditionValue("bad,bad").build()));
    }

    @Test
    void hostPatternDoubleStarLastAndNonLast() {
        RouteCondition last = RouteCondition.builder()
                .conditionType("HOST").operator("EQ").conditionValue("**").build();
        assertTrue(matcher.match(exchangeWithHeader("Host", "anything.example"), last), "** 结尾匹配任意主机（含多点）");

        RouteCondition nonLast = RouteCondition.builder()
                .conditionType("HOST").operator("EQ").conditionValue("**.example.com").build();
        assertTrue(matcher.match(exchangeWithHeader("Host", "a.b.example.com"), nonLast), "** 非结尾匹配多层子域");
        assertTrue(matcher.match(exchangeWithHeader("Host", "x.example.com"), nonLast), "** 非结尾也匹配单层子域");
        assertFalse(matcher.match(exchangeWithHeader("Host", "a.b.example.org"), nonLast));
    }

    @Test
    void methodOperatorIsCaseInsensitiveAndGroovySeesBodyBinding() {
        assertTrue(matcher.match(exchangeWithHeader("X-A", "1"), RouteCondition.builder()
                .conditionType("METHOD").operator("EQ").conditionValue("get").build()));
        assertFalse(matcher.match(exchangeWithHeader("X-A", "1"), RouteCondition.builder()
                .conditionType("METHOD").operator("NE").conditionValue("GET").build()));

        MockServerWebExchange exchange = exchangeWithHeader("X-A", "1");
        exchange.getAttributes().put(
                fun.commons.gateway4j.common.constant.GatewayConstants.CACHED_REQUEST_BODY_KEY,
                "{\"k\":\"v\"}");
        assertTrue(matcher.match(exchange, RouteCondition.builder()
                .conditionType("GROOVY").operator("EQ")
                .conditionValue("body.contains('v') && queryParams.isEmpty() && headers.getFirst('X-A') == '1'").build()));
    }

    // ---------------- S20-B3 补：null 键值 / 非数值比较回退 / ISO 时间 ----------------

    @Test
    void bodyConditionWithNullKeyYieldsNoMatchOnEq() {
        MockServerWebExchange exchange = exchangeWithBody("{\"a\":1}");
        RouteCondition nullKey = RouteCondition.builder()
                .conditionType("BODY").operator("EQ").conditionValue("1").build();
        assertFalse(matcher.match(exchange, nullKey), "conditionKey 缺失 → 提不到值 → EQ false");
    }

    @Test
    void methodConditionWithNullValueFallsBackToNullExpected() {
        RouteCondition cond = RouteCondition.builder()
                .conditionType("METHOD").operator("EQ").build();
        assertFalse(matcher.match(exchangeWithHeader("X-A", "1"), cond));
        RouteCondition ne = RouteCondition.builder()
                .conditionType("METHOD").operator("NE").build();
        assertTrue(matcher.match(exchangeWithHeader("X-A", "1"), ne), "null expected → NE true");
    }

    @Test
    void gtLtWithNonNumericOperandsFallBackToLexicalCompare() {
        RouteCondition gt = RouteCondition.builder()
                .conditionType("HEADER").operator("GT").conditionKey("X-W").conditionValue("beta").build();
        assertFalse(matcher.match(exchangeWithHeader("X-W", "alpha"), gt), "字典序 alpha<beta → GT false");
        RouteCondition lt = RouteCondition.builder()
                .conditionType("HEADER").operator("LT").conditionKey("X-W").conditionValue("beta").build();
        assertTrue(matcher.match(exchangeWithHeader("X-W", "alpha"), lt), "字典序 alpha<beta → LT true");
    }

    @Test
    void betweenAndAfterAcceptIsoInstantForms() {
        assertTrue(matcher.match(exchangeWithHeader("X-A", "1"), RouteCondition.builder()
                .conditionType("AFTER").operator("EQ")
                .conditionValue("2020-01-01T00:00:00Z").build()), "Instant.parse 回退分支");
        assertFalse(matcher.match(exchangeWithHeader("X-A", "1"), RouteCondition.builder()
                .conditionType("BETWEEN").operator("EQ")
                .conditionValue("2020-01-01T00:00:00Z,2021-01-01T00:00:00Z").build()), "已过区间 → BETWEEN false");
    }
}
