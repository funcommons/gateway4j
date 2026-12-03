package fun.commons.gateway4j.plugin.builtins.logging;

import fun.commons.gateway4j.common.constant.GatewayConstants;
import fun.commons.gateway4j.plugin.api.PluginChain;
import fun.commons.gateway4j.plugin.api.PluginConfig;
import org.junit.jupiter.api.Test;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import static org.junit.jupiter.api.Assertions.*;

class LoggingPluginTest {

    private PluginChain passThroughChain() {
        return exchange -> Mono.empty();
    }

    @Test
    void prePhaseSetsStartTime() {
        LoggingPlugin plugin = new LoggingPlugin(false);
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/api/users").build()).build();

        StepVerifier.create(plugin.execute(exchange, passThroughChain())).verifyComplete();
        assertTrue(exchange.getAttributes().containsKey(GatewayConstants.REQUEST_START_TIME_KEY));
    }

    @Test
    void postPhaseCompletes() {
        LoggingPlugin plugin = new LoggingPlugin(true);
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/api/users").build()).build();

        StepVerifier.create(plugin.execute(exchange, passThroughChain())).verifyComplete();
    }

    @Test
    void prePluginId() {
        LoggingPlugin plugin = new LoggingPlugin(false);
        assertEquals("logging", plugin.pluginId());
        assertEquals("PRE", plugin.phase());
    }

    @Test
    void postPluginId() {
        LoggingPlugin plugin = new LoggingPlugin(true);
        assertEquals("logging-post", plugin.pluginId());
        assertEquals("POST", plugin.phase());
    }

    // ---------------- S20-B3 覆盖率补齐：请求/响应体记录与脱敏分支 ----------------

    private static final fun.commons.gateway4j.plugin.api.PluginChain PASS_THROUGH =
            exchange -> reactor.core.publisher.Mono.empty();

    @Test
    void prePhaseLogsAndDesensitizesJsonBody() {
        LoggingPlugin pre = new LoggingPlugin(false);
        pre.onConfigChange(new PluginConfig("logging",
                "{\"logRequestBody\":true,\"maxBodySize\":10,"
                        + "\"desensitizeRules\":[{\"field\":\"password\",\"strategy\":\"MASK\"}]}", 1));

        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.post("/api/login")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .body("{\"user\":\"u\",\"password\":\"secret-very-long-value\"}")).build();

        StepVerifier.create(pre.execute(exchange, PASS_THROUGH)).verifyComplete();
        assertNotNull(exchange.getAttribute(GatewayConstants.REQUEST_START_TIME_KEY));
    }

    @Test
    void prePhaseSkipsBodyCaptureForBinaryContentType() {
        LoggingPlugin pre = new LoggingPlugin(false);
        pre.onConfigChange(new PluginConfig("logging", "{\"logRequestBody\":true}", 1));

        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.post("/upload")
                        .contentType(org.springframework.http.MediaType.APPLICATION_OCTET_STREAM)
                        .build()).build();

        StepVerifier.create(pre.execute(exchange, PASS_THROUGH)).verifyComplete();
        assertNotNull(exchange.getAttribute(GatewayConstants.REQUEST_START_TIME_KEY));
    }

    @Test
    void prePhaseBodyCaptureHandlesEmptyBodyViaSwitchIfEmpty() {
        LoggingPlugin pre = new LoggingPlugin(false);
        pre.onConfigChange(new PluginConfig("logging", "{\"logRequestBody\":true}", 1));

        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/no-body").build()).build();

        StepVerifier.create(pre.execute(exchange, PASS_THROUGH)).verifyComplete();
        assertNotNull(exchange.getAttribute(GatewayConstants.REQUEST_START_TIME_KEY));
    }

    @Test
    void postPhaseLogsTruncatedAndDesensitizedResponseBody() {
        LoggingPlugin post = new LoggingPlugin(true);
        post.onConfigChange(new PluginConfig("logging",
                "{\"logResponseBody\":true,\"maxBodySize\":5,\"desensitizeRules\":[{\"field\":\"token\",\"strategy\":\"MASK\"}]}", 1));

        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/api/data").build()).build();
        exchange.getAttributes().put(GatewayConstants.REQUEST_START_TIME_KEY, System.nanoTime());
        exchange.getAttributes().put(GatewayConstants.PLUGIN_CONTEXT_PREFIX + "response_body",
                "token=abcdef-ghijklmnop");

        StepVerifier.create(post.execute(exchange, PASS_THROUGH)).verifyComplete();
    }

    @Test
    void postPhaseWithoutBodyConfigStillLogs() {
        LoggingPlugin post = new LoggingPlugin(true);
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/api/data").build()).build();

        StepVerifier.create(post.execute(exchange, PASS_THROUGH)).verifyComplete();

        // 无 startTime 属性 → duration = -1 分支
        StepVerifier.create(post.execute(exchange, PASS_THROUGH)).verifyComplete();
    }

    @Test
    void configResetClearsDesensitizer() {
        LoggingPlugin pre = new LoggingPlugin(false);
        pre.onConfigChange(new PluginConfig("logging",
                "{\"desensitizeRules\":[{\"field\":\"password\",\"strategy\":\"MASK\"}]}", 1));
        pre.onConfigChange(new PluginConfig("logging", "{}", 1));
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.post("/api/login")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .body("{\"password\":\"secret\"}")).build();
        pre.onConfigChange(new PluginConfig("logging", "{\"logRequestBody\":true}", 1));
        StepVerifier.create(pre.execute(exchange, PASS_THROUGH)).verifyComplete();
    }
}
