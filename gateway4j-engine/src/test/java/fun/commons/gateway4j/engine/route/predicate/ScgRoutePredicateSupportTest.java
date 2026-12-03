package fun.commons.gateway4j.engine.route.predicate;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.cloud.gateway.handler.AsyncPredicate;
import org.springframework.cloud.gateway.support.StringToZonedDateTimeConverter;
import org.springframework.core.convert.ConversionService;
import org.springframework.core.convert.support.DefaultConversionService;
import org.springframework.http.HttpCookie;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.validation.Errors;
import org.springframework.validation.Validator;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.net.InetSocketAddress;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

import fun.commons.gateway4j.engine.route.ScgDefinitionCheck;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * S12-1：路由级 SCG 原生谓词支持。
 *
 * <p>本测试类钉住的是「语义锚」——每条都对应 gateway4j 自研 matcher 做不到或
 * 口径不同的 SCG 行为：Host 的 AntPathMatcher('.') 裸域匹配、Method 多值 +
 * 大小写敏感、Cookie 正则全串 matches、RemoteAddr CIDR、After/Before 时区偏移。</p>
 *
 * <p>失败语义分两类（主 agent 裁决）：未知谓词名 → 跳过该谓词（其余照常）；
 * 已知谓词缺必填参数/参数值非法 → 该谓词恒不匹配（对齐 SCG「路由加载失败 →
 * 不注册」）。</p>
 */
class ScgRoutePredicateSupportTest {

    /** 默认走内置绑定器（SCG ConfigurationService 不可用时的等价路径）。 */
    private final ScgRoutePredicateSupport support = new ScgRoutePredicateSupport();

    // ------------------------------------------------------------------
    // 1) Host：AntPathMatcher('.') 口径 —— **.example.com 能匹配裸域
    // ------------------------------------------------------------------
    @Test
    void hostPredicateMatchesBareDomainAndSubdomain() {
        AsyncPredicate<ServerWebExchange> predicate = support.buildPredicate("Host=**.example.com");

        assertTrue(matches(predicate, host("api.example.com")));
        // SCG AntPathMatcher('.') 口径：** 允许零段 → 裸域命中（gateway4j 旧自研口径做不到）
        assertTrue(matches(predicate, host("example.com")));
        assertTrue(matches(predicate, host("a.b.example.com")));
        assertFalse(matches(predicate, host("example.org")));
    }

    // ------------------------------------------------------------------
    // 2) Method：多值 + 大小写敏感（SCG HttpMethod 枚举口径）
    // ------------------------------------------------------------------
    @Test
    void methodPredicateSupportsMultipleValues() {
        AsyncPredicate<ServerWebExchange> predicate = support.buildPredicate("Method=GET,POST");

        assertTrue(matches(predicate, MockServerHttpRequest.get("/x")));
        assertTrue(matches(predicate, MockServerHttpRequest.post("/x")));
        assertFalse(matches(predicate, MockServerHttpRequest.method(HttpMethod.PUT, "/x")));
        assertFalse(matches(predicate, MockServerHttpRequest.method(HttpMethod.DELETE, "/x")));
    }

    // ------------------------------------------------------------------
    // 3) Cookie：正则全串 matches（不是子串 find）
    // ------------------------------------------------------------------
    @Test
    void cookiePredicateUsesFullStringRegexMatch() {
        AsyncPredicate<ServerWebExchange> predicate = support.buildPredicate("Cookie=session,^v1$");

        assertTrue(matches(predicate, MockServerHttpRequest.get("/x").cookie(new HttpCookie("session", "v1"))));
        assertFalse(matches(predicate, MockServerHttpRequest.get("/x").cookie(new HttpCookie("session", "v2"))));
        // 子串不命中：全串 matches 口径
        assertFalse(matches(predicate, MockServerHttpRequest.get("/x").cookie(new HttpCookie("session", "xv1"))));
        // cookie 名不匹配
        assertFalse(matches(predicate, MockServerHttpRequest.get("/x").cookie(new HttpCookie("other", "v1"))));
        // cookie 缺失
        assertFalse(matches(predicate, MockServerHttpRequest.get("/x")));
    }

    // ------------------------------------------------------------------
    // 4) RemoteAddr：CIDR（IpSubnetFilterRule 口径）
    // ------------------------------------------------------------------
    @Test
    void remoteAddrPredicateMatchesCidrRange() {
        AsyncPredicate<ServerWebExchange> predicate = support.buildPredicate("RemoteAddr=10.0.0.0/8");

        assertTrue(matches(predicate, MockServerHttpRequest.get("/x")
                .remoteAddress(new InetSocketAddress("10.1.2.3", 1234))));
        assertFalse(matches(predicate, MockServerHttpRequest.get("/x")
                .remoteAddress(new InetSocketAddress("192.168.1.1", 1234))));
    }

