package fun.commons.gateway4j.plugin.builtins;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.auth0.jwt.JWT;
import com.auth0.jwt.algorithms.Algorithm;
import fun.commons.gateway4j.common.constant.GatewayConstants;
import fun.commons.gateway4j.plugin.api.DefaultPluginContext;
import fun.commons.gateway4j.plugin.api.PluginChain;
import fun.commons.gateway4j.plugin.api.PluginConfig;
import fun.commons.gateway4j.plugin.api.PluginContext;
import fun.commons.gateway4j.plugin.builtins.basicauth.BasicAuthPlugin;
import fun.commons.gateway4j.plugin.builtins.contextpath.ContextPathPlugin;
import fun.commons.gateway4j.plugin.builtins.cryptor.CryptorRequestPlugin;
import fun.commons.gateway4j.plugin.builtins.cryptor.CryptorResponsePlugin;
import fun.commons.gateway4j.plugin.builtins.jwt.JwtPlugin;
import fun.commons.gateway4j.plugin.builtins.keyauth.KeyAuthPlugin;
import fun.commons.gateway4j.plugin.builtins.logging.LoggingPlugin;
import fun.commons.gateway4j.plugin.builtins.metrics.MetricsPlugin;
import fun.commons.gateway4j.plugin.builtins.mock.MockPlugin;
import fun.commons.gateway4j.plugin.builtins.modifyresponse.ModifyResponsePlugin;
import fun.commons.gateway4j.plugin.builtins.parammapping.ParamMappingPlugin;
import fun.commons.gateway4j.plugin.builtins.redirect.RedirectPlugin;
import fun.commons.gateway4j.plugin.builtins.request.RequestPlugin;
import fun.commons.gateway4j.plugin.builtins.rewrite.RewritePlugin;
import fun.commons.gateway4j.plugin.builtins.security.SecurityPlugin;
import fun.commons.gateway4j.plugin.builtins.sign.SignPlugin;
import fun.commons.gateway4j.plugin.builtins.waf.WafPlugin;
import fun.commons.gateway4j.plugin.builtins.watermark.WatermarkPlugin;
import fun.commons.gateway4j.plugin.builtins.websocket.WebSocketPlugin;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Date;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

/**
 * S24-B4 位置模型契约（ADR-023）：19 个无连接资源内置插件改为<b>执行期按位置取配置</b>
 * ——{@code onConfigChange} 只留定义配置兜底，新重载 {@code execute(ctx, chain)} 按
 * {@code ctx.config()}（定义 ‖ 位置覆盖的生效配置）行事。本测试对每个迁移类钉同一条
 * 不变量：定义配置 A + 生效配置 B → 新重载按 B 行事、按 A 不行事；旧签名退回按 A
 * 行事（兜底语义，既有单测因此不动）。
 */
class PluginPositionConfigTest {

    private static final String REWRITE_ATTR = GatewayConstants.PLUGIN_CONTEXT_PREFIX + "rewrite_uri";
    private static final String DECO_KEY = GatewayConstants.RESPONSE_DECORATOR_FACTORY_KEY;
    private static final PluginChain PASS_THROUGH = exchange -> Mono.empty();

    private ListAppender<ILoggingEvent> logAppender;
    private Logger loggingLogger;

    @BeforeEach
    void setUp() {
        // logging 用例的 [PRE] 行断言走 ListAppender；其余插件不写日志不受影响
        loggingLogger = (Logger) LoggerFactory.getLogger(LoggingPlugin.class);
        logAppender = new ListAppender<>();
        logAppender.start();
        loggingLogger.addAppender(logAppender);
    }

    @AfterEach
    void tearDown() {
        loggingLogger.detachAppender(logAppender);
        logAppender.stop();
    }

    // ------------------------------------------------------------------
    // 公共手脚架
    // ------------------------------------------------------------------

    private static MockServerWebExchange get(String path, String... headers) {
        MockServerHttpRequest.BaseBuilder<?> builder = MockServerHttpRequest.get(path);
        for (int i = 0; i < headers.length; i += 2) {
            builder.header(headers[i], headers[i + 1]);
        }
        return MockServerWebExchange.builder(builder.build()).build();
    }

    private static MockServerWebExchange jsonPost(String body) {
        return MockServerWebExchange.builder(
                MockServerHttpRequest.post("/p")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(body)).build();
    }

    /** 携带生效配置 B 的链位置 ctx（引擎 ConfiguredPlugin 的 withConfig 视图等价形态）。 */
    private static PluginContext ctx(ServerWebExchange exchange, String effectiveJson) {
        return new DefaultPluginContext(exchange,
                new PluginConfig("p", effectiveJson, 2));
    }

    private static PluginChain capture(AtomicReference<ServerWebExchange> seen) {
        return exchange -> {
            seen.set(exchange);
            return Mono.empty();
        };
    }

