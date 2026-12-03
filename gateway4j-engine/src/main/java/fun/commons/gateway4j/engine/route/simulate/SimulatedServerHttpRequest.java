package fun.commons.gateway4j.engine.route.simulate;

import fun.commons.gateway4j.common.util.RoutePathUtils;
import org.springframework.http.HttpCookie;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.server.RequestPath;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import reactor.core.publisher.Flux;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * S13-B4 模拟请求：管理面「路由模拟」对模拟请求求值谓词/过滤器用的最小
 * {@link ServerHttpRequest}——<b>不依赖 spring-test</b>（test scope，生产 classpath
 * 没有），只实现 SCG 谓词/过滤器工厂真正消费的面：
 * <ul>
 *   <li>method / URI / {@link RequestPath}（{@code pathWithinApplication} = 全路径，
 *       与引擎 path 谓词的消费形态一致）；</li>
 *   <li>headers（{@link HttpHeaders}，入参原样承载；Host 头缺失时回落 localhost）；</li>
 *   <li>query params（入参 map → {@link MultiValueMap}，解码值，与
 *       {@code getQueryParams()} 的真实语义一致）；</li>
 *   <li>cookies（解析 Cookie 头 → {@link HttpCookie}）；</li>
 *   <li>remote address（{@code ip:port} / 裸 IP → <b>已解析</b>
 *       {@link InetSocketAddress}——SCG RemoteAddr 谓词与引擎
 *       {@code RouteConditionMatcher#matchRemoteAddr} 都要求
 *       {@code getAddress() != null}；主机名 → unresolved（CIDR 判不到，与
 *       「CIDR 只匹配地址字面量」的现实一致）；</li>
 *   <li>{@code mutate()} 不覆写——接口 default（{@code DefaultServerHttpRequestBuilder}）
 *       产出的 {@code MutatedServerHttpRequest} 以本实例为 delegate，过滤器改写
 *       path/header 后链尾看到的是改后的请求。</li>
 * </ul>
 */
public final class SimulatedServerHttpRequest implements ServerHttpRequest {

    /** Host 头缺失时的回落主机（模拟请求不来自网络，无真实 Host）。 */
    public static final String DEFAULT_HOST = "localhost";

    private static final java.util.concurrent.atomic.AtomicInteger SEQ = new java.util.concurrent.atomic.AtomicInteger();

    private final String id;
    private final HttpMethod method;
    private final URI uri;
    private final RequestPath path;
    private final HttpHeaders headers;
    private final MultiValueMap<String, String> queryParams;
    private final MultiValueMap<String, HttpCookie> cookies;
    private final Map<String, Object> attributes;
    private final InetSocketAddress remoteAddress;

    private SimulatedServerHttpRequest(String id, HttpMethod method, URI uri, RequestPath path,
                                       HttpHeaders headers, MultiValueMap<String, String> queryParams,
                                       MultiValueMap<String, HttpCookie> cookies,
                                       Map<String, Object> attributes, InetSocketAddress remoteAddress) {
        this.id = id;
        this.method = method;
        this.uri = uri;
        this.path = path;
        this.headers = headers;
        this.queryParams = queryParams;
        this.cookies = cookies;
        this.attributes = attributes;
        this.remoteAddress = remoteAddress;
    }

    /**
     * 构造模拟请求。
     *
     * @param path          请求路径（缺前导 "/" 会补上；不带 query）
     * @param method        HTTP 方法（空/缺省 GET）
     * @param headers       请求头（Host 头缺失时回落 localhost；Cookie 头会解析成 cookies）
     * @param query         查询参数（单值 map；值保持解码语义）
     * @param remoteAddress 客户端地址（{@code ip} 或 {@code ip:port}，IPv6 可带 []；可空）
     */
    public static SimulatedServerHttpRequest of(String path, String method,
                                                Map<String, String> headers,
                                                Map<String, String> query,
                                                String remoteAddress) {
        // path 里误带的 query 串拆回 query（path 字段语义 = 纯路径；防御合并，不丢弃）
        String normalizedPath;
        MultiValueMap<String, String> queryParams = new LinkedMultiValueMap<>();
        String pathOnly = path;
        if (pathOnly != null) {
            int q = pathOnly.indexOf('?');
            if (q >= 0) {
                parseRawQuery(pathOnly.substring(q + 1), queryParams);
                // S20-B3 AvoidReassigningParameters：拆 query 走局部变量，入参不复写
                pathOnly = pathOnly.substring(0, q);
            }
        }
        normalizedPath = RoutePathUtils.normalizeRequestPath(pathOnly);
        String normalizedMethod = method == null || method.isBlank()
                ? "GET" : method.toUpperCase(Locale.ROOT);

        // Host 头：大小写不敏感查找（HttpHeaders 口径），缺失回落 localhost
        HttpHeaders httpHeaders = new HttpHeaders();
        String hostHeader = null;
        if (headers != null) {
            for (Map.Entry<String, String> entry : headers.entrySet()) {
                if (entry.getKey() == null) {
                    continue;
                }
                httpHeaders.add(entry.getKey(), entry.getValue());
                if (HttpHeaders.HOST.equalsIgnoreCase(entry.getKey())) {
                    hostHeader = entry.getValue();
                }
            }
        }
        String host = hostHeader == null || hostHeader.isBlank() ? DEFAULT_HOST : hostHeader.trim();
        String hostname = host;
        int port = -1;
        if (host.startsWith("[") && host.indexOf(']') > 0) {
            int close = host.indexOf(']');
            hostname = host.substring(1, close);
            String tail = host.substring(close + 1);
            if (tail.startsWith(":")) {
                port = parsePort(tail.substring(1));
            }
        } else {
            int colon = host.lastIndexOf(':');
            if (colon > 0 && host.indexOf(':') == colon) {
                port = parsePort(host.substring(colon + 1));
                hostname = host.substring(0, colon);
            }
        }
        if (hostHeader == null || hostHeader.isBlank()) {
            httpHeaders.set(HttpHeaders.HOST, DEFAULT_HOST);
        }

        MultiValueMap<String, String> queryParamsRef = queryParams;
        if (query != null) {
            for (Map.Entry<String, String> entry : query.entrySet()) {
                if (entry.getKey() != null) {
                    queryParamsRef.add(entry.getKey(), entry.getValue() == null ? "" : entry.getValue());
                }
            }
        }

        URI uri = buildUri(hostname, port, normalizedPath, queryParams);
        RequestPath requestPath = RequestPath.parse(uri, "");

        MultiValueMap<String, HttpCookie> cookies = parseCookies(httpHeaders.getFirst(HttpHeaders.COOKIE));
        Map<String, Object> attributes = new LinkedHashMap<>();

        return new SimulatedServerHttpRequest("simulated-" + SEQ.incrementAndGet(),
                HttpMethod.valueOf(normalizedMethod), uri, requestPath, httpHeaders,
                queryParams, cookies, attributes, parseRemoteAddress(remoteAddress));
    }

    /** URI 与 queryParams 同源：query 值编码进 URI，params map 保留解码值。 */
    private static URI buildUri(String hostname, int port, String path, MultiValueMap<String, String> queryParams) {
        StringBuilder uriString = new StringBuilder("http://");
        if (hostname.indexOf(':') >= 0 && !hostname.startsWith("[")) {
            uriString.append('[').append(hostname).append(']');
        } else {
            uriString.append(hostname);
        }
        if (port > 0) {
            uriString.append(':').append(port);
        }
        uriString.append(path);
        if (!queryParams.isEmpty()) {
            StringBuilder qs = new StringBuilder();
            for (Map.Entry<String, java.util.List<String>> entry : queryParams.entrySet()) {
                for (String value : entry.getValue()) {
                    if (qs.length() > 0) {
                        qs.append('&');
                    }
                    qs.append(URLEncoder.encode(entry.getKey(), StandardCharsets.UTF_8));
                    qs.append('=');
                    qs.append(URLEncoder.encode(value, StandardCharsets.UTF_8));
                }
            }
            uriString.append('?').append(qs);
        }
        try {
            return URI.create(uriString.toString());
        } catch (IllegalArgumentException e) {
            // path/query 含非法字符（空格等）：路径按 URI 规则编码后重试
            String encodedPath = org.springframework.web.util.UriComponentsBuilder.fromPath(path)
                    .encode().build().toUriString();
            return URI.create(uriString.substring(0, uriString.indexOf(path)) + encodedPath
                    + (qsOf(queryParams)));
        }
    }

    private static String qsOf(MultiValueMap<String, String> queryParams) {
        StringBuilder qs = new StringBuilder();
        for (Map.Entry<String, java.util.List<String>> entry : queryParams.entrySet()) {
            for (String value : entry.getValue()) {
                qs.append(qs.length() == 0 ? "" : "&")
                        .append(URLEncoder.encode(entry.getKey(), StandardCharsets.UTF_8))
                        .append('=')
                        .append(URLEncoder.encode(value, StandardCharsets.UTF_8));
            }
        }
        return qs.isEmpty() ? "" : "?" + qs;
    }

    /** path 上误带的 query 串（a=1&b=2）→ 解码参数（与 getQueryParams 的解码语义一致）。 */
    private static void parseRawQuery(String rawQuery, MultiValueMap<String, String> target) {
        if (rawQuery == null || rawQuery.isBlank()) {
            return;
        }
        for (String pair : rawQuery.split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int eq = pair.indexOf('=');
            String key = eq < 0 ? pair : pair.substring(0, eq);
            String value = eq < 0 ? "" : pair.substring(eq + 1);
            target.add(java.net.URLDecoder.decode(key, StandardCharsets.UTF_8),
                    java.net.URLDecoder.decode(value, StandardCharsets.UTF_8));
        }
    }

    private static int parsePort(String raw) {
        try {
            int port = Integer.parseInt(raw.trim());
            return port > 0 && port <= 65535 ? port : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** Cookie 头 → HttpCookie（值为原样字符串，不做 URL 解码，与真实请求一致）。 */
    private static MultiValueMap<String, HttpCookie> parseCookies(String cookieHeader) {
        MultiValueMap<String, HttpCookie> cookies = new LinkedMultiValueMap<>();
        if (cookieHeader == null || cookieHeader.isBlank()) {
            return cookies;
        }
        for (String segment : cookieHeader.split(";")) {
            String pair = segment.trim();
            int eq = pair.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String name = pair.substring(0, eq).trim();
            String value = pair.substring(eq + 1).trim();
            if (!name.isEmpty()) {
                cookies.add(name, new HttpCookie(name, value));
            }
        }
        return cookies;
    }

    /**
     * {@code ip} / {@code ip:port}（IPv6 可带 []）→ <b>已解析</b>的
     * InetSocketAddress（SCG RemoteAddr 谓词与引擎 matchRemoteAddr 都需要
     * {@code getAddress() != null}）；主机名/解析失败 → unresolved（CIDR 判不到，
     * 不做 DNS——模拟不做网络副作用）。格式非法 → null。
     */
    private static InetSocketAddress parseRemoteAddress(String remoteAddress) {
        if (remoteAddress == null || remoteAddress.isBlank()) {
            return null;
        }
        String raw = remoteAddress.trim();
        String host = raw;
        int port = 0;
        if (raw.startsWith("[") && raw.indexOf(']') > 0) {
            int close = raw.indexOf(']');
            host = raw.substring(1, close);
            String tail = raw.substring(close + 1);
            if (tail.startsWith(":")) {
                port = parsePort(tail.substring(1));
                if (port < 0) {
                    port = 0;
                }
            }
        } else {
            int colon = raw.lastIndexOf(':');
            if (colon > 0 && raw.indexOf(':') == colon) {
                int parsed = parsePort(raw.substring(colon + 1));
                if (parsed >= 0) {
                    host = raw.substring(0, colon);
                    port = parsed;
                }
            }
        }
        if (host.isEmpty()) {
            return null;
        }
        if (isIpLiteral(host)) {
            try {
                return new InetSocketAddress(InetAddress.getByName(host), port);
            } catch (Exception e) {
                return InetSocketAddress.createUnresolved(host, port);
            }
        }
        return InetSocketAddress.createUnresolved(host, port);
    }

    /** IPv4 点分四段或含 ':'（IPv6 字面量）才走解析；主机名不做 DNS。 */
    private static boolean isIpLiteral(String host) {
        if (host.indexOf(':') >= 0) {
            return true;
        }
        String[] parts = host.split("\\.", -1);
        if (parts.length != 4) {
            return false;
        }
        for (String part : parts) {
            if (!part.matches("\\d{1,3}")) {
                return false;
            }
        }
        return true;
    }

    @Override
    public String getId() {
        return id;
    }

    @Override
    public HttpMethod getMethod() {
        return method;
    }

    @Override
    public URI getURI() {
        return uri;
    }

    @Override
    public RequestPath getPath() {
        return path;
    }

    @Override
    public HttpHeaders getHeaders() {
        return headers;
    }

    @Override
    public MultiValueMap<String, String> getQueryParams() {
        return queryParams;
    }

    @Override
    public MultiValueMap<String, HttpCookie> getCookies() {
        return cookies;
    }

    @Override
    public InetSocketAddress getRemoteAddress() {
        return remoteAddress;
    }

    @Override
    public Map<String, Object> getAttributes() {
        return attributes;
    }

    @Override
    public Flux<org.springframework.core.io.buffer.DataBuffer> getBody() {
        // 模拟请求不承载请求体（ReadBody/ModifyRequestBody 类谓词/过滤器不在引擎支持名单）
        return Flux.error(new UnsupportedOperationException("simulated request carries no body"));
    }
}
