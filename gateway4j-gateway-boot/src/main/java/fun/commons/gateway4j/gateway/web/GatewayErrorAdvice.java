package fun.commons.gateway4j.gateway.web;

import fun.commons.gateway4j.common.constant.ErrorCode;
import fun.commons.gateway4j.engine.web.GatewayErrorResponses;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.reactive.resource.NoResourceFoundException;
import org.springframework.web.server.ServerWebExchange;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 404 兜底（网关数据面）：SCG 没有任何路由匹配时，{@code RoutePredicateHandlerMapping}
 * 不命中，DispatcherHandler 落到静态资源处理并抛出 {@link NoResourceFoundException}；
 * framework4j-web 的全局兜底 advice 会把它吞成 500「系统繁忙」，掩盖了"路径未注册"
 * 的真实语义。
 *
 * <p>这里用最高优先级的 advice 先行接管该异常，返回 404 + 统一信封结构，
 * 保证"未匹配任何路由 = 网关明确的 404（非转发）"。<b>实现落点选型（S17-B1）</b>：
 * 该异常产生于 DispatcherHandler 的异常解析层——{@code RoutePredicateHandlerMapping}
 * 未命中意味着 SCG 过滤器链根本不会执行，最外层的
 * {@code UpstreamErrorMappingFilter} 拦不到它；而自定义 {@code ErrorWebExceptionHandler}
 * 只有在 advice 未消化异常时才会被调到，属第二道兜底，单独实现是死代码（除非拆掉
 * advice，反而扩大改动面）。故沿用本 advice——它已是该异常的第一响应者，S17-B1
 * 只改写 body 口径。</p>
 *
 * <p>S17-B1 S-11：信封从「Spring 原文」（code=404、message="Not Found: No static
 * resource …"）改为一一对应的 {@code ErrorCode.ROUTE_NOT_MATCHED(40400)}「无匹配路由」，
 * body 尾部带 {@code trace_id}（与 {@code X-Trace-Id} 头同值，同一次
 * {@link GatewayErrorResponses#traceId} 解析，二者不可能漂移）。口径边界：只处理
 * 「无匹配路由」类 404——该异常仅在网关侧无路由命中时产生，上游真实回的 404 是
 * 上游响应、原样透流不产生异常，不经本码；advice 只在异常路径被调，已写出的响应
 * 不存在被覆盖的问题。</p>
 */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
public class GatewayErrorAdvice {

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<Map<String, Object>> notFound(NoResourceFoundException e, ServerWebExchange exchange) {
        String traceId = GatewayErrorResponses.traceId(exchange);
        Map<String, Object> body = new LinkedHashMap<>(GatewayErrorResponses.envelope(
                ErrorCode.ROUTE_NOT_MATCHED.code(), ErrorCode.ROUTE_NOT_MATCHED.message()));
        body.put("trace_id", traceId);
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .header(GatewayErrorResponses.TRACE_HEADER, traceId)
                .body(body);
    }
}
