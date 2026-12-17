package fun.commons.gateway4j.plugin.builtins.dingtalk;

import fun.commons.gateway4j.plugin.api.PluginChain;
import fun.commons.gateway4j.plugin.api.PluginConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpCookie;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class DingTalkPluginSsoTest {

    private DingTalkPlugin plugin;
    private PluginChain noopChain;

    @BeforeEach
    void setUp() {
        plugin = new DingTalkPlugin();
        String cfgJson = """
                {
                  "enabled": true,
                  "corpId": "ding-corp-1",
                  "appKey": "ding-app-key",
                  "appSecret": "super-secret-for-sso-testing-32bytes",
                  "loginServer": "https://sso.center.com"
                }
                """;
        plugin.onConfigChange(new PluginConfig("dingtalk", cfgJson, 1));
        noopChain = exchange -> Mono.empty();
    }

    @Test
    void unauthenticatedBizDomainRedirectsToLoginServer() {
        MockServerWebExchange ex = MockServerWebExchange.from(
                MockServerHttpRequest.get("https://app-a.biz1.com/dashboard?tab=1")
                        .header("Accept", "text/html").build());

        plugin.execute(ex, noopChain).block();

        assertEquals(HttpStatus.FOUND, ex.getResponse().getStatusCode());
        URI loc = ex.getResponse().getHeaders().getLocation();
        assertNotNull(loc);
        assertEquals("https://sso.center.com/_dingtalk/login?redirect="
                + URLEncoder.encode("https://app-a.biz1.com/dashboard?tab=1", StandardCharsets.UTF_8),
                loc.toString());
    }

    @Test
    void centerLoginWithoutCookieRedirectsToDingTalkWithFixedCallback() {
        String target = "https://app-a.biz1.com/dashboard";
        MockServerWebExchange ex = MockServerWebExchange.from(
                MockServerHttpRequest.get("https://sso.center.com/_dingtalk/login?redirect="
                        + URLEncoder.encode(target, StandardCharsets.UTF_8)).build());

        plugin.execute(ex, noopChain).block();

        assertEquals(HttpStatus.FOUND, ex.getResponse().getStatusCode());
        String loc = String.valueOf(ex.getResponse().getHeaders().getLocation());
        assertTrue(loc.startsWith("https://login.dingtalk.com/oauth2/auth?"));
        assertTrue(loc.contains("redirect_uri="
                + URLEncoder.encode("https://sso.center.com/_dingtalk/callback", StandardCharsets.UTF_8)));
        assertTrue(loc.contains("scope=openid%20corpid"));
        assertTrue(loc.contains("corpId=ding-corp-1"));
    }

    @Test
    void centerLoginWithValidCookieSkipsDingTalkAndIssuesLocalLoginForOtherDomain() {
        // 先构造一个合法会话 JWT（模拟已在域名 A 登录过，sso.center.com 下已有 Cookie）
        String jwt = issueValidJwt();
        String targetB = "https://app-b.biz2.com/orders";

        MockServerWebExchange centerEx = MockServerWebExchange.from(
                MockServerHttpRequest.get("https://sso.center.com/_dingtalk/login?redirect="
                        + URLEncoder.encode(targetB, StandardCharsets.UTF_8))
                        .cookie(new HttpCookie("fu-gw-token", jwt))
                        .build());

        plugin.execute(centerEx, noopChain).block();

        assertEquals(HttpStatus.FOUND, centerEx.getResponse().getStatusCode());
        String loc = String.valueOf(centerEx.getResponse().getHeaders().getLocation());
        assertTrue(loc.startsWith("https://app-b.biz2.com/_dingtalk/local-login?"), "got: " + loc);
        assertTrue(loc.contains("token=" + URLEncoder.encode(jwt, StandardCharsets.UTF_8)));

        // 业务域 B 收到 /_dingtalk/local-login → 验签 JWT → 种下 .biz2.com 根域 Cookie → 302 回原页
        MockServerWebExchange bizEx = MockServerWebExchange.from(MockServerHttpRequest.get(loc).build());
        plugin.execute(bizEx, noopChain).block();

        assertEquals(HttpStatus.FOUND, bizEx.getResponse().getStatusCode());
        assertEquals(URI.create(targetB), bizEx.getResponse().getHeaders().getLocation());
        ResponseCookie tokenCookie = bizEx.getResponse().getCookies().getFirst("fu-gw-token");
        assertNotNull(tokenCookie);
        assertEquals(jwt, tokenCookie.getValue());
        assertTrue(tokenCookie.isHttpOnly());
        assertEquals(".biz2.com", tokenCookie.getDomain());
    }

    @Test
    void localLoginRejectsForgedToken() {
        MockServerWebExchange ex = MockServerWebExchange.from(
                MockServerHttpRequest.get("https://app-b.biz2.com/_dingtalk/local-login?token=forged.jwt.value&redirect="
                        + URLEncoder.encode("https://app-b.biz2.com/home", StandardCharsets.UTF_8)).build());

        plugin.execute(ex, noopChain).block();

        assertEquals(HttpStatus.UNAUTHORIZED, ex.getResponse().getStatusCode());
        assertNull(ex.getResponse().getCookies().getFirst("fu-gw-token"));
    }

    @Test
    void resolveCookieDomainHandlesDomainsAndLocalhost() {
        assertEquals(".lhs11.com", DingTalkPlugin.resolveCookieDomain(
                MockServerWebExchange.from(MockServerHttpRequest.get("https://mt.lhs11.com/fxm").build())));
        assertNull(DingTalkPlugin.resolveCookieDomain(
                MockServerWebExchange.from(MockServerHttpRequest.get("http://localhost:9300/baidu").build())));
        assertNull(DingTalkPlugin.resolveCookieDomain(
                MockServerWebExchange.from(MockServerHttpRequest.get("http://127.0.0.1:9300/baidu").build())));
    }

    @Test
    void injectUserHeadersAddsMaskedMobileAndStripsGatewayCookiesByDefault() {
        String jwt = issueValidJwt();
        MockServerWebExchange ex = MockServerWebExchange.from(
                MockServerHttpRequest.get("https://app.biz.com/home")
                        .header("X-User-Mobile", "19999999999")
                        .header("Cookie", "fu-gw-token=" + jwt + "; fu-gw-nick=foo%7Cbar; biz_sid=xyz123")
                        .cookie(new HttpCookie("fu-gw-token", jwt))
                        .build());

        java.util.concurrent.atomic.AtomicReference<org.springframework.http.server.reactive.ServerHttpRequest> forwarded =
                new java.util.concurrent.atomic.AtomicReference<>();
        PluginChain captureChain = e -> {
            forwarded.set(e.getRequest());
            return Mono.empty();
        };

        plugin.execute(ex, captureChain).block();

        assertNotNull(forwarded.get());
        assertEquals("u1", forwarded.get().getHeaders().getFirst("X-User"));
        assertEquals("张三", forwarded.get().getHeaders().getFirst("X-User-Nick"));
        assertEquals("138****8000", forwarded.get().getHeaders().getFirst("X-User-Mobile"));
        assertEquals("biz_sid=xyz123", forwarded.get().getHeaders().getFirst("Cookie"));
    }

    @Test
    void stripGatewayCookiesFalsePreservesGatewayCookiesForUpstream() {
        plugin.onConfigChange(new PluginConfig("dingtalk", """
                {
                  "enabled": true,
                  "appKey": "ding-key",
                  "appSecret": "ding-secret-value-for-sso-test",
                  "loginServer": "https://sso.center.com",
                  "stripGatewayCookies": false
                }
                """, 1L));
        String jwt = issueValidJwt();
        MockServerWebExchange ex = MockServerWebExchange.from(
                MockServerHttpRequest.get("https://app.biz.com/home")
                        .header("Cookie", "fu-gw-token=" + jwt + "; biz_sid=xyz123")
                        .cookie(new HttpCookie("fu-gw-token", jwt))
                        .build());

        java.util.concurrent.atomic.AtomicReference<org.springframework.http.server.reactive.ServerHttpRequest> forwarded =
                new java.util.concurrent.atomic.AtomicReference<>();
        plugin.execute(ex, e -> {
            forwarded.set(e.getRequest());
            return Mono.empty();
        }).block();

        assertNotNull(forwarded.get());
        String cookieHeader = forwarded.get().getHeaders().getFirst("Cookie");
        assertNotNull(cookieHeader);
        assertTrue(cookieHeader.contains("fu-gw-token=" + jwt));
        assertTrue(cookieHeader.contains("biz_sid=xyz123"));
    }

    private String issueValidJwt() {
        try {
            var m = DingTalkPlugin.class.getDeclaredMethod("issueJwt", Map.class, DingTalkPluginConfig.class, String.class);
            m.setAccessible(true);
            var cfgField = DingTalkPlugin.class.getDeclaredField("config");
            cfgField.setAccessible(true);
            DingTalkPluginConfig cfg = (DingTalkPluginConfig) cfgField.get(plugin);
            return (String) m.invoke(plugin, Map.of("unionId", "u1", "nick", "张三", "mobile", "13800138000"), cfg, "def");
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }
}
