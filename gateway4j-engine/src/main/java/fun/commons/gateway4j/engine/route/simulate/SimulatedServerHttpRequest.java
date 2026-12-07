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
 *       {@code getAddress() != null}；仅本地严格校验通过的 IP 字面量才解析、
 *       绝不触发 DNS（S23-B5，见 {@link #parseRemoteAddress}）；主机名 →
 *       unresolved（CIDR 判不到，与「CIDR 只匹配地址字面量」的现实一致）；</li>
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
     * {@code ip} / {@code ip:port}（IPv6 可带 []）→ InetSocketAddress。SCG RemoteAddr
     * 谓词与引擎 matchRemoteAddr 都需要 {@code getAddress() != null}（resolved），
     * 主机名拿不到地址 → unresolved（CIDR 判不到）。格式非法 → null。
     *
     * <p><b>绝不触发 DNS（S23-B5）</b>：只有本地严格校验通过的 IP 字面量才走解析——
     * IPv4（四段、每段 0–255 纯数字）直接 {@link InetAddress#getByAddress(byte[])}
     * 拼地址、不经解析器；IPv6（{@code ::} 至多一个 / 每组 1–4 位十六进制 / 允许结尾
     * 内嵌 IPv4 点分四段）校验通过才 {@link InetAddress#getByName(String)}（JDK 对
     * 合法 IPv6 字面量本地解析、不查 DNS）。其余一律
     * {@link InetSocketAddress#createUnresolved}——旧实现把「点分四段」笼统当 IP 字面量
     * 交给 {@code getByName}，越界段（如 999.999.999.999）不是合法 IPv4，JDK 按主机名
     * 发起 DNS 查询：wildcard DNS 网络下「非法字面量」被解析成功、无 DNS 网络下
     * UnknownHostException，同一输入结果依赖网络环境。端口解析、IPv6 方括号等
     * 既有行为不变。</p>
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
        // 合法 IPv4 字面量：本地拼 byte[4]（getByAddress 不经解析器，无 DNS）
        if (isDottedQuad(host)) {
            try {
                return new InetSocketAddress(InetAddress.getByAddress(ipv4Bytes(host)), port);
            } catch (Exception e) {
                return InetSocketAddress.createUnresolved(host, port);
            }
        }
        // 合法 IPv6 字面量：本地校验通过才 getByName（JDK 本地解析、不查 DNS）；
        // 校验不通过的一律不当字面量（否则 JDK 按主机名发起 DNS 查询）
        if (isIpv6Literal(host)) {
            try {
                return new InetSocketAddress(InetAddress.getByName(host), port);
            } catch (Exception e) {
                return InetSocketAddress.createUnresolved(host, port);
            }
        }
        // 主机名 / 非法字面量：unresolved，绝不发起 DNS 查询
        return InetSocketAddress.createUnresolved(host, port);
    }

    /** 严格点分四段（S23-B5）：四段、每段 0–255 的 ASCII 纯数字。 */
    private static boolean isDottedQuad(String host) {
        String[] parts = host.split("\\.", -1);
        if (parts.length != 4) {
            return false;
        }
        for (String part : parts) {
            if (!part.matches("[0-9]{1,3}") || Integer.parseInt(part) > 255) {
                return false;
            }
        }
        return true;
    }

    /** 点分四段 → 4 字节地址（{@link #isDottedQuad} 已保证每段可解析且 ≤255）。 */
    private static byte[] ipv4Bytes(String host) {
        String[] parts = host.split("\\.");
        byte[] addr = new byte[4];
        for (int i = 0; i < 4; i++) {
            addr[i] = (byte) Integer.parseInt(parts[i]);
        }
        return addr;
    }

    /**
     * 保守的 IPv6 字面量校验（S23-B5）：{@code ::} 至多一个、每组 1–4 位十六进制、
     * 允许结尾内嵌 IPv4 点分四段（如 {@code ::ffff:192.168.0.1}）。显式组数还须满足
     * 「无压缩段恰 8 组 / 有压缩段 ≤ 7 组」（压缩至少替代一个全零组）——否则 JDK 的
     * 解析器会拒绝并按主机名发起 DNS 查询，正是本方法要杜绝的副作用。
     */
    private static boolean isIpv6Literal(String host) {
        if (host.indexOf(':') < 0) {
            return false;
        }
        // 结尾内嵌 IPv4（x:x:…:d.d.d.d）：占位为两组十六进制后统一按纯十六进制计数
        // （S20-B3 AvoidReassigningParameters：改写走局部变量，入参不复写）
        int lastColon = host.lastIndexOf(':');
        String tail = host.substring(lastColon + 1);
        String normalized = host;
        if (tail.indexOf('.') >= 0) {
            if (!isDottedQuad(tail)) {
                return false;
            }
            normalized = host.substring(0, lastColon + 1) + "0:0";
        }
        int dc = normalized.indexOf("::");
        if (dc >= 0 && normalized.indexOf("::", dc + 1) >= 0) {
            return false;
        }
        int leftGroups = countHexGroups(dc >= 0 ? normalized.substring(0, dc) : normalized);
        int rightGroups = dc >= 0 ? countHexGroups(normalized.substring(Math.min(dc + 2, normalized.length()))) : 0;
        if (leftGroups < 0 || rightGroups < 0) {
            return false;
        }
        int groups = leftGroups + rightGroups;
        return dc >= 0 ? groups <= 7 : groups == 8;
    }

    /** 冒号分隔十六进制组计数：每组 1–4 位十六进制；出现空段（非法冒号位置）返回 -1。 */
    private static int countHexGroups(String segment) {
        if (segment.isEmpty()) {
            return 0;
        }
        int count = 0;
        for (String token : segment.split(":", -1)) {
            if (!token.matches("[0-9a-fA-F]{1,4}")) {
                return -1;
            }
            count++;
        }
        return count;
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
