package fun.commons.gateway4j.engine.filter;

import fun.commons.gateway4j.common.constant.ErrorCode;
import fun.commons.gateway4j.engine.web.GatewayErrorResponses;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.core.Ordered;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.net.ConnectException;
import java.net.http.HttpConnectTimeoutException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeoutException;

/**
 * S14-B7 网关上游失败的 HTTP 语义：标准网关口径是上游连不上 = 502 Bad Gateway、
 * 上游读超时 = 504 Gateway Timeout，而 SCG 默认把这两类异常原样放行给 Boot 的
 * {@code DefaultErrorWebExceptionHandler}（上游连不上/读超时一律裸 500「系统繁忙」，
 * 且 body 是 Boot 默认错误页而非项目信封）。本过滤器是整条 SCG 过滤器链的最外层
 * 兜底（order = {@code HIGHEST_PRECEDENCE + 1}，仅内于 {@code RemoveCachedBodyFilter}
 * 的 -2^31 清理层），把下游 {@code NettyRoutingFilter} 透传上来的上游异常按 cause
 * 链分类后改写为正确的 HTTP 语义。
 *
 * <p><b>分类口径</b>（cause 链逐层识别，先连接类后提前关闭、再超时类）：</p>
 * <ul>
 *   <li><b>连接建立失败 → 502</b>：{@link ConnectException}（实测上游拒连抛
 *       {@code io.netty.channel.AbstractChannel$AnnotatedConnectException}，即其子类；
 *       {@code io.netty.channel.ConnectTimeoutException} 同样继承
 *       {@code java.net.ConnectException}）、{@link HttpConnectTimeoutException}；</li>
 *   <li><b>上游提前关闭连接 → 502</b>（S15-B4-2）：Reactor Netty
 *       {@code PrematureCloseException}——上游接受了连接却提前断开不是「超时」，
 *       对齐 nginx {@code upstream_prematurely_closed} = 502；code 沿用
 *       {@code UPSTREAM_UNREACHABLE}(50200)，message「上游连接提前关闭」；</li>
 *   <li><b>上游响应等待失败 → 504</b>：Netty {@code ReadTimeoutException}
 *       （response-timeout 触发的实际类型）、其父类 Netty {@code TimeoutException}、
 *       {@code java.util.concurrent.TimeoutException}（Reactor {@code .timeout()}）、
 *       SCG 自有的 {@code org.springframework.cloud.gateway.support.TimeoutException}
 *       —— {@code NettyRoutingFilter} 对配置了 response-timeout 的路由用 Reactor
 *       {@code .timeout()} 超时并 onErrorMap 成 {@code ResponseStatusException(504)}
 *       （状态已对但 body 是 Boot 默认错误页，缺信封/X-Trace-Id/route_id；其 cause
 *       即 SCG TimeoutException，本过滤器据此接管渲染统一信封）；</li>
 *   <li><b>其余异常 → 原样传播</b>：不乱归。IO reset/中断/插件运行时等未分类异常
 *       保持既有 500 口径，由 Boot 默认错误处理器兜底。</li>
 * </ul>
 *
 * <p><b>不动的既有口径</b>（S14-B7 票面边界）：谓词不匹配 / 分发无目标的 404
 * （{@link DispatchRoutingFilter} 与 {@code GatewayErrorAdvice} 自答，过滤器链根本
 * 收不到错误）、插件自身异常（fail-open 继续 / on_error=close 503 均正常完成链，
 * 不产生错误信号）、on_error=close 的 503 短路。另外：响应已 committed（上游流式
 * 响应半途失败）不再二次写；链上已显式设置的非 5xx 状态码（某个过滤器/插件已经
 * 给出客户端答案）不覆盖。</p>
 *
 * <p>响应体与网关其余自答同形（{@link GatewayErrorResponses} 统一信封）并在尾部
 * 追加 {@code route_id}（SCG 匹配路由 id，无匹配为 null）与 {@code trace_id}
 * （与 {@code X-Trace-Id} 头同值）。WARN 一行（route_id、uri、异常类型、归类结果），
 * 不打堆栈——DEBUG 级别才打，热路径零堆栈开销。</p>
 */
public class UpstreamErrorMappingFilter implements GlobalFilter, Ordered {

    private static final Logger log = LoggerFactory.getLogger(UpstreamErrorMappingFilter.class);

    /**
     * 最外层兜底位：{@code HIGHEST_PRECEDENCE + 1} 仅内于 {@code RemoveCachedBodyFilter}
     * （order = -2^31，缓存体清理），保证本过滤器改写后的正常完成仍能穿过该清理层。
     * 参考 SCG 对「全局过滤器错误兜底」的推荐落位。
     */
    public static final int UPSTREAM_ERROR_FILTER_ORDER = Ordered.HIGHEST_PRECEDENCE + 1;

    /** cause 链深度防御：病态自引用的 cause 链不允许把分类循环变成死循环。 */
    private static final int MAX_CAUSE_DEPTH = 10;

