package fun.commons.gateway4j.engine.route.simulate;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpHeaders;
import org.springframework.util.MultiValueMap;
import org.springframework.http.HttpCookie;

import java.net.InetSocketAddress;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * S20-B3 覆盖率补齐：SimulatedServerHttpRequest 工厂解析分支全路径
 * （path 带 query 拆分 / Host 变体 / Cookie 解析 / remoteAddress 变体 /
 * 非法字符编码回退）。纯内存构造，无网络副作用。
 */
class SimulatedServerHttpRequestTest {

    @Test
    void defaultsWhenPathAndMethodAndHeadersEmpty() {
        SimulatedServerHttpRequest req = SimulatedServerHttpRequest.of(null, null, null, null, null);

        assertEquals(HttpMethod.GET, req.getMethod());
        assertEquals("/", req.getPath().value());
        assertEquals("http://" + SimulatedServerHttpRequest.DEFAULT_HOST + "/",
                req.getURI().toString());
        assertEquals(SimulatedServerHttpRequest.DEFAULT_HOST, req.getHeaders().getFirst(HttpHeaders.HOST));
        assertEquals(SimulatedServerHttpRequest.DEFAULT_HOST, req.getHeaders().getHost().getHostName());
        assertTrue(req.getQueryParams().isEmpty());
        assertTrue(req.getCookies().isEmpty());
        assertNull(req.getRemoteAddress());
        assertTrue(req.getAttributes().isEmpty());
        assertTrue(req.getId().startsWith("simulated-"));
        assertThrows(UnsupportedOperationException.class, () -> req.getBody().blockFirst(),
                "模拟请求不承载请求体（ReadBody 类谓词不在引擎支持名单）");
    }

    @Test
    void pathWithQueryIsSplitIntoQueryParamsWithDecoding() {
        SimulatedServerHttpRequest req = SimulatedServerHttpRequest.of(
                "/api/search?q=a%20b&flag&empty=", "get", null, null, null);

        assertEquals("/api/search", req.getPath().value());
        assertEquals("a b", req.getQueryParams().getFirst("q"));
        assertEquals("", req.getQueryParams().getFirst("flag"));
        assertEquals("", req.getQueryParams().getFirst("empty"));
        // URLEncoder 编码空格为 +（qsOf 与 buildUri 同一编码器）
        assertTrue(req.getURI().toString().contains("q=a+b"));
    }

    @Test
    void hostHeaderWithPortIsParsed() {
        Map<String, String> headers = new HashMap<>();
        headers.put("Host", "example.com:8443");
        SimulatedServerHttpRequest req = SimulatedServerHttpRequest.of("/p", "POST", headers, null, null);

        assertEquals(HttpMethod.POST, req.getMethod());
        assertEquals("example.com", req.getURI().getHost());
        assertEquals(8443, req.getURI().getPort());
        assertEquals("example.com:8443", req.getHeaders().getFirst(HttpHeaders.HOST));
    }

    @Test
    void ipv6HostInBracketsIsParsed() {
        Map<String, String> headers = new HashMap<>();
        headers.put("Host", "[::1]:9090");
        SimulatedServerHttpRequest req = SimulatedServerHttpRequest.of("/p", null, headers, null, null);

        assertEquals("[::1]", req.getURI().getHost());
        assertEquals(9090, req.getURI().getPort());
    }

    @Test
    void blankHostFallsBackToLocalhost() {
        Map<String, String> headers = new HashMap<>();
        headers.put("Host", "  ");
        SimulatedServerHttpRequest req = SimulatedServerHttpRequest.of("/p", null, headers, null, null);

        assertEquals(SimulatedServerHttpRequest.DEFAULT_HOST, req.getURI().getHost());
        assertEquals(SimulatedServerHttpRequest.DEFAULT_HOST, req.getHeaders().getFirst(HttpHeaders.HOST));
    }

    @Test
    void nullHeaderKeyIsSkipped() {
        Map<String, String> headers = new HashMap<>();
        headers.put(null, "ignored");
        headers.put("X-Ok", "1");
        SimulatedServerHttpRequest req = SimulatedServerHttpRequest.of("/p", null, headers, null, null);

        assertEquals("1", req.getHeaders().getFirst("X-Ok"));
        assertEquals(SimulatedServerHttpRequest.DEFAULT_HOST, req.getURI().getHost());
    }

    @Test
    void cookiesAreParsedFromCookieHeaderVerbatim() {
        Map<String, String> headers = new HashMap<>();
        headers.put("Cookie", "a=1; b=two; malformed; =empty; c=a=b");
        SimulatedServerHttpRequest req = SimulatedServerHttpRequest.of("/p", null, headers, null, null);

        MultiValueMap<String, HttpCookie> cookies = req.getCookies();
        assertEquals("1", cookies.getFirst("a").getValue());
        assertEquals("two", cookies.getFirst("b").getValue());
        assertEquals("a=b", cookies.getFirst("c").getValue());
        assertNull(cookies.getFirst("malformed"));
    }

