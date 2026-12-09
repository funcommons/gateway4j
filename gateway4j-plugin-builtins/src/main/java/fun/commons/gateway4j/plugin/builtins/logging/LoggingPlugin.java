package fun.commons.gateway4j.plugin.builtins.logging;

import fun.commons.gateway4j.common.util.JsonUtils;
import fun.commons.gateway4j.common.constant.GatewayConstants;
import fun.commons.gateway4j.plugin.api.AbstractGatewayPlugin;
import fun.commons.gateway4j.plugin.api.DefaultPluginContext;
import fun.commons.gateway4j.plugin.api.GatewayPlugin;
import fun.commons.gateway4j.plugin.api.PluginChain;
import fun.commons.gateway4j.plugin.api.PluginConfig;
import fun.commons.gateway4j.plugin.api.PluginContext;
import fun.commons.gateway4j.plugin.api.ResponseDecoration;
import fun.commons.gateway4j.plugin.builtins.BuiltinPluginConstants;
import fun.commons.gateway4j.plugin.builtins.common.PluginConfigs;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.core.io.buffer.DefaultDataBufferFactory;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.http.server.reactive.ServerHttpRequestDecorator;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.http.server.reactive.ServerHttpResponseDecorator;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 日志插件（S23-B3 单链合并）。S23-B2 引擎换单链洋葱后，成对的 {@code logging-post}
 * 已无存在必要（旧 POST 实例在同一条链里以前置时机执行——实播里它在请求刚进来就打了
 * {@code status=200 OK duration=0ms}）——本类单实例一段洋葱：前置段记开始时间 + 请求
 * 日志，转发完成后置段打响应日志（成功 / 失败都打，错误继续向上传播）。
 *
 * <p><b>S23-B3 一并修的两处既有缺陷</b>：</p>
 * <ul>
 *   <li>{@code logRequestBody=true} 时前置段把请求体读掉后仍委派原 exchange——转发出去
 *       的 POST 请求体是空的（更早版本直接挂死到客户端超时）。修：读出字节后以
 *       {@link ServerHttpRequestDecorator} 覆写 {@code getBody()} 把体<b>放回</b>再委派
 *       （原 buffer 读完即 release；wrap 的是拷贝字节数组；空体不包装、委派原 exchange）；
 *       注：Spring 6.2 的 {@code ServerHttpRequest.Builder} 已无 {@code body(...)} 方法，
 *       放回体用 decorator 形态。</li>
 *   <li>{@code logResponseBody=true} 读取的 {@code response_body} 属性全仓无人写入——
 *       响应体日志是死功能。修：经 {@link ResponseDecoration#decorate} 注册一个
 *       <b>旁路拷贝</b>装饰器（{@code doOnNext} 里按 readable 区间拷贝字节、不移动读
 *       指针、不改写响应体，累计到 {@code maxBodySize} 截断），写回完成后置段打一条
 *       响应体日志（脱敏沿用 {@link LogDesensitizer}）；非文本类内容（SSE、二进制）
 *       不记录。重试重订阅经每请求一次闸收口（只注册一次）。</li>
 * </ul>
 */
public class LoggingPlugin extends AbstractGatewayPlugin {

    private static final Logger log = LoggerFactory.getLogger(LoggingPlugin.class);
    private static final int MAX_BODY_SIZE = 1024 * 1024;

    /** 响应体旁路拷贝暂存属性键（既有 {@code gw4j:response_body} 键，本批起活）。 */
    private static final String RESPONSE_BODY_ATTR =
            GatewayConstants.PLUGIN_CONTEXT_PREFIX + "response_body";

    /**
     * 每请求一次闸（exchange attribute）：重试算子重订阅下游时本插件 execute 会被再次
     * 调用——再注册一次工厂会叠加第二层旁路拷贝装饰器（日志翻倍）。同链不会出现两行同
     * plugin_id（S14-B4 已排除 GLOBAL 行进绑定），按插件类型命名不串行。
     */
    private static final String REGISTERED_ONCE_ATTR =
            GatewayConstants.PLUGIN_CONTEXT_PREFIX + "loggingBodyRegistered";

    private volatile LoggingPluginConfig config;

    public LoggingPlugin() {
        super(BuiltinPluginConstants.LOGGING, "日志插件", GatewayPlugin.PHASE_AROUND, 5);
    }

    /**
     * S24 位置模型（ADR-023）：引擎调用入口——开关与脱敏规则都按本链位置的<b>生效配置</b>
     * 行事；脱敏器按生效规则串经 {@link LogDesensitizers} 取（S24-B5 外部日志插件共用）。
     * {@code cfg} / {@code desensitizer} 在 execute 入口捕获并穿透所有闭包与装饰器——
     * 洋葱后置段跑在内层位置完成之后，不得回读实例字段（ADR-022）。
     */
    @Override
    public Mono<Void> execute(PluginContext ctx, PluginChain chain) {
        LoggingPluginConfig cfg = PluginConfigs.get(ctx, LoggingPluginConfig.class, () -> config);
        LogDesensitizer desensitizer = LogDesensitizers.of(cfg == null ? null : cfg.getDesensitizeRules());
        ServerWebExchange exchange = ctx.exchange();

        exchange.getAttributes().put(GatewayConstants.REQUEST_START_TIME_KEY, System.nanoTime());

        if (exchange.getAttributes().putIfAbsent(REGISTERED_ONCE_ATTR, Boolean.TRUE) == null) {
            maybeRegisterResponseBodyCopier(exchange, cfg);
        }

        if (cfg != null && cfg.isLogRequestBody()) {
            MediaType contentType = exchange.getRequest().getHeaders().getContentType();
            if (contentType != null && isTextBased(contentType)) {
                return logRequestBodyAndDelegate(exchange, chain, cfg, desensitizer);
            }
        }

        logRequestLine(exchange, null);
        return delegateAndLogResponse(exchange, chain, cfg, desensitizer);
    }

    /** 旧签名：无配置 ctx → 兜底定义配置（既有单测 / 第三方调用方语义不变）。 */
    @Override
    public Mono<Void> execute(ServerWebExchange exchange, PluginChain chain) {
        return execute(new DefaultPluginContext(exchange), chain);
    }

    /**
     * 读请求体 → 打请求日志 → 把体<b>放回</b>（decorator 覆写 getBody，字节为拷贝）→
     * 委派 → 响应日志。空体（GET / 无体请求）不包装、委派原 exchange。
     *
     * <p><b>F 步修复（P1）</b>：委派的 {@code chain.execute} 返回 {@code Mono<Void>}
     * ——空值完成。{@code flatMap} 的 mapper 产出空值会让下游 {@code switchIfEmpty}
     * <b>把无体分支再执行一次</b>（同一请求被委派两次：第一次带体、第二次体已耗尽
     * 为空体——上游被打两次、客户端拿到第二次的响应）。修法：委派结果
     * {@code thenReturn(Boolean.TRUE)} 抬回值信号，无体兜底不再误触发，{@code then()}
     * 收尾还原 Void 形态（与 engine DispatchRoutingFilter 对同款陷阱的防御同源）。</p>
     */
    private Mono<Void> logRequestBodyAndDelegate(ServerWebExchange exchange, PluginChain chain,
                                                 LoggingPluginConfig cfg, LogDesensitizer desensitizer) {
        int maxSize = cfg.getMaxBodySize() > 0 ? cfg.getMaxBodySize() : 4096;
        return DataBufferUtils.join(exchange.getRequest().getBody(), MAX_BODY_SIZE)
                .flatMap(buffer -> {
                    byte[] bytes;
                    try {
                        bytes = new byte[buffer.readableByteCount()];
                        buffer.read(bytes);
                    } finally {
                        DataBufferUtils.release(buffer);
                    }
                    String body = new String(bytes, StandardCharsets.UTF_8);
                    if (body.length() > maxSize) {
                        body = body.substring(0, maxSize) + "...(truncated)";
                    }
                    logRequestLine(exchange, desensitize(body, desensitizer));
                    return delegateAndLogResponse(exchangeWithRestoredBody(exchange, bytes), chain, cfg, desensitizer)
                            .thenReturn(Boolean.TRUE);
                })
                .switchIfEmpty(Mono.defer(() -> {
                    logRequestLine(exchange, null);
                    return delegateAndLogResponse(exchange, chain, cfg, desensitizer).thenReturn(Boolean.TRUE);
                }))
                .then();
    }

    /**
     * 把读出的请求体字节放回请求：decorator 覆写 getBody()（拷贝字节数组，非原始
     * buffer）。{@code getBody()} 经 {@code Flux.defer} <b>每次订阅</b>新包一份
     * {@code bytes.clone()}——同一请求体内存可被下游完整重读多次（转发只读一次是主
     * 路径，但 param-mapping / cryptor-request 等内层插件也读体，重订阅读空等于把
     * 体悄悄清零，F 步修复）；读出字节已是拷贝，原 Netty buffer 已在 join 后释放。
     */
    private ServerWebExchange exchangeWithRestoredBody(ServerWebExchange exchange, byte[] bytes) {
        ServerHttpRequest original = exchange.getRequest();
        ServerHttpRequest decorated = new ServerHttpRequestDecorator(original) {
            @Override
            public Flux<DataBuffer> getBody() {
                return Flux.defer(() -> Flux.just(DefaultDataBufferFactory.sharedInstance.wrap(bytes.clone())));
            }
        };
        return exchange.mutate().request(decorated).build();
    }

    private void logRequestLine(ServerWebExchange exchange, String body) {
        if (body != null) {
            log.info("[PRE] method={} path={} headers={} body={}",
                    exchange.getRequest().getMethod(),
                    exchange.getRequest().getPath().value(),
                    exchange.getRequest().getHeaders().size(),
                    body);
        } else {
            log.info("[PRE] method={} path={} headers={}",
                    exchange.getRequest().getMethod(),
                    exchange.getRequest().getPath().value(),
                    exchange.getRequest().getHeaders().size());
        }
    }

    /** 委派 + 洋葱后置段：成功与失败都打响应日志（失败时错误继续向上传播，不吞）。 */
    private Mono<Void> delegateAndLogResponse(ServerWebExchange exchange, PluginChain chain,
                                              LoggingPluginConfig cfg, LogDesensitizer desensitizer) {
        return chain.execute(exchange)
                .doOnSuccess(v -> logResponse(exchange, null, cfg, desensitizer))
                .doOnError(e -> logResponse(exchange, e, cfg, desensitizer));
    }

    /**
     * logResponseBody=true 时注册响应体<b>旁路拷贝</b>装饰器（晚绑定桥写回时应用）：
     * 只拷贝不改写——响应体按原样写给客户端，同时把文本类内容累计进 {@code gw4j:response_body}
     * 属性（截断到 maxBodySize），后置段的响应日志把它带出来。SSE / 二进制不记录。
     */
    private void maybeRegisterResponseBodyCopier(ServerWebExchange exchange, LoggingPluginConfig cfg) {
        if (cfg == null || !cfg.isLogResponseBody()) {
            return;
        }
        ResponseDecoration.decorate(exchange, response -> new ResponseBodyCopyingDecorator(response, exchange, cfg));
    }

    private void logResponse(ServerWebExchange exchange, Throwable error,
                             LoggingPluginConfig cfg, LogDesensitizer desensitizer) {
        Long startTime = exchange.getAttribute(GatewayConstants.REQUEST_START_TIME_KEY);
        long durationMs = startTime != null ? (System.nanoTime() - startTime) / 1_000_000 : -1;

        String bodyLog = "";
        if (cfg != null && cfg.isLogResponseBody()) {
            int maxSize = cfg.getMaxBodySize() > 0 ? cfg.getMaxBodySize() : 4096;
            Object captured = exchange.getAttribute(RESPONSE_BODY_ATTR);
            if (captured instanceof String body) {
                if (body.length() > maxSize) {
                    body = body.substring(0, maxSize) + "...(truncated)";
                }
                bodyLog = desensitize(body, desensitizer);
            }
        }

        if (error != null) {
            log.info("[POST] status={} duration={}ms path={} error={} body={}",
                    exchange.getResponse().getStatusCode(),
                    durationMs,
                    exchange.getRequest().getPath().value(),
                    error.getClass().getSimpleName(),
                    bodyLog);
        } else {
            log.info("[POST] status={} duration={}ms path={} body={}",
                    exchange.getResponse().getStatusCode(),
                    durationMs,
                    exchange.getRequest().getPath().value(),
                    bodyLog);
        }
    }

    @Override
    public void onConfigChange(PluginConfig pluginConfig) {
        this.config = JsonUtils.parseObject(pluginConfig.config(), LoggingPluginConfig.class);
    }

    private String desensitize(String text, LogDesensitizer desensitizer) {
        if (desensitizer != null) return desensitizer.desensitize(text);
        return text;
    }

    private boolean isTextBased(MediaType contentType) {
        return contentType.isCompatibleWith(MediaType.APPLICATION_JSON)
                || contentType.isCompatibleWith(MediaType.APPLICATION_FORM_URLENCODED)
                || contentType.isCompatibleWith(MediaType.TEXT_XML)
                || contentType.isCompatibleWith(MediaType.TEXT_PLAIN);
    }

    /**
     * 响应体旁路拷贝装饰器：{@code doOnNext} 里从 readable 区间拷字节（不移动读指针、
     * 不改写响应体——返回原 publisher），文本类内容累计（片段列表，写回完成时拼接）
     * 到 exchange 属性；非文本不拷。
     */
    private final class ResponseBodyCopyingDecorator extends ServerHttpResponseDecorator {

        private final ServerWebExchange exchange;
        /** 生效配置的截断上限（S24 位置模型：execute 入口捕获，写回时不再回读实例字段）。 */
        private final int maxBodySize;
        private final List<String> pieces = new ArrayList<>();
        private int capturedBytes;

        ResponseBodyCopyingDecorator(ServerHttpResponse delegate, ServerWebExchange exchange,
                                     LoggingPluginConfig cfg) {
            super(delegate);
            this.exchange = exchange;
            this.maxBodySize = cfg.getMaxBodySize() > 0 ? cfg.getMaxBodySize() : 4096;
        }

        @Override
        public Mono<Void> writeWith(org.reactivestreams.Publisher<? extends DataBuffer> body) {
            if (!(body instanceof Flux<? extends DataBuffer> flux)) {
                return super.writeWith(body);
            }
            MediaType contentType = getHeaders().getContentType();
            if (contentType == null || !isTextBased(contentType)) {
                return super.writeWith(body);
            }
            return super.writeWith(Flux.from(flux)
                    .doOnNext(buffer -> copyInto(buffer, maxBodySize))
                    // 后置段（logResponse）在链完成后才读属性——拼接在写回完成时刻落位
                    .doOnComplete(() -> exchange.getAttributes().put(RESPONSE_BODY_ATTR, String.join("", pieces))));
        }

        /**
         * 旁路拷贝：多留 <b>1 字节哨兵</b>（最多拷 {@code maxSize + 1} 字节）——后置段的
         * {@code body.length() > maxSize} 判断才能区分「恰好 max」与「被截断」，否则
         * 截断发生时日志静默少一截而无 {@code ...(truncated)} 标记（F 步修复）。截断
         * 只影响日志侧，写回体不受影响。
         */
        private void copyInto(DataBuffer buffer, int maxSize) {
            if (capturedBytes > maxSize) {
                return;
            }
            int take = Math.min(buffer.readableByteCount(), maxSize - capturedBytes + 1);
            ByteBuffer source = buffer.toByteBuffer(buffer.readPosition(), take);
            byte[] copy = new byte[take];
            source.get(copy);
            pieces.add(new String(copy, StandardCharsets.UTF_8));
            capturedBytes += take;
        }
    }
}
