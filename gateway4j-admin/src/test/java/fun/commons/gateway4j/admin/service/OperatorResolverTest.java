package fun.commons.gateway4j.admin.service;

import fun.commons.framework4j.accesstoken.config.AccessTokenProperties;
import fun.commons.framework4j.accesstoken.context.TokenContext;
import fun.commons.framework4j.accesstoken.util.TokenUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * S13-B5：操作人解析器——配置变更事件与审计日志的统一归因口径。
 * 登录用户名优先（TokenContext → 请求 Bearer JWT 自解析），确无登录态才 anonymous。
 */
class OperatorResolverTest {

    private static final String SECRET = "s13b5-resolver-secret";

    @AfterEach
    void tearDown() {
        TokenContext.clear();
        RequestContextHolder.resetRequestAttributes();
    }

    private OperatorResolver resolver() {
        AccessTokenProperties properties = new AccessTokenProperties();
        properties.setSecretKey(SECRET);
        return new OperatorResolver(new ObjectProvider<>() {
            @Override
            public AccessTokenProperties getObject(Object... args) {
                return properties;
            }

            @Override
            public AccessTokenProperties getObject() {
                return properties;
            }

            @Override
            public AccessTokenProperties getIfAvailable() {
                return properties;
            }

            @Override
            public AccessTokenProperties getIfUnique() {
                return properties;
            }
        });
    }

    @Test
    void noContextNoRequestYieldsAnonymous() {
        TokenContext.clear();
        assertEquals(OperatorResolver.ANONYMOUS, resolver().resolve());
    }

    /** TokenContext claims.username（@RequiresToken 端点请求线程）→ 直接归因。 */
    @Test
    void resolvesUsernameFromTokenContext() {
        TokenContext.set("access", Map.of("username", "admin"));
        assertEquals("admin", resolver().resolve());
    }

    /** TokenContext 为空 → 请求 Bearer JWT 自解析（HMAC 验签）出 username。 */
    @Test
    void resolvesUsernameFromBearerHeader() {
        TokenContext.clear();
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer " + mintToken("zhangsan"));
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));

        assertEquals("zhangsan", resolver().resolve());
    }

    /** 无 Authorization 头（开放 API HMAC / 系统调用）→ anonymous。 */
    @Test
    void requestWithoutAuthorizationYieldsAnonymous() {
        TokenContext.clear();
        RequestContextHolder.setRequestAttributes(
                new ServletRequestAttributes(new MockHttpServletRequest()));
        assertEquals(OperatorResolver.ANONYMOUS, resolver().resolve());
    }

    /** 篡改/坏 token → 验签失败归 anonymous，绝不抛出。 */
    @Test
    void tamperedTokenYieldsAnonymousWithoutThrowing() {
        TokenContext.clear();
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer " + mintToken("alice") + "tampered");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));

        assertEquals(OperatorResolver.ANONYMOUS, resolver().resolve());
    }

    /** claims 无 username（如纯机器 token）→ anonymous。 */
    @Test
    void tokenWithoutUsernameClaimYieldsAnonymous() {
        TokenContext.clear();
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer " + mintToken(null));
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));

        assertEquals(OperatorResolver.ANONYMOUS, resolver().resolve());
    }

    private static String mintToken(String username) {
        long iat = System.currentTimeMillis();
        Map<String, Object> claims = username == null
                ? Map.of("type", "BEARER")
                : Map.of("username", username, "type", "BEARER");
        return TokenUtils.createToken("BEARER", "nonce", "keyhash", "gateway4j-admin",
                iat, iat + 3600_000L, "jti", "family", claims, SECRET);
    }
}
