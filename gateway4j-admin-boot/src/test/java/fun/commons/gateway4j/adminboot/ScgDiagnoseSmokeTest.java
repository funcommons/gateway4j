package fun.commons.gateway4j.adminboot;

import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports;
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
import org.testcontainers.containers.ContainerState;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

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
 * <p>容器/端口安全段约定与连接串覆盖口径照抄 {@link AdminBootApplicationSmokeTest}
 * （postgres 15432-15531 / redis 16379-16478 安全段，两模块测试串行无冲突）。
 * capabilities 走直接调 service（RouteController 是 @RequiresToken 保护面，冒烟
 * 无登录态；service 是 controller 的唯一数据来源，语义等价）。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
class ScgDiagnoseSmokeTest {

    static final int POSTGRES_HOST_PORT_RANGE_START = 15432;
    static final int POSTGRES_HOST_PORT_RANGE_END = 15531;
    static final int REDIS_HOST_PORT_RANGE_START = 16379;
    static final int REDIS_HOST_PORT_RANGE_END = 16478;

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17")
            .withDatabaseName("gateway4j")
            .withUsername("admin")
            .withPassword("test@2026")
            .withCreateContainerCmdModifier(cmd -> cmd.withPortBindings(new PortBinding(
                    Ports.Binding.bindPortRange(POSTGRES_HOST_PORT_RANGE_START, POSTGRES_HOST_PORT_RANGE_END),
                    new ExposedPort(5432))));

    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7")
            .withExposedPorts(6379)
            .withCreateContainerCmdModifier(cmd -> cmd.withPortBindings(new PortBinding(
                    Ports.Binding.bindPortRange(REDIS_HOST_PORT_RANGE_START, REDIS_HOST_PORT_RANGE_END),
                    new ExposedPort(6379))));

    @DynamicPropertySource
    static void overrideFramework4jConnections(DynamicPropertyRegistry registry) {
        // 端口碰撞兜底（同 AdminBootApplicationSmokeTest）：越界即快败
        Integer pg = POSTGRES.getMappedPort(5432);
        Integer redis = REDIS.getMappedPort(6379);
        if (pg == null || pg < POSTGRES_HOST_PORT_RANGE_START || pg > POSTGRES_HOST_PORT_RANGE_END
                || redis == null || redis < REDIS_HOST_PORT_RANGE_START || redis > REDIS_HOST_PORT_RANGE_END) {
            throw new IllegalStateException("Testcontainers 宿主映射端口越界（期望落在安全段）"
                    + "：postgres=" + pg + " redis=" + redis);
        }
        registry.add("framework4j.datasource.datasources.default.url", POSTGRES::getJdbcUrl);
        registry.add("framework4j.datasource.datasources.default.username", POSTGRES::getUsername);
        registry.add("framework4j.datasource.datasources.default.password", POSTGRES::getPassword);
        registry.add("framework4j.redis.datasources.default.host", REDIS::getHost);
        registry.add("framework4j.redis.datasources.default.port", () -> REDIS.getMappedPort(6379));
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
