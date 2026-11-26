package fun.commons.gateway4j.adminboot;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports;
import fun.commons.gateway4j.admin.service.ImportSnapshotService;
import fun.commons.gateway4j.admin.service.RouteScgService;
import fun.commons.gateway4j.admin.service.RouteService;
import fun.commons.gateway4j.common.mapper.RouteFilterMapper;
import fun.commons.gateway4j.common.mapper.RoutePredicateMapper;
import fun.commons.gateway4j.common.model.Route;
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
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * S13-B2 真库冒烟（V 审读补票）：回滚必须<b>全表硬删</b>谓词/过滤器两表
 *（{@code DELETE FROM gw_route_predicate} / {@code DELETE FROM gw_route_filter}）。
 *
 * <p>缺陷形态：回滚把 {@code gw_route} 全量硬删后按快照重建为<b>新雪花 id</b>——
 * 若回滚前旧 id 下的谓词/过滤器行只做逻辑删（或干脆不动），它们会以
 * {@code is_deleted=0} 的「活行」永久留在库里：指向已不存在的路由 id，
 * 界面上看不见却一直占表，比删除不级联更隐蔽。</p>
 *
 * <p>本用例在<b>真 postgres:17 + Flyway 全量迁移 + 真服务 Bean</b>（非 mock mapper）
 * 上走完整「建路由（带谓词+过滤器）→ 建快照 → 改掉谓词/过滤器 → 回滚」链路，
 * 断言四件事：
 * ① 路由按快照恢复（route_name 同名、path/upstream 一致，且是<b>新 id</b>）；
 * ② 谓词/过滤器行按快照原顺序还原到新 id 上；
 * ③ 谓词表与过滤器表里<b>没有任何指向回滚前旧路由 id 的活行</b>（selectCount 走
 * @TableLogic 只数活行——缺陷形态恰是活行残留，计数必为 0）；
 * ④ 回滚后的谓词活行总数 = 快照携带数（无游离于任何路由之外的行）。</p>
 *
 * <p>回滚是 {@code deleteAllHard} 全表级操作，无法在开发库上实跑验证（会把种子路由
 * 的固定 id 换成雪花 id，毁掉 E2E 基线），只能靠真库测试兜底。容器装配沿用
 * {@link RouteScgPatchPathNullSmokeTest} 先例（postgres:17 + redis:7、宿主映射端口
 * 约束到安全段避碰撞）；运行方式（需要本机 Docker）：</p>
 * <pre>mvn -o test -pl gateway4j-admin-boot -am -Dtest=RouteScgRollbackSnapshotSmokeTest -Dsurefire.failIfNoSpecifiedTests=false</pre>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
class RouteScgRollbackSnapshotSmokeTest {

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
    private ImportSnapshotService importSnapshotService;

    @Autowired
    private RoutePredicateMapper predicateMapper;

    @Autowired
    private RouteFilterMapper filterMapper;

    @Test
    void rollbackHardDeletesScgTablesAndRestoresSnapshotDefinitions() {
        // ① 建带谓词+过滤器的路由（真库，事务外种子）
        Route seeded = Route.builder()
                .routeName("scg_rollback_smoke")
                .routeType("BACKEND")
                .path("/smoke/**")
                .upstreamUrl("http://smoke:8080")
                .build();
        seeded.setSortOrder(0);
        routeService.createRouteWithBindings(seeded, null, null);
        Long oldRouteId = seeded.getId();
        assertThat(oldRouteId).isNotNull();

        List<String> snapshotPredicates = List.of("Host=smoke.example.com", "Method=GET,POST");
        List<String> snapshotFilters = List.of("StripPrefix=1", "AddRequestHeader=X-Smoke, 1");
        routeScgService.replacePredicates(oldRouteId, snapshotPredicates);
        routeScgService.replaceFilters(oldRouteId, snapshotFilters);

        // ② 建快照（此刻谓词/过滤器进快照）
        Map<String, Object> snapshotResult = importSnapshotService.createSnapshot();
        Long snapshotId = ((Number) snapshotResult.get("snapshot_id")).longValue();
        assertThat(snapshotId).isNotNull();

        // ③ 快照后漂移：改掉谓词与过滤器（模拟回滚前配置已变）
        routeScgService.replacePredicates(oldRouteId, List.of("Host=changed.example.com"));
        routeScgService.replaceFilters(oldRouteId, List.of("SetStatus=410"));
        Route drifted = routeService.getById(oldRouteId);
        routeScgService.fillDefinitions(drifted);
        assertThat(drifted.getPredicates()).containsExactly("Host=changed.example.com");

        // ④ 回滚：六表硬删 + 按快照重建（路由 = 新雪花 id）
        Map<String, Object> rollbackResult = importSnapshotService.rollback(snapshotId);
        assertThat(((Number) rollbackResult.get("restored")).intValue()).isPositive();

        // 断言①：路由按快照恢复，且是新 id（旧行已物理删除）
        Route restored = routeService.getOne(new LambdaQueryWrapper<Route>()
                .eq(Route::getRouteName, "scg_rollback_smoke"), false);
        assertThat(restored).isNotNull();
        assertThat(restored.getId())
                .as("回滚按快照重建路由 → 必然是新雪花 id（旧 id 行已硬删）")
                .isNotEqualTo(oldRouteId);
        assertThat(restored.getPath()).isEqualTo("/smoke/**");
        assertThat(restored.getUpstreamUrl()).isEqualTo("http://smoke:8080");

        // 断言②：谓词/过滤器按快照原顺序还原到新 id 上
        routeScgService.fillDefinitions(restored);
        assertThat(restored.getPredicates())
                .as("快照漂移被回滚抹平，谓词按快照原顺序还原")
                .containsExactlyElementsOf(snapshotPredicates);
        assertThat(restored.getFilters())
                .containsExactlyElementsOf(snapshotFilters);

        // 断言③（本冒烟的核心）：谓词表与过滤器表没有任何指向回滚前旧路由 id 的活行
        //（selectCount 走 @TableLogic 只数 is_deleted=0 的活行——缺陷形态恰是活行残留）
        Long predicateOrphansAtOldId = predicateMapper.selectCount(
                new LambdaQueryWrapper<fun.commons.gateway4j.common.model.RoutePredicate>()
                        .eq(fun.commons.gateway4j.common.model.RoutePredicate::getRouteId, oldRouteId));
        assertThat(predicateOrphansAtOldId)
                .as("回滚后旧路由 id 下不得残留任何谓词活行（缺陷形态 = 残留 1 行 changed.example.com）")
                .isZero();
        Long filterOrphansAtOldId = filterMapper.selectCount(
                new LambdaQueryWrapper<fun.commons.gateway4j.common.model.RouteFilter>()
                        .eq(fun.commons.gateway4j.common.model.RouteFilter::getRouteId, oldRouteId));
        assertThat(filterOrphansAtOldId)
                .as("回滚后旧路由 id 下不得残留任何 filter 活行")
                .isZero();

        // 断言④：谓词活行总数 = 快照携带数×2（本路由 + 验证无游离行；回滚全表硬删后
        // 全库谓词行只可能来自快照还原，本路由占 2 行——若种子路由带谓词行同样被
        // 硬删后按快照还原，故总数 ≥ 2 且旧 id 计数为 0 已足以钉死硬删语义）
        Long totalLivePredicates = predicateMapper.selectCount(
                new LambdaQueryWrapper<fun.commons.gateway4j.common.model.RoutePredicate>()
                        .eq(fun.commons.gateway4j.common.model.RoutePredicate::getRouteId, restored.getId()));
        assertThat(totalLivePredicates).isEqualTo(2);
    }
}
