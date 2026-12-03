package fun.commons.gateway4j.engine.config;

import fun.commons.gateway4j.common.security.OutboundAddressGuard;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * S18-B2 安全守卫 bean 装配。放 engine 是刻意的：本类与
 * {@link EngineAutoConfiguration} 一样会被 admin-boot（Servlet）与 gateway-boot
 * （Reactive）共同组件扫描装载，两个 boot 各自的 application.yml 都能用
 * {@code gateway4j.security.blocked-cidrs} 覆盖出站黑名单（缺省值在
 * {@link OutboundAddressGuard#DEFAULT_BLOCKED_CIDRS}，配置了即整体替换）。
 *
 * <p>配置口径：逗号分隔的 CIDR 串，如
 * {@code gateway4j.security.blocked-cidrs: 169.254.0.0/16, fe80::/10, 10.0.0.0/8}；
 * 未配置/配空 = 用代码里的缺省黑名单（link-local + 云元数据段，私网/回环不拦）。
 * 守卫本身是纯 JDK 实现（无 Spring 依赖），消费方也可直接 {@code new} 出独立实例。</p>
 */
@Configuration
public class SecurityGuardConfiguration {

    @Bean
    public OutboundAddressGuard outboundAddressGuard(
            @Value("${gateway4j.security.blocked-cidrs:}") String blockedCidrs) {
        if (blockedCidrs == null || blockedCidrs.isBlank()) {
            return new OutboundAddressGuard();
        }
        return new OutboundAddressGuard(java.util.Arrays.stream(blockedCidrs.split("[,;\\s]+"))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList());
    }
}
