package fun.commons.gateway4j.plugin.builtins.common;

import fun.commons.gateway4j.common.constant.GatewayConstants;
import fun.commons.gateway4j.plugin.api.PluginChain;
import org.reactivestreams.Publisher;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.function.Function;

/**
 * S20-B3 CPD 提取：内置插件共用的请求/响应体改写骨架与客户端 IP 解析。
 * 消重前散落在 CryptorRequest / ParamMapping（请求体）、CryptorResponse /
 * ModifyResponse（响应体装饰器）、Security / AbstractExternalLogging（客户端 IP）。
 */
public final class PluginBodySupport {

    /** 与既有插件一致的 mapped_body 属性键（engine 侧按此约定透传改写后的请求体）。 */
    public static final String MAPPED_BODY_ATTRIBUTE =
            GatewayConstants.PLUGIN_CONTEXT_PREFIX + "mapped_body";

    private PluginBodySupport() {
    }

    /**
     * 请求体重写公共骨架：join（限长）→ transformer → 无变化放行原请求；
     * 有变化则改写 Content-Length 并把新 body 放入 mapped_body 属性后放行 mutated exchange。
     */
    public static Mono<Void> rewriteRequestBody(ServerWebExchange exchange, PluginChain chain,
                                                Function<String, String> transformer, int maxBodySize) {
        return DataBufferUtils.join(exchange.getRequest().getBody(), maxBodySize)
                .flatMap(dataBuffer -> {
                    byte[] bytes = new byte[dataBuffer.readableByteCount()];
                    dataBuffer.read(bytes);
                    DataBufferUtils.release(dataBuffer);
                    String body = new String(bytes, StandardCharsets.UTF_8);

                    String modified = transformer.apply(body);
                    if (modified.equals(body)) {
                        return chain.execute(exchange);
                    }

                    byte[] modifiedBytes = modified.getBytes(StandardCharsets.UTF_8);
                    DataBuffer outBuffer = new org.springframework.core.io.buffer.DefaultDataBufferFactory().wrap(modifiedBytes);

                    ServerWebExchange mutated = exchange.mutate().request(builder -> {
                        builder.headers(headers -> headers.setContentLength(modifiedBytes.length));
                    }).build();

                    mutated.getAttributes().put(MAPPED_BODY_ATTRIBUTE, Flux.just(outBuffer));
                    return chain.execute(mutated);
                })
                .switchIfEmpty(chain.execute(exchange));
    }

    /**
     * 响应体装饰公共骨架：聚合 Flux 体 → transformer → 重设 Content-Length → 包回 buffer。
     * 调用方（装饰器自身）用 {@code super.writeWith(…)} 写回结果，避免递归。
     */
    public static Mono<DataBuffer> transformResponseBody(Flux<? extends DataBuffer> body,
                                                         Function<String, String> transformer,
                                                         HttpHeaders headers) {
        return body.reduce(new StringBuilder(),
                        (sb, buf) -> sb.append(buf.toString(StandardCharsets.UTF_8)))
                .map(StringBuilder::toString)
                .flatMap(bodyStr -> {
                    String modified = transformer.apply(bodyStr);
                    byte[] bytes = modified.getBytes(StandardCharsets.UTF_8);
                    headers.setContentLength(bytes.length);
                    return Mono.just(new org.springframework.core.io.buffer.DefaultDataBufferFactory().wrap(bytes));
                });
    }

    /**
     * 响应体装饰器公共入口（S23-B2 起含内容类型闸）：响应是 JSON
     * （{@code application/json} 或 {@code +json} 子类型）且体为 Flux 时返回聚合转换
     * 后的结果（调用方以 {@code super.writeWith(…)} 写回，避免递归回装饰器覆写）；
     * 其余（SSE {@code text/event-stream} 流式、二进制、HTML、无 Content-Type、非 Flux
     * 体）一律<b>原 publisher 引用透传</b>——聚合流式响应会破坏 SSE 逐事件语义并无谓
     * 占内存，非 JSON 文本/二进制的 JSON-Path 改写无意义。
     *
     * <p>转换产物特意以 <b>Flux</b> 形态交回：装饰器叠加时（S23 单链多响应改写插件），
     * 外层装饰器的 {@code super.writeWith} 把结果交给内层装饰器，若产物是 Mono，内层
     * 的「非 Flux 透传」分支会跳过聚合改写（实测：modify-response 在外时 cryptor 的
     * 加密静默失效）——统一 Flux 形态让每个 JSON 装饰器都能再聚合。</p>
     */
    public static Publisher<? extends DataBuffer> transformedBodyOrSame(Publisher<? extends DataBuffer> body,
                                                                        Function<String, String> transformer,
                                                                        HttpHeaders headers) {
        if (!isJsonContentType(headers.getContentType())) {
            return body;
        }
        if (body instanceof Flux<? extends DataBuffer> flux) {
            return transformResponseBody(flux, transformer, headers).flux();
        }
        return body;
    }

    /** JSON 内容类型判定：application/json 兼容类型，或 {@code +json} 结构化子类型。 */
    private static boolean isJsonContentType(org.springframework.http.MediaType contentType) {
        if (contentType == null) {
            return false;
        }
        if (org.springframework.http.MediaType.APPLICATION_JSON.isCompatibleWith(contentType)) {
            return true;
        }
        String subtype = contentType.getSubtype();
        return subtype != null && subtype.toLowerCase(java.util.Locale.ROOT).endsWith("+json");
    }

    /** 客户端 IP 解析：X-Forwarded-For 首段 → X-Real-IP → remoteAddress → "unknown"。 */
    public static String resolveClientIp(ServerWebExchange exchange) {
        String ip = exchange.getRequest().getHeaders().getFirst("X-Forwarded-For");
        if (ip != null && !ip.isEmpty()) {
            return ip.split(",")[0].trim();
        }
        ip = exchange.getRequest().getHeaders().getFirst("X-Real-IP");
        if (ip != null && !ip.isEmpty()) {
            return ip.trim();
        }
        InetSocketAddress remoteAddress = exchange.getRequest().getRemoteAddress();
        return remoteAddress != null ? remoteAddress.getAddress().getHostAddress() : "unknown";
    }
}
