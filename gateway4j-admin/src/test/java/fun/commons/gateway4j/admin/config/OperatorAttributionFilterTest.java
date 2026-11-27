package fun.commons.gateway4j.admin.config;

import fun.commons.framework4j.accesstoken.context.TokenContext;
import fun.commons.gateway4j.admin.service.OperatorResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockFilterChain;

import java.util.Collections;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * S13-B5（V 实播打回后重构）：审计 actor 头<b>惰性注值</b>——filter 执行时登录态尚未
 * 装配（TokenContext 由 DispatcherServlet 内的 TokenInterceptor 装配，晚于一切 filter；
 * 真实 access token 的 JWT payload 也不带业务 claims），因此包装无条件、求值推迟到
 * 「审计切面读头」那一刻。防伪造：读不到登录态返回 null，不透传客户端自报的 X-User-Id。
 */
class OperatorAttributionFilterTest {

    /** 测试套件里唯一使用的 actor 头（framework4j-audit 缺省）。 */
    private static final String ACTOR_HEADER = "X-User-Id";

    @AfterEach
    void tearDown() {
        TokenContext.clear();
    }

    private static OperatorAttributionConfiguration.OperatorAttributionFilter filter() {
        return new OperatorAttributionConfiguration.OperatorAttributionFilter(
                new OperatorResolver(emptyProvider()), ACTOR_HEADER);
    }

    /** 求值发生在读头时刻，而非 filter 时刻：包装时 TokenContext 为空、之后装配 → 读到用户名。 */
    @Test
    void actorHeaderIsResolvedLazilyAtReadTime() throws Exception {
        TokenContext.clear();
        MockHttpServletRequest request = new MockHttpServletRequest();
        MockFilterChain chain = new MockFilterChain();

        filter().doFilter(request, new MockHttpServletResponse(), chain);
        HttpServletRequest downstream = (HttpServletRequest) chain.getRequest();
        assertTrue(downstream instanceof HttpServletRequestWrapper);

        // filter 已过、handler 未进（此刻 TokenContext 仍空）→ null
        assertNull(downstream.getHeader(ACTOR_HEADER), "filter 阶段登录态未装配，不得提前给值");

        // TokenInterceptor 装配登录态（等价 API：TokenContext.set）→ 审计切面读头时拿到用户名
        TokenContext.set("access", Map.of("username", "admin"));
        assertEquals("admin", downstream.getHeader(ACTOR_HEADER),
                "读头时刻（handler 内）按 TokenContext 解析出登录用户名");
    }

    /** 登录态清掉（匿名请求线程）→ 返回 null。 */
    @Test
    void actorHeaderReturnsNullAfterContextCleared() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        MockFilterChain chain = new MockFilterChain();
        filter().doFilter(request, new MockHttpServletResponse(), chain);

        TokenContext.set("access", Map.of("username", "admin"));
        assertEquals("admin", ((HttpServletRequest) chain.getRequest()).getHeader(ACTOR_HEADER));

        TokenContext.clear();
        assertNull(((HttpServletRequest) chain.getRequest()).getHeader(ACTOR_HEADER),
                "无登录态 → null（audit 落缺省 anonymous）");
    }

    /** 防伪造：原始请求自带 X-User-Id: evil 且无登录态 → 读头返回 null，不透传自报头。 */
    @Test
    void spoofedActorHeaderIsNeverPassedThrough() throws Exception {
        TokenContext.clear();
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(ACTOR_HEADER, "evil");
        MockFilterChain chain = new MockFilterChain();

        filter().doFilter(request, new MockHttpServletResponse(), chain);

        HttpServletRequest downstream = (HttpServletRequest) chain.getRequest();
        assertNull(downstream.getHeader(ACTOR_HEADER), "自报的 actor 头不得透传");
        assertTrue(downstream.getHeaders(ACTOR_HEADER).hasMoreElements() == false,
                "getHeaders 口径一致：无登录态为空枚举");
        assertFalse(Collections.list(downstream.getHeaderNames()).contains(ACTOR_HEADER),
                "getHeaderNames 口径一致：无登录态不列 actor 头");
        // 其余头不受影响
        request.addHeader("Accept-Language", "zh-CN");
        assertEquals("zh-CN", downstream.getHeader("Accept-Language"));
    }

    /** 客户端伪造 X-User-Id: evil + 真登录态 → 以登录用户名为准（鉴权身份优先）。 */
    @Test
    void authenticatedIdentityBeatsSpoofedActorHeader() throws Exception {
        TokenContext.set("access", Map.of("username", "admin"));
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(ACTOR_HEADER, "evil");
        MockFilterChain chain = new MockFilterChain();

        filter().doFilter(request, new MockHttpServletResponse(), chain);

        assertEquals("admin", ((HttpServletRequest) chain.getRequest()).getHeader(ACTOR_HEADER));
    }

    /** 其余头全透传：actor 头名之外的读写与原请求一致。 */
    @Test
    void nonActorHeadersPassThrough() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer abc");
        request.addHeader("Accept-Language", "zh-CN");
        MockFilterChain chain = new MockFilterChain();

        filter().doFilter(request, new MockHttpServletResponse(), chain);

        HttpServletRequest downstream = (HttpServletRequest) chain.getRequest();
        assertEquals("Bearer abc", downstream.getHeader("Authorization"));
        assertEquals("zh-CN", downstream.getHeader("Accept-Language"));
    }

    /** 无登录态时链上对象仍是包装（无条件包装口径）。 */
    @Test
    void downstreamRequestIsAlwaysTheWrapper() throws Exception {
        TokenContext.clear();
        MockHttpServletRequest request = new MockHttpServletRequest();
        MockFilterChain chain = new MockFilterChain();

        filter().doFilter(request, new MockHttpServletResponse(), chain);

        assertTrue(chain.getRequest() instanceof HttpServletRequestWrapper,
                "无条件包装（惰性求值后不再依赖 filter 顺序）");
    }

    /** 空 provider：无 AccessTokenProperties（Bearer 自解析退化路径），TokenContext 主路不受影响。 */
    private static ObjectProvider<fun.commons.framework4j.accesstoken.config.AccessTokenProperties>
            emptyProvider() {
        return new ObjectProvider<>() {
            @Override
            public fun.commons.framework4j.accesstoken.config.AccessTokenProperties getObject(Object... args) {
                return null;
            }

            @Override
            public fun.commons.framework4j.accesstoken.config.AccessTokenProperties getObject() {
                return null;
            }

            @Override
            public fun.commons.framework4j.accesstoken.config.AccessTokenProperties getIfAvailable() {
                return null;
            }

            @Override
            public fun.commons.framework4j.accesstoken.config.AccessTokenProperties getIfUnique() {
                return null;
            }
        };
    }
}
