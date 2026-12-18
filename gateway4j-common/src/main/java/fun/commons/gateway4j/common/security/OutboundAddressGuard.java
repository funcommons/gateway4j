package fun.commons.gateway4j.common.security;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;

/**
 * S18-B2 出站地址守卫（docs/archive/ui-v2/实施契约.md §16.1 S18-B2）：管理面一切
 * 「按用户给的 URL 发出站请求」的入口（上游探测、调试台真实回放）先过
 * {@link #blocked(String)}，把 link-local / 云元数据地址挡在真实网络请求之前。
 *
 * <p>口径：</p>
 * <ul>
 *   <li><b>scheme</b>：只允许 http/https（大小写不敏感）；其余（file/ftp/gopher/…）
 *       以及 null/空白/无法解析/无主机 —— 一律阻断（fail-closed）。</li>
 *   <li><b>CIDR 黑名单</b>：目标主机解析为 InetAddress（多 IP <b>任一</b>命中即阻断），
 *       IPv4-mapped IPv6 形态（{@code ::ffff:a9fe:a9fe}）归一后比对。缺省
 *       {@link #DEFAULT_BLOCKED_CIDRS}（AWS link-local 元数据段、IPv6 link-local、
 *       阿里云元数据 100.100.100.200、EC2 IPv6 元数据 fd00:ec2::254）。</li>
 *   <li><b>私网/回环不拦</b>：缺省黑名单不含 10/8、172.16/12、192.168/16、127/8、
 *       ::1 —— 内部网关的上游本就是内网，探测与回放常态走这些地址。</li>
 *   <li><b>自定义</b>：{@code gateway4j.security.blocked-cidrs}（逗号分隔）为
 *       <b>整体替换</b>语义（配置了就只用配置的段）；坏条目忽略不炸。</li>
 *   <li><b>解析失败不算命中</b>：DNS 不可达/主机名打错时放行，让下游发请求自然失败
 *       ——守卫只回答「这是不是被禁地址」，不替代连通性诊断（诚实边界：本检查与
 *       真实发送之间存在 DNS rebinding TOCTOU 窗口，公网元数据段按 IP 直打时无此窗口）。</li>
 * </ul>
 *
 * <p>纯 JDK 实现、无 Spring 依赖（gateway4j-common 无 spring-context 编译依赖）；
 * Spring 装配在 engine {@code SecurityGuardConfiguration}（admin-boot 与 gateway-boot
 * 共同组件扫描），两个 boot 各自 yml 都能用 {@code gateway4j.security.blocked-cidrs}
 * 覆盖。</p>
 */
public class OutboundAddressGuard {

    /** 缺省 CIDR 黑名单（可在各 boot 的 yml 里整体覆盖）。 */
    public static final List<String> DEFAULT_BLOCKED_CIDRS = List.of(
            "169.254.0.0/16",   // AWS/GCP link-local 元数据
            "fe80::/10",        // IPv6 link-local
            "100.100.100.200/32", // 阿里云元数据
            "fd00:ec2::254/128"); // AWS EC2 IPv6 元数据

    /** 主机名 → InetAddress[] 的解析口（缺省走系统 DNS；测试注入桩避免真 DNS）。 */
    @FunctionalInterface
    public interface Resolver {
        InetAddress[] resolve(String host) throws UnknownHostException;
    }

    private final List<Cidr> blockedCidrs;
    private final Resolver resolver;

    /** 缺省黑名单 + 系统 DNS。 */
    public OutboundAddressGuard() {
        this(null);
    }

    /**
     * @param cidrs 自定义 CIDR 列表；null/空 = 用缺省黑名单（非空 = 整体替换）
     */
    public OutboundAddressGuard(List<String> cidrs) {
        this(cidrs, InetAddress::getAllByName);
    }

    /** 全量构造（测试注入解析桩）。 */
    public OutboundAddressGuard(List<String> cidrs, Resolver resolver) {
        this.resolver = resolver == null ? InetAddress::getAllByName : resolver;
        List<String> effective = cidrs == null || cidrs.isEmpty() ? DEFAULT_BLOCKED_CIDRS : cidrs;
        List<Cidr> parsed = new ArrayList<>();
        for (String entry : effective) {
            Cidr c = Cidr.parse(entry);
            if (c != null) {
                parsed.add(c);
            }
            // 坏条目忽略：安全配置坏了不能让整个网关拒绝服务（fail-open on config,
            // fail-closed on URL）
        }
        this.blockedCidrs = List.copyOf(parsed);
    }

