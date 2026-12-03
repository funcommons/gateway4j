package fun.commons.gateway4j.engine.config;

import fun.commons.gateway4j.engine.filter.DispatchRoutingFilter;
import fun.commons.gateway4j.engine.filter.OutboundGuardFilter;
import fun.commons.gateway4j.engine.filter.PluginExecutionFilter;
import fun.commons.gateway4j.engine.filter.PluginResponseDecorationBridgeFilter;
import fun.commons.gateway4j.engine.filter.UpstreamErrorMappingFilter;
import fun.commons.gateway4j.engine.metrics.InFlightRequestTracker;
import fun.commons.gateway4j.engine.plugin.metrics.PluginExecutionStats;
import fun.commons.gateway4j.engine.plugin.runtime.PluginInstanceRegistry;
import fun.commons.gateway4j.engine.route.dispatcher.RouteDispatcher;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * SCG 桥接 bean（DispatchRoutingFilter / PluginExecutionFilter）。
 *
 * <p>这个配置类的方法签名引用了 Spring Cloud Gateway 类型（GlobalFilter 等）。
 * admin-boot 与 gateway-boot 共用 {@code fun.commons.gateway4j} 组件扫描，而
 * admin-boot（Servlet 栈）的 fat jar 里没有 spring-cloud-gateway——若把这两个
 * bean 放进 EngineAutoConfiguration，Spring 装配 admin 上下文时反射
 * introspect 该配置类即抛 NoClassDefFoundError，admin 直接无法启动。</p>
 *
 * <p>因此：① 与 EngineAutoConfiguration 拆分；② {@code @ConditionalOnClass} 用
 * 字符串形式，条件评估走 ASM，不需要加载本类引用的类型；③
 * {@code proxyBeanMethods = false} 使本类保持 lite 配置，无需 CGLIB 增强。
 * 类加载安全的原理：本类自身的签名只引用 engine 内类型（在 admin 类路径上存在），
 * Java 惰性解析保证不触发 DispatchRoutingFilter/PluginExecutionFilter 的加载
 * （它们的接口才是缺失的 GlobalFilter）。</p>
 *
 * <p><b>S13-B3 部署实跑教训（第二道门）</b>：admin-boot 为 scg-capabilities /
 * scg-validate 补了 spring-cloud-gateway-server 裸 jar 之后，上面的
 * {@code @ConditionalOnClass} 在 admin 上下文<b>翻真</b>——这个类原本就是靠
 * 「admin 无 SCG 类」来整体跳过的，条件一真就会装配数据面桥接过滤器
 * （DispatchRoutingFilter 还依赖只有 gateway-boot 才有的 ConfigService →
 * Unsatisfied dependency，上下文起不来）。所以再加属性门
 * {@code gateway4j.engine.data-plane.enabled}（缺省 true，gateway-boot 行为零变化）：
 * 管理端 JVM 在 yml 里显式关掉——本 JVM 只做诊断，不装配数据面 SCG 桥接过滤器；
 * 同住本类的 {@link InFlightRequestTracker} / {@link PluginExecutionStats} 随之不在
 * admin 创建（admin 全模块零注入点，已核实）。</p>
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnClass(name = "org.springframework.cloud.gateway.filter.GlobalFilter")
@ConditionalOnProperty(prefix = "gateway4j.engine.data-plane", name = "enabled", matchIfMissing = true)
public class GatewayFilterBeansConfiguration {

    @Bean
    public DispatchRoutingFilter dispatchRoutingFilter(ConfigService configService,
                                                       RouteDispatcher routeDispatcher) {
        return new DispatchRoutingFilter(configService, routeDispatcher);
    }

    /**
     * S14-B7 上游失败的 HTTP 语义映射：SCG 过滤器链最外层兜底
     * （{@code HIGHEST_PRECEDENCE + 1}，仅内于 RemoveCachedBodyFilter 清理层），
     * 上游连接类失败 → 502、上游读超时类 → 504，body 为统一信封 +
     * {@code route_id}/{@code trace_id}；未分类异常原样传播（既有 500 口径不变）。
     * 无依赖（纯链内行为），条件门与本配置类的其余数据面 bean 一致。
     */
    @Bean
    public UpstreamErrorMappingFilter upstreamErrorMappingFilter() {
        return new UpstreamErrorMappingFilter();
    }

    /**
     * S18-B2 数据面出站守卫：order=10030（分发解析/插件链之后、Netty 转发之前），
     * 对最终上游 URL（GATEWAY_REQUEST_URL_ATTR）做出站 CIDR 黑名单检查——命中在
     * 真实外连前自答 502 + 统一信封（code=50203、route_id、trace_id）。守卫 bean 与
     * admin 探测/回放同源（{@code SecurityGuardConfiguration}，同一
     * {@code gateway4j.security.blocked-cidrs} 口径）；判定按 URL 字符串 Caffeine 缓存。
     */
    @Bean
    public OutboundGuardFilter outboundGuardFilter(
            fun.commons.gateway4j.common.security.OutboundAddressGuard guard) {
        return new OutboundGuardFilter(guard);
    }

    /**
     * P1-1 in-flight request gauge (per route path pattern bucket), read by the
     * gateway-boot MetricsSnapshotPublisher for the Redis snapshot's
     * {@code active} field. Plain object, admin-safe (no SCG types).
     */
    @Bean
    public InFlightRequestTracker inFlightRequestTracker() {
        return new InFlightRequestTracker();
    }

    /**
     * P1-2 plugin execution counters ({@code gateway4j_plugin_execution} meter +
     * runtime catalog {@code stats}). The MeterRegistry is optional: this bean
     * may also be created in the admin (Servlet) context where micrometer's
     * registry exists anyway, so wiring it is safe on both sides.
     */
    @Bean
    public PluginExecutionStats pluginExecutionStats(org.springframework.beans.factory.ObjectProvider<io.micrometer.core.instrument.MeterRegistry> meterRegistry) {
        return new PluginExecutionStats(meterRegistry.getIfAvailable());
    }

    /**
     * S11a：第 5 参数为影子回放共享口令（{@code gateway4j.debug.shadow-token}，
     * 默认空 = 影子识别关闭）。admin 调试台以 {@code X-Gw4j-Shadow} 头携带同值
     * 口令，引擎据此豁免影子请求的 in-flight gauge 与插件级统计。
     */
    @Bean
    public PluginExecutionFilter pluginExecutionFilter(ConfigService configService,
                                                       PluginInstanceRegistry pluginInstanceRegistry,
                                                       InFlightRequestTracker inFlightRequestTracker,
                                                       PluginExecutionStats pluginExecutionStats,
                                                       @Value("${gateway4j.debug.shadow-token:}") String shadowToken) {
        return new PluginExecutionFilter(configService, pluginInstanceRegistry,
                inFlightRequestTracker, pluginExecutionStats, shadowToken);
    }

    /**
     * S11-4e 响应装饰晚绑定桥：order=-2（WRITE_RESPONSE_FILTER_ORDER-1，先于写过滤器
     * 被调），无条件把 response 换成透明晚绑定装饰器，使插件链运行时 PRE 插件置入
     * attributes 的装饰工厂在写回时才被解析应用——穿透 SCG NettyWriteResponseFilter
     * 写回闭包（写回闭包在插件链运行前已绑定原始 exchange，PRE 的 mutate().response()
     * 结构上不可达）。无工厂时逐字节透传，普通请求零影响。
     */
    @Bean
    public PluginResponseDecorationBridgeFilter pluginResponseDecorationBridgeFilter() {
        return new PluginResponseDecorationBridgeFilter();
    }
}
