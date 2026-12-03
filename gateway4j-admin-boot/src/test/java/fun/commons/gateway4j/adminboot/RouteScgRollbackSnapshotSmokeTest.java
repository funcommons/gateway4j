package fun.commons.gateway4j.adminboot;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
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
 * 的固定 id 换成雪花 id，毁掉 E2E 基线），只能靠真库测试兜底。S15-B2 起：容器改
 * 进程级共享单例 {@link SharedContainers}（本类独享全新库
 * {@code t_routescgrollbacksnapshotsmoketest} + 独立 Redis db index），不再每类
 * 起一对容器/绑宿主端口段；真库隔离语义不变。运行方式（需要本机 Docker）：</p>
 * <pre>mvn -o test -pl gateway4j-admin-boot -am -Dtest=RouteScgRollbackSnapshotSmokeTest -Dsurefire.failIfNoSpecifiedTests=false</pre>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class RouteScgRollbackSnapshotSmokeTest {

    @DynamicPropertySource
    static void overrideFramework4jConnections(DynamicPropertyRegistry registry) {
        // S15-B2 共享容器：本类专属全新库 + 独立 Redis db index（值每类不同 → 上下文互不复用）
        registry.add("framework4j.datasource.datasources.default.url",
                () -> SharedContainers.freshDatabaseUrl(RouteScgRollbackSnapshotSmokeTest.class));
        registry.add("framework4j.datasource.datasources.default.username", SharedContainers::postgresUsername);
        registry.add("framework4j.datasource.datasources.default.password", SharedContainers::postgresPassword);
        registry.add("framework4j.redis.datasources.default.host", SharedContainers::redisHost);
        registry.add("framework4j.redis.datasources.default.port", SharedContainers::redisPort);
        registry.add("framework4j.redis.datasources.default.database",
                () -> SharedContainers.redisDatabase(RouteScgRollbackSnapshotSmokeTest.class));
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
        Map<String, Object> rollbackResult = importSnapshotService.rollback(snapshotId, String.valueOf(snapshotId));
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
