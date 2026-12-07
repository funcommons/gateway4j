package fun.commons.gateway4j.plugin.builtins.common;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * S23-B3 F 步（{@link PluginBodySupport#rewriteRequestBody} 骨架纪律钉）：
 * {@code chain.execute} 返回的 {@code Mono<Void>} 是<b>空值完成</b>——骨架旧形态
 * {@code flatMap(…).switchIfEmpty(…)} 会让「无体兜底」在有体的每次成功委派后
 * <b>误触发一次</b>（param-mapping / cryptor-request 同款受累：同一请求被转发两次，
 * 第二次用的是体已耗尽的原 exchange）。修复 = 委派结果 {@code thenReturn} 抬回值
 * 信号，{@code then()} 收尾。本类钉住三条路径各恰好委派一次。
 */
class PluginBodySupportRewriteTest {

    private static final Function<String, String> UPPERCASE = body -> body.toUpperCase(java.util.Locale.ROOT);

    private static final Function<String, String> IDENTITY = Function.identity();

    private Mono<Void> rewrite(MockServerWebExchange exchange, Function<String, String> transformer,
                               AtomicInteger delegations, AtomicReference<org.springframework.web.server.ServerWebExchange> seen) {
        return PluginBodySupport.rewriteRequestBody(exchange, ex -> {
            delegations.incrementAndGet();
            seen.set(ex);
            return Mono.empty();
        }, transformer, 4096);
    }

    private static String bodyOf(org.springframework.web.server.ServerWebExchange exchange) {
        return exchange.getRequest().getBody()
                .map(buffer -> {
                    byte[] bytes = new byte[buffer.readableByteCount()];
                    buffer.read(bytes);
                    return new String(bytes, StandardCharsets.UTF_8);
                })
                .collectList().block().stream().reduce("", String::concat);
    }

    /** mapped_body 属性里的改写体（engine 转发时按它接管，不再读原始 body）。 */
    @SuppressWarnings("unchecked")
    private static String mappedBodyOf(org.springframework.web.server.ServerWebExchange exchange) {
        Object mapped = exchange.getAttributes().get(PluginBodySupport.MAPPED_BODY_ATTRIBUTE);
        return ((reactor.core.publisher.Flux<DataBuffer>) mapped)
                .map(buffer -> {
                    byte[] bytes = new byte[buffer.readableByteCount()];
                    buffer.read(bytes);
                    return new String(bytes, StandardCharsets.UTF_8);
                })
                .collectList().block().stream().reduce("", String::concat);
    }

    /** 有变化：恰好委派一次，委派的是 mutated（mapped_body 属性 + Content-Length 改写）。 */
    @Test
    void changedBodyDelegatesExactlyOnceWithMappedBody() {
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.post("/rewrite").body("hello")).build();
        AtomicInteger delegations = new AtomicInteger();
        AtomicReference<org.springframework.web.server.ServerWebExchange> seen = new AtomicReference<>();

        rewrite(exchange, UPPERCASE, delegations, seen).block();

        assertEquals(1, delegations.get(), "有变化必须恰好委派一次（修复前双委派）");
        assertNotSame(exchange, seen.get(), "有变化委派 mutated exchange");
        assertEquals("HELLO", mappedBodyOf(seen.get()), "改写体经 mapped_body 属性交给转发");
        assertEquals("HELLO".length(), seen.get().getRequest().getHeaders().getContentLength(),
                "Content-Length 随改写重设");
    }

    /** 无变化：恰好委派一次，透传原 exchange（无 mapped_body 属性）。 */
    @Test
    void unchangedBodyDelegatesOriginalExactlyOnce() {
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.post("/keep").body("stable")).build();
        AtomicInteger delegations = new AtomicInteger();
        AtomicReference<org.springframework.web.server.ServerWebExchange> seen = new AtomicReference<>();

        rewrite(exchange, IDENTITY, delegations, seen).block();

        assertEquals(1, delegations.get(), "无变化必须恰好委派一次");
        assertSame(exchange, seen.get(), "无变化透传原 exchange");
        assertNull(seen.get().getAttributes().get(PluginBodySupport.MAPPED_BODY_ATTRIBUTE),
                "无变化不写 mapped_body");
        assertEquals("stable", bodyOf(seen.get()), "体不被改写");
    }

    /** 无体：恰好委派一次（switchIfEmpty 兜底路径自身也不得重复触发）。 */
    @Test
    void emptyBodyDelegatesOriginalExactlyOnce() {
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/no-body").build()).build();
        AtomicInteger delegations = new AtomicInteger();
        AtomicReference<org.springframework.web.server.ServerWebExchange> seen = new AtomicReference<>();

        rewrite(exchange, UPPERCASE, delegations, seen).block();

        assertEquals(1, delegations.get(), "无体必须恰好委派一次");
        assertSame(exchange, seen.get(), "无体透传原 exchange");
    }

    /** 读出的源请求体必须释放（join 产出的 buffer），骨架不双读体。 */
    @Test
    void rewrittenBodyContentLengthMatchesMappedBody() {
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.post("/len").body("abc")).build();
        AtomicInteger delegations = new AtomicInteger();
        AtomicReference<org.springframework.web.server.ServerWebExchange> seen = new AtomicReference<>();

        rewrite(exchange, body -> body + "-tail", delegations, seen).block();

        assertEquals("abc-tail", mappedBodyOf(seen.get()));
        assertEquals("abc-tail".length(), seen.get().getRequest().getHeaders().getContentLength(),
                "Content-Length 必须与 mapped_body 字节数一致");
        assertEquals(1, delegations.get());
    }
}
