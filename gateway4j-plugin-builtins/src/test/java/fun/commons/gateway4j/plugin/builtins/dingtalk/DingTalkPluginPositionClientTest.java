package fun.commons.gateway4j.plugin.builtins.dingtalk;

import fun.commons.gateway4j.plugin.api.DefaultPluginContext;
import fun.commons.gateway4j.plugin.api.PluginChain;
import fun.commons.gateway4j.plugin.api.PluginConfig;
import fun.commons.gateway4j.plugin.api.PluginContext;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.lang.reflect.Field;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * S24-B5 位置模型契约：dingtalk 的位置路径 WebClient 按<b>生效配置串</b>各建一份
 * （有界池，上限 64；旧签名路径继续用 {@code webClient} 字段——既有反射注入测试的
 * 契约）；onConfigChange / onDestroy 清空位置池。回调出站经工厂缝注入死端口
 * WebClient（127.0.0.1:1 连接拒绝，不连任何真实服务）。
 */
class DingTalkPluginPositionClientTest {

    private static final String APP_KEY = "test-app-key";
    private static final String APP_SECRET = "test-app-secret";
    private static final String ORIGINAL_URL = "http://localhost/api/protected?foo=bar";
    private static final String API_ACCEPT = "application/json";

    private static final PluginChain PASS_THROUGH = exchange -> Mono.empty();

    /** 工厂缝桩：位置路径的出站客户端 = 死端口（连接拒绝，不出站到真实钉钉）。 */
    private static final class SeamPlugin extends DingTalkPlugin {
        final AtomicInteger creations = new AtomicInteger();

        @Override
        protected WebClient createWebClient() {
            creations.incrementAndGet();
            return WebClient.builder().baseUrl("http://127.0.0.1:1").build();
        }
    }

    private static int poolSize(DingTalkPlugin plugin) {
        try {
            Field f = DingTalkPlugin.class.getDeclaredField("webClients");
            f.setAccessible(true);
            return ((fun.commons.gateway4j.plugin.builtins.common.BoundedResourcePool<?>) f.get(plugin)).size();
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("缺少位置客户端池字段 webClients（S24-B5 未实现？）", e);
        }
    }

    /** 一轮「发起 → 携 authCode+state 回调」：回调以<b>位置配置</b>执行（出站走缝注入的死端口客户端）。 */
    private static void callbackRoundTrip(SeamPlugin plugin, String positionCfg) {
        MockServerWebExchange init = MockServerWebExchange.builder(
                MockServerHttpRequest.get(ORIGINAL_URL).header("Accept", API_ACCEPT).build()).build();
        StepVerifier.create(plugin.execute(init, PASS_THROUGH)).verifyComplete();
        assertEquals(HttpStatus.FOUND, init.getResponse().getStatusCode(), "发起必须 302 跳钉钉");
        String state = stateParamOf(init.getResponse().getHeaders().getFirst("Location"));
        assertNotNull(state, "发起必须发 state");

        String callbackUrl = ORIGINAL_URL + "&authCode=dt-code-1&state="
                + URLEncoder.encode(state, StandardCharsets.UTF_8);
        MockServerWebExchange callback = MockServerWebExchange.builder(
                MockServerHttpRequest.get(callbackUrl).header("Accept", API_ACCEPT).build()).build();
        // state 用同 appSecret 可验签（发起与回调同一对密钥）→ 走到出站（死端口拒绝）→ 401 JSON
        StepVerifier.create(plugin.execute(ctx(callback, positionCfg), PASS_THROUGH)).verifyComplete();
        assertEquals(HttpStatus.UNAUTHORIZED, callback.getResponse().getStatusCode(),
                "出站连接拒绝 → authFailure 401（未连任何真实服务）");
    }

    private static PluginContext ctx(MockServerWebExchange exchange, String effectiveJson) {
        return new DefaultPluginContext(exchange, new PluginConfig("p", effectiveJson, 2));
    }

    private static String stateParamOf(String location) {
        URI uri = URI.create(location);
        for (String pair : uri.getRawQuery().split("&")) {
            if (pair.startsWith("state=")) {
                return java.net.URLDecoder.decode(pair.substring("state=".length()), StandardCharsets.UTF_8);
            }
        }
        return null;
    }

    @Test
    void positionWebClientsArePooledPerEffectiveConfigAndCleared() {
        SeamPlugin plugin = new SeamPlugin();
        String definition = "{\"enabled\":true,\"appKey\":\"" + APP_KEY + "\",\"appSecret\":\"" + APP_SECRET + "\"}";
        plugin.onConfigChange(new PluginConfig("dingtalk", definition, 1));
        assertEquals(1, plugin.creations.get(), "定义配置路径（旧签名兜底字段）在 onConfigChange 建一份");

        String cfgB = "{\"enabled\":true,\"appKey\":\"" + APP_KEY + "\",\"appSecret\":\"" + APP_SECRET
                + "\",\"apiBaseUrl\":\"https://api.dingtalk.com\"}";
        String cfgC = "{\"enabled\":true,\"appKey\":\"" + APP_KEY + "\",\"appSecret\":\"" + APP_SECRET
                + "\",\"apiBaseUrl\":\"https://api.dingtalk.com/\"}";

        callbackRoundTrip(plugin, cfgB);
        assertEquals(1, poolSize(plugin), "第一份生效配置建一份位置客户端");

        callbackRoundTrip(plugin, cfgB);
        assertEquals(1, poolSize(plugin), "同一配置串复用同一客户端");
        assertEquals(2, plugin.creations.get(), "同串不得重建（1 字段 + 1 池）");

        callbackRoundTrip(plugin, cfgC);
        assertEquals(2, poolSize(plugin), "两份生效配置各建一份位置客户端");

        // onDestroy → 位置池清空（定义配置字段不动——旧签名路径语义）
        plugin.onDestroy();
        assertEquals(0, poolSize(plugin), "onDestroy 必须清空位置池");
    }

    /** 定义变更 → 位置池清空（懒重建）。 */
    @Test
    void onConfigChangeClearsPositionClientPool() {
        SeamPlugin plugin = new SeamPlugin();
        String definition = "{\"enabled\":true,\"appKey\":\"" + APP_KEY + "\",\"appSecret\":\"" + APP_SECRET + "\"}";
        plugin.onConfigChange(new PluginConfig("dingtalk", definition, 1));
        String cfgB = "{\"enabled\":true,\"appKey\":\"" + APP_KEY + "\",\"appSecret\":\"" + APP_SECRET
                + "\",\"cookieName\":\"fu-gw-token\"}";

        callbackRoundTrip(plugin, cfgB);
        assertEquals(1, poolSize(plugin));

        plugin.onConfigChange(new PluginConfig("dingtalk", definition, 2));
        assertEquals(0, poolSize(plugin), "定义变更必须清空位置池（懒重建）");
        plugin.onDestroy();
    }
}
