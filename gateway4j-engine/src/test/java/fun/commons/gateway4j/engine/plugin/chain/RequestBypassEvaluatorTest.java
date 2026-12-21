package fun.commons.gateway4j.engine.plugin.chain;

import fun.commons.gateway4j.plugin.api.AbstractGatewayPlugin;
import fun.commons.gateway4j.plugin.api.PluginChain;
import fun.commons.gateway4j.plugin.api.PluginConfig;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpCookie;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.net.InetSocketAddress;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RequestBypassEvaluatorTest {

    @Test
    void urlAndMethodAndHeaderWithAndLogic() {
        String cfg = """
                {
                  "bypassRules": [
                    {
                      "name": "支付回调放行",
                      "enabled": true,
                      "target": "pay.example.com",
                      "logic": "AND",
                      "conditions": [
                        {"type": "URL", "operator": "PREFIX", "value": "/api/pay/callback/"},
                        {"type": "METHOD", "operator": "IN", "value": "POST"},
                        {"type": "HEADER", "key": "X-Sign", "operator": "EXISTS"}
                      ]
                    }
                  ]
                }
                """;
        List<BypassRule> rules = RequestBypassEvaluator.parseEnabledRules(cfg);
        assertEquals(1, rules.size());

        MockServerWebExchange hit = MockServerWebExchange.from(
                MockServerHttpRequest.post("http://pay.example.com/api/pay/callback/alipay")
                        .header("Host", "pay.example.com")
                        .header("X-Sign", "abc")
                        .build());
        assertTrue(RequestBypassEvaluator.shouldBypass(hit, rules));

        // 缺 Header 不放行
        MockServerWebExchange missHeader = MockServerWebExchange.from(
                MockServerHttpRequest.post("http://pay.example.com/api/pay/callback/alipay")
                        .header("Host", "pay.example.com")
                        .build());
        assertFalse(RequestBypassEvaluator.shouldBypass(missHeader, rules));

        // 域名不匹配不放行
        MockServerWebExchange missHost = MockServerWebExchange.from(
                MockServerHttpRequest.post("http://other.example.com/api/pay/callback/alipay")
                        .header("Host", "other.example.com")
                        .header("X-Sign", "abc")
                        .build());
        assertFalse(RequestBypassEvaluator.shouldBypass(missHost, rules));
    }

    @Test
    void urlExtAntRegexQueryCookieClientIpAndSpel() {
        String cfg = """
                {
                  "bypassRules": [
                    {
                      "name": "静态资源",
                      "enabled": true,
                      "logic": "OR",
                      "conditions": [
                        {"type": "URL", "operator": "EXT", "value": ".js,.css,.png"},
                        {"type": "URL", "operator": "ANT", "value": "/public/**"},
                        {"type": "QUERY", "key": "preview", "operator": "EQ", "value": "1"},
                        {"type": "COOKIE", "key": "bypass", "operator": "EQ", "value": "yes"},
                        {"type": "CLIENT_IP", "operator": "CIDR", "value": "10.0.0.0/8"},
                        {"type": "SPEL", "script": "#method == 'HEAD' && #header['X-Probe'] == 'k8s'"}
                      ]
                    }
                  ]
                }
                """;
        List<BypassRule> rules = RequestBypassEvaluator.parseEnabledRules(cfg);

        assertTrue(RequestBypassEvaluator.shouldBypass(MockServerWebExchange.from(
                MockServerHttpRequest.get("http://a.com/assets/app.js").build()), rules));
        assertTrue(RequestBypassEvaluator.shouldBypass(MockServerWebExchange.from(
                MockServerHttpRequest.get("http://a.com/public/v1/doc").build()), rules));
        assertTrue(RequestBypassEvaluator.shouldBypass(MockServerWebExchange.from(
                MockServerHttpRequest.get("http://a.com/page?preview=1").build()), rules));
        assertTrue(RequestBypassEvaluator.shouldBypass(MockServerWebExchange.from(
                MockServerHttpRequest.get("http://a.com/page").cookie(new HttpCookie("bypass", "yes")).build()), rules));
        assertTrue(RequestBypassEvaluator.shouldBypass(MockServerWebExchange.from(
                MockServerHttpRequest.get("http://a.com/page").remoteAddress(new InetSocketAddress("10.2.3.4", 1234)).build()), rules));
        assertTrue(RequestBypassEvaluator.shouldBypass(MockServerWebExchange.from(
                MockServerHttpRequest.head("http://a.com/health").header("X-Probe", "k8s").build()), rules));
        assertFalse(RequestBypassEvaluator.shouldBypass(MockServerWebExchange.from(
                MockServerHttpRequest.get("http://a.com/private/api").remoteAddress(new InetSocketAddress("8.8.8.8", 80)).build()), rules));
    }

    @Test
    void groovyConditionWorksAndBlocksDangerousCalls() {
        String okCfg = """
                {
                  "bypassRules": [
                    {
                      "name": "Groovy 动态放行",
                      "enabled": true,
                      "target": "*.demo.com",
                      "logic": "AND",
                      "conditions": [
                        {"type": "GROOVY", "script": "path.startsWith('/open/') && headers['X-Token'] == 'ok'"}
                      ]
                    }
                  ]
                }
                """;
        List<BypassRule> okRules = RequestBypassEvaluator.parseEnabledRules(okCfg);
        assertTrue(RequestBypassEvaluator.shouldBypass(MockServerWebExchange.from(
                MockServerHttpRequest.get("http://app.demo.com/open/ping")
                        .header("Host", "app.demo.com")
                        .header("X-Token", "ok").build()), okRules));
        assertFalse(RequestBypassEvaluator.shouldBypass(MockServerWebExchange.from(
                MockServerHttpRequest.get("http://app.demo.com/open/ping")
                        .header("Host", "app.demo.com")
                        .header("X-Token", "bad").build()), okRules));

        // 危险脚本必须被拦截且 fail-closed 返回 false
        String evilCfg = """
                {
                  "bypassRules": [
                    {
                      "name": "恶意脚本",
                      "enabled": true,
                      "conditions": [
                        {"type": "GROOVY", "script": "Runtime.getRuntime().exec('id'); return true"}
                      ]
                    }
                  ]
                }
                """;
        List<BypassRule> evilRules = RequestBypassEvaluator.parseEnabledRules(evilCfg);
        assertFalse(RequestBypassEvaluator.shouldBypass(MockServerWebExchange.from(
                MockServerHttpRequest.get("http://app.demo.com/any").build()), evilRules));
    }

    @Test
    void configuredPluginSkipsAnyPluginButProtectsDingtalkControlPaths() {
        String cfg = """
                {
                  "bypassRules": [
                    {
                      "name": "GET 全放行",
                      "enabled": true,
                      "conditions": [{"type": "METHOD", "operator": "IN", "value": "GET"}]
                    }
                  ]
                }
                """;
        AbstractGatewayPlugin dingtalkStub = new AbstractGatewayPlugin("dingtalk", "钉钉", "PRE", 1) {
            @Override
            public Mono<Void> execute(ServerWebExchange exchange, PluginChain chain) {
                return chain.execute(exchange);
            }
        };
        ConfiguredPlugin wrapped = new ConfiguredPlugin(dingtalkStub, 1, new PluginConfig("dingtalk", cfg, 1L));

        // 普通 GET 请求被放行（skip=true）
        assertTrue(wrapped.skip(MockServerWebExchange.from(
                MockServerHttpRequest.get("http://a.com/baidu").build())));
        // 钉钉 SSO 回调路径受保护（skip=false）
        assertFalse(wrapped.skip(MockServerWebExchange.from(
                MockServerHttpRequest.get("http://a.com/_dingtalk/callback?authCode=123").build())));
        assertFalse(wrapped.skip(MockServerWebExchange.from(
                MockServerHttpRequest.get("http://a.com/_dingtalk/login?redirect=/").build())));
    }

    @Test
    void findMatchingRuleAndMatchesRuleAndParseAllRules() {
        String cfg = """
                {
                  "bypassRules": [
                    {
                      "name": "禁用规则",
                      "enabled": false,
                      "conditions": [{"type": "URL", "operator": "PREFIX", "value": "/health"}]
                    },
                    {
                      "name": "健康检查",
                      "enabled": true,
                      "conditions": [{"type": "URL", "operator": "PREFIX", "value": "/health"}]
                    },
                    {
                      "name": "静态资源",
                      "enabled": true,
                      "conditions": [{"type": "URL", "operator": "EXT", "value": ".js"}]
                    }
                  ]
                }
                """;
        List<BypassRule> allRules = RequestBypassEvaluator.parseAllRules(cfg);
        assertEquals(3, allRules.size());
        assertFalse(allRules.get(0).isEnabled());

        MockServerWebExchange healthReq = MockServerWebExchange.from(
                MockServerHttpRequest.get("http://a.com/health/live").build());

        // 禁用规则 matchesRule 返回 false
        assertFalse(RequestBypassEvaluator.matchesRule(healthReq, allRules.get(0)));
        // 启用规则 matchesRule 返回 true
        assertTrue(RequestBypassEvaluator.matchesRule(healthReq, allRules.get(1)));
        assertFalse(RequestBypassEvaluator.matchesRule(healthReq, allRules.get(2)));

        // findMatchingRule 命中第一条启用规则
        var matched = RequestBypassEvaluator.findMatchingRule(healthReq, allRules);
        assertTrue(matched.isPresent());
        assertEquals("健康检查", matched.get().getName());

        // 无命中返回 Optional.empty()
        MockServerWebExchange apiReq = MockServerWebExchange.from(
                MockServerHttpRequest.get("http://a.com/api/orders").build());
        assertTrue(RequestBypassEvaluator.findMatchingRule(apiReq, allRules).isEmpty());
    }
}