    @Test
    void queryMapValuesKeepNullAsEmpty() {
        Map<String, String> query = new HashMap<>();
        query.put("k1", null);
        query.put("k2", "v");
        SimulatedServerHttpRequest req = SimulatedServerHttpRequest.of("/p", null, null, query, null);

        assertEquals("", req.getQueryParams().getFirst("k1"));
        assertEquals("v", req.getQueryParams().getFirst("k2"));
    }

    @Test
    void remoteAddressVariants() {
        SimulatedServerHttpRequest ipOnly = SimulatedServerHttpRequest.of("/p", null, null, null, "10.0.0.1");
        InetSocketAddress a = ipOnly.getRemoteAddress();
        assertNotNull(a);
        assertTrue(a.getAddress() != null, "IP 字面量 → 已解析地址（CIDR 判得到）");
        assertEquals("10.0.0.1", a.getAddress().getHostAddress());
        assertEquals(0, a.getPort());

        SimulatedServerHttpRequest ipPort = SimulatedServerHttpRequest.of("/p", null, null, null, "10.0.0.1:5678");
        assertEquals(5678, ipPort.getRemoteAddress().getPort());

        SimulatedServerHttpRequest ipv6 = SimulatedServerHttpRequest.of("/p", null, null, null, "[::1]:9090");
        assertEquals(9090, ipv6.getRemoteAddress().getPort());
        assertTrue(ipv6.getRemoteAddress().getAddress().getHostAddress().contains("1"));

        SimulatedServerHttpRequest hostname = SimulatedServerHttpRequest.of("/p", null, null, null, "gw.invalid"); // RFC 2606 保留 TLD，DNS 恒 NXDOMAIN
        assertNotNull(hostname.getRemoteAddress());
        assertTrue(hostname.getRemoteAddress().isUnresolved(), "主机名 → unresolved（模拟不做 DNS）");

        SimulatedServerHttpRequest blank = SimulatedServerHttpRequest.of("/p", null, null, null, "  ");
        assertNull(blank.getRemoteAddress());
        SimulatedServerHttpRequest invalid = SimulatedServerHttpRequest.of("/p", null, null, null, "[]");
        assertNull(invalid.getRemoteAddress(), "host 解析为空 → null");
    }

    @Test
    void pathWithIllegalCharactersIsUriEncodedAsFallback() {
        SimulatedServerHttpRequest req = SimulatedServerHttpRequest.of("/api/白 名字", null, null, null, null);

        // URI 编码兜底：RequestPath 是编码后的形态（匹配按 pattern 走 URL decode 语义）
        assertEquals("/api/%E7%99%BD%20%E5%90%8D%E5%AD%97", req.getPath().value());
        assertTrue(req.getURI().toString().contains("%20"), "URI 编码兜底生效");
    }

    @Test
    void attributesMapIsMutablePerRequest() {
        SimulatedServerHttpRequest req = SimulatedServerHttpRequest.of("/p", null, null, null, null);
        req.getAttributes().put("k", "v");
        assertEquals("v", req.getAttributes().get("k"));
    }

    // ---------------- S20-B3 补：解析边界（非法端口 / query 合并进非法字符路径） ----------------

    @Test
    void invalidHostPortFallsBackToPlainHost() {
        Map<String, String> headers = new HashMap<>();
        headers.put("Host", "example.com:notaport");
        SimulatedServerHttpRequest req = SimulatedServerHttpRequest.of("/p", null, headers, null, null);
        assertEquals("example.com:notaport", req.getHeaders().getFirst(HttpHeaders.HOST));
        assertEquals(-1, req.getURI().getPort(), "端口非法 → -1（URI 用默认口）");

        Map<String, String> overflow = new HashMap<>();
        overflow.put("Host", "example.com:99999");
        SimulatedServerHttpRequest req2 = SimulatedServerHttpRequest.of("/p", null, overflow, null, null);
        assertEquals(-1, req2.getURI().getPort(), "端口越界 → -1");

        Map<String, String> ipv6Bad = new HashMap<>();
        ipv6Bad.put("Host", "[::1]:abc");
        SimulatedServerHttpRequest req3 = SimulatedServerHttpRequest.of("/p", null, ipv6Bad, null, null);
        assertEquals(-1, req3.getURI().getPort());
    }

    @Test
    void illegalCharPathWithQueryUsesEncodedFallbackForBoth() {
        SimulatedServerHttpRequest req = SimulatedServerHttpRequest.of(
                "/api/白 名字?x=1", null, null, null, null);
        assertEquals("/api/%E7%99%BD%20%E5%90%8D%E5%AD%97", req.getPath().value(), "RequestPath 是编码后形态");
        assertEquals("1", req.getQueryParams().getFirst("x"), "query 仍从 path 拆出");
        assertTrue(req.getURI().toString().contains("x=1"));
    }

    @Test
    void emptyRawQuerySegmentsAreSkipped() {
        SimulatedServerHttpRequest req = SimulatedServerHttpRequest.of(
                "/p?a=1&&b=2&", null, null, null, null);
        assertEquals("1", req.getQueryParams().getFirst("a"));
        assertEquals("2", req.getQueryParams().getFirst("b"));
        assertEquals(2, req.getQueryParams().size(), "空段被跳过");
    }