    private static String readBody(ServerWebExchange exchange) {
        return exchange.getRequest().getBody()
                .map(buffer -> {
                    byte[] bytes = new byte[buffer.readableByteCount()];
                    buffer.read(bytes);
                    return new String(bytes, StandardCharsets.UTF_8);
                })
                .collectList()
                .block()
                .stream()
                .reduce("", String::concat);
    }

    /** param-mapping / cryptor-request 改写后的请求体（mapped_body 属性）。 */
    private static String mappedBody(ServerWebExchange seen) {
        Flux<DataBuffer> flux = (Flux<DataBuffer>)
                seen.getAttributes().get(fun.commons.gateway4j.plugin.builtins.common.PluginBodySupport.MAPPED_BODY_ATTRIBUTE);
        return flux == null ? null : readBuffer(flux);
    }

    private static String readBuffer(Flux<DataBuffer> flux) {
        return flux.map(buffer -> {
                    byte[] bytes = new byte[buffer.readableByteCount()];
                    buffer.read(bytes);
                    return new String(bytes, StandardCharsets.UTF_8);
                })
                .collectList()
                .block()
                .stream()
                .reduce("", String::concat);
    }

    /** 模拟晚绑定桥：解析装饰工厂 → 应用 → 写 body（写回文本送 out）。 */
    private static PluginChain writeWith(MockServerWebExchange exchange, String html,
                                         AtomicReference<String> out) {
        return ex -> {
            Function<ServerHttpResponse, ServerHttpResponse> factory =
                    (Function<ServerHttpResponse, ServerHttpResponse>) ex.getAttributes().get(DECO_KEY);
            assertNotNull(factory, "execute 后必须置入装饰工厂（晚绑定桥契约）");
            ServerHttpResponse decorated = factory.apply(ex.getResponse());
            return decorated.writeWith(Flux.just(
                            ex.getResponse().bufferFactory().wrap(html.getBytes(StandardCharsets.UTF_8))))
                    .doOnSuccess(v -> out.set(exchange.getResponse().getBodyAsString().block()));
        };
    }

    private java.util.List<String> logLines() {
        return logAppender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
    }

