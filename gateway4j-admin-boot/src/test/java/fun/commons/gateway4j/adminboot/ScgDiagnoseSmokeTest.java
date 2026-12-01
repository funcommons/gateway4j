package fun.commons.gateway4j.adminboot;

import fun.commons.gateway4j.engine.config.GatewayFilterBeansConfiguration;
import fun.commons.gateway4j.engine.filter.DispatchRoutingFilter;
import fun.commons.gateway4j.engine.filter.PluginExecutionFilter;
import fun.commons.gateway4j.engine.route.filter.ScgRouteFilterSupport;
import fun.commons.gateway4j.engine.route.predicate.ScgRoutePredicateSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * S13-B3 守卫冒烟测试（Testcontainers 基座同 {@link AdminBootApplicationSmokeTest}）：
 * 钉住「<b>管理端只诊断、不装配数据面</b>」这条部署红线——admin-boot 为 scg-capabilities /
 * scg-validate 补了 spring-cloud-gateway-server 裸 jar 后，上下文里必须：
 * <ol>
 *   <li><b>存在</b>诊断单例 {@link ScgRoutePredicateSupport} / {@link ScgRouteFilterSupport}
 *       （{@code ScgDiagnoseConfiguration} 的 @ConditionalOnClass 条件为真）；</li>
 *   <li><b>不存在</b>数据面 SCG 桥接过滤器 {@link DispatchRoutingFilter} /
 *       {@link PluginExecutionFilter}（{@link GatewayFilterBeansConfiguration} 被
 *       {@code gateway4j.engine.data-plane.enabled=false} 属性门整体关闭——没有这扇门，
 *       补 jar 后该配置类的 @ConditionalOnClass 翻真，会装配数据面过滤器并在 admin
 *       上下文里因缺 ConfigService 起不来）；</li>
 *   <li>scg-capabilities 数据段 {@code degraded=false}（真实能力清单可答，不是降级态）。</li>
 * </ol>
 *
 * <p>S15-B2 起：容器改进程级共享单例 {@link SharedContainers}（本类独享全新库
 * {@code t_scgdiagnosesmoketest} + 独立 Redis db index），不再每类起一对容器/
 * 绑宿主端口段；隔离语义（独立库 + 独立上下文）不变。capabilities 走直接调
 * service（RouteController 是 @RequiresToken 保护面，冒烟无登录态；service 是
 * controller 的唯一数据来源，语义等价）。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ScgDiagnoseSmokeTest {

    @DynamicPropertySource
    static void overrideFramework4jConnections(DynamicPropertyRegistry registry) {
        // S15-B2 共享容器：本类专属全新库 + 独立 Redis db index（值每类不同 → 上下文互不复用）
        registry.add("framework4j.datasource.datasources.default.url",
                () -> SharedContainers.freshDatabaseUrl(ScgDiagnoseSmokeTest.class));
        registry.add("framework4j.datasource.datasources.default.username", SharedContainers::postgresUsername);
        registry.add("framework4j.datasource.datasources.default.password", SharedContainers::postgresPassword);
        registry.add("framework4j.redis.datasources.default.host", SharedContainers::redisHost);
        registry.add("framework4j.redis.datasources.default.port", SharedContainers::redisPort);
        registry.add("framework4j.redis.datasources.default.database",
                () -> SharedContainers.redisDatabase(ScgDiagnoseSmokeTest.class));
    }

    @Autowired
    ApplicationContext context;

    @Autowired
    fun.commons.gateway4j.admin.service.ScgDiagnoseService scgDiagnoseService;

    /** 诊断单例在（SCG 类在 classpath 且 ScgDiagnoseConfiguration 条件为真）。 */
    @Test
    void diagnoseSupportsArePresent() {
        assertThat(context.getBean(ScgRoutePredicateSupport.class)).isNotNull();
        assertThat(context.getBean(ScgRouteFilterSupport.class)).isNotNull();
    }

    /** 数据面 SCG 桥接过滤器不在（gateway4j.engine.data-plane.enabled=false 关闸）。 */
    @Test
    void dataPlaneBridgeFiltersAreAbsent() {
        assertThat(context.getBeanProvider(DispatchRoutingFilter.class).getIfAvailable()).isNull();
        assertThat(context.getBeanProvider(PluginExecutionFilter.class).getIfAvailable()).isNull();
        // 同住一个配置类的辅助 bean 一并关闭（admin 零注入点，已核实）
        assertThat(context.getBeanProvider(
                fun.commons.gateway4j.engine.metrics.InFlightRequestTracker.class).getIfAvailable()).isNull();
        assertThat(context.getBeanProvider(
                fun.commons.gateway4j.engine.plugin.metrics.PluginExecutionStats.class).getIfAvailable()).isNull();
    }

    /** 能力清单真实可答：degraded=false 且名单非空（不是降级态假装空数据）。 */
    @Test
    void capabilitiesAreNotDegraded() {
        var capabilities = scgDiagnoseService.capabilities();
        assertThat(capabilities.get("degraded")).isEqualTo(false);
        assertThat((java.util.List<?>) capabilities.get("predicates")).isNotEmpty();
        assertThat((java.util.List<?>) capabilities.get("filters")).isNotEmpty();
    }
}
