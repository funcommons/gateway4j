package fun.commons.gateway4j.admin.service;

import fun.commons.gateway4j.admin.model.V2DebugReplayRequest;
import fun.commons.gateway4j.common.constant.ErrorCode;
import fun.commons.gateway4j.common.constant.GatewayConstants;
import fun.commons.gateway4j.common.exception.BusinessException;
import fun.commons.gateway4j.common.model.Route;
import fun.commons.gateway4j.common.security.OutboundAddressGuard;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * S11a 影子回放服务（UI v2 契约 docs/archive/ui-v2/实施契约.md S11，2026-11-05 已裁决）：
 * 把调试台构造的请求<b>真实转发</b>到网关数据面（携带 {@code X-Gw4j-Shadow} 口令头，
 * 引擎据此豁免统计、插件链照跑），并内嵌 {@link RouteSimulateService} 的静态预测段。
 *
 * <p>行为口径：</p>
 * <ul>
 *   <li>route_id 仅 admin 侧校验（数据面无 route_id 直查，path 首命中）：不存在或
 *       非 PUBLISHED → {@link BusinessException}(ROUTE_NOT_FOUND=10601)；</li>
 *   <li>网关的任何 HTTP 响应（含 4xx/5xx）都进结果路径：status/headers/body 原样
 *       回传、latency_ms 照记（C 步契约「4xx/5xx 不抛」，V 轮实播评审缺陷①修复）；
 *       仅传输级失败（connect 1s / read 3s 超时、连接拒绝、DNS、响应体读取中断）
 *       → {@link BusinessException}(SERVICE_UNAVAILABLE=10607)；</li>
 *   <li>响应 Map（snake_case）：{@code status}（上游真实状态码）、{@code latency_ms}
 *       （回放墙钟 ≥0）、{@code headers}（上游响应头）、{@code body}（响应体，&gt;64KB
 *       截断为前 65536 字符前缀）、{@code simulate}（预测段原样内嵌，不做拷贝改造）。</li>
 * </ul>
 */
@Slf4j
@Service
public class DebugReplayService {

    /** 连接超时 1s（MonitorTimeseriesService buildPrometheusClient 同款 HttpClient 基座）。 */
    private static final int CONNECT_TIMEOUT_MS = 1000;
    /** 读超时 3s：调试回放不能把管理线程挂死在上游。 */
    private static final int READ_TIMEOUT_MS = 3000;
    /** 响应体截断上限 64KB（=65536 字符前缀）。 */
    static final int MAX_BODY_CHARS = 64 * 1024;

    private final RouteService routeService;
    private final RouteSimulateService simulateService;
    private final String gatewayBaseUrl;
    private final String shadowToken;
    /** S18-B2 出站地址守卫：回放目标（base+path）先过 CIDR 黑名单再发请求。 */
    private final OutboundAddressGuard guard;
    /** S18-B2 写路径守卫：目标路由的 upstream_url 同口径（10611/OUTBOUND_BLOCKED，S20-B2 与写路径统一）。 */
    private final UpstreamPolicyGuard upstreamPolicy;
    private final RestClient restClient;

    /**
     * Spring 装配入口：守卫 bean 由 {@code SecurityGuardConfiguration} 提供
     * （{@code gateway4j.security.blocked-cidrs} 可在 admin yml 覆盖）。
     */
    @org.springframework.beans.factory.annotation.Autowired
    public DebugReplayService(RouteService routeService,
                              RouteSimulateService simulateService,
                              @Value("${gateway4j.debug.gateway-base-url:}") String gatewayBaseUrl,
                              @Value("${gateway4j.debug.shadow-token:}") String shadowToken,
                              OutboundAddressGuard guard,
                              UpstreamPolicyGuard upstreamPolicy) {
        this.routeService = routeService;
        this.simulateService = simulateService;
        this.gatewayBaseUrl = gatewayBaseUrl;
        this.shadowToken = shadowToken;
        this.guard = guard == null ? new OutboundAddressGuard() : guard;
        this.upstreamPolicy = upstreamPolicy == null ? new UpstreamPolicyGuard() : upstreamPolicy;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(CONNECT_TIMEOUT_MS);
        factory.setReadTimeout(READ_TIMEOUT_MS);
        this.restClient = RestClient.builder().requestFactory(factory).build();
    }