    private static String aes(String key, int mode, String value) {
        try {
            Cipher cipher = Cipher.getInstance("AES");
            cipher.init(mode, new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "AES"));
            // 加密入参为明文（出参 base64）；解密入参为 base64 串（先解码再解密）
            byte[] input = mode == Cipher.ENCRYPT_MODE
                    ? value.getBytes(StandardCharsets.UTF_8)
                    : Base64.getDecoder().decode(value);
            byte[] out = cipher.doFinal(input);
            return mode == Cipher.ENCRYPT_MODE
                    ? Base64.getEncoder().encodeToString(out)
                    : new String(out, StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String hmacSign(String secret, String appKey, String timestamp, String fullPath) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(
                    mac.doFinal((appKey + timestamp + fullPath).getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    // ------------------------------------------------------------------
    // 读点最多的 6 类 + rewrite + metrics
    // ------------------------------------------------------------------

    @Test
    void jwtFollowsPositionConfigOverDefinition() {
        JwtPlugin plugin = new JwtPlugin();
        plugin.onConfigChange(new PluginConfig("jwt", "{\"secretKey\":\"" + SECRET_A + "\"}", 1));
        String effectiveB = "{\"secretKey\":\"" + SECRET_B + "\"}";
        String tokenB = sign(SECRET_B);
        String tokenA = sign(SECRET_A);

        // 生效配置 B：B 签名的 token 通过（按 B 行事）
        MockServerWebExchange byB = get("/p", "Authorization", "Bearer " + tokenB);
        StepVerifier.create(plugin.execute(ctx(byB, effectiveB), PASS_THROUGH)).verifyComplete();
        assertNotEquals(HttpStatus.UNAUTHORIZED, byB.getResponse().getStatusCode(), "B 位置配置必须生效");

        // 按 A 不行事：A 签名的 token 在 B 位置被拒
        MockServerWebExchange byBWithAToken = get("/p", "Authorization", "Bearer " + tokenA);
        StepVerifier.create(plugin.execute(ctx(byBWithAToken, effectiveB), PASS_THROUGH)).verifyComplete();
        assertEquals(HttpStatus.UNAUTHORIZED, byBWithAToken.getResponse().getStatusCode(),
                "定义配置 A 不得泄漏进 B 位置");

        // 旧签名：退回定义配置 A（A 签名通过）
        MockServerWebExchange legacy = get("/p", "Authorization", "Bearer " + tokenA);
        StepVerifier.create(plugin.execute(legacy, PASS_THROUGH)).verifyComplete();
        assertNotEquals(HttpStatus.UNAUTHORIZED, legacy.getResponse().getStatusCode(), "旧签名必须退回定义配置 A");
    }

    @Test
    void paramMappingFollowsPositionConfigOverDefinition() {
        ParamMappingPlugin plugin = new ParamMappingPlugin();
        plugin.onConfigChange(new PluginConfig("param-mapping",
                "{\"addParameterKeys\":[{\"key\":\"aaa\",\"value\":\"1\"}]}", 1));
        String effectiveB = "{\"addParameterKeys\":[{\"key\":\"bbb\",\"value\":\"2\"}]}";

        AtomicReference<ServerWebExchange> seen = new AtomicReference<>();
        StepVerifier.create(plugin.execute(ctx(jsonPost("{\"k\":\"v\"}"), effectiveB), capture(seen)))
                .verifyComplete();
        String bodyB = mappedBody(seen.get());
        assertNotNull(bodyB);
        assertTrue(bodyB.contains("\"bbb\":\"2\""), "B 位置配置必须生效：" + bodyB);
        assertFalse(bodyB.contains("aaa"), "定义配置 A 不得泄漏进 B 位置：" + bodyB);

        AtomicReference<ServerWebExchange> seenA = new AtomicReference<>();
        StepVerifier.create(plugin.execute(jsonPost("{\"k\":\"v\"}"), capture(seenA))).verifyComplete();
        String bodyA = mappedBody(seenA.get());
        assertNotNull(bodyA);
        assertTrue(bodyA.contains("\"aaa\":\"1\""), "旧签名必须退回定义配置 A：" + bodyA);
    }

    @Test
    void requestFollowsPositionConfigOverDefinition() {
        RequestPlugin plugin = new RequestPlugin();
        plugin.onConfigChange(new PluginConfig("request", "{\"addHeaders\":{\"X-Pos-A\":\"a\"}}", 1));
        String effectiveB = "{\"addHeaders\":{\"X-Pos-B\":\"b\"}}";

        AtomicReference<ServerWebExchange> seen = new AtomicReference<>();
        StepVerifier.create(plugin.execute(ctx(get("/p"), effectiveB), capture(seen))).verifyComplete();
        assertEquals("b", seen.get().getRequest().getHeaders().getFirst("X-Pos-B"), "B 位置配置必须生效");
        assertNull(seen.get().getRequest().getHeaders().getFirst("X-Pos-A"), "定义配置 A 不得泄漏");

        AtomicReference<ServerWebExchange> seenA = new AtomicReference<>();
        StepVerifier.create(plugin.execute(get("/p"), capture(seenA))).verifyComplete();
        assertEquals("a", seenA.get().getRequest().getHeaders().getFirst("X-Pos-A"), "旧签名退回定义配置 A");
    }

    @Test
    void modifyResponseFollowsPositionConfigOverDefinition() {
        ModifyResponsePlugin plugin = new ModifyResponsePlugin();
        plugin.onConfigChange(new PluginConfig("modify-response", "{\"addHeaders\":{\"X-Pos-A\":\"a\"}}", 1));
        String effectiveB = "{\"addHeaders\":{\"X-Pos-B\":\"b\"}}";

        MockServerWebExchange byB = get("/p");
        StepVerifier.create(plugin.execute(ctx(byB, effectiveB), PASS_THROUGH)).verifyComplete();
        assertEquals("b", byB.getResponse().getHeaders().getFirst("X-Pos-B"), "B 位置配置必须生效");
        assertNull(byB.getResponse().getHeaders().getFirst("X-Pos-A"), "定义配置 A 不得泄漏");

        MockServerWebExchange legacy = get("/p");
        StepVerifier.create(plugin.execute(legacy, PASS_THROUGH)).verifyComplete();
        assertEquals("a", legacy.getResponse().getHeaders().getFirst("X-Pos-A"), "旧签名退回定义配置 A");
    }

    @Test
    void watermarkFollowsPositionConfigOverDefinition() {
        WatermarkPlugin plugin = new WatermarkPlugin();
        plugin.onConfigChange(new PluginConfig("watermark", "{\"org\":\"ORG-A\"}", 1));
        String effectiveB = "{\"org\":\"ORG-B\"}";
        String html = "<html><body>x</body></html>";

        MockServerWebExchange byB = get("/page");
        byB.getResponse().getHeaders().setContentType(MediaType.TEXT_HTML);
        AtomicReference<String> outB = new AtomicReference<>();
        StepVerifier.create(plugin.execute(ctx(byB, effectiveB), writeWith(byB, html, outB))).verifyComplete();
        assertTrue(outB.get().contains("org:'ORG-B'"), "B 位置配置必须生效：" + outB.get());
        assertFalse(outB.get().contains("org:'ORG-A'"), "定义配置 A 不得泄漏：" + outB.get());

        MockServerWebExchange legacy = get("/page");
        legacy.getResponse().getHeaders().setContentType(MediaType.TEXT_HTML);
        AtomicReference<String> outA = new AtomicReference<>();
        StepVerifier.create(plugin.execute(legacy, writeWith(legacy, html, outA))).verifyComplete();
        assertTrue(outA.get().contains("org:'ORG-A'"), "旧签名退回定义配置 A：" + outA.get());
    }

    /** logging：生效配置决定 logRequestBody 开关与脱敏规则（脱敏器跟随生效配置）。 */
    @Test
    void loggingFollowsPositionConfigOverDefinition() {
        LoggingPlugin plugin = new LoggingPlugin();
        plugin.onConfigChange(new PluginConfig("logging",
                "{\"logRequestBody\":true,\"desensitizeRules\":[{\"field\":\"password\",\"strategy\":\"MASK\"}]}", 1));
        String effectiveB =
                "{\"logRequestBody\":true,\"desensitizeRules\":[{\"field\":\"mobile\",\"strategy\":\"MD5\"}]}";
        String raw = "{\"password\":\"secret\",\"mobile\":\"13800000000\"}";

        // 生效配置 B：mobile 被 MD5（按 B 行事）、password 保持明文（按 A 不行事）
        MockServerWebExchange byB = jsonPost(raw);
        AtomicReference<ServerWebExchange> seen = new AtomicReference<>();
        int before = logLines().size();
        StepVerifier.create(plugin.execute(ctx(byB, effectiveB), capture(seen))).verifyComplete();
        String preB = logLines().get(before);
        assertTrue(preB.contains("secret"), "B 规则不脱敏 password（按 A 不行事）：" + preB);
        assertFalse(preB.contains("13800000000"), "B 规则必须 MD5 mobile：" + preB);

        // 旧签名：退回定义配置 A（password MASK、mobile 明文）
        MockServerWebExchange legacy = jsonPost(raw);
        AtomicReference<ServerWebExchange> seenA = new AtomicReference<>();
        before = logLines().size();
        StepVerifier.create(plugin.execute(legacy, capture(seenA))).verifyComplete();
        String preA = logLines().get(before);
        assertFalse(preA.contains("secret"), "旧签名按 A 的 MASK 规则脱敏 password：" + preA);
        assertTrue(preA.contains("13800000000"), "旧签名按 A：mobile 不在 A 规则内，保持明文：" + preA);
    }

    /** logging：logRequestBody 开关跟随生效配置（false 的定义配置 + true 的位置配置 → 体被放回）。 */
    @Test
    void loggingRequestBodyToggleFollowsPositionConfig() {
        LoggingPlugin plugin = new LoggingPlugin();
        plugin.onConfigChange(new PluginConfig("logging", "{\"logRequestBody\":false}", 1));
        String effectiveB = "{\"logRequestBody\":true}";
        String raw = "{\"k\":\"v\"}";

        MockServerWebExchange byB = jsonPost(raw);
        AtomicReference<ServerWebExchange> seen = new AtomicReference<>();
        StepVerifier.create(plugin.execute(ctx(byB, effectiveB), capture(seen))).verifyComplete();
        assertNotSame(byB, seen.get(), "logRequestBody=true（位置配置）必须读体放回 → mutate 后的 exchange");
        assertEquals(raw, readBody(seen.get()), "放回的体内容不变");

        MockServerWebExchange legacy = jsonPost(raw);
        AtomicReference<ServerWebExchange> seenA = new AtomicReference<>();
        StepVerifier.create(plugin.execute(legacy, capture(seenA))).verifyComplete();
        assertSame(legacy, seenA.get(), "旧签名按定义配置 A（false）：透传原 exchange");
    }

    @Test
    void rewriteFollowsPositionConfigWithPerConfigPatterns() {
        RewritePlugin plugin = new RewritePlugin();
        plugin.onConfigChange(new PluginConfig("rewrite",
                "{\"regex\":\"/svc-a/(.*)\",\"replace\":\"/a/$1\"}", 1));
        String effectiveB = "{\"regex\":\"/svc-b/(.*)\",\"replace\":\"/b/$1\"}";

        // B 位置的 Pattern：/svc-b/** → /b/**
        MockServerWebExchange byB = get("/svc-b/orders");
        StepVerifier.create(plugin.execute(ctx(byB, effectiveB), PASS_THROUGH)).verifyComplete();
        assertEquals("/b/orders", byB.getAttribute(REWRITE_ATTR), "B 位置配置必须生效");

        // A 的请求在 B 位置不重写（A 的 Pattern 不生效）
        MockServerWebExchange aUnderB = get("/svc-a/orders");
        StepVerifier.create(plugin.execute(ctx(aUnderB, effectiveB), PASS_THROUGH)).verifyComplete();
        assertNull(aUnderB.getAttribute(REWRITE_ATTR), "定义配置 A 的 Pattern 不得泄漏进 B 位置");

        // 旧签名按 A：两份配置两份 Pattern，互不污染
        MockServerWebExchange legacy = get("/svc-a/orders");
        StepVerifier.create(plugin.execute(legacy, PASS_THROUGH)).verifyComplete();
        assertEquals("/a/orders", legacy.getAttribute(REWRITE_ATTR), "旧签名退回定义配置 A");
    }

    /** 位置路径非法正则：请求不炸、不重写（告警按串去重）——S24-B4 设计分叉钉住。 */
    @Test
    void rewriteInvalidRegexOnPositionPathDisablesRewriteWithoutBreakingRequest() {
        RewritePlugin plugin = new RewritePlugin();
        plugin.onConfigChange(new PluginConfig("rewrite",
                "{\"regex\":\"/svc-a/(.*)\",\"replace\":\"/a/$1\"}", 1));
        String badRegex = "{\"regex\":\"[invalid\",\"replace\":\"/b/$1\"}";

        MockServerWebExchange ex = get("/svc-a/orders");
        StepVerifier.create(plugin.execute(ctx(ex, badRegex), PASS_THROUGH)).verifyComplete();
        assertNull(ex.getAttribute(REWRITE_ATTR), "位置路径非法正则必须不重写");
        assertNull(ex.getResponse().getStatusCode(), "非法正则不得炸请求（直通）");
    }

    /** metrics：生效配置决定开关与前缀；空白/解析失败一律退回定义配置（缺省语义保留）。 */
    @Test
    void metricsFollowsPositionConfigAndKeepsDefaults() {
        MetricsPlugin plugin = new MetricsPlugin();
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        plugin.setMeterRegistry(registry);
        plugin.onConfigChange(new PluginConfig("metrics", "{\"enabled\":false}", 1));

        // 生效配置空白 → 兜底定义配置（disabled）→ 不计数
        MockServerWebExchange blank = get("/p");
        StepVerifier.create(plugin.execute(ctx(blank, "   "), PASS_THROUGH)).verifyComplete();
        assertEquals(0, registry.find("gateway4j.requests.total").counters().size(), "空白生效配置必须退回定义配置");

        // 生效配置 B（enabled + 自定义前缀）→ 按 B 计数
        MockServerWebExchange byB = get("/p");
        StepVerifier.create(plugin.execute(ctx(byB, "{\"enabled\":true,\"metricsPrefix\":\"p4j\"}"), PASS_THROUGH))
                .verifyComplete();
        assertEquals(1.0, registry.counter("p4j.requests.total", "method", "GET", "path", "/p").count(), 0.001,
                "B 位置配置必须生效");

        // 生效配置解析失败 → 兜底定义配置（disabled）→ 不计数、不抛
        MockServerWebExchange bad = get("/p");
        StepVerifier.create(plugin.execute(ctx(bad, "{\"enabled\":"), PASS_THROUGH)).verifyComplete();
        assertEquals(0, registry.find("gateway4j.requests.total").counters().size());

        // 缺省兜底：定义配置本身无效 → onConfigChange 缺省（enabled）→ 旧签名以 gateway4j 前缀计数
        MetricsPlugin defaults = new MetricsPlugin();
        SimpleMeterRegistry defaultsRegistry = new SimpleMeterRegistry();
        defaults.setMeterRegistry(defaultsRegistry);
        defaults.onConfigChange(new PluginConfig("metrics", "not-json", 1));
        StepVerifier.create(defaults.execute(get("/p"), PASS_THROUGH)).verifyComplete();
        assertEquals(1.0, defaultsRegistry.counter("gateway4j.requests.total", "method", "GET", "path", "/p").count(),
                0.001, "缺省语义保留（enabled 缺省 true、前缀缺省 gateway4j）");
    }

    // ------------------------------------------------------------------
    // 其余 11 类
    // ------------------------------------------------------------------

    @Test
    void redirectFollowsPositionConfigOverDefinition() {
        RedirectPlugin plugin = new RedirectPlugin();
        plugin.onConfigChange(new PluginConfig("redirect", "{\"redirectURI\":\"/from-a\"}", 1));
        String effectiveB = "{\"redirectURI\":\"/from-b\"}";

        AtomicReference<ServerWebExchange> seen = new AtomicReference<>();
        StepVerifier.create(plugin.execute(ctx(get("/p"), effectiveB), capture(seen))).verifyComplete();
        assertEquals("/from-b", seen.get().getRequest().getPath().value(), "B 位置配置必须生效");

        AtomicReference<ServerWebExchange> seenA = new AtomicReference<>();
        StepVerifier.create(plugin.execute(get("/p"), capture(seenA))).verifyComplete();
        assertEquals("/from-a", seenA.get().getRequest().getPath().value(), "旧签名退回定义配置 A");
    }

    @Test
    void contextPathFollowsPositionConfigOverDefinition() {
        ContextPathPlugin plugin = new ContextPathPlugin();
        plugin.onConfigChange(new PluginConfig("context-path", "{\"stripPrefix\":1}", 1));
        String effectiveB = "{\"addPrefix\":\"/pfx\"}";

        AtomicReference<ServerWebExchange> seen = new AtomicReference<>();
        StepVerifier.create(plugin.execute(ctx(get("/svc/users"), effectiveB), capture(seen))).verifyComplete();
        assertEquals("/pfx/svc/users", seen.get().getRequest().getPath().value(), "B 位置配置必须生效");

        AtomicReference<ServerWebExchange> seenA = new AtomicReference<>();
        StepVerifier.create(plugin.execute(get("/svc/users"), capture(seenA))).verifyComplete();
        assertEquals("/users", seenA.get().getRequest().getPath().value(), "旧签名退回定义配置 A");
    }

    /** cryptor-request：B 位置的密钥解不开 A 密钥加密的字段（密文保持），A 位置可解。 */
    @Test
    void cryptorRequestFollowsPositionConfigOverDefinition() {
        CryptorRequestPlugin plugin = new CryptorRequestPlugin();
        plugin.onConfigChange(new PluginConfig("cryptor-request",
                "{\"algorithm\":\"AES\",\"secretKey\":\"" + AES_KEY_A + "\",\"decryptFields\":[\"$.token\"]}", 1));
        String effectiveB = "{\"algorithm\":\"AES\",\"secretKey\":\"" + AES_KEY_B
                + "\",\"decryptFields\":[\"$.token\"]}";
        String payload = "{\"token\":\"" + aes(AES_KEY_A, Cipher.ENCRYPT_MODE, "plain-val") + "\"}";

        // B 位置：密钥不匹配 → 字段保持密文（按 B 行事、按 A 不行事）。
        // 解不开时体无变化 → 委派原 exchange（无 mapped_body 属性）→ 读原请求体。
        AtomicReference<ServerWebExchange> seen = new AtomicReference<>();
        StepVerifier.create(plugin.execute(ctx(jsonPost(payload), effectiveB), capture(seen))).verifyComplete();
        String bodyB = mappedBody(seen.get());
        String downstreamB = bodyB != null ? bodyB : readBody(seen.get());
        assertFalse(downstreamB.contains("plain-val"), "B 位置的密钥解不开 A 的密文：" + downstreamB);
        assertTrue(downstreamB.contains("token"), "密文仍在下游体里：" + downstreamB);

        // 旧签名按 A：解出明文
        AtomicReference<ServerWebExchange> seenA = new AtomicReference<>();
        StepVerifier.create(plugin.execute(jsonPost(payload), capture(seenA))).verifyComplete();
        String bodyA = mappedBody(seenA.get());
        assertNotNull(bodyA);
        assertTrue(bodyA.contains("plain-val"), "旧签名必须用定义配置 A 的密钥解密：" + bodyA);
    }

    /** cryptor-response：A / B 两把密钥加密出的响应体不同（B 位置按 B 密钥加密）。 */
    @Test
    void cryptorResponseFollowsPositionConfigOverDefinition() {
        CryptorResponsePlugin plugin = new CryptorResponsePlugin();
        plugin.onConfigChange(new PluginConfig("cryptor-response",
                "{\"algorithm\":\"AES\",\"secretKey\":\"" + AES_KEY_A + "\",\"encryptFields\":[\"$.token\"]}", 1));
        String effectiveB = "{\"algorithm\":\"AES\",\"secretKey\":\"" + AES_KEY_B
                + "\",\"encryptFields\":[\"$.token\"]}";
        String plain = "{\"token\":\"plain-val\"}";

        AtomicReference<String> outB = new AtomicReference<>();
        MockServerWebExchange byB = get("/p");
        byB.getResponse().getHeaders().setContentType(MediaType.APPLICATION_JSON); // 装饰器只改写 JSON 体
        StepVerifier.create(plugin.execute(ctx(byB, effectiveB), writeBody(byB, plain, outB))).verifyComplete();
        String writtenB = outB.get();
        assertFalse(writtenB.contains("plain-val"), "必须加密：" + writtenB);
        assertEquals("plain-val", aes(AES_KEY_B, Cipher.DECRYPT_MODE, jsonToken(writtenB)), "必须用 B 密钥加密");

        AtomicReference<String> outA = new AtomicReference<>();
        MockServerWebExchange legacy = get("/p");
        legacy.getResponse().getHeaders().setContentType(MediaType.APPLICATION_JSON);
        StepVerifier.create(plugin.execute(legacy, writeBody(legacy, plain, outA))).verifyComplete();
        assertFalse(outA.get().contains("plain-val"));
        assertEquals("plain-val", aes(AES_KEY_A, Cipher.DECRYPT_MODE, jsonToken(outA.get())), "旧签名必须用 A 密钥加密");
        assertNotEquals(jsonToken(outA.get()), jsonToken(writtenB), "A / B 两把密钥的密文必须不同");
    }

    /** 晚绑定桥驱动（响应体改写类）：解析装饰工厂 → 应用 → 写 body（写回文本送 out）。 */
    private static PluginChain writeBody(MockServerWebExchange exchange, String body,
                                         AtomicReference<String> out) {
        return ex -> {
            Function<ServerHttpResponse, ServerHttpResponse> factory =
                    (Function<ServerHttpResponse, ServerHttpResponse>) ex.getAttributes().get(DECO_KEY);
            assertNotNull(factory, "execute 后必须置入装饰工厂（晚绑定桥契约）");
            ServerHttpResponse decorated = factory.apply(ex.getResponse());
            return decorated.writeWith(Flux.just(
                            ex.getResponse().bufferFactory().wrap(body.getBytes(StandardCharsets.UTF_8))))
                    .doOnSuccess(v -> out.set(exchange.getResponse().getBodyAsString().block()));
        };
    }

    private static String jsonToken(String body) {
        int start = body.indexOf("\":\"") + 3;
        return body.substring(start, body.lastIndexOf('"'));
    }

    @Test
    void websocketFollowsPositionConfig() {
        WebSocketPlugin plugin = new WebSocketPlugin();
        plugin.onConfigChange(new PluginConfig("websocket", "{}", 1));
        String effectiveB = "{\"upstreamUrl\":\"ws://\"}"; // 空 authority → 装配期 IllegalArgumentException（同既有口径）

        MockServerWebExchange byB = get("/ws", "Upgrade", "websocket");
        assertThrows(IllegalArgumentException.class, () -> plugin.execute(ctx(byB, effectiveB), PASS_THROUGH),
                "B 位置配置的 upstream 必须生效");

        MockServerWebExchange legacy = get("/ws", "Upgrade", "websocket");
        StepVerifier.create(plugin.execute(legacy, PASS_THROUGH)).verifyComplete();
        assertNull(legacy.getResponse().getStatusCode(), "旧签名退回定义配置 A（无 upstream）→ upgrade 也透传");
    }

    @Test
    void mockFollowsPositionConfigOverDefinition() {
        MockPlugin plugin = new MockPlugin();
        plugin.onConfigChange(new PluginConfig("mock", "{\"responseContent\":\"BODY-A\"}", 1));
        String effectiveB = "{\"responseContent\":\"BODY-B\"}";

        MockServerWebExchange byB = get("/p");
        StepVerifier.create(plugin.execute(ctx(byB, effectiveB), PASS_THROUGH)).verifyComplete();
        assertEquals("BODY-B", byB.getResponse().getBodyAsString().block(), "B 位置配置必须生效");

        MockServerWebExchange legacy = get("/p");
        StepVerifier.create(plugin.execute(legacy, PASS_THROUGH)).verifyComplete();
        assertEquals("BODY-A", legacy.getResponse().getBodyAsString().block(), "旧签名退回定义配置 A");
    }

    @Test
    void basicAuthFollowsPositionConfigOverDefinition() {
        BasicAuthPlugin plugin = new BasicAuthPlugin();
        plugin.onConfigChange(new PluginConfig("basic-auth", "{\"accounts\":{\"u\":\"pwA\"}}", 1));
        String effectiveB = "{\"accounts\":{\"u\":\"pwB\"}}";
        String credB = "Basic " + Base64.getEncoder().encodeToString("u:pwB".getBytes(StandardCharsets.UTF_8));
        String credA = "Basic " + Base64.getEncoder().encodeToString("u:pwA".getBytes(StandardCharsets.UTF_8));

        MockServerWebExchange byB = get("/p", "Authorization", credB);
        StepVerifier.create(plugin.execute(ctx(byB, effectiveB), PASS_THROUGH)).verifyComplete();
        assertNotEquals(HttpStatus.UNAUTHORIZED, byB.getResponse().getStatusCode(), "B 位置配置必须生效");

        MockServerWebExchange byBWithA = get("/p", "Authorization", credA);
        StepVerifier.create(plugin.execute(ctx(byBWithA, effectiveB), PASS_THROUGH)).verifyComplete();
        assertEquals(HttpStatus.UNAUTHORIZED, byBWithA.getResponse().getStatusCode(), "A 的口令在 B 位置无效");

        MockServerWebExchange legacy = get("/p", "Authorization", credA);
        StepVerifier.create(plugin.execute(legacy, PASS_THROUGH)).verifyComplete();
        assertNotEquals(HttpStatus.UNAUTHORIZED, legacy.getResponse().getStatusCode(), "旧签名退回定义配置 A");
    }

    @Test
    void keyAuthFollowsPositionConfigOverDefinition() {
        KeyAuthPlugin plugin = new KeyAuthPlugin();
        plugin.onConfigChange(new PluginConfig("key-auth", "{\"keyName\":\"X-Key\",\"key\":\"ka\"}", 1));
        String effectiveB = "{\"keyName\":\"X-Key\",\"key\":\"kb\"}";

        MockServerWebExchange byB = get("/p", "X-Key", "kb");
        StepVerifier.create(plugin.execute(ctx(byB, effectiveB), PASS_THROUGH)).verifyComplete();
        assertNotEquals(HttpStatus.UNAUTHORIZED, byB.getResponse().getStatusCode(), "B 位置配置必须生效");

        MockServerWebExchange byBWithA = get("/p", "X-Key", "ka");
        StepVerifier.create(plugin.execute(ctx(byBWithA, effectiveB), PASS_THROUGH)).verifyComplete();
        assertEquals(HttpStatus.UNAUTHORIZED, byBWithA.getResponse().getStatusCode(), "A 的 key 在 B 位置无效");

        MockServerWebExchange legacy = get("/p", "X-Key", "ka");
        StepVerifier.create(plugin.execute(legacy, PASS_THROUGH)).verifyComplete();
        assertNotEquals(HttpStatus.UNAUTHORIZED, legacy.getResponse().getStatusCode(), "旧签名退回定义配置 A");
    }

    /** sign：B 位置的 appSecret 决定期望签名。 */
    @Test
    void signFollowsPositionConfigOverDefinition() {
        SignPlugin plugin = new SignPlugin();
        plugin.onConfigChange(new PluginConfig("sign",
                "{\"appKey\":\"ak\",\"appSecret\":\"" + SECRET_A + "\"}", 1));
        String effectiveB = "{\"appKey\":\"ak\",\"appSecret\":\"" + SECRET_B + "\"}";
        String timestamp = String.valueOf(System.currentTimeMillis());
        String fullPath = "/p?x=1";
        String signB = hmacSign(SECRET_B, "ak", timestamp, fullPath);
        String signA = hmacSign(SECRET_A, "ak", timestamp, fullPath);

        MockServerWebExchange byB = get(fullPath, "appKey", "ak", "timestamp", timestamp, "sign", signB);
        StepVerifier.create(plugin.execute(ctx(byB, effectiveB), PASS_THROUGH)).verifyComplete();
        assertNotEquals(HttpStatus.UNAUTHORIZED, byB.getResponse().getStatusCode(), "B 位置配置必须生效");

        MockServerWebExchange byBWithA = get(fullPath, "appKey", "ak", "timestamp", timestamp, "sign", signA);
        StepVerifier.create(plugin.execute(ctx(byBWithA, effectiveB), PASS_THROUGH)).verifyComplete();
        assertEquals(HttpStatus.UNAUTHORIZED, byBWithA.getResponse().getStatusCode(), "A 的签名在 B 位置无效");

        MockServerWebExchange legacy = get(fullPath, "appKey", "ak", "timestamp", timestamp, "sign", signA);
        StepVerifier.create(plugin.execute(legacy, PASS_THROUGH)).verifyComplete();
        assertNotEquals(HttpStatus.UNAUTHORIZED, legacy.getResponse().getStatusCode(), "旧签名退回定义配置 A");
    }

    @Test
    void securityFollowsPositionConfigOverDefinition() {
        SecurityPlugin plugin = new SecurityPlugin();
        plugin.onConfigChange(new PluginConfig("security", "{\"ipBlacklist\":[\"10.0.0.1\"]}", 1));
        String effectiveB = "{\"ipBlacklist\":[\"10.0.0.9\"]}";

        MockServerWebExchange byB = get("/p", "X-Forwarded-For", "10.0.0.1");
        StepVerifier.create(plugin.execute(ctx(byB, effectiveB), PASS_THROUGH)).verifyComplete();
        assertNotEquals(HttpStatus.FORBIDDEN, byB.getResponse().getStatusCode(), "B 黑名单不含 10.0.0.1 → 放行");

        MockServerWebExchange byBWithB = get("/p", "X-Forwarded-For", "10.0.0.9");
        StepVerifier.create(plugin.execute(ctx(byBWithB, effectiveB), PASS_THROUGH)).verifyComplete();
        assertEquals(HttpStatus.FORBIDDEN, byBWithB.getResponse().getStatusCode(), "B 黑名单命中 → 拒绝");

        MockServerWebExchange legacy = get("/p", "X-Forwarded-For", "10.0.0.1");
        StepVerifier.create(plugin.execute(legacy, PASS_THROUGH)).verifyComplete();
        assertEquals(HttpStatus.FORBIDDEN, legacy.getResponse().getStatusCode(), "旧签名退回定义配置 A（黑名单含 10.0.0.1）");
    }

    @Test
    void wafFollowsPositionConfigOverDefinition() {
        WafPlugin plugin = new WafPlugin();
        plugin.onConfigChange(new PluginConfig("waf", "{\"permission\":\"reject\",\"statusCode\":403}", 1));
        String effectiveB = "{\"permission\":\"allow\"}";

        MockServerWebExchange byB = get("/p");
        StepVerifier.create(plugin.execute(ctx(byB, effectiveB), PASS_THROUGH)).verifyComplete();
        assertNull(byB.getResponse().getStatusCode(), "B 位置配置（allow）必须生效");

        MockServerWebExchange legacy = get("/p");
        StepVerifier.create(plugin.execute(legacy, PASS_THROUGH)).verifyComplete();
        assertEquals(HttpStatus.FORBIDDEN, legacy.getResponse().getStatusCode(), "旧签名退回定义配置 A（reject 403）");
    }

    // ------------------------------------------------------------------
    // 常量（测试内随机口径见 agent-brief：无真实密钥；这是单测自造值，非生产机密）
    // ------------------------------------------------------------------

    private static final String SECRET_A = "position-secret-a";
    private static final String SECRET_B = "position-secret-b";
    private static final String AES_KEY_A = "poskey-a-1234567";
    private static final String AES_KEY_B = "poskey-b-1234567";

    private String sign(String secret) {
        var builder = JWT.create()
                .withIssuedAt(new Date())
                .withExpiresAt(new Date(System.currentTimeMillis() + 3600000));
        builder.withClaim("sub", "u1");
        return builder.sign(Algorithm.HMAC256(secret));
    }
}
