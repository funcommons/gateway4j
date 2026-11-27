package fun.commons.gateway4j.admin.config;

import fun.commons.gateway4j.engine.route.filter.ScgRouteFilterSupport;
import fun.commons.gateway4j.engine.route.predicate.ScgRoutePredicateSupport;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * S13-B3：admin 侧 SCG 诊断单例装配——类加载安全守卫（GatewayFilterBeansConfiguration
 * 先例）钉死：
 * <ul>
 *   <li>SCG 在 classpath（admin 模块测试 classpath 经 gateway4j-engine 传递持有）→
 *       两个支持类单例 bean 装配成功（构造镜像 gateway-boot 的
 *       {@code ServerAutoConfiguration}：ConfigurationService 缺席 → 内置绑定器）；</li>
 *   <li>守卫是<b>字符串形式</b>的 {@code @ConditionalOnClass}（条件评估走 ASM，不加载
 *       本类引用的类型）——admin-boot（fat jar 无 SCG）跳过整段配置而不抛
 *       NoClassDefFoundError，诊断服务按 degraded 降级。</li>
 * </ul>
 */
class ScgDiagnoseConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(ScgDiagnoseConfiguration.class);

    /** SCG 在 classpath：两个支持类单例 bean 装配成功且真实可用（能跑 check）。 */
    @Test
    void registersSingletonSupportsWhenScgPresent() {
        runner.run(context -> {
            assertThat(context).hasSingleBean(ScgRoutePredicateSupport.class);
            assertThat(context).hasSingleBean(ScgRouteFilterSupport.class);
            assertThat(context.getBean(ScgRoutePredicateSupport.class).check("Host=**.example.com")
                    .status()).isEqualTo(fun.commons.gateway4j.engine.route.ScgDefinitionCheck.Status.OK);
            assertThat(context.getBean(ScgRouteFilterSupport.class).check("StripPrefix=1", "r1")
                    .status()).isEqualTo(fun.commons.gateway4j.engine.route.ScgDefinitionCheck.Status.OK);
        });
    }

    /** 守卫用字符串形式（ASM 评估，不加载本类引用的类型）——装配安全的前提。 */
    @Test
    void guardIsStringFormConditionalOnClass() {
        ConditionalOnClass annotation = ScgDiagnoseConfiguration.class.getAnnotation(ConditionalOnClass.class);
        assertThat(annotation).isNotNull();
        assertThat(annotation.name()).containsExactly(
                "org.springframework.cloud.gateway.handler.predicate.RoutePredicateFactory");
    }
}
