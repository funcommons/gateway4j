package fun.commons.gateway4j.engine.route.filter;

import fun.commons.gateway4j.engine.route.ScgDefinitionCheck;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.cloud.gateway.filter.GatewayFilter;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.OrderedGatewayFilter;
import org.springframework.cloud.gateway.support.StringToZonedDateTimeConverter;
import org.springframework.core.convert.support.DefaultConversionService;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.validation.Errors;
import org.springframework.validation.Validator;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * S12-7a：路由级 SCG 原生 filter 支持。
 *
 * <p>失败语义（与 {@code ScgRoutePredicateSupport} 同构，主 agent 裁决口径）：
 * 未知 filter 名 / 语法坏 → 跳过该 filter + WARN；已知 filter 缺必填参数 /
 * 参数值非法 / 含 SpEL → 该 filter <b>恒不放行</b>（请求 503、永不转发下游）
 * + WARN。</p>
 */
class ScgRouteFilterSupportTest {

    /** 默认走内置绑定器（SCG ConfigurationService 不可用时的等价路径）。 */
    private final ScgRouteFilterSupport support = new ScgRouteFilterSupport();

    // ------------------------------------------------------------------
    // 1) AddRequestHeader：绑出 filter 且真实作用（请求头被加上）
    //    SCG 的 AddRequestHeader 是 AbstractNameValueGatewayFilterFactory
    //    （name+value @NotEmpty），apply 返回普通 GatewayFilter。
    // ------------------------------------------------------------------
    @Test
    void addRequestHeaderFilterActuallyAddsTheHeader() {
        GatewayFilter filter = support.buildFilter("AddRequestHeader=X-Foo, bar", "1");

        AtomicReference<ServerWebExchange> forwarded = new AtomicReference<>();
        MockServerWebExchange exchange = exchange(MockServerHttpRequest.get("/api/user"));
        filter.filter(exchange, chain(forwarded::set)).block();

        assertEquals("bar", forwarded.get().getRequest().getHeaders().getFirst("X-Foo"));
    }

    // ------------------------------------------------------------------
    // 1b) 批量路径复刻 SCG loadGatewayFilters：非 Ordered 的 filter 包
    //     OrderedGatewayFilter(i+1)
    // ------------------------------------------------------------------
    @Test
    void batchWrapsPlainFiltersAsOrderedLikeScg() {
        List<GatewayFilter> filters = support.buildFilters(
                List.of("AddRequestHeader=X-Foo, bar", "PreserveHostHeader"), "1");

        assertEquals(2, filters.size());
        assertTrue(filters.get(0) instanceof OrderedGatewayFilter);
        assertEquals(1, ((OrderedGatewayFilter) filters.get(0)).getOrder());
        assertTrue(filters.get(1) instanceof OrderedGatewayFilter);
        assertEquals(2, ((OrderedGatewayFilter) filters.get(1)).getOrder());
    }

    // ------------------------------------------------------------------
    // 2) RewritePath：SCG 文档原样 shortcut（正则捕获组 + $\{segment} 转义）
    // ------------------------------------------------------------------
    @Test
    void rewritePathFilterRewritesTheRequestPath() {
        GatewayFilter filter = support.buildFilter(
                "RewritePath=/red/(?<segment>.*), /$\\{segment}", "1");

        AtomicReference<ServerWebExchange> forwarded = new AtomicReference<>();
        MockServerWebExchange exchange = exchange(MockServerHttpRequest.get("/red/123"));
        filter.filter(exchange, chain(forwarded::set)).block();

        assertEquals("/123", forwarded.get().getRequest().getPath().value());
    }