    @Test
    void trailingQuestionMarkWithBlankQueryIsTolerated() {
        SimulatedServerHttpRequest req = SimulatedServerHttpRequest.of("/p?", null, null, null, null);
        assertTrue(req.getQueryParams().isEmpty());
        assertEquals("/p", req.getPath().value());
    }

    @Test
    void s20b3Ipv6RemoteWithInvalidPortFallsBackToZero() {
        SimulatedServerHttpRequest req = SimulatedServerHttpRequest.of("/p", null, null, null, "[::1]:abc");
        assertNotNull(req.getRemoteAddress());
        assertEquals(0, req.getRemoteAddress().getPort(), "IPv6 带非法端口 → 端口归 0");
    }

    @Test
    void s20b3DegenerateCookieHeaderYieldsEmptyCookies() {
        Map<String, String> headers = new HashMap<>();
        headers.put("Cookie", "; ; =;");
        SimulatedServerHttpRequest req = SimulatedServerHttpRequest.of("/p", null, headers, null, null);
        assertTrue(req.getCookies().isEmpty(), "全退化段 → 无 cookie");
    }

    // ---------------- S23-B5：字面量严格本地解析，绝不触发 DNS（网络无关） ----------------

    /**
     * S23-B5：合法字面量本地校验通过后按字面量解析（IPv4 → {@code getByAddress}，
     * IPv6 → JDK 本地解析），结果与网络环境无关。
     */
    @Test
    void s23b5ValidIpLiteralsResolveLocally() {
        SimulatedServerHttpRequest v4 = SimulatedServerHttpRequest.of("/p", null, null, null, "1.2.3.4");
        assertNotNull(v4.getRemoteAddress());
        assertFalse(v4.getRemoteAddress().isUnresolved(), "合法 IPv4 字面量 → resolved");
        assertEquals("1.2.3.4", v4.getRemoteAddress().getAddress().getHostAddress(), "四段逐段正确");
        assertEquals(0, v4.getRemoteAddress().getPort());

        SimulatedServerHttpRequest v4Port = SimulatedServerHttpRequest.of("/p", null, null, null, "1.2.3.4:8080");
        assertNotNull(v4Port.getRemoteAddress());
        assertFalse(v4Port.getRemoteAddress().isUnresolved());
        assertEquals(8080, v4Port.getRemoteAddress().getPort(), "ip:port → resolved 且端口正确");

        for (String literal : new String[]{"::1", "2001:db8::1", "1:2:3:4:5:6:7:8", "::ffff:192.168.0.1"}) {
            InetSocketAddress addr = SimulatedServerHttpRequest.of("/p", null, null, null, literal).getRemoteAddress();
            assertNotNull(addr, literal + " 应产出地址");
            assertFalse(addr.isUnresolved(), literal + "（合法 IPv6 字面量）→ resolved");
        }

        SimulatedServerHttpRequest v6Port = SimulatedServerHttpRequest.of("/p", null, null, null, "[::1]:443");
        assertNotNull(v6Port.getRemoteAddress());
        assertFalse(v6Port.getRemoteAddress().isUnresolved());
        assertEquals(443, v6Port.getRemoteAddress().getPort(), "[::1]:443 → resolved 且端口正确");
    }

    /**
     * S23-B5：越界 / 非法字面量一律按主机名处理 → unresolved，<b>绝不触发 DNS</b>
     * （旧实现把点分四段直接交给 {@code getByName}——越界段不是合法 IPv4，JDK 按主机名
     * 去查：wildcard DNS 网络下「非法字面量」被解析成功、无 DNS 网络下
     * UnknownHostException，结果依赖网络环境）。结构钉：不写计时断言，钉
     * 「unresolved + 不抛异常」这一结构性质。
     */
    @Test
    void s23b5IllegalIpLiteralsAreUnresolvedWithoutDns() {
        for (String bad : new String[]{"999.999.999.999", "256.1.1.1", "zz::1", "::1::2", "1::2.3.4.999"}) {
            InetSocketAddress addr = SimulatedServerHttpRequest.of("/p", null, null, null, bad).getRemoteAddress();
            assertNotNull(addr, bad + " 按主机名处理，仍产出地址");
            assertTrue(addr.isUnresolved(), bad + "（非法字面量）→ unresolved，不做 DNS");
            assertEquals(bad, addr.getHostString(), "host 原样保留");
        }
        assertDoesNotThrow(() -> {
            InetSocketAddress addr = SimulatedServerHttpRequest
                    .of("/p", null, null, null, "example.invalid").getRemoteAddress();
            assertNotNull(addr, "绝不可能被 DNS 解析的名字仍产出地址");
            assertTrue(addr.isUnresolved(), "example.invalid（RFC 6761 保留 TLD）→ unresolved 且不抛");
        }, "非法 / 不可解析输入一律不抛异常");
    }
}
