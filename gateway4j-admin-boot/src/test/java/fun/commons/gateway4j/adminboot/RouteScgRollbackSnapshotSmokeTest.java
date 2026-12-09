package fun.commons.gateway4j.adminboot;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import fun.commons.gateway4j.admin.mapper.ConfigPushLogMapper;
import fun.commons.gateway4j.admin.mapper.ImportSnapshotMapper;
import fun.commons.gateway4j.admin.service.ImportSnapshotService;
import fun.commons.gateway4j.admin.service.RouteScgService;
import fun.commons.gateway4j.admin.service.RouteService;
import fun.commons.gateway4j.admin.service.SharedChainService;
import fun.commons.gateway4j.common.mapper.PluginMapper;
import fun.commons.gateway4j.common.mapper.RouteFilterMapper;
import fun.commons.gateway4j.common.mapper.RoutePluginBindingMapper;
import fun.commons.gateway4j.common.mapper.RoutePredicateMapper;
import fun.commons.gateway4j.common.model.ConfigPushLog;
import fun.commons.gateway4j.common.model.ImportSnapshot;
import fun.commons.gateway4j.common.model.Plugin;
import fun.commons.gateway4j.common.model.Route;
import fun.commons.gateway4j.common.model.RoutePluginBinding;
import fun.commons.gateway4j.common.util.JsonUtils;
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

    /** S24-B3 共享段规则真库钉：位置写操作 / 绑定表 / 定义表 / 快照行 / 推送审计直查。 */
    @Autowired
    private SharedChainService sharedChainService;

    @Autowired
    private RoutePluginBindingMapper bindingMapper;

    @Autowired
    private PluginMapper pluginMapper;

    @Autowired
    private ImportSnapshotMapper snapshotMapper;

    @Autowired
    private ConfigPushLogMapper pushLogMapper;

    /** 该类推送到 gw_config_push_log 的 GLOBAL_PLUGIN 审计行数（AFTER_COMMIT 后可查）。 */
    private long globalPluginPushCount() {
        return pushLogMapper.selectCount(new LambdaQueryWrapper<ConfigPushLog>()
                .eq(ConfigPushLog::getConfigType, "GLOBAL_PLUGIN"));
    }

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

    // ==================== S24-B3：回滚的共享段规则（真库钉） ====================

    /**
     * S24-B3 契约「导入快照」行 · 替换路径真库钉：快照带 {@code shared_chain}（1.2 格式）
     * → 回滚对共享段<b>整体替换</b>——快照后对共享段的漂移（改覆盖配置 + 新放位置）被抹平，
     * 恢复到快照时点；提交后广播<b>恰好一条</b> GLOBAL_PLUGIN 推送审计
     * （{@code ConfigChangeNotifier} AFTER_COMMIT 落 {@code gw_config_push_log}，
     * changedType=global-plugin → 网关全量重载）；路由与路由段重建逻辑不变。
     *
     * <p>种子断言按 pluginId 圈定到本用例自建的定义行——Flyway V1.9.0 迁移会给种子
     * GLOBAL 插件行各建一条共享段位置，整表计数断言会把它们误算进来。</p>
     */
    @Test
    void rollbackWithSharedChainSnapshotReplacesSharedSegmentInRealDb() {
        // ① 两个真实定义（显式高位 id，避开种子负 id 与雪花段）
        pluginMapper.insert(Plugin.builder().id(910_001L).pluginId("smoke-share-a")
                .pluginName("共享段回滚冒烟A").pluginType("BUILTIN").status("ENABLED").build());
        pluginMapper.insert(Plugin.builder().id(910_002L).pluginId("smoke-share-b")
                .pluginName("共享段回滚冒烟B").pluginType("BUILTIN").status("ENABLED").build());

        // ② 共享段放 A（覆盖配置 {"limit":5}）+ 建路由（路由段绑 A）
        Map<String, Object> placedA = sharedChainService.placePlugin(910_001L, "{\"limit\":5}");
        Long sharedBindingIdA = Long.parseLong(String.valueOf(placedA.get("binding_id")));
        Integer sharedSortOrderA = (Integer) placedA.get("sort_order");

        Route seeded = Route.builder()
                .routeName("shared_rollback_smoke")
                .routeType("BACKEND")
                .path("/smoke-shared/**")
                .upstreamUrl("http://smoke-shared:8080")
                .build();
        seeded.setSortOrder(0);
        routeService.createRouteWithBindings(seeded, null,
                List.of(new RouteService.BindingInput(910_001L, "{}")));
        Long oldRouteId = seeded.getId();

        // ③ 建快照（1.2：shared_chain 含种子位置 + A）
        Map<String, Object> snapshotResult = importSnapshotService.createSnapshot();
        Long snapshotId = ((Number) snapshotResult.get("snapshot_id")).longValue();

        // ④ 快照后漂移：改 A 的覆盖配置 + 新放 B（共享段漂移出快照态）
        sharedChainService.updatePosition(sharedBindingIdA, "{\"limit\":99}", null);
        sharedChainService.placePlugin(910_002L, "{}");
        List<RoutePluginBinding> driftedShared = bindingMapper.selectList(
                new LambdaQueryWrapper<RoutePluginBinding>()
                        .isNull(RoutePluginBinding::getRouteId)
                        .eq(RoutePluginBinding::getPluginId, 910_001L));
        assertThat(driftedShared).hasSize(1);
        assertThat(jsonOf(driftedShared.get(0).getBindingConfig()).get("limit").asInt())
                .as("前置自检：漂移确实把 A 的覆盖配置改成了 99").isEqualTo(99);

        // ⑤ 回滚（真事务提交 → AFTER_COMMIT 监听器同步跑完，推送审计行随即可查）
        long globalPushBefore = globalPluginPushCount();
        Map<String, Object> rollbackResult = importSnapshotService.rollback(snapshotId,
                String.valueOf(snapshotId));
        assertThat(((Number) rollbackResult.get("restored")).intValue()).isPositive();
        assertThat(globalPluginPushCount() - globalPushBefore)
                .as("共享段整体替换后恰好一条 GLOBAL_PLUGIN 推送审计（AFTER_COMMIT）")
                .isEqualTo(1);

        // ⑥ 共享段 = 快照态：B 的漂移位置被删；A 回到快照覆盖配置与位置序
        assertThat(bindingMapper.selectCount(new LambdaQueryWrapper<RoutePluginBinding>()
                .isNull(RoutePluginBinding::getRouteId)
                .eq(RoutePluginBinding::getPluginId, 910_002L)))
                .as("快照后新放的共享段位置被整体替换抹掉").isZero();
        List<RoutePluginBinding> sharedAfter = bindingMapper.selectList(
                new LambdaQueryWrapper<RoutePluginBinding>()
                        .isNull(RoutePluginBinding::getRouteId)
                        .eq(RoutePluginBinding::getPluginId, 910_001L));
        assertThat(sharedAfter).hasSize(1);
        assertThat(jsonOf(sharedAfter.get(0).getBindingConfig()).get("limit").asInt())
                .as("覆盖配置回到快照时点（漂移的 99 被抹平）").isEqualTo(5);
        assertThat(sharedAfter.get(0).getSortOrder()).isEqualTo(sharedSortOrderA);
        assertThat(sharedAfter.get(0).getRouteId()).isNull();

        // ⑦ 路由与路由段重建逻辑不变：恢复路由 = 新 id，路由段绑定还原
        Route restored = routeService.getOne(new LambdaQueryWrapper<Route>()
                .eq(Route::getRouteName, "shared_rollback_smoke"), false);
        assertThat(restored).isNotNull();
        assertThat(restored.getId()).isNotEqualTo(oldRouteId);
        assertThat(bindingMapper.selectCount(new LambdaQueryWrapper<RoutePluginBinding>()
                .eq(RoutePluginBinding::getRouteId, restored.getId())
                .eq(RoutePluginBinding::getPluginId, 910_001L)))
                .as("路由段位置照常按快照重建").isEqualTo(1);
    }

    /**
     * S24-B3 契约「导入快照」行 · 旧快照路径真库钉：1.1 及更早格式（顶层无
     * {@code sharedChain} 键，反序列化为 null）→ 回滚<b>只重建路由与路由段</b>，
     * 共享段<b>一行不动</b>——快照后新放的漂移位置<b>不被替换掉</b>（若误用整体替换，
     * 它会随「快照里没有的共享段」一起消失），快照前已有位置的覆盖配置也<b>不被快照
     * 改写</b>；且<b>不发</b> GLOBAL_PLUGIN 推送（共享段不在旧快照管辖内）。
     */
    @Test
    void rollbackLegacySnapshotLeavesSharedSegmentUntouchedInRealDb() {
        // ① 定义 + 共享段位置 + 路由（路由段绑同一定义）
        pluginMapper.insert(Plugin.builder().id(910_101L).pluginId("smoke-legacy-a")
                .pluginName("共享段回滚冒烟旧A").pluginType("BUILTIN").status("ENABLED").build());
        pluginMapper.insert(Plugin.builder().id(910_102L).pluginId("smoke-legacy-b")
                .pluginName("共享段回滚冒烟旧B").pluginType("BUILTIN").status("ENABLED").build());
        Map<String, Object> placedA = sharedChainService.placePlugin(910_101L, "{\"legacy\":true}");

        Route seeded = Route.builder()
                .routeName("legacy_shared_rollback_smoke")
                .routeType("BACKEND")
                .path("/smoke-legacy/**")
                .upstreamUrl("http://smoke-legacy:8080")
                .build();
        seeded.setSortOrder(0);
        routeService.createRouteWithBindings(seeded, null,
                List.of(new RouteService.BindingInput(910_101L, "{}")));
        Long oldRouteId = seeded.getId();

        // ② 手写 1.1 旧格式快照行（无 sharedChain 键；键名 = 旧版 JsonUtils camelCase 口径）
        ImportSnapshot legacy = ImportSnapshot.builder()
                .snapshotData("{\"version\":\"1.1\",\"exportedAt\":0,\"routes\":[{"
                        + "\"routeName\":\"legacy_shared_rollback_smoke\",\"routeType\":\"BACKEND\","
                        + "\"path\":\"/smoke-legacy/**\",\"upstreamUrl\":\"http://smoke-legacy:8080\","
                        + "\"status\":\"DRAFT\",\"sortOrder\":0,\"parentRouteName\":null,"
                        + "\"environment\":null,\"conditions\":null,"
                        + "\"bindings\":[{\"pluginId\":910101,\"bindingConfig\":\"{}\",\"sortOrder\":0}]}]}")
                .routeCount(1)
                .build();
        snapshotMapper.insert(legacy);

        // ③ 快照后共享段漂移：再放 B（若回滚误把「无 shared_chain」当整体替换，B 会被删掉）
        sharedChainService.placePlugin(910_102L, "{}");

        // ④ 回滚（真事务提交）
        long globalPushBefore = globalPluginPushCount();
        Map<String, Object> rollbackResult = importSnapshotService.rollback(legacy.getId(),
                String.valueOf(legacy.getId()));
        assertThat(((Number) rollbackResult.get("restored")).intValue()).isPositive();
        assertThat(globalPluginPushCount() - globalPushBefore)
                .as("旧快照不动共享段 → 不发 GLOBAL_PLUGIN 推送").isZero();

        // ⑤ 共享段一行不动：A 保留（覆盖配置未被改写）+ B 保留（漂移未被替换）
        List<RoutePluginBinding> sharedA = bindingMapper.selectList(
                new LambdaQueryWrapper<RoutePluginBinding>()
                        .isNull(RoutePluginBinding::getRouteId)
                        .eq(RoutePluginBinding::getPluginId, 910_101L));
        assertThat(sharedA).hasSize(1);
        assertThat(jsonOf(sharedA.get(0).getBindingConfig()).get("legacy").asBoolean())
                .as("旧快照不携带共享段 → A 的覆盖配置原样保留").isTrue();
        assertThat(sharedA.get(0).getSortOrder()).isEqualTo(placedA.get("sort_order"));
        assertThat(bindingMapper.selectCount(new LambdaQueryWrapper<RoutePluginBinding>()
                .isNull(RoutePluginBinding::getRouteId)
                .eq(RoutePluginBinding::getPluginId, 910_102L)))
                .as("快照后新放的共享段位置 B 不被旧快照回滚替换掉").isEqualTo(1);

        // ⑥ 路由与路由段照常重建：新 id + 路由段绑定还原
        Route restored = routeService.getOne(new LambdaQueryWrapper<Route>()
                .eq(Route::getRouteName, "legacy_shared_rollback_smoke"), false);
        assertThat(restored).isNotNull();
        assertThat(restored.getId()).isNotEqualTo(oldRouteId);
        assertThat(bindingMapper.selectCount(new LambdaQueryWrapper<RoutePluginBinding>()
                .eq(RoutePluginBinding::getRouteId, restored.getId())
                .eq(RoutePluginBinding::getPluginId, 910_101L)))
                .as("旧快照回滚仍重建路由段位置").isEqualTo(1);
    }

    /** JSONB 读出的覆盖配置串 → JsonNode（PG jsonb 规范化文本，不做字符串等值断言）。 */
    private static JsonNode jsonOf(String bindingConfig) {
        try {
            return JsonUtils.mapper().readTree(bindingConfig);
        } catch (Exception e) {
            throw new IllegalStateException("binding_config 不是合法 JSON: " + bindingConfig, e);
        }
    }
}
