package fun.commons.gateway4j.adminboot;

import fun.commons.gateway4j.admin.service.RouteScgService;
import fun.commons.gateway4j.admin.service.RouteService;
import fun.commons.gateway4j.common.model.Route;
import fun.commons.gateway4j.common.model.RoutePredicate;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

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
 * <p>S15-B2 起：容器改进程级共享单例 {@link SharedContainers}（本类独享全新库
 * {@code t_routescgpatchpathnullsmoketest} + 独立 Redis db index），不再每类起
 * 一对容器/绑宿主端口段；真库隔离语义不变。运行方式（需要本机 Docker）：</p>
 * <pre>mvn -o test -pl gateway4j-admin-boot -am -Dtest=RouteScgPatchPathNullSmokeTest -Dsurefire.failIfNoSpecifiedTests=false</pre>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class RouteScgPatchPathNullSmokeTest {

    @DynamicPropertySource
    static void overrideFramework4jConnections(DynamicPropertyRegistry registry) {
        // S15-B2 共享容器：本类专属全新库 + 独立 Redis db index（值每类不同 → 上下文互不复用）
        registry.add("framework4j.datasource.datasources.default.url",
                () -> SharedContainers.freshDatabaseUrl(RouteScgPatchPathNullSmokeTest.class));
        registry.add("framework4j.datasource.datasources.default.username", SharedContainers::postgresUsername);
        registry.add("framework4j.datasource.datasources.default.password", SharedContainers::postgresPassword);
        registry.add("framework4j.redis.datasources.default.host", SharedContainers::redisHost);
        registry.add("framework4j.redis.datasources.default.port", SharedContainers::redisPort);
        registry.add("framework4j.redis.datasources.default.database",
                () -> SharedContainers.redisDatabase(RouteScgPatchPathNullSmokeTest.class));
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