    // ------------------------------------------------------------------
    // 5) After / Before：带时区偏移的 ISO-8601 时刻边界
    // ------------------------------------------------------------------
    @Test
    void afterAndBeforePredicatesUseTimeWindow() {
        String past = offset(-1);
        String future = offset(1);

        assertTrue(matches(support.buildPredicate("After=" + past), MockServerHttpRequest.get("/x")));
        assertFalse(matches(support.buildPredicate("After=" + future), MockServerHttpRequest.get("/x")));
        assertTrue(matches(support.buildPredicate("Before=" + future), MockServerHttpRequest.get("/x")));
        assertFalse(matches(support.buildPredicate("Before=" + past), MockServerHttpRequest.get("/x")));
    }

    // ------------------------------------------------------------------
    // 6) 未知谓词 → 拒绝
    // ------------------------------------------------------------------
    @Test
    void unknownPredicateIsRejected() {
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> support.buildPredicate("Foo=bar"));
        assertTrue(error.getMessage().contains("Foo"));
    }

    // ------------------------------------------------------------------
    // 7) 格式非法（未知谓词名）→ 跳过该谓词 + 不抛异常 + 其余谓词仍生效
    // ------------------------------------------------------------------
    @Test
    void unknownPredicateIsSkippedAndOthersStillWork() {
        List<AsyncPredicate<ServerWebExchange>> predicates = support.buildPredicates(
                List.of("Foo=bar", "Method=GET"));

        assertEquals(1, predicates.size());
        assertTrue(matches(predicates.get(0), MockServerHttpRequest.get("/x")));
        assertFalse(matches(predicates.get(0), MockServerHttpRequest.method(HttpMethod.PUT, "/x")));
    }

    // ------------------------------------------------------------------
    // 7b) 已知谓词但缺必填参数 → 该谓词恒不匹配（对齐 SCG「路由加载失败 → 不注册」）
    // ------------------------------------------------------------------
    @Test
    void missingRequiredArgumentYieldsNeverMatchPredicate() {
        AsyncPredicate<ServerWebExchange> predicate = support.buildPredicate("Cookie=session");

        assertFalse(matches(predicate, MockServerHttpRequest.get("/x")
                .cookie(new HttpCookie("session", "v1"))));
        assertFalse(matches(predicate, MockServerHttpRequest.get("/x")));
    }

    @Test
    void emptyArgumentYieldsNeverMatchPredicate() {
        AsyncPredicate<ServerWebExchange> predicate = support.buildPredicate("Method=");

        assertFalse(matches(predicate, MockServerHttpRequest.get("/x")));
        assertFalse(matches(predicate, MockServerHttpRequest.post("/x")));
    }

    @Test
    void hostWithoutArgumentYieldsNeverMatchPredicate() {
        AsyncPredicate<ServerWebExchange> predicate = support.buildPredicate("Host");

        assertFalse(matches(predicate, MockServerHttpRequest.get("/x")
                .header(HttpHeaders.HOST, "api.example.com")));
    }

    @Test
    void invalidValueYieldsNeverMatchPredicate() {
        AsyncPredicate<ServerWebExchange> predicate = support.buildPredicate("After=not-a-date");

        assertFalse(matches(predicate, MockServerHttpRequest.get("/x")));
    }

    @Test
    void missingArgumentInBatchKeepsTheNeverMatchPredicate() {
        List<AsyncPredicate<ServerWebExchange>> predicates = support.buildPredicates(
                List.of("Cookie=session", "Method=GET"));

        // 缺参的谓词不被跳过，而是恒不匹配 → AND 链整体不中
        assertEquals(2, predicates.size());
        assertFalse(matches(predicates.get(0), MockServerHttpRequest.get("/x")
                .cookie(new HttpCookie("session", "v1"))));
        assertTrue(matches(predicates.get(1), MockServerHttpRequest.get("/x")));
    }

    // ------------------------------------------------------------------
    // 8) 走 SCG 自己的 ConfigurationService：语义与内置绑定器一致
    // ------------------------------------------------------------------
    @Test
    void scgConfigurationServicePathProducesTheSameSemantics() {
        ScgRoutePredicateSupport withScg = new ScgRoutePredicateSupport(newScgConfigurationService());

        AsyncPredicate<ServerWebExchange> host = withScg.buildPredicate("Host=**.example.com");
        assertTrue(matches(host, host("api.example.com")));
        assertTrue(matches(host, host("example.com")));
        assertFalse(matches(host, host("example.org")));

        AsyncPredicate<ServerWebExchange> cookie = withScg.buildPredicate("Cookie=session,^v1$");
        assertTrue(matches(cookie, MockServerHttpRequest.get("/x").cookie(new HttpCookie("session", "v1"))));
        assertFalse(matches(cookie, MockServerHttpRequest.get("/x").cookie(new HttpCookie("session", "v2"))));
    }

    // ------------------------------------------------------------------
    // S13-B3：无副作用 check（OK / UNKNOWN+建议 / UNKNOWN 无近名 / INVALID / 空白）
    // ------------------------------------------------------------------

    // ------------------------------------------------------------------
    // S13-B5：Query= 路由级谓词（SCG 4.3.1 shortcutFieldOrder=[param,regexp,predicate]，
    // 第三位 Predicate<String> 在定义串里表达不了、SCG 自己留 null，靠 Config 的
    // @AssertTrue isValid() 治理可选性）——旧启发式要求 shortcut 每位非空，导致
    // 一切 Query= 恒不匹配。修后：可选性交回 SCG Config 校验，Query= 真实生效。
    // ------------------------------------------------------------------

    /** Query=color, red → check OK；对 ?color=red true、?color=baz false（regexp 口径）。 */
    @Test
    void queryPredicateWithRegexpChecksOkAndMatchesByRegexp() {
        ScgDefinitionCheck check = support.check("Query=color, red");

        assertEquals(ScgDefinitionCheck.Status.OK, check.status(),
                "Query= 的 regexp/predicate 可选性由 SCG Config isValid 治理，不按缺参拒: "
                        + check.message());
        assertEquals("Query", check.name());
        AsyncPredicate<ServerWebExchange> predicate = support.buildPredicate("Query=color, red");
        assertTrue(matches(predicate, MockServerHttpRequest.get("/x").queryParam("color", "red")));
        assertFalse(matches(predicate, MockServerHttpRequest.get("/x").queryParam("color", "baz")));
        assertFalse(matches(predicate, MockServerHttpRequest.get("/x")));
    }

    /** Query=foo → SCG 真语义 = param 存在性匹配（isValid 允许 regexp 缺省，test() containsKey）。 */
    @Test
    void queryPredicateWithoutRegexpIsParamExistencePerScg() {
        ScgDefinitionCheck check = support.check("Query=foo");

        assertEquals(ScgDefinitionCheck.Status.OK, check.status(),
                "SCG isValid 允许 Query 只有 param（存在性匹配）: " + check.message());
        AsyncPredicate<ServerWebExchange> predicate = support.buildPredicate("Query=foo");
        assertTrue(matches(predicate, MockServerHttpRequest.get("/x").queryParam("foo", "any")));
        assertTrue(matches(predicate, MockServerHttpRequest.get("/x").queryParam("foo", "")));
        assertFalse(matches(predicate, MockServerHttpRequest.get("/x")));
    }

    /** After= 带时区偏移 + ZoneId 全写法：内置绑定器经 SCG ZonedDateTime 转换器可绑定。 */
    @Test
    void afterPredicateAcceptsFullZonedDateTimeLiteral() {
        ScgDefinitionCheck check = support.check("After=2020-01-01T00:00:00+08:00[Asia/Shanghai]");

        assertEquals(ScgDefinitionCheck.Status.OK, check.status(),
                "SCG stringToZonedDateTimeConverter 应注册进内置绑定器: " + check.message());
        AsyncPredicate<ServerWebExchange> predicate =
                support.buildPredicate("After=2020-01-01T00:00:00+08:00[Asia/Shanghai]");
        assertTrue(matches(predicate, MockServerHttpRequest.get("/x")),
                "2020 年早已过去 → 对现在时刻恒 true");
    }

    /** OK：名字在支持名单且参数齐备。 */
    @Test
    void checkReturnsOkForValidPredicate() {
        ScgDefinitionCheck check = support.check("Host=**.example.com");

        assertEquals(ScgDefinitionCheck.Status.OK, check.status());
        assertEquals("Host", check.name());
        assertNull(check.message());
        assertNull(check.suggestion());
    }

    /** UNKNOWN：名字不在名单 → suggestion 给编辑距离最近的支持名（Hst → Host）。 */
    @Test
    void checkUnknownNameSuggestsNearestSupportedName() {
        ScgDefinitionCheck check = support.check("Hst=**.example.com");

        assertEquals(ScgDefinitionCheck.Status.UNKNOWN, check.status());
        assertEquals("Hst", check.name());
        assertEquals("Host", check.suggestion());
    }

    /** UNKNOWN 无近名（距离 > 2）→ suggestion 为 null，不瞎建议。 */
    @Test
    void checkUnknownNameWithoutNearCandidateOmitsSuggestion() {
        ScgDefinitionCheck check = support.check("Zzzzzqqq=1");

        assertEquals(ScgDefinitionCheck.Status.UNKNOWN, check.status());
        assertNull(check.suggestion());
    }

    /** INVALID：已知谓词缺必填参数 → message 中文一句话带原因。 */
    @Test
    void checkInvalidWhenKnownPredicateMissesRequiredArgument() {
        ScgDefinitionCheck check = support.check("Cookie=session");

        assertEquals(ScgDefinitionCheck.Status.INVALID, check.status());
        assertEquals("Cookie", check.name());
        assertTrue(check.message().contains("regexp"),
                "message 应点出缺失字段： " + check.message());
    }

    /** INVALID：参数值非法（After=not-a-date）。 */
    @Test
    void checkInvalidWhenValueIllegal() {
        ScgDefinitionCheck check = support.check("After=not-a-date");

        assertEquals(ScgDefinitionCheck.Status.INVALID, check.status());
        assertEquals("After", check.name());
        assertNotNull(check.message());
    }

    /** 空白串 → INVALID，message 说明为空。 */
    @Test
    void checkBlankDefinitionIsInvalidWithEmptyMessage() {
        ScgDefinitionCheck check = support.check("   ");

        assertEquals(ScgDefinitionCheck.Status.INVALID, check.status());
        assertTrue(check.message().contains("空"), check.message());
    }

    /** SpEL → INVALID（fail-closed 口径与 build 一致）。 */
    @Test
    void checkInvalidWhenSpelPresent() {
        ScgDefinitionCheck check = support.check("Header=X-User,#{T(java.lang.Runtime)}");

        assertEquals(ScgDefinitionCheck.Status.INVALID, check.status());
    }

    /** check 不打 WARN、无副作用（与 buildPredicates 的 WARN 跳过日志形成对照）。 */
    @Test
    void checkDoesNotLogWarnings() {
        ch.qos.logback.classic.Logger logger = (ch.qos.logback.classic.Logger)
                org.slf4j.LoggerFactory.getLogger(ScgRoutePredicateSupport.class);
        ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> appender =
                new ch.qos.logback.core.read.ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            support.check("Cookie=session");
            support.check("Zzz=1");
            support.check("   ");
            support.check("Method=GET");
            long warnings = appender.list.stream()
                    .filter(event -> event.getLevel() == ch.qos.logback.classic.Level.WARN)
                    .count();
            assertEquals(0, warnings, "check 不得打 WARN");
        } finally {
            logger.detachAppender(appender);
        }
    }

    /** check 与 build 同判定的对照：build 的既有语义（本文件其余用例）不被 check 改写。 */
    @Test
    void checkDoesNotChangeBuildBehavior() {
        // check 跑一轮各类坏串后，buildPredicates 仍按既有语义跳过未知名、恒不匹配坏参
        support.check("Zzz=1");
        support.check("Cookie=session");
        List<AsyncPredicate<ServerWebExchange>> predicates = support.buildPredicates(
                List.of("Zzz=1", "Cookie=session", "Method=GET"));
        assertEquals(2, predicates.size());
        assertFalse(matches(predicates.get(0), MockServerHttpRequest.get("/x")
                .cookie(new HttpCookie("session", "v1"))));
        assertTrue(matches(predicates.get(1), MockServerHttpRequest.get("/x")));
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private static MockServerHttpRequest.BaseBuilder<?> host(String host) {
        return MockServerHttpRequest.get("/x").header(HttpHeaders.HOST, host);
    }

    /** 当前时刻的相对偏移（小时），ISO_OFFSET_DATE_TIME 带时区偏移。 */
    private static String offset(int hours) {
        return ZonedDateTime.now().plusHours(hours).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
    }

    private static boolean matches(AsyncPredicate<ServerWebExchange> predicate,
                                    MockServerHttpRequest.BaseBuilder<?> request) {
        MockServerWebExchange exchange = MockServerWebExchange.builder(request.build()).build();
        return Boolean.TRUE.equals(Mono.from(predicate.apply(exchange)).block());
    }

    /**
     * 手工装配 SCG 自己的 ConfigurationService（生产环境由 GatewayAutoConfiguration
     * 提供）：BeanFactory 供 shortcut 归一化，转换服务补 SCG 的 ZonedDateTime 转换器。
     */
    private static org.springframework.cloud.gateway.support.ConfigurationService newScgConfigurationService() {
        DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();
        DefaultConversionService conversionService = new DefaultConversionService();
        conversionService.addConverter(new StringToZonedDateTimeConverter());
        Validator validator = new Validator() {
            @Override
            public boolean supports(Class<?> clazz) {
                return true;
            }

            @Override
            public void validate(Object target, Errors errors) {
                // no-op：必填参数由 ScgRoutePredicateSupport 的 shortcutFieldOrder 检查兜底
            }
        };
        return new org.springframework.cloud.gateway.support.ConfigurationService(
                beanFactory, () -> conversionService, () -> validator);
    }

    // ---------------- S20-B3 覆盖率补齐：diagnose 失败分支矩阵 ----------------

    @Test
    void spelAndMissingArgAndBindFailMatrix() {
        // SpEL 拒绝（fail-closed：定义串来自数据库，不接受 #{...} 求值）
        org.junit.jupiter.api.Assertions.assertEquals(
                fun.commons.gateway4j.engine.route.ScgDefinitionCheck.Status.INVALID,
                support.check("Header=X-User,#{T(java.lang.Runtime)}").status());
        // 已知名 + 空参 → MISSING_ARG（必填参数缺失）
        org.junit.jupiter.api.Assertions.assertEquals(
                fun.commons.gateway4j.engine.route.ScgDefinitionCheck.Status.INVALID,
                support.check("After=").status());
        // 已知名 + 非法值 → BIND（绑定/校验失败）
        org.junit.jupiter.api.Assertions.assertEquals(
                fun.commons.gateway4j.engine.route.ScgDefinitionCheck.Status.INVALID,
                support.check("After=not-a-date").status());
        // 语法坏（'=' 打头，名字不可恢复）→ UNKNOWN(UNPARSABLE)
        org.junit.jupiter.api.Assertions.assertEquals(
                fun.commons.gateway4j.engine.route.ScgDefinitionCheck.Status.UNKNOWN,
                support.check("=Path").status());
        // 成功路径回包谓词名
        fun.commons.gateway4j.engine.route.ScgDefinitionCheck ok = support.check("Host=**.example.com");
        org.junit.jupiter.api.Assertions.assertEquals(
                fun.commons.gateway4j.engine.route.ScgDefinitionCheck.Status.OK, ok.status());
        org.junit.jupiter.api.Assertions.assertEquals("Host", ok.name());
    }

    @Test
    void s20b3ConfigurationServiceBindingFailureFallsBackToBuiltin() {
        ScgRoutePredicateSupport withScg = new ScgRoutePredicateSupport(newScgConfigurationService());
        // CS 路径绑定失败（缺 regexp 必参）→ catch → 退回内置绑定器 → 同样 MISSING → INVALID
        org.junit.jupiter.api.Assertions.assertEquals(
                fun.commons.gateway4j.engine.route.ScgDefinitionCheck.Status.INVALID,
                withScg.check("Cookie=session").status());
    }

    @Test
    void s20b3BuildPredicatesNullAndEmptyAndBareNameRecovery() {
        assertTrue(support.buildPredicates(null).isEmpty());
        assertTrue(support.buildPredicates(List.of()).isEmpty());
        // 无 '=' 的裸名 → recoverName 走 eq<0 分支（原样返回），unknown 名单查无 → UNKNOWN
        org.junit.jupiter.api.Assertions.assertEquals(
                fun.commons.gateway4j.engine.route.ScgDefinitionCheck.Status.UNKNOWN,
                support.check("JustBareName").status());
    }

    @Test
    void s20b3ValidationProviderAbsentDegradesToBindLevelDetection() {
        // 数据面（engine 运行时）无 jakarta Validation provider → validateConfig 走
        // 「validator == null → 跳过」降级分支，缺参/非法值由 missing-arg 探测与
        // bind 失败兜底（与「无 ValidationProvider 的 SCG」一致）。本用例钉住降级
        // 路径的判定结果不变。
        org.junit.jupiter.api.Assertions.assertEquals(
                fun.commons.gateway4j.engine.route.ScgDefinitionCheck.Status.INVALID,
                support.check("Cookie=session").status());
        org.junit.jupiter.api.Assertions.assertEquals(
                fun.commons.gateway4j.engine.route.ScgDefinitionCheck.Status.OK,
                support.check("Host=**.example.com").status());
    }
}
