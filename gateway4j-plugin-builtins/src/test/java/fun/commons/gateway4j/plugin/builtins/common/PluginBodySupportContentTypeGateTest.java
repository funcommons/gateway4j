package fun.commons.gateway4j.plugin.builtins.common;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DefaultDataBufferFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 响应体改写的内容类型闸（S23-B2）：只有 JSON（application/json 或 +json）才聚合改写；
 * SSE（text/event-stream 流式）、二进制、HTML、无 Content-Type 一律原 publisher 透传、
 * 不缓冲——聚合流式响应会破坏 SSE 的逐事件语义并白白占内存。
 */
class PluginBodySupportContentTypeGateTest {

    private static final Function<String, String> UPPER =
            body -> body.toUpperCase(java.util.Locale.ROOT);

    private static final DefaultDataBufferFactory BUFFERS = new DefaultDataBufferFactory();

    private static Flux<DataBuffer> toBuffers(Flux<String> body) {
        return body.map(s -> BUFFERS.wrap(s.getBytes(StandardCharsets.UTF_8)));
    }

    private static HttpHeaders headersOf(MediaType contentType) {
        HttpHeaders headers = new HttpHeaders();
        if (contentType != null) {
            headers.setContentType(contentType);
        }
        return headers;
    }

    private static String decodeLast(org.reactivestreams.Publisher<? extends DataBuffer> out) {
        return Flux.from(out).map(buf -> buf.toString(StandardCharsets.UTF_8)).blockLast();
    }

    @Test
    void jsonBodyIsAggregatedAndTransformed() {
        AtomicInteger contentLength = new AtomicInteger(-1);
        HttpHeaders headers = headersOf(MediaType.APPLICATION_JSON);
        Function<String, String> transformer = body -> {
            String modified = body.toUpperCase(java.util.Locale.ROOT);
            headers.setContentLength(modified.getBytes(StandardCharsets.UTF_8).length);
            contentLength.set(modified.length());
            return modified;
        };
        org.reactivestreams.Publisher<? extends DataBuffer> out =
                PluginBodySupport.transformedBodyOrSame(
                        toBuffers(Flux.just("{\"a\":1}")), transformer, headers);

        assertEquals("{\"A\":1}", decodeLast(out), "JSON 才聚合改写");
        assertEquals(7, contentLength.get(), "Content-Length 已按改写后长度重设");
    }

    @Test
    void sseStreamPassesThroughUntouchedAndUnbuffered() {
        Flux<DataBuffer> source = toBuffers(Flux.just("data: a", "data: b"));
        org.reactivestreams.Publisher<? extends DataBuffer> out =
                PluginBodySupport.transformedBodyOrSame(source, UPPER,
                        headersOf(MediaType.TEXT_EVENT_STREAM));

        assertSame(source, out, "text/event-stream 必须原 publisher 引用透传（不聚合、不缓冲）");
    }

    @Test
    void missingContentTypePassesThroughWithSameReference() {
        Flux<DataBuffer> source = toBuffers(Flux.just("opaque-bytes"));
        org.reactivestreams.Publisher<? extends DataBuffer> out =
                PluginBodySupport.transformedBodyOrSame(source, UPPER, headersOf(null));

        assertSame(source, out, "无 Content-Type 必须原 publisher 引用透传（不冒险聚合）");
    }

    @Test
    void htmlPassesThrough() {
        Flux<DataBuffer> source = toBuffers(Flux.just("<html/>"));
        org.reactivestreams.Publisher<? extends DataBuffer> out =
                PluginBodySupport.transformedBodyOrSame(source, UPPER, headersOf(MediaType.TEXT_HTML));
        assertSame(source, out, "HTML 不聚合改写");
    }

    @Test
    void jsonSubtypesLikeSuffixPlusJsonAreAggregated() {
        org.reactivestreams.Publisher<? extends DataBuffer> out =
                PluginBodySupport.transformedBodyOrSame(toBuffers(Flux.just("{\"a\":1}")), UPPER,
                        headersOf(MediaType.parseMediaType("application/vnd.api+json")));
        assertEquals("{\"A\":1}", decodeLast(out), "+json 子类型同口径聚合改写");
    }

    /** 单 Mono body（非 Flux）在 JSON 下也保持原引用（transformedBodyOrSame 既有口径）。 */
    @Test
    void nonFluxPublisherStillPassesThroughEvenForJson() {
        Mono<DataBuffer> source = Mono.just(BUFFERS.wrap("x".getBytes(StandardCharsets.UTF_8)));
        org.reactivestreams.Publisher<? extends DataBuffer> out =
                PluginBodySupport.transformedBodyOrSame(source, UPPER, headersOf(MediaType.APPLICATION_JSON));
        assertSame(source, out, "非 Flux publisher 既有口径：原样返回（JSON 也不聚合 Mono）");
    }
}
