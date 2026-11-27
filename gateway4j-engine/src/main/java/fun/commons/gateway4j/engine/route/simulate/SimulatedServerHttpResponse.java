package fun.commons.gateway4j.engine.route.simulate;

import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferFactory;
import org.springframework.core.io.buffer.DefaultDataBufferFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseCookie;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import reactor.core.publisher.Mono;

import java.util.function.Supplier;

/**
 * S13-B4 模拟响应：与 {@link SimulatedServerHttpRequest} 同包的最小
 * {@link ServerHttpResponse}（不依赖 spring-test）。SCG 路由过滤器对响应的写面：
 * <ul>
 *   <li>headers（RedirectTo 写 Location、AddResponseHeader/DedupeResponseHeader 等
 *       读写——直接落在可读的 {@link HttpHeaders} 上）；</li>
 *   <li>statusCode（SetStatus / RedirectTo 经
 *       {@code ServerWebExchangeUtils#setResponseStatus} 写入）；</li>
 *   <li>{@code setComplete()}（RedirectTo 的终止形态）→ 记录 completed 并
 *       {@code Mono.empty()}——过滤器链据此判定「终止态」。</li>
 * </ul>
 * 写体（writeWith/writeAndFlushWith）模拟上不会有真实下游输出，返回空 Mono 并置
 * committed；{@code beforeCommit} 只记录不执行（模拟不做真实提交）。
 */
public final class SimulatedServerHttpResponse implements ServerHttpResponse {

    private static final DataBufferFactory BUFFER_FACTORY = DefaultDataBufferFactory.sharedInstance;

    private final HttpHeaders headers = new HttpHeaders();
    private final MultiValueMap<String, ResponseCookie> cookies = new LinkedMultiValueMap<>();

    private HttpStatusCode statusCode;
    private boolean committed;
    private boolean completed;

    @Override
    public HttpHeaders getHeaders() {
        return headers;
    }

    @Override
    public DataBufferFactory bufferFactory() {
        return BUFFER_FACTORY;
    }

    @Override
    public void beforeCommit(Supplier<? extends Mono<Void>> action) {
        // 模拟不真实提交响应，commit 前置动作只记录语义（此处不执行）
    }

    @Override
    public boolean isCommitted() {
        return committed;
    }

    @Override
    public Mono<Void> writeWith(org.reactivestreams.Publisher<? extends DataBuffer> body) {
        this.committed = true;
        return Mono.empty();
    }

    @Override
    public Mono<Void> writeAndFlushWith(
            org.reactivestreams.Publisher<? extends org.reactivestreams.Publisher<? extends DataBuffer>> body) {
        this.committed = true;
        return Mono.empty();
    }

    @Override
    public Mono<Void> setComplete() {
        this.committed = true;
        this.completed = true;
        return Mono.empty();
    }

    @Override
    public boolean setStatusCode(HttpStatusCode status) {
        if (this.committed) {
            return false;
        }
        this.statusCode = status;
        return true;
    }

    @Override
    public HttpStatusCode getStatusCode() {
        return statusCode;
    }

    @Override
    public MultiValueMap<String, ResponseCookie> getCookies() {
        return cookies;
    }

    @Override
    public void addCookie(ResponseCookie cookie) {
        if (cookie != null) {
            cookies.add(cookie.getName(), cookie);
        }
    }

    /** setComplete() 是否被调用过（RedirectTo/SetStatus 类终止态判据之一）。 */
    public boolean isCompleted() {
        return completed;
    }
}
