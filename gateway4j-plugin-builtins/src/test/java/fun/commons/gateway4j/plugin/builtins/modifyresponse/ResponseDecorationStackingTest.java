package fun.commons.gateway4j.plugin.builtins.modifyresponse;

import fun.commons.gateway4j.common.constant.GatewayConstants;
import fun.commons.gateway4j.plugin.api.PluginConfig;
import fun.commons.gateway4j.plugin.api.ResponseDecoration;
import fun.commons.gateway4j.plugin.builtins.cryptor.CryptorResponsePlugin;
import fun.commons.gateway4j.plugin.builtins.watermark.WatermarkPlugin;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.buffer.DefaultDataBufferFactory;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.nio.charset.StandardCharsets;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 响应改写类插件叠加契约（S23-B2）：多个插件先后经
 * {@link ResponseDecoration#decorate} 注册装饰工厂——叠加（两个装饰器都在），
 * 不得互相覆盖（旧「直接覆盖工厂」的用法会让先注册的插件装饰丢失）。写回链序 =
 * 后注册者先改写（洋葱后置段倒序）。
 */
class ResponseDecorationStackingTest {

    private static final DefaultDataBufferFactory BUFFERS = new DefaultDataBufferFactory();

    @SuppressWarnings("unchecked")
    private static Function<ServerHttpResponse, ServerHttpResponse> factoryOf(
            MockServerWebExchange exchange) {
        return (Function<ServerHttpResponse, ServerHttpResponse>)
                exchange.getAttributes().get(GatewayConstants.RESPONSE_DECORATOR_FACTORY_KEY);
    }

    private static Mono<Void> writeThrough(MockServerWebExchange exchange, String body) {
        Function<ServerHttpResponse, ServerHttpResponse> factory = factoryOf(exchange);
        assertNotNull(factory, "写回时装饰工厂必须在");
        ServerHttpResponse decorated = factory.apply(exchange.getResponse());
        // 写回体是 Flux（真转发链 Netty 写回即 Flux 流；transformedBodyOrSame 只聚合 Flux）
        return decorated.writeWith(reactor.core.publisher.Flux.just(
                decorated.bufferFactory().wrap(body.getBytes(StandardCharsets.UTF_8))));
    }

    /** modify-response + cryptor-response 同链：两个装饰器都在（叠加不是覆盖）。 */
    @Test
    void modifyResponseAndCryptorResponseStackTheirDecorators() {
        ModifyResponsePlugin modify = new ModifyResponsePlugin();
        modify.onConfigChange(new PluginConfig("modify-response",
                "{\"addBodyKeys\":{\"src\":\"hello\"}}", 1));
        CryptorResponsePlugin cryptor = new CryptorResponsePlugin();
        cryptor.onConfigChange(new PluginConfig("cryptor-response",
                "{\"secretKey\":\"1234567890123456\",\"encryptFields\":[\"$.src\"]}", 1));

        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/stack/x").build()).build();
        exchange.getResponse().getHeaders().setContentType(MediaType.APPLICATION_JSON);

        // 链序：cryptor 靠外先注册（工厂先组合），modify-response 靠内后注册 →
        // 写回链序：modify-response 先改写（加键），cryptor 后改写（加密刚加上的键）
        StepVerifier.create(cryptor.execute(exchange, ex ->
                modify.execute(ex, ex2 -> Mono.empty()))).verifyComplete();

        StepVerifier.create(writeThrough(exchange, "{\"up\":1}")).verifyComplete();

        String body = exchange.getResponse().getBodyAsString().block();
        assertNotNull(body);
        assertFalse(body.contains("hello"), "modify-response 加的明文键被 cryptor 加密：" + body);
        assertTrue(body.contains("\"up\""), "上游字段保留：" + body);
        assertTrue(body.contains("src"), "modify-response 加的键在（cryptor 改的是它的值）：" + body);
    }

    /** watermark 不再直接覆盖工厂：与 modify-response 同链时两者都生效。 */
    @Test
    void watermarkDoesNotOverwriteAnExistingFactory() {
        ModifyResponsePlugin modify = new ModifyResponsePlugin();
        modify.onConfigChange(new PluginConfig("modify-response",
                "{\"addHeaders\":{\"X-From-Modify\":\"1\"}}", 1));
        WatermarkPlugin watermark = new WatermarkPlugin();
        watermark.onConfigChange(new PluginConfig("watermark", "{}", 1L));

        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/stack/wm").build()).build();

        // modify 先注册（无 body 操作 → 只加头、不注册工厂），watermark 后注册工厂
        StepVerifier.create(modify.execute(exchange, ex -> Mono.empty())).verifyComplete();
        StepVerifier.create(watermark.execute(exchange, ex -> Mono.empty())).verifyComplete();

        assertEquals("1", exchange.getResponse().getHeaders().getFirst("X-From-Modify"),
                "modify-response 的头效果保留");

        // 反向场景证明叠加：先 watermark 注册工厂，再让一个 body 装饰工厂叠上来
        MockServerWebExchange stacked = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/stack/wm2").build()).build();
        stacked.getResponse().getHeaders().setContentType(MediaType.TEXT_HTML);
        StepVerifier.create(watermark.execute(stacked, ex -> Mono.empty())).verifyComplete();
        ResponseDecoration.decorate(stacked, response -> new org.springframework.http.server.reactive.ServerHttpResponseDecorator(response) {
            @Override
            public Mono<Void> writeWith(org.reactivestreams.Publisher<? extends org.springframework.core.io.buffer.DataBuffer> body) {
                return super.writeWith(Mono.just(response.bufferFactory().wrap(
                        "<html><body>marked</body></html>".getBytes(StandardCharsets.UTF_8))));
            }
        });

        StepVerifier.create(writeThrough(stacked, "ignored")).verifyComplete();

        String body = stacked.getResponse().getBodyAsString().block();
        assertNotNull(body);
        assertTrue(body.contains("<script>"), "watermark 注入生效（工厂未被覆盖）：" + body);
        assertTrue(body.contains("marked"), "后注册的 body 装饰先改写：" + body);
    }

    /**
     * S23-B2 F 步复核：重试重订阅（同一 exchange 二次 execute）不得叠加第二层水印工厂
     * ——两层装饰器会把水印脚本注入两次。
     */
    @Test
    void watermarkResubscriptionDoesNotStackASecondFactory() {
        WatermarkPlugin watermark = new WatermarkPlugin();
        watermark.onConfigChange(new PluginConfig("watermark", "{}", 1L));

        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/stack/wm-retry").build()).build();
        exchange.getResponse().getHeaders().setContentType(MediaType.TEXT_HTML);

        StepVerifier.create(watermark.execute(exchange, ex -> Mono.empty())).verifyComplete();
        Object factoryAfterFirst =
                exchange.getAttributes().get(GatewayConstants.RESPONSE_DECORATOR_FACTORY_KEY);

        StepVerifier.create(watermark.execute(exchange, ex -> Mono.empty())).verifyComplete();

        assertSame(factoryAfterFirst,
                exchange.getAttributes().get(GatewayConstants.RESPONSE_DECORATOR_FACTORY_KEY),
                "重订阅不得再组合第二层水印工厂（水印脚本会注入两次）");
    }
}