    // ------------------------------------------------------------------
    // 3) 未知 filter 名 → 抛 IllegalArgumentException（调用方跳过）
    // ------------------------------------------------------------------
    @Test
    void unknownFilterIsRejected() {
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> support.buildFilter("Foo=bar", "1"));
        assertTrue(error.getMessage().contains("Foo"));
    }

    // ------------------------------------------------------------------
    // 4) 未知 filter 名 → 批量里跳过该 filter，其余照常生效
    // ------------------------------------------------------------------
    @Test
    void unknownFilterIsSkippedAndOthersStillWork() {
        List<GatewayFilter> filters = support.buildFilters(
                List.of("Foo=bar", "AddRequestHeader=X-Foo, bar"), "1");

        assertEquals(1, filters.size());
        AtomicReference<ServerWebExchange> forwarded = new AtomicReference<>();
        filters.get(0).filter(exchange(MockServerHttpRequest.get("/x")), chain(forwarded::set)).block();
        assertEquals("bar", forwarded.get().getRequest().getHeaders().getFirst("X-Foo"));
    }

    // ------------------------------------------------------------------
    // 5) 已知 filter 缺必填参数（value 缺失，@NotEmpty 违约）→ 恒不放行
    //    （对齐 SCG：绑定校验失败 → 整条路由加载失败 → 永不服务）
    // ------------------------------------------------------------------
    @Test
    void missingRequiredArgumentYieldsDenyFilter() {
        GatewayFilter filter = support.buildFilter("AddRequestHeader=X-Only-Name", "1");

        AtomicBoolean forwarded = new AtomicBoolean(false);
        MockServerWebExchange exchange = exchange(MockServerHttpRequest.get("/x"));
        filter.filter(exchange, chain(ex -> forwarded.set(true))).block();

        assertFalse(forwarded.get());
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, exchange.getResponse().getStatusCode());
    }

    // ------------------------------------------------------------------
    // 6) 已知 filter 参数值非法（SetStatus 非 3xx/合法状态码，apply 期抛）
    //    → 恒不放行
    // ------------------------------------------------------------------
    @Test
    void invalidValueYieldsDenyFilter() {
        GatewayFilter filter = support.buildFilter("SetStatus=not-a-status", "1");

        AtomicBoolean forwarded = new AtomicBoolean(false);
        MockServerWebExchange exchange = exchange(MockServerHttpRequest.get("/x"));
        filter.filter(exchange, chain(ex -> forwarded.set(true))).block();

        assertFalse(forwarded.get());
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, exchange.getResponse().getStatusCode());
    }

    // ------------------------------------------------------------------
    // 7) 无参的合法 filter（PreserveHostHeader 裸名，SCG 合法用法）→ 正常放行
    //    （与谓词不同：filter 的无参定义对部分工厂是合法的，不能按缺参拒）
    // ------------------------------------------------------------------
    @Test
    void bareKnownFilterWithoutArgsStillPasses() {
        List<GatewayFilter> filters = support.buildFilters(List.of("PreserveHostHeader"), "1");

        assertEquals(1, filters.size());
        AtomicBoolean forwarded = new AtomicBoolean(false);
        filters.get(0).filter(exchange(MockServerHttpRequest.get("/x")), chain(ex -> forwarded.set(true))).block();
        assertTrue(forwarded.get());
    }

    // ------------------------------------------------------------------
    // 8) SpEL（#{...}，定义串来自 DB）→ 拒绝 → 恒不放行（fail-closed）
    // ------------------------------------------------------------------
    @Test
    void spelExpressionIsRejected() {
        GatewayFilter filter = support.buildFilter("AddRequestHeader=X-Foo, #{T(java.lang.Runtime)}", "1");

        AtomicBoolean forwarded = new AtomicBoolean(false);
        MockServerWebExchange exchange = exchange(MockServerHttpRequest.get("/x"));
        filter.filter(exchange, chain(ex -> forwarded.set(true))).block();

        assertFalse(forwarded.get());
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, exchange.getResponse().getStatusCode());
    }

    // ------------------------------------------------------------------
    // 9) 走 SCG 自己的 ConfigurationService：语义与内置绑定器一致
    // ------------------------------------------------------------------
    @Test
    void scgConfigurationServicePathProducesTheSameSemantics() {
        ScgRouteFilterSupport withScg = new ScgRouteFilterSupport(newScgConfigurationService());

        GatewayFilter addHeader = withScg.buildFilter("AddRequestHeader=X-Foo, bar", "1");
        AtomicReference<ServerWebExchange> forwarded = new AtomicReference<>();
        addHeader.filter(exchange(MockServerHttpRequest.get("/x")), chain(forwarded::set)).block();
        assertEquals("bar", forwarded.get().getRequest().getHeaders().getFirst("X-Foo"));

        GatewayFilter strip = withScg.buildFilter("StripPrefix=1", "1");
        AtomicReference<ServerWebExchange> stripped = new AtomicReference<>();
        strip.filter(exchange(MockServerHttpRequest.get("/api/user")), chain(stripped::set)).block();
        assertEquals("/user", stripped.get().getRequest().getPath().value());
    }

    // ------------------------------------------------------------------
    // S13-B3：无副作用 check（OK / UNKNOWN+建议 / UNKNOWN 无近名 / INVALID / 空白）
    // ------------------------------------------------------------------

    // ------------------------------------------------------------------
    // S13-B5：内置绑定器缺 SCG 转换器 → AddRequestHeadersIfNotPresent=
    // （KeyValueConfig: GATHER_LIST → List<String> → KeyValue[]，需要 SCG 在
    // GatewayAutoConfiguration 注册的 KeyValueConverter）在管理端恒 INVALID
    // （Failed to bind properties under 'key-values'）。修后与网关侧（SCG
    // ConfigurationService 路径）口径一致。
    // ------------------------------------------------------------------

    /** AddRequestHeadersIfNotPresent=X-Foo:bar → check OK（SCG KeyValueConverter 已注册）。 */
    @Test
    void addRequestHeadersIfNotPresentChecksOkWithKeyValueConverter() {
        ScgDefinitionCheck check = support.check("AddRequestHeadersIfNotPresent=X-Foo:bar", "1");

        assertEquals(ScgDefinitionCheck.Status.OK, check.status(),
                "内置绑定器应注册 SCG KeyValueConverter（与 GatewayAutoConfiguration 同源）: "
                        + check.message());
        assertEquals("AddRequestHeadersIfNotPresent", check.name());
    }

    /** buildFilter 得到可执行 filter：请求无 X-Foo → 被加上；已有 X-Foo → 不覆盖。 */
    @Test
    void addRequestHeadersIfNotPresentFilterActuallyAddsWhenAbsent() {
        GatewayFilter filter = support.buildFilter("AddRequestHeadersIfNotPresent=X-Foo:bar", "1");

        AtomicReference<ServerWebExchange> forwarded = new AtomicReference<>();
        filter.filter(exchange(MockServerHttpRequest.get("/x")), chain(forwarded::set)).block();
        assertEquals("bar", forwarded.get().getRequest().getHeaders().getFirst("X-Foo"));

        AtomicReference<ServerWebExchange> kept = new AtomicReference<>();
        filter.filter(exchange(MockServerHttpRequest.get("/x").header("X-Foo", "original")),
                chain(kept::set)).block();
        assertEquals("original", kept.get().getRequest().getHeaders().getFirst("X-Foo"));
    }


    /** OK：名字在支持名单且参数齐备（含 routeId 注入路径，如 Retry）。 */
    @Test
    void checkReturnsOkForValidFilter() {
        ScgDefinitionCheck check = support.check("RewritePath=/a/(?<s>.*), /$\\{s}", "route-1");

        assertEquals(ScgDefinitionCheck.Status.OK, check.status());
        assertEquals("RewritePath", check.name());
        assertNull(check.message());
        assertNull(check.suggestion());
    }

    /** OK：无参的合法 filter（裸名，SCG 合法用法）不按缺参拒。 */
    @Test
    void checkBareKnownFilterWithoutArgsIsOk() {
        assertEquals(ScgDefinitionCheck.Status.OK, support.check("PreserveHostHeader", "1").status());
    }

    /** UNKNOWN：SCG 自带但本仓不收的名字（CircuitBreaker）在引擎侧也是 UNKNOWN。 */
    @Test
    void checkNotCollectedFactoryNameIsUnknown() {
        ScgDefinitionCheck check = support.check("CircuitBreaker=myCb", "1");

        assertEquals(ScgDefinitionCheck.Status.UNKNOWN, check.status());
        assertEquals("CircuitBreaker", check.name());
    }

    /** UNKNOWN 无近名（距离 > 2）→ suggestion 为 null。 */
    @Test
    void checkUnknownNameWithoutNearCandidateOmitsSuggestion() {
        ScgDefinitionCheck check = support.check("Zzzzzqqq=1", "1");

        assertEquals(ScgDefinitionCheck.Status.UNKNOWN, check.status());
        assertNull(check.suggestion());
    }

    /** UNKNOWN + 建议：AddRequestHeaderX 拼错 → 建议最近支持名。 */
    @Test
    void checkUnknownNameSuggestsNearestSupportedName() {
        ScgDefinitionCheck check = support.check("AddRequestHeadr=X-Foo, bar", "1");

        assertEquals(ScgDefinitionCheck.Status.UNKNOWN, check.status());
        assertEquals("AddRequestHeader", check.suggestion());
    }

    /** INVALID：已知 filter 缺必填参数（NameValueConfig 的 @NotEmpty 违约）。 */
    @Test
    void checkInvalidWhenKnownFilterMissesRequiredArgument() {
        ScgDefinitionCheck check = support.check("AddRequestHeader=X-Only-Name", "1");

        assertEquals(ScgDefinitionCheck.Status.INVALID, check.status());
        assertEquals("AddRequestHeader", check.name());
        assertTrue(check.message().contains("value"), check.message());
    }

    /** INVALID：apply 期失败（SetStatus 非 3xx/合法状态码）。 */
    @Test
    void checkInvalidWhenValueIllegalAtApplyTime() {
        ScgDefinitionCheck check = support.check("SetStatus=not-a-status", "1");

        assertEquals(ScgDefinitionCheck.Status.INVALID, check.status());
        assertEquals("SetStatus", check.name());
        assertNotNull(check.message());
    }

    /** 空白串 → INVALID，message 说明为空。 */
    @Test
    void checkBlankDefinitionIsInvalidWithEmptyMessage() {
        ScgDefinitionCheck check = support.check("   ", "1");

        assertEquals(ScgDefinitionCheck.Status.INVALID, check.status());
        assertTrue(check.message().contains("空"), check.message());
    }

    /** check 不打 WARN（对照：buildFilters 对同类坏串会各打一条 WARN）。 */
    @Test
    void checkDoesNotLogWarnings() {
        ch.qos.logback.classic.Logger logger = (ch.qos.logback.classic.Logger)
                org.slf4j.LoggerFactory.getLogger(ScgRouteFilterSupport.class);
        ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> appender =
                new ch.qos.logback.core.read.ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            support.check("AddRequestHeader=X-Only-Name", "1");
            support.check("Zzz=1", "1");
            support.check("   ", "1");
            support.check("RewritePath=/a/(?<s>.*), /$\\{s}", "1");
            long warnings = appender.list.stream()
                    .filter(event -> event.getLevel() == ch.qos.logback.classic.Level.WARN)
                    .count();
            assertEquals(0, warnings, "check 不得打 WARN");
        } finally {
            logger.detachAppender(appender);
        }
    }

    /** check 与 build 同判定的对照：跑完 check 后 build 既有语义不变。 */
    @Test
    void checkDoesNotChangeBuildBehavior() {
        support.check("Zzz=1", "1");
        support.check("AddRequestHeader=X-Only-Name", "1");
        List<GatewayFilter> filters = support.buildFilters(
                List.of("Zzz=1", "AddRequestHeader=X-Foo, bar"), "1");
        assertEquals(1, filters.size());
        AtomicReference<ServerWebExchange> forwarded = new AtomicReference<>();
        filters.get(0).filter(exchange(MockServerHttpRequest.get("/x")), chain(forwarded::set)).block();
        assertEquals("bar", forwarded.get().getRequest().getHeaders().getFirst("X-Foo"));
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private static MockServerWebExchange exchange(MockServerHttpRequest.BaseBuilder<?> request) {
        return MockServerWebExchange.builder(request.build()).build();
    }

    private static GatewayFilterChain chain(java.util.function.Consumer<ServerWebExchange> onForward) {
        return exchange -> {
            onForward.accept(exchange);
            return Mono.empty();
        };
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
                // no-op：必填参数由 ScgRouteFilterSupport 自身的 jakarta 校验兜底
            }
        };
        return new org.springframework.cloud.gateway.support.ConfigurationService(
                beanFactory, () -> conversionService, () -> validator);
    }

    // ---------------- S20-B3 覆盖率补齐：diagnose 失败分支（桩工厂精确制导） ----------------

    /** apply 期抛异常的桩工厂（DEFAULT shortcut，归一化恒等不抛）。 */
    private static org.springframework.cloud.gateway.filter.factory.GatewayFilterFactory<Object> applyThrowsStub() {
        return new org.springframework.cloud.gateway.filter.factory.AbstractGatewayFilterFactory<>() {
            @Override
            public org.springframework.cloud.gateway.filter.GatewayFilter apply(Object config) {
                throw new IllegalStateException("boom-on-apply");
            }
        };
    }

    /** apply 返回 null 的桩工厂。 */
    private static org.springframework.cloud.gateway.filter.factory.GatewayFilterFactory<Object> applyNullStub() {
        return new org.springframework.cloud.gateway.filter.factory.AbstractGatewayFilterFactory<>() {
            @Override
            public org.springframework.cloud.gateway.filter.GatewayFilter apply(Object config) {
                return null;
            }
        };
    }

    @Test
    void unparsableDefinitionWithUnknownRecoveredNameIsUnknown() {
        ScgRouteFilterSupport support = new ScgRouteFilterSupport();
        ScgDefinitionCheck check = support.check("=not-a-name", "1");
        assertEquals(ScgDefinitionCheck.Status.UNKNOWN, check.status());
    }

    @Test
    void applyThrowingFactoryYieldsInvalidWithApplyReason() {
        ScgRouteFilterSupport support = new ScgRouteFilterSupport(null,
                Map.of("BoomStub", applyThrowsStub()));
        ScgDefinitionCheck check = support.check("BoomStub=x", "1");
        assertEquals(ScgDefinitionCheck.Status.INVALID, check.status());
        assertTrue(check.message().contains("无法应用") || check.message().contains("applied"),
                "apply 期失败 → INVALID(APPLY)：" + check.message());
    }

    @Test
    void applyNullFactoryYieldsInvalidNoFilter() {
        ScgRouteFilterSupport support = new ScgRouteFilterSupport(null,
                Map.of("NullStub", applyNullStub()));
        ScgDefinitionCheck check = support.check("NullStub=x", "1");
        assertEquals(ScgDefinitionCheck.Status.INVALID, check.status());
        assertTrue(check.message().contains("未产出") || check.message().contains("filter"),
                "工厂未产出 filter → INVALID(NO_FILTER)：" + check.message());
    }

    @Test
    void customFactoryMapConstructorDrivesDiagnose() {
        ScgRouteFilterSupport support = new ScgRouteFilterSupport(null, Map.of("StubOnly", applyNullStub()));
        // 桩工厂不在默认名单里 → 默认构造器下 unknown；自定义 Map 下 known
        assertEquals(ScgDefinitionCheck.Status.UNKNOWN, new ScgRouteFilterSupport().check("StubOnly=x", "1").status());
        assertEquals(ScgDefinitionCheck.Status.INVALID, support.check("StubOnly=x", "1").status());
    }

    @Test
    void s20b3ConfigurationServiceBindingFailureFallsBackToBuiltin() {
        ScgRouteFilterSupport withScg = new ScgRouteFilterSupport(newScgConfigurationService());
        // CS 路径绑定失败（已知 filter 缺必填参）→ catch → 退回内置绑定器 → 恒不放行语义不变
        ScgDefinitionCheck check = withScg.check("AddRequestHeader=X-Name", "1");
        assertEquals(ScgDefinitionCheck.Status.INVALID, check.status());
    }

    @Test
    void s20b3BuildFiltersNullAndEmpty() {
        assertTrue(support.buildFilters(null, "1").isEmpty());
        assertTrue(support.buildFilters(List.of(), "1").isEmpty());
    }
}