    /** 便捷构造（既有测试/手工装配口径）：缺省黑名单守卫。 */
    public DebugReplayService(RouteService routeService,
                              RouteSimulateService simulateService,
                              @Value("${gateway4j.debug.gateway-base-url:}") String gatewayBaseUrl,
                              @Value("${gateway4j.debug.shadow-token:}") String shadowToken) {
        this(routeService, simulateService, gatewayBaseUrl, shadowToken,
                new OutboundAddressGuard(), null);
    }

    /**
     * 回放一次调试请求。
     *
     * @param request 回放请求体（path/method/headers/query/body）
     * @param routeId 目标路由 id（仅做 PUBLISHED 校验，转发走网关正常决策）
     * @return status/latency_ms/headers/body/simulate 五键响应 Map
     */
    public Map<String, Object> replay(V2DebugReplayRequest request, Long routeId) {
        Route route = validateRoute(routeId);
        // S18-B2：目标路由的 upstream_url 再查一道出站黑名单——回放经网关转发后
        // 真实外连的就是这个地址（网关 base 是回环，守卫放行；上游是元数据地址则
        // 真实请求会打到 link-local）。命中 → 业务错 10611（OUTBOUND_BLOCKED，与本
        // 服务 base 守卫同一 BusinessException 形态），请求不发。
        if (upstreamPolicy.blocked(route.getUpstreamUrl())) {
            log.warn("[调试回放] 目标路由上游被安全策略禁止，已拦截: route_id={} upstream={}",
                    routeId, route.getUpstreamUrl());
            throw new BusinessException(ErrorCode.OUTBOUND_BLOCKED);
        }

        Map<String, String> headers = request.headers() == null ? Map.of() : request.headers();
        Map<String, String> query = request.query() == null ? Map.of() : request.query();

        Map<String, Object> result = new LinkedHashMap<>();
        // 预测段先行（纯 DB 聚合，不触达上游），结果原样内嵌（契约：不做拷贝改造）
        result.put("simulate", simulateService.simulate(request.path(), request.method(), headers, query));

        String method = request.method() == null || request.method().isBlank()
                ? "GET" : request.method().toUpperCase(java.util.Locale.ROOT);
        URI uri = buildUri(request.path(), query);

        // S18-B2：回放目标先过出站守卫再发任何请求——base+path 拼出的完整 URL 命中
        // CIDR 黑名单（link-local/云元数据段）或非 http/https → 业务错 10611
        // （OUTBOUND_BLOCKED），绝不发出真实请求（base 为空时 path 即完整目标，
        // 是典型 SSRF 注入面）。
        if (guard.blocked(uri.toString())) {
            log.warn("[调试回放] 目标地址被安全策略禁止，已拦截: {}", uri);
            throw new BusinessException(ErrorCode.OUTBOUND_BLOCKED);
        }

        long start = System.nanoTime();
        ResponseEntity<String> entity;
        try {
            RestClient.RequestBodySpec spec = restClient.method(HttpMethod.valueOf(method))
                    .uri(uri)
                    .headers(httpHeaders -> {
                        headers.forEach(httpHeaders::add);
                        if (shadowToken != null && !shadowToken.isBlank()) {
                            httpHeaders.add(GatewayConstants.SHADOW_HEADER, shadowToken);
                        }
                    });
            RestClient.RequestHeadersSpec<?> headersSpec = request.body() == null
                    ? spec : spec.body(request.body());
            // 4xx/5xx 不抛（V 轮评审缺陷①修复）：RestClient 的 status handler 链尾恒挂内置
            // defaultHandler（isError → 抛 HttpServerErrorException/HttpClientErrorException），
            // 故必须注册一个【匹配 isError 的 no-op handler】抢先命中且不抛——响应才会按
            // 正常路径读体并 toEntity 返回。此前 onStatus(status -> false, no-op) 谓词永不命中，
            // 500 仍落进内置 handler 抛异常、被误判为「网关不可达」10607。
            entity = headersSpec.retrieve()
                    .onStatus(HttpStatusCode::isError, (req, res) -> { })
                    .toEntity(String.class);
        } catch (BusinessException e) {
            throw e;
        } catch (ResourceAccessException e) {
            // 仅传输级失败才映射 10607：ResourceAccessException（connect 1s / read 3s 超时、
            // 连接拒绝、DNS）。S20-B3：拆 catch 替代 instanceof 判定（AvoidInstanceofChecksInCatchClause）。
            log.warn("[调试回放] 网关不可达/超时（{}{}）: {}", gatewayBaseUrl, request.path(), e.toString());
            throw new BusinessException(ErrorCode.SERVICE_UNAVAILABLE, e.getClass().getSimpleName(), e);
        } catch (RestClientException e) {
            // 底层 IO 中断（响应体读取时断连/超时，DefaultRestClient 包装为
            // cause=IOException 的 RestClientException）。其余异常原样上抛，不得误标「网关不可达」。
            if (e.getCause() instanceof IOException) {
                log.warn("[调试回放] 网关不可达/超时（{}{}）: {}", gatewayBaseUrl, request.path(), e.toString());
                throw new BusinessException(ErrorCode.SERVICE_UNAVAILABLE, e.getClass().getSimpleName(), e);
            }
            throw e;
        }
        long latencyMs = Math.max(0, (System.nanoTime() - start) / 1_000_000);

        result.put("status", entity.getStatusCode().value());
        result.put("latency_ms", latencyMs);
        Map<String, Object> responseHeaders = new LinkedHashMap<>();
        entity.getHeaders().forEach((name, values) ->
                responseHeaders.put(name, values == null || values.isEmpty() ? "" : values.get(0)));
        result.put("headers", responseHeaders);
        String body = entity.getBody();
        result.put("body", body != null && body.length() > MAX_BODY_CHARS
                ? body.substring(0, MAX_BODY_CHARS) : body);
        return result;
    }