    /**
     * 判断目标 URL 是否被安全策略禁止出站。
     *
     * @param url 完整目标 URL（如 {@code http://169.254.169.254/latest/meta-data/}）
     * @return true = 阻断（非 http/https、无法解析、无主机，或任一解析 IP 落在黑名单段）
     */
    public boolean blocked(String url) {
        if (url == null || url.isBlank()) {
            return true;
        }
        URI uri;
        try {
            uri = URI.create(url.trim());
        } catch (IllegalArgumentException e) {
            return true;
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(java.util.Locale.ROOT);
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            return true;
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            return true;
        }
        InetAddress[] addresses;
        try {
            addresses = resolver.resolve(host);
        } catch (Exception e) {
            // 解析失败不算命中：交给下游发请求自然失败（口径见类注）
            return false;
        }
        if (addresses == null) {
            return true;
        }
        for (InetAddress address : addresses) {
            if (hits(address)) {
                return true;
            }
        }
        return false;
    }

    private boolean hits(InetAddress address) {
        byte[] normalized = toComparableBytes(address);
        for (Cidr cidr : blockedCidrs) {
            if (cidr.matches(normalized)) {
                return true;
            }
        }
        return false;
    }

    /** 地址归一：IPv4 → 4 字节；IPv6（含 IPv4-mapped）→ 16 字节（mapped 折回 4 字节）。 */
    private static byte[] toComparableBytes(InetAddress address) {
        byte[] raw = address.getAddress();
        if (address instanceof Inet6Address && raw.length == 16 && isIpv4Mapped(raw)) {
            byte[] v4 = new byte[4];
            System.arraycopy(raw, 12, v4, 0, 4);
            return v4;
        }
        return raw;
    }

    /** {@code ::ffff:0:0/96} 形态（前 10 字节 0、第 11/12 字节 0xff）。 */
    private static boolean isIpv4Mapped(byte[] raw) {
        for (int i = 0; i < 10; i++) {
            if (raw[i] != 0) {
                return false;
            }
        }
        return raw[10] == (byte) 0xff && raw[11] == (byte) 0xff;
    }

    /** 解析好的 CIDR 段：归一后的网络地址字节 + 前缀长度。 */
    private record Cidr(byte[] network, int prefixBits) {

        /** 解析失败（非 IP 字面量、前缀越界、格式坏）返回 null。 */
        static Cidr parse(String entry) {
            if (entry == null || entry.isBlank()) {
                return null;
            }
            String text = entry.trim();
            String addrPart = text;
            int prefixBits;
            int slash = text.indexOf('/');
            if (slash >= 0) {
                addrPart = text.substring(0, slash);
                try {
                    prefixBits = Integer.parseInt(text.substring(slash + 1).trim());
                } catch (NumberFormatException e) {
                    return null;
                }
            } else {
                prefixBits = -1; // 裸 IP = /32（v4）或 /128（v6）
            }
            InetAddress base;
            try {
                base = InetAddress.getByName(addrPart);
            } catch (UnknownHostException e) {
                return null;
            }
            byte[] bytes = toComparableBytesStatic(base);
            int totalBits = bytes.length * 8;
            if (prefixBits < 0) {
                prefixBits = totalBits;
            }
            if (prefixBits > totalBits) {
                return null;
            }
            // 网络地址归零主机位（对齐 CIDR 语义：169.254.5.5/16 → 169.254.0.0/16）
            byte[] network = bytes.clone();
            int fullBytes = prefixBits / 8;
            int remainder = prefixBits % 8;
            if (remainder > 0 && fullBytes < network.length) {
                int mask = 0xFF << (8 - remainder);
                network[fullBytes] = (byte) (network[fullBytes] & mask);
                fullBytes++;
            }
            for (int i = fullBytes; i < network.length; i++) {
                network[i] = 0;
            }
            return new Cidr(network, prefixBits);
        }

        /** 目标地址（已归一）是否落在本段内。 */
        boolean matches(byte[] target) {
            if (target.length != network.length) {
                return false; // v4 段不匹配 v6 地址，反之亦然
            }
            int fullBytes = prefixBits / 8;
            int remainder = prefixBits % 8;
            for (int i = 0; i < fullBytes; i++) {
                if (target[i] != network[i]) {
                    return false;
                }
            }
            if (remainder > 0 && fullBytes < network.length) {
                int mask = 0xFF << (8 - remainder);
                return (target[fullBytes] & mask) == (network[fullBytes] & mask);
            }
            return true;
        }

        private static byte[] toComparableBytesStatic(InetAddress address) {
            byte[] raw = address.getAddress();
            if (address instanceof Inet6Address && raw.length == 16 && isIpv4MappedStatic(raw)) {
                byte[] v4 = new byte[4];
                System.arraycopy(raw, 12, v4, 0, 4);
                return v4;
            }
            return raw;
        }

        private static boolean isIpv4MappedStatic(byte[] raw) {
            for (int i = 0; i < 10; i++) {
                if (raw[i] != 0) {
                    return false;
                }
            }
            return raw[10] == (byte) 0xff && raw[11] == (byte) 0xff;
        }
    }
}
