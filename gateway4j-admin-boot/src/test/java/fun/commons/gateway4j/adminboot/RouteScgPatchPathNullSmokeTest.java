package fun.commons.gateway4j.adminboot;

import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports;
import fun.commons.gateway4j.admin.service.RouteScgService;
import fun.commons.gateway4j.admin.service.RouteService;
import fun.commons.gateway4j.common.model.Route;
import fun.commons.gateway4j.common.model.RoutePredicate;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.ContainerState;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * S13-B1 真库冒烟（V 实播缺陷回归兜底）：「PATCH 携带<b>不带 Path=</b> 的 predicates」
 * 时 {@code gw_route.path} 必须真正落 <b>NULL</b>，而不是残留旧值。
 *
 * <p>缺陷与根因：{@code RouteService.updateRouteWithBindings} 的显式清除语义只落在
 * 内存实体上，而 {@code updateById} 走 MyBatis-Plus <b>默认更新策略 NOT_NULL</b>——
 * null 字段被排除在 UPDATE 语句外，真库 path 残留旧值（如 {@code /vb1/**}）。
 * 管理面单测（RouteServiceTest）的 mock updateById 探不到这类 SQL 形态问题，
 * 必须真库端到端兜底；修复 = 定向 {@code LambdaUpdateWrapper.set(Route::getPath, null)}
 * 补一条 UPDATE（不改全局 update-strategy、不给实体加 updateStrategy=ALWAYS，
 * 避免其它以部分字段实体调 updateById 的路径被误清）。</p>
 *
 * <p>本用例在<b>真 postgres:17 + Flyway 全量迁移 + 真服务 Bean</b>（非 mock mapper）
 * 上走完整 PATCH 事务，断言三件事：
 * ① 清空后 {@code getById} 读回 path = null（真库列值为 NULL）；
 * ② 旧行被删、新定义串落库（整体替换）；
 * ③ 未携带的字段（sort_order/tags/metadata 等）维持既有值（NOT_NULL 策略既有语义不被本修复破坏）。</p>
 *
 * <p>容器装配沿用 {@link AdminBootApplicationSmokeTest} 先例（postgres:17 + redis:7、
 * 宿主映射端口约束到安全段避碰撞）；运行方式（需要本机 Docker）：</p>
 * <pre>mvn -o test -pl gateway4j-admin-boot -am -Dtest=RouteScgPatchPathNullSmokeTest -Dsurefire.failIfNoSpecifiedTests=false</pre>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
class RouteScgPatchPathNullSmokeTest {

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

    private static void assertMappedPortWithinSafeRange(ContainerState container, int containerPort,
                                                        int rangeStart, int rangeEnd, String name) {
        Integer mapped = container.getMappedPort(containerPort);
        if (mapped == null || mapped < rangeStart || mapped > rangeEnd) {
            throw new IllegalStateException(String.format(
                    "%s 容器宿主映射端口越界：期望 %d-%d（安全段），实际 %s",
                    name, rangeStart, rangeEnd, mapped));
        }
    }

    @DynamicPropertySource
    static void overrideFramework4jConnections(DynamicPropertyRegistry registry) {
        assertMappedPortWithinSafeRange(POSTGRES, 5432,
                POSTGRES_HOST_PORT_RANGE_START, POSTGRES_HOST_PORT_RANGE_END, "postgres");
        assertMappedPortWithinSafeRange(REDIS, 6379,
                REDIS_HOST_PORT_RANGE_START, REDIS_HOST_PORT_RANGE_END, "redis");

        registry.add("framework4j.datasource.datasources.default.url", POSTGRES::getJdbcUrl);
        registry.add("framework4j.datasource.datasources.default.username", POSTGRES::getUsername);
        registry.add("framework4j.datasource.datasources.default.password", POSTGRES::getPassword);
        registry.add("framework4j.redis.datasources.default.host", REDIS::getHost);
        registry.add("framework4j.redis.datasources.default.port", () -> REDIS.getMappedPort(6379));
    }

    @Autowired
    private RouteService routeService;

    @Autowired
    private RouteScgService routeScgService;

    @Autowired
    private org.springframework.context.ApplicationContext context;

    @Test
    void patchPredicatesWithoutPathPredicateReallyLandsNullPathInDatabase() {
        // 建一条带旧 path 与旧谓词行的 DRAFT 路由（真库，事务外种子）
        Route seeded = Route.builder()
                .routeName("scg_path_null_smoke")
                .routeType("BACKEND")
                .path("/vb1/**")
                .upstreamUrl("http://vb1:8080")
                .build();
        seeded.setSortOrder(0);
        routeService.createRouteWithBindings(seeded, null, null);
        Long routeId = seeded.getId();
        assertThat(routeId).isNotNull();
        // 旧谓词行（PATCH 后必须被整体替换删除）
        context.getBean(fun.commons.gateway4j.common.mapper.RoutePredicateMapper.class)
                .insert(RoutePredicate.builder().routeId(routeId)
                        .definition("Host=old.example.com").sortOrder(0).build());

        // PATCH：携带不带 Path= 的 predicates（控制器抽取结果 path = null），其余字段未携带
        Route patch = new Route();
        patch.setId(routeId);
        // 控制器契约：抵消 @Builder.Default 的 new 默认值，null = 请求未携带
        patch.setStatus(null);
        patch.setSortOrder(null);
        patch.setTags(null);
        patch.setConfigVersion(null);
        patch.setEnvironment(null);
        patch.setMetadata(null);
        patch.setPath(null);
        patch.setPredicates(List.of("Header=X-T, acme"));
        routeService.updateRouteWithBindings(patch, null, null);

        // 真库读回：path 必须是 NULL（缺陷形态 = 残留 "/vb1/**"）
        Route after = routeService.getById(routeId);
        assertThat(after).isNotNull();
        assertThat(after.getPath())
                .as("携带不带 Path= 的 predicates 后 gw_route.path 必须真正落 NULL")
                .isNull();
        // 未携带字段维持既有值：本修复不得破坏 NOT_NULL 既有语义
        assertThat(after.getSortOrder()).isEqualTo(0);
        assertThat(after.getUpstreamUrl()).isEqualTo("http://vb1:8080");

        // 谓词整体替换：旧行删除、新定义串按声明顺序落库
        routeScgService.fillDefinitions(after);
        assertThat(after.getPredicates()).containsExactly("Header=X-T, acme");
    }
}