    /** route_id 仅 admin 侧校验：不存在 / 非 PUBLISHED（DRAFT/OFFLINE）→ ROUTE_NOT_FOUND。 */
    private Route validateRoute(Long routeId) {
        if (routeId == null) {
            throw new BusinessException(ErrorCode.ROUTE_NOT_FOUND);
        }
        Route route = routeService.getById(routeId);
        if (route == null || !"PUBLISHED".equals(route.getStatus())) {
            throw new BusinessException(ErrorCode.ROUTE_NOT_FOUND);
        }
        return route;
    }

    /** {gateway-base-url}{path}?{query}：path 原样拼接，query 走 form URL 编码（顺序不敏感）。 */
    private URI buildUri(String path, Map<String, String> query) {
        StringBuilder sb = new StringBuilder(gatewayBaseUrl == null ? "" : gatewayBaseUrl);
        if (path == null || path.isEmpty()) {
            sb.append('/');
        } else {
            if (!gatewayBaseUrl.endsWith("/") && !path.startsWith("/")) {
                sb.append('/');
            }
            sb.append(path);
        }
        if (!query.isEmpty()) {
            StringBuilder qs = new StringBuilder();
            for (Map.Entry<String, String> entry : query.entrySet()) {
                if (qs.length() > 0) {
                    qs.append('&');
                }
                qs.append(URLEncoder.encode(entry.getKey() == null ? "" : entry.getKey(), StandardCharsets.UTF_8))
                        .append('=')
                        .append(URLEncoder.encode(entry.getValue() == null ? "" : entry.getValue(),
                                StandardCharsets.UTF_8));
            }
            sb.append('?').append(qs);
        }
        return URI.create(sb.toString());
    }
}
