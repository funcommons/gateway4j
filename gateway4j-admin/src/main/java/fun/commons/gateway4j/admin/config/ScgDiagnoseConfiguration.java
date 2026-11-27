package fun.commons.gateway4j.admin.config;

import fun.commons.gateway4j.engine.route.filter.ScgRouteFilterSupport;
import fun.commons.gateway4j.engine.route.predicate.ScgRoutePredicateSupport;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * S13-B3：admin 侧 SCG 诊断<b>单例</b>支持类（scg-capabilities / scg-validate 的引擎接缝）。
 *
 * <p>镜像 gateway-boot {@code ServerAutoConfiguration} 的构造方式（ConfigurationService
 * 经 ObjectProvider 可选注入、缺席时退回内置绑定器），但不引入 SCG 的任何路由刷新 /
 * WebFlux / Netty 基础设施 bean——本类只装配两个纯工厂持有者。</p>
 *
 * <p><b>类加载安全</b>（同 engine {@code GatewayFilterBeansConfiguration} 先例）：
 * admin-boot 与 gateway-boot 共用 {@code fun.commons.gateway4j} 组件扫描，而 admin-boot
 * （Servlet 栈）历史上排除 spring-cloud-gateway——若把本配置无条件装配，Spring 反射
 * introspect 方法签名即抛 NoClassDefFoundError。因此：</p>
 * <ul>
 *   <li>{@code @ConditionalOnClass} 用<b>字符串形式</b>（条件评估走 ASM，不加载本类
 *       引用的类型）；SCG 缺席的 JVM 上本配置整体跳过，诊断服务按 degraded 降级；</li>
 *   <li>{@code proxyBeanMethods = false} 保持 lite 配置。</li>
 * </ul>
 *
 * <p>要让 9301 真正提供语义诊断，admin-boot 需把 {@code spring-cloud-gateway-server}
 * 裸 jar 留在 classpath（见 admin-boot pom 与 application.yml 的
 * {@code spring.cloud.gateway.server.webflux.enabled=false} 关闸注释）。</p>
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnClass(name = "org.springframework.cloud.gateway.handler.predicate.RoutePredicateFactory")
public class ScgDiagnoseConfiguration {

    /**
     * S13-B3：路由级 SCG 原生谓词支持（单例）。构造与 gateway-boot 同口径：可选注入
     * SCG 自己的 {@code ConfigurationService}（admin 上下文通常缺席 → 内置绑定器）；
     * Host 含端口口径读同名配置，缺省 true。
     */
    @Bean
    public ScgRoutePredicateSupport scgRoutePredicateSupport(
            ObjectProvider<org.springframework.cloud.gateway.support.ConfigurationService> scgConfigurationService,
            Environment environment) {
        boolean hostIncludePort = environment.getProperty(
                "spring.cloud.gateway.server.webflux.predicate.host.include-port", Boolean.class, true);
        return new ScgRoutePredicateSupport(scgConfigurationService.getIfAvailable(), hostIncludePort);
    }

    /** S13-B3：路由级 SCG 原生 filter 支持（单例，构造口径同 gateway-boot）。 */
    @Bean
    public ScgRouteFilterSupport scgRouteFilterSupport(
            ObjectProvider<org.springframework.cloud.gateway.support.ConfigurationService> scgConfigurationService) {
        return new ScgRouteFilterSupport(scgConfigurationService.getIfAvailable());
    }
}
