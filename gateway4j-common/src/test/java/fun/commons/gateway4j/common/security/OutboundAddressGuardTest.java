package fun.commons.gateway4j.common.security;

import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * S18-B2 出站地址守卫单测（docs/archive/ui-v2/实施契约.md §16.1 S18-B2）。
 *
 * <p>口径：非 http/https 阻断；目标主机解析出的 InetAddress <b>任一</b>命中 CIDR
 * 黑名单即阻断（缺省 {@code 169.254.0.0/16}、{@code fe80::/10}、
 * {@code 100.100.100.200/32}〔阿里云元数据〕、{@code fd00:ec2::254/128}）；私网
 * （10/8、172.16/12、192.168/16）与回环<b>不拦</b>（内部网关的上游本就是内网）；
 * 自定义 {@code gateway4j.security.blocked-cidrs} 为<b>整体替换</b>语义；解析失败
 * 不算命中（交给下游自然失败，不误报安全策略）。</p>
 */
class OutboundAddressGuardTest {

    private static final OutboundAddressGuard DEFAULT = new OutboundAddressGuard();

    private static InetAddress ip(String literal) {
        try {
            return InetAddress.getByName(literal);
        } catch (UnknownHostException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 测试桩：不走真 DNS，按主机名返回固定解析结果。 */
    private static OutboundAddressGuard withResolver(
            java.util.function.Function<String, InetAddress[]> resolver) {
        return new OutboundAddressGuard(null, host -> resolver.apply(host));
    }

    // ---------------- IPv4 缺省黑名单 ----------------

    @Test
    void blocksAwsLinkLocalMetadata() {
        assertTrue(DEFAULT.blocked("http://169.254.169.254/latest/meta-data/"));
    }

    @Test
    void blocksAnyIpInRange() {
        assertTrue(DEFAULT.blocked("http://169.254.1.2/x"));
        assertTrue(DEFAULT.blocked("http://169.254.254.254/x"));
    }

    @Test
    void blocksAlibabaMetadataLiteral() {
        assertTrue(DEFAULT.blocked("http://100.100.100.200/latest/meta-data/"));
    }

    @Test
    void doesNotBlockNeighborOutsideSlash32() {
        assertFalse(DEFAULT.blocked("http://100.100.100.201/"));
    }

    // ---------------- IPv6 ----------------

    @Test
    void blocksFe80LinkLocal() {
        assertTrue(DEFAULT.blocked("http://[fe80::1]:8080/"));
        assertTrue(DEFAULT.blocked("http://[febf::1]/"), "fe80::/10 覆盖 fe80::～febf::");
    }

    @Test
    void allowsFe00OutsidePrefix() {
        assertFalse(DEFAULT.blocked("http://[fe00::1]/"));
    }

    @Test
    void blocksEc2Ipv6Metadata() {
        assertTrue(DEFAULT.blocked("http://[fd00:ec2::254]/"));
    }

    @Test
    void blocksIpv4MappedIpv6Literal() {
        assertTrue(DEFAULT.blocked("http://[::ffff:169.254.169.254]/"));
    }

    @Test
    void blocksMappedFormReturnedByResolver() {
        OutboundAddressGuard mapped = withResolver(host -> new InetAddress[]{ip("::ffff:169.254.169.254")});
        assertTrue(mapped.blocked("http://meta.example/"),
                "解析结果为 IPv4-mapped 形态也要归一后命中");
    }

    // ---------------- 私网 / 回环不拦 ----------------

    @Test
    void allowsPrivateAndLoopback() {
        assertFalse(DEFAULT.blocked("http://10.1.2.3:9300/"));
        assertFalse(DEFAULT.blocked("http://172.16.0.1/"));
        assertFalse(DEFAULT.blocked("http://172.31.255.254/"));
        assertFalse(DEFAULT.blocked("http://172.32.0.1/"), "172.16/12 之外不误伤");
        assertFalse(DEFAULT.blocked("http://192.168.1.1/"));
        assertFalse(DEFAULT.blocked("http://127.0.0.1:9300/"));
        assertFalse(DEFAULT.blocked("http://[::1]:9300/"));
    }

    // ---------------- scheme 口径 ----------------

    @Test
    void allowsHttps() {
        assertFalse(DEFAULT.blocked("https://127.0.0.1:9301/actuator/health"));
    }

    @Test
    void blocksNonHttpSchemes() {
        assertTrue(DEFAULT.blocked("file:///etc/passwd"));
        assertTrue(DEFAULT.blocked("ftp://10.0.0.1/x"));
        assertTrue(DEFAULT.blocked("gopher://169.254.169.254/"));
    }

    @Test
    void blocksNullBlankUnparseableOrHostless() {
        assertTrue(DEFAULT.blocked(null));
        assertTrue(DEFAULT.blocked(""));
        assertTrue(DEFAULT.blocked("   "));
        assertTrue(DEFAULT.blocked("not-a-url"));
        assertTrue(DEFAULT.blocked("http:///path"), "无主机 → fail-closed");
    }

    // ---------------- 主机名解析多 IP：任一命中即阻断 ----------------

    @Test
    void blocksHostnameWhenAnyResolvedIpHits() {
        OutboundAddressGuard dual = withResolver(host -> "dual.example".equals(host)
                ? new InetAddress[]{ip("10.0.0.5"), ip("169.254.169.254")}
                : new InetAddress[]{ip("10.0.0.5"), ip("192.168.0.9")});
        assertTrue(dual.blocked("http://dual.example/x"), "多 IP 任一命中即阻断");
        assertFalse(dual.blocked("http://safe.example/x"), "多 IP 全不命中放行");
    }

    @Test
    void resolutionFailurePassesThrough() {
        OutboundAddressGuard dnsDown = new OutboundAddressGuard(null, host -> {
            throw new UnknownHostException("dns down");
        });
        assertFalse(dnsDown.blocked("http://typo.internal.invalid/x"),
                "解析失败不算命中：交给下游自然失败，不误报安全策略");
    }

    // ---------------- 自定义 CIDR（整体替换缺省） ----------------

    @Test
    void customCidrsReplaceDefaults() {
        OutboundAddressGuard custom = new OutboundAddressGuard(List.of("10.0.0.0/8"));
        assertTrue(custom.blocked("http://10.9.9.9/"));
        assertFalse(custom.blocked("http://169.254.169.254/"), "自定义列表整体替换缺省黑名单");
        assertFalse(custom.blocked("http://[fe80::1]/"));
    }

    @Test
    void malformedCustomEntriesIgnored() {
        OutboundAddressGuard custom = new OutboundAddressGuard(List.of("not-a-cidr", "10.0.0.0/8", "999.1.2.3/24"));
        assertTrue(custom.blocked("http://10.0.0.1/"), "坏条目忽略，好条目照常生效");
    }
}
