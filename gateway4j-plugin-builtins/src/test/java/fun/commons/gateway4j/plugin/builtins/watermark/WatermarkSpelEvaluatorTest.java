package fun.commons.gateway4j.plugin.builtins.watermark;

import org.junit.jupiter.api.Test;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

class WatermarkSpelEvaluatorTest {

    @Test
    void evaluatesHeaderVariablesAndHelpers() {
        String encodedNick = URLEncoder.encode("张三丰", StandardCharsets.UTF_8);
        MockServerHttpRequest req = MockServerHttpRequest.get("/api/order/list?env=prod")
                .header("Host", "api.example.com")
                .header("X-User", "u10086")
                .header("X-User-Nick", encodedNick)
                .header("X-Forwarded-For", "10.20.30.40, 192.168.1.1")
                .build();
        MockServerWebExchange exchange = MockServerWebExchange.from(req);
        WatermarkPluginConfig cfg = new WatermarkPluginConfig();
        cfg.setOrg("张大密");

        String main = WatermarkSpelEvaluator.evaluate(
                "#{#org}内部数据 · #{#maskName(#urlDecode(#header['x-user-nick'])) ?: '访客'}",
                exchange, cfg, "fallback");
        assertEquals("张大密内部数据 · 张*丰", main);

        String sub = WatermarkSpelEvaluator.evaluate(
                "#{#header['X-User'] ?: #clientIp} #{#query['env']} #{#crc16('u10086')}",
                exchange, cfg, "fallback");
        assertTrue(sub.startsWith("u10086 prod "));
        assertEquals(2, sub.substring(sub.lastIndexOf(' ') + 1).length());
    }

    @Test
    void fallsBackWhenHeaderMissing() {
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/baidu").header("X-Real-IP", "127.0.0.1").build());
        WatermarkPluginConfig cfg = new WatermarkPluginConfig();
        cfg.setOrg("研发部");

        String main = WatermarkSpelEvaluator.evaluate(
                "#{#org} · #{#header['X-User-Nick'] ?: '访客'}", exchange, cfg, "fallback");
        assertEquals("研发部 · 访客", main);

        String sub = WatermarkSpelEvaluator.evaluate(
                "#{#header['X-User'] ?: #clientIp}", exchange, cfg, "fallback");
        assertEquals("127.0.0.1", sub);
    }

    @Test
    void blocksStaticTypeAccessAndFallsBackSafely() {
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/").build());
        WatermarkPluginConfig cfg = new WatermarkPluginConfig();

        String result = WatermarkSpelEvaluator.evaluate(
                "#{T(java.lang.Runtime).getRuntime().exec('id')}", exchange, cfg, "SAFE_FALLBACK");
        assertEquals("SAFE_FALLBACK", result);
    }
}