    /** 归类结果：语义状态码 + 业务错误码（信封 body 的 code/message 来源）。 */
    enum UpstreamFailure {
        /** 连接建立失败（拒绝/连接超时）→ 502。 */
        UNREACHABLE(HttpStatus.BAD_GATEWAY, ErrorCode.UPSTREAM_UNREACHABLE, null),
        /**
         * S15-B4-2：上游提前关闭连接 → 502（沿用 {@code UPSTREAM_UNREACHABLE}(50200)，
         * message 覆写「上游连接提前关闭」）。nginx {@code upstream_prematurely_closed}
         * 同口径：上游接受了连接却提前断开不是「超时」。
         */
        PREMATURE_CLOSE(HttpStatus.BAD_GATEWAY, ErrorCode.UPSTREAM_UNREACHABLE, "上游连接提前关闭"),
        /** 上游响应等待失败（读超时）→ 504。 */
        TIMEOUT(HttpStatus.GATEWAY_TIMEOUT, ErrorCode.UPSTREAM_TIMEOUT, null);

        final HttpStatus status;
        final ErrorCode errorCode;
        /** message 覆写；null 时用 errorCode 自带 message（ErrorCode 码值唯一，不另开 50200 常量）。 */
        final String messageOverride;

        UpstreamFailure(HttpStatus status, ErrorCode errorCode, String messageOverride) {
            this.status = status;
            this.errorCode = errorCode;
            this.messageOverride = messageOverride;
        }

        /** 信封 body 的 message 来源。 */
        String message() {
            return messageOverride != null ? messageOverride : errorCode.message();
        }

        String label() {
            return this == TIMEOUT ? "timeout" : this == PREMATURE_CLOSE ? "premature-close" : "unreachable";
        }

        /** cause 链逐层分类；命中连接类立即返回（连接超时异常也是 ConnectException 子类）。 */
        static UpstreamFailure classify(Throwable error) {
            Throwable current = error;
            int depth = 0;
            while (current != null && depth++ < MAX_CAUSE_DEPTH) {
                if (current instanceof ConnectException || current instanceof HttpConnectTimeoutException) {
                    return UNREACHABLE;
                }
                // S15-B4-2：提前关闭从超时类挪出，单列 502
                if (current instanceof reactor.netty.http.client.PrematureCloseException) {
                    return PREMATURE_CLOSE;
                }
                if (current instanceof io.netty.handler.timeout.ReadTimeoutException
                        || current instanceof io.netty.handler.timeout.TimeoutException
                        || current instanceof TimeoutException
                        || current instanceof org.springframework.cloud.gateway.support.TimeoutException) {
                    return TIMEOUT;
                }
                current = current.getCause();
            }
            return null;
        }
    }

    @Override
    public int getOrder() {
        return UPSTREAM_ERROR_FILTER_ORDER;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        return chain.filter(exchange).onErrorResume(error -> {
            UpstreamFailure failure = UpstreamFailure.classify(error);
            if (failure == null) {
                // 未分类异常保持既有口径：原样传播给 Boot 默认错误处理器（500）
                return Mono.error(error);
            }
            if (exchange.getResponse().isCommitted()) {
                // 上游流式响应半途失败：响应头/体已写出，任何二次写都不可能成立
                log.debug("Upstream {} failure after response committed, letting connection abort: {}",
                        failure.label(), error.toString());
                return exchange.getResponse().setComplete();
            }
            HttpStatus existingStatus = httpStatus(exchange.getResponse().getStatusCode());
            if (existingStatus != null && !existingStatus.is5xxServerError()
                    && existingStatus.value() != HttpStatus.OK.value()) {
                // 链上已有显式非 5xx 决定（如插件/过滤器给出 4xx）：不覆盖，原样传播。
                // 注意：真实栈上 getStatusCode() 永不为 null —— ReactorServerHttpResponse
                // 未显式设状态时回退读 Netty 底层响应（缺省 200 OK），无法区分「显式 200」
                // 与「缺省 200」；故 200 一律视为未决定（放行映射），只有显式非 5xx 非 200
                // （4xx 等）才视为链上已有客户端答案。
                log.debug("Upstream {} failure but response status {} already set explicitly, not overriding",
                        failure.label(), existingStatus.value());
                return Mono.error(error);
            }
            String routeId = routeIdOf(exchange);
            log.warn("Upstream {} for route {} uri {} — responding {} ({}): {}",
                    failure.label(), routeId, exchange.getRequest().getURI(),
                    failure.status.value(), failure.errorCode.code(), error.toString());
            if (log.isDebugEnabled()) {
                log.debug("Upstream failure stack", error);
            }
            String traceId = GatewayErrorResponses.traceId(exchange);
            return GatewayErrorResponses.respond(exchange, failure.status,
                    upstreamBody(failure, routeId, traceId), traceId);
        });
    }

    /**
     * 统一信封 + S14-B7 追加字段（route_id / trace_id 与 {@code X-Trace-Id} 头同值）。
     * 前五个字段与 {@link GatewayErrorResponses#envelope(int, String)} 逐键同序。
     */
    private Map<String, Object> upstreamBody(UpstreamFailure failure, String routeId, String traceId) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", failure.errorCode.code());
        body.put("message", failure.message());
        body.put("data", null);
        body.put("success", false);
        body.put("fail", true);
        body.put("route_id", routeId);
        body.put("trace_id", traceId);
        return body;
    }

    private HttpStatus httpStatus(org.springframework.http.HttpStatusCode statusCode) {
        return statusCode instanceof HttpStatus status ? status : null;
    }

    private String routeIdOf(ServerWebExchange exchange) {
        org.springframework.cloud.gateway.route.Route scgRoute =
                exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR);
        return scgRoute != null ? scgRoute.getId() : null;
    }
}
