package fun.commons.gateway4j.admin.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import fun.commons.gateway4j.admin.mapper.ImportSnapshotMapper;
import fun.commons.gateway4j.common.mapper.PluginMapper;
import fun.commons.gateway4j.admin.mapper.RouteCanvasMapper;
import fun.commons.gateway4j.common.mapper.RouteConditionMapper;
import fun.commons.gateway4j.common.mapper.RouteMapper;
import fun.commons.gateway4j.common.mapper.RoutePluginBindingMapper;
import fun.commons.framework4j.api.ApiCode;
import fun.commons.framework4j.web.ApiException;
import fun.commons.gateway4j.common.constant.ErrorCode;
import fun.commons.gateway4j.common.exception.BusinessException;
import fun.commons.gateway4j.common.model.ImportSnapshot;
import fun.commons.gateway4j.common.model.Plugin;
import fun.commons.gateway4j.common.model.Route;
import fun.commons.gateway4j.common.model.RouteCondition;
import fun.commons.gateway4j.common.model.RoutePluginBinding;
import fun.commons.gateway4j.common.util.JsonUtils;
import fun.commons.gateway4j.engine.config.event.ConfigChangeEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 导入快照与回滚（阶段二 T2）。
 * <p>
 * POST /v1/routes/import/snapshot：把当前全量路由（含 conditions/bindings/tags）
 * 序列化存入 gw_import_snapshot；POST /v1/routes/import/rollback：事务内物理清空
 * 当前路由数据（路由/条件/绑定/画布级联）后按快照恢复。
 * 快照为自包含 JSON：路由引用父路由/条件目标用 route_name（不依赖雪花 ID），
 * 绑定用 plugin_id（数值主键），可完整还原 route+condition+binding 及状态。
 * <p>
 * S13-B2：快照携带 SCG 谓词/过滤器定义串与 metadata——建快照经
 * {@link RouteScgService#loadDefinitionsByRoute} 批量装载（恰好两条 IN 查询，禁 N+1）；
 * 回滚按快照原顺序还原（sort_order 从 0 重建，相对顺序 = SCG 声明顺序语义）。
 * <b>旧快照兼容口径</b>：无 predicates/filters/metadata 字段的旧快照（反序列化为
 * null）回滚时<b>不写任何 SCG 行</b>、metadata 归一缺省 "{}"——旧行为完全不变。
 */
@Service
public class ImportSnapshotService {

    private final ImportSnapshotMapper snapshotMapper;
    private final RouteService routeService;
    private final RouteMapper routeMapper;
    private final RouteConditionMapper conditionMapper;
    private final RoutePluginBindingMapper bindingMapper;
    private final RouteCanvasMapper canvasMapper;
    private final PluginMapper pluginMapper;
    private final ApplicationEventPublisher eventPublisher;
    /** S13-B2：SCG 谓词/过滤器批量装载（建快照）与删旧插新还原（回滚）。 */
    private final RouteScgService routeScgService;

    public ImportSnapshotService(ImportSnapshotMapper snapshotMapper,
                                 RouteService routeService,
                                 RouteMapper routeMapper,
                                 RouteConditionMapper conditionMapper,
                                 RoutePluginBindingMapper bindingMapper,
                                 RouteCanvasMapper canvasMapper,
                                 PluginMapper pluginMapper,
                                 ApplicationEventPublisher eventPublisher,
                                 RouteScgService routeScgService) {
        this.snapshotMapper = snapshotMapper;
        this.routeService = routeService;
        this.routeMapper = routeMapper;
        this.conditionMapper = conditionMapper;
        this.bindingMapper = bindingMapper;
        this.canvasMapper = canvasMapper;
        this.pluginMapper = pluginMapper;
        this.eventPublisher = eventPublisher;
        this.routeScgService = routeScgService;
    }

    // ==================== 快照 JSON 结构（内部格式，JsonUtils 序列化） ====================

    /**
     * S24-B3（版本 1.2）：追加顶层可选 {@code shared_chain}——共享段位置
     * （route_id IS NULL）整体入快照；旧快照（1.1 及更早，无该字段）反序列化为
     * null = 「共享段不在快照管辖内」（回滚时原样不动）。旧 3 参构造为存量调用方
     * 兼容入口：shared_chain 缺省 = 无（旧快照语义）。
     */
    public record SnapshotPackage(String version, Long exportedAt, List<SnapshotRoute> routes,
                                  List<SnapshotSharedPlacement> sharedChain) {
        /** 旧 3 参构造（存量调用方兼容）：shared_chain 缺省 = 无（旧快照语义）。 */
        public SnapshotPackage(String version, Long exportedAt, List<SnapshotRoute> routes) {
            this(version, exportedAt, routes, null);
        }
    }

    /**
     * 共享段位置（S24-B3）：定义行主键 + 位置覆盖配置 + 段内顺序（与路由段
     * {@link SnapshotBinding} 同构，只是 route_id 恒 null 不携带）。
     */
    public record SnapshotSharedPlacement(Long pluginId, String bindingConfig, Integer sortOrder) {}

    /**
     * S13-B2：追加 predicates/filters/metadata 三个组件（record 追加，旧快照 JSON 缺
     * 字段反序列化为 null）。旧 12 参构造为存量调用方兼容入口：SCG 三字段缺省 = 无
     *（旧快照语义，回滚不写 SCG 行）。
     */
    public record SnapshotRoute(String routeName, String routeType, String path, String upstreamUrl,
                                String status, Integer sortOrder, String remark, String tags,
                                String parentRouteName,
                                /** P2-2 多环境（T5）：快照原路由环境；旧快照（V1.4.2 前）反序列化为 null → 回滚落 default。 */
                                String environment,
                                List<SnapshotCondition> conditions,
                                List<SnapshotBinding> bindings,
                                /** S13-B2：SCG 原生谓词定义串（有序）；旧快照 null = 无 → 回滚不写 SCG 行。 */
                                List<String> predicates,
                                /** S13-B2：SCG 原生 filter 定义串（有序）；旧快照 null = 无 → 回滚不写 SCG 行。 */
                                List<String> filters,
                                /** S13-B2：gw_route.metadata JSON 字符串；旧快照 null → 回滚落缺省 {}。 */
                                String metadata) {
        /** 旧 12 参构造（存量调用方兼容）：predicates/filters/metadata 缺省 = 无（旧快照语义）。 */
        public SnapshotRoute(String routeName, String routeType, String path, String upstreamUrl,
                             String status, Integer sortOrder, String remark, String tags,
                             String parentRouteName, String environment,
                             List<SnapshotCondition> conditions, List<SnapshotBinding> bindings) {
            this(routeName, routeType, path, upstreamUrl, status, sortOrder, remark, tags,
                    parentRouteName, environment, conditions, bindings, null, null, null);
        }
    }

    public record SnapshotCondition(String conditionType, String operator, String conditionKey,
                                    String conditionValue, String targetRouteName, Integer priority) {}

    public record SnapshotBinding(Long pluginId, String bindingConfig, Integer sortOrder) {}

    // ==================== 快照 ====================

    @Transactional
    public Map<String, Object> createSnapshot() {
        List<Route> routes = routeService.listRoutes(null, null, null);
        Map<Long, String> nameById = new HashMap<>();
        for (Route r : routes) {
            nameById.put(r.getId(), r.getRouteName());
        }

        Map<Long, List<RouteCondition>> condByRoute = new HashMap<>();
        for (RouteCondition c : conditionMapper.selectList(null)) {
            condByRoute.computeIfAbsent(c.getRouteId(), k -> new ArrayList<>()).add(c);
        }
        // S24-B3 位置模型：绑定表 = 位置表——route_id IS NULL 的行是共享段位置（不属
        // 任何路由，入顶层 shared_chain），其余按路由分组进各路由的 bindings。
        // selectList(null) 一次查询承载两路；共享段位置显式按 sort 升序 / id 升序重排
        //（禁依赖 DB 返回序），路由段组不重排——组内顺序由每行的 sort_order 随行携带
        //（回滚按行还原 sort_order，JSON 数组序不承载语义）
        List<RoutePluginBinding> allBindings = bindingMapper.selectList(null);
        Map<Long, List<RoutePluginBinding>> bindByRoute = new HashMap<>();
        List<RoutePluginBinding> sharedPositions = new ArrayList<>();
        for (RoutePluginBinding b : allBindings) {
            if (b.getRouteId() == null) {
                sharedPositions.add(b);
            } else {
                bindByRoute.computeIfAbsent(b.getRouteId(), k -> new ArrayList<>()).add(b);
            }
        }
        sharedPositions.sort(java.util.Comparator
                .comparing(RoutePluginBinding::getSortOrder,
                        java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder()))
                .thenComparing(RoutePluginBinding::getId,
                        java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder())));
        // S13-B2：SCG 谓词/过滤器整表批量装载（恰好两条 IN 查询，禁 N+1）
        Map<Long, RouteScgService.ScgDefinitions> scgByRoute =
                routeScgService.loadDefinitionsByRoute(nameById.keySet());

        List<SnapshotRoute> nodes = new ArrayList<>();
        for (Route r : routes) {
            List<SnapshotCondition> conds = new ArrayList<>();
            for (RouteCondition c : condByRoute.getOrDefault(r.getId(), List.of())) {
                conds.add(new SnapshotCondition(c.getConditionType(), c.getOperator(),
                        c.getConditionKey(), c.getConditionValue(),
                        nameById.get(c.getTargetRouteId()), c.getPriority()));
            }
            List<SnapshotBinding> binds = new ArrayList<>();
            for (RoutePluginBinding b : bindByRoute.getOrDefault(r.getId(), List.of())) {
                binds.add(new SnapshotBinding(b.getPluginId(), b.getBindingConfig(), b.getSortOrder()));
            }
            // S13-B2：谓词/过滤器定义串（组内 sort_order→id 有序）与 metadata 进快照
            RouteScgService.ScgDefinitions scg =
                    scgByRoute.getOrDefault(r.getId(), RouteScgService.ScgDefinitions.EMPTY);
            nodes.add(new SnapshotRoute(r.getRouteName(), r.getRouteType(), r.getPath(),
                    r.getUpstreamUrl(), r.getStatus(), r.getSortOrder(), r.getRemark(),
                    r.getTags(), r.getParentRouteId() != null ? nameById.get(r.getParentRouteId()) : null,
                    r.getEnvironment(),
                    conds, binds, scg.predicates(), scg.filters(), r.getMetadata()));
        }

        // S24-B3：共享段位置整体入快照（定义不入快照——回滚时按 pluginId 校验存在性，
        // 与路由段绑定同口径）
        List<SnapshotSharedPlacement> sharedChain = new ArrayList<>(sharedPositions.size());
        for (RoutePluginBinding b : sharedPositions) {
            sharedChain.add(new SnapshotSharedPlacement(b.getPluginId(), b.getBindingConfig(),
                    b.getSortOrder()));
        }

        SnapshotPackage pkg = new SnapshotPackage("1.2", System.currentTimeMillis(), nodes, sharedChain);
        ImportSnapshot snapshot = ImportSnapshot.builder()
                .snapshotData(JsonUtils.toCompactJson(pkg))
                .routeCount(routes.size())
                .build();
        snapshotMapper.insert(snapshot);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("snapshot_id", snapshot.getId());
        result.put("route_count", routes.size());
        return result;
    }

    // ==================== 回滚 ====================

    /**
     * S18-B5 dry-run 预览（read-only）：返回 快照信息 / 当前各表计数 / 将删（=回滚
     * 将硬删的六表现状）/ 将恢复（快照路由数）/ 差异摘要（快照有当前无 = 将新增；
     * 两侧都有 = 同名重建；当前有快照无 = 将删除）。<b>不写任何表、不发任何事件</b>
     * ——回滚仍须走 {@link #rollback}（confirm + 2/min/IP）。
     */
    @Transactional(readOnly = true)
    public Map<String, Object> previewRollback(Long snapshotId) {
        var loaded = loadSnapshotPackage(snapshotId);
        SnapshotPackage pkg = loaded.pkg();
        List<SnapshotRoute> all = pkg != null && pkg.routes() != null ? pkg.routes() : List.of();
        java.util.Set<String> snapshotNames = new java.util.TreeSet<>();
        for (SnapshotRoute sr : all) {
            snapshotNames.add(sr.routeName());
        }

        List<Route> current = routeService.listRoutes(null, null, null);
        java.util.Set<String> currentNames = new java.util.TreeSet<>();
        for (Route r : current) {
            currentNames.add(r.getRouteName());
        }

        List<String> toAdd = snapshotNames.stream().filter(n -> !currentNames.contains(n)).toList();
        List<String> toDelete = currentNames.stream().filter(n -> !snapshotNames.contains(n)).toList();
        List<String> unchanged = snapshotNames.stream().filter(currentNames::contains).toList();
        // 差异摘要名单上限（防大快照把预览响应撑爆；计数永远是全量）
        final int NAME_CAP = 200;

        long currentRoutes = current.size();
        long currentConditions = nz(conditionMapper.selectCount(null));
        // S24-B3：bindings 只算路由段位置（route_id IS NOT NULL）；共享段位置单列
        boolean hasSharedChain = pkg != null && pkg.sharedChain() != null;
        long currentBindings = nz(bindingMapper.selectCount(new LambdaQueryWrapper<RoutePluginBinding>()
                .isNotNull(RoutePluginBinding::getRouteId)));
        // S24-B6（实播 V2 发现）：current_counts 是「现在库里有几条」的事实口径——
        // 共享段计数永远照查当前（与快照新旧无关）；「旧快照不动共享段」的语义只落在
        // will_delete（下方单独置 0），不再把 current_counts.shared_chain 一并写成 0
        long currentShared = nz(bindingMapper.selectCount(
                new LambdaQueryWrapper<RoutePluginBinding>()
                        .isNull(RoutePluginBinding::getRouteId)));
        long currentCanvases = nz(canvasMapper.selectCount(null));
        long currentScg = routeScgService.countDefinitions();

        Map<String, Object> result = new LinkedHashMap<>();
        Map<String, Object> snapshotInfo = new LinkedHashMap<>();
        snapshotInfo.put("snapshot_id", String.valueOf(snapshotId));
        snapshotInfo.put("route_count", all.size());
        snapshotInfo.put("created_at", loaded.snapshot().getCreatedAt());
        result.put("snapshot", snapshotInfo);

        Map<String, Object> currentCounts = new LinkedHashMap<>();
        currentCounts.put("routes", currentRoutes);
        currentCounts.put("conditions", currentConditions);
        currentCounts.put("bindings", currentBindings);
        currentCounts.put("shared_chain", currentShared);
        currentCounts.put("canvases", currentCanvases);
        currentCounts.put("scg_definitions", currentScg);
        result.put("current_counts", currentCounts);

        // 将删 = 回滚会硬删清空的六张表现状。S24-B6：与 current_counts 拆成两份 Map——
        // current_counts 照实报当前（含共享段数）；will_delete 的 shared_chain 按
        // 「快照是否动共享段」折算（旧快照原样不动 → 0；带 shared_chain → 整体替换，
        // 与当前数同值），其余键值与 current_counts 一致
        Map<String, Object> willDelete = new LinkedHashMap<>(currentCounts);
        willDelete.put("shared_chain", hasSharedChain ? currentShared : 0L);
        result.put("will_delete", willDelete);
        Map<String, Object> willRestore = new LinkedHashMap<>();
        willRestore.put("routes", all.size());
        // S24-B3 回滚规则预览：快照带 shared_chain → 共享段整体替换（will_restore =
        // 快照携带数）；旧快照不带 → 共享段原样不动（untouched=true、数量 null）
        willRestore.put("shared_chain", hasSharedChain ? pkg.sharedChain().size() : null);
        willRestore.put("shared_chain_untouched", !hasSharedChain);
        result.put("will_restore", willRestore);

        Map<String, Object> diff = new LinkedHashMap<>();
        diff.put("to_add_count", toAdd.size());
        diff.put("to_add", toAdd.size() > NAME_CAP ? toAdd.subList(0, NAME_CAP) : toAdd);
        diff.put("unchanged_count", unchanged.size());
        diff.put("unchanged", unchanged.size() > NAME_CAP ? unchanged.subList(0, NAME_CAP) : unchanged);
        diff.put("to_delete_count", toDelete.size());
        diff.put("to_delete", toDelete.size() > NAME_CAP ? toDelete.subList(0, NAME_CAP) : toDelete);
        result.put("diff", diff);
        return result;
    }

    private static long nz(Long value) {
        return value == null ? 0L : value;
    }

    /**
     * S18-B5 回滚安全：真回滚必须显式确认——{@code confirmSnapshotId}（字符串形态）
     * 必须等于 {@code snapshotId}，否则 10100「需确认快照 id」。配合端点 2/min/IP 限流
     * 与审计带快照 id（targetIdSpel）。dry-run 预览走 {@link #previewRollback}。
     */
    @Transactional
    public Map<String, Object> rollback(Long snapshotId, String confirmSnapshotId) {
        if (snapshotId == null
                || !String.valueOf(snapshotId).equals(confirmSnapshotId == null
                        ? "" : confirmSnapshotId.trim())) {
            throw new ApiException(ApiCode.PARAM_ERROR,
                    "需确认快照 id（confirm_snapshot_id 必须等于 snapshot_id）");
        }
        SnapshotPackage pkg = loadSnapshotPackage(snapshotId).pkg();
        List<SnapshotRoute> all = pkg != null && pkg.routes() != null ? pkg.routes() : List.of();

        // 级联清空当前路由数据（物理删除：逻辑删除会让 route_name 唯一索引外的
        // 历史数据堆积，且回滚语义即“恢复到快照时点”）。S13-B2：谓词/filter 两表
        // 同样全表硬删——路由重建为新 id，旧 id 行若只逻辑删会以活行永久留库成孤儿。
        // S24-B3 位置模型：绑定表按段拆删——只硬删路由段位置；共享段位置（route_id
        // IS NULL）仅当快照带 shared_chain（整体替换语义）时一并硬删并按快照重建，
        // 旧快照（不带）时共享段原样不动（回滚管辖范围 = 路由 + 路由段）。
        boolean hasSharedChain = pkg != null && pkg.sharedChain() != null;
        bindingMapper.deleteRouteSegmentHard();
        if (hasSharedChain) {
            bindingMapper.deleteSharedSegmentHard();
        }
        conditionMapper.deleteAllHard();
        canvasMapper.deleteAllHard();
        routeMapper.deleteAllHard();
        routeScgService.deleteAllHard();

        // 恢复路由主体：父路由先建；悬空父引用兜底置空，保证有限轮收敛
        Map<String, Long> idByName = new HashMap<>();
        List<SnapshotRoute> pending = new ArrayList<>(all);
        int restored = 0;
        while (!pending.isEmpty()) {
            boolean progressed = false;
            Iterator<SnapshotRoute> it = pending.iterator();
            while (it.hasNext()) {
                SnapshotRoute sr = it.next();
                Long parentRouteId = null;
                if (sr.parentRouteName() != null) {
                    parentRouteId = idByName.get(sr.parentRouteName());
                    if (parentRouteId == null) {
                        continue; // 父路由尚未恢复，下一轮再处理
                    }
                }
                Long id = insertRoute(sr, parentRouteId);
                idByName.put(sr.routeName(), id);
                it.remove();
                progressed = true;
                restored++;
            }
            if (!progressed) {
                // 剩余路由父链断裂（快照内父路由缺失）：按顶级路由兜底恢复
                SnapshotRoute orphan = pending.remove(0);
                Long id = insertRoute(orphan, null);
                idByName.put(orphan.routeName(), id);
                restored++;
            }
        }

        // 恢复条件 + 绑定
        Map<Long, Plugin> pluginById = new HashMap<>();
        List<Long> pluginIds = new ArrayList<>();
        for (SnapshotRoute sr : all) {
            if (sr.bindings() != null) {
                for (SnapshotBinding b : sr.bindings()) {
                    if (b.pluginId() != null) {
                        pluginIds.add(b.pluginId());
                    }
                }
            }
        }
        // S24-B3：共享段位置的定义同样要查存在性（定义已删的位置跳过不重建）
        List<SnapshotSharedPlacement> sharedChain = hasSharedChain ? pkg.sharedChain() : List.of();
        for (SnapshotSharedPlacement sp : sharedChain) {
            if (sp.pluginId() != null) {
                pluginIds.add(sp.pluginId());
            }
        }
        List<Long> distinctPluginIds = pluginIds.stream().distinct().toList();
        if (!distinctPluginIds.isEmpty()) {
            for (Plugin p : pluginMapper.selectByIds(distinctPluginIds)) {
                pluginById.put(p.getId(), p);
            }
        }

        // 恢复共享段位置（S24-B3，仅快照带 shared_chain 时）：整体替换——上文已硬删
        // 共享段，这里按快照序（sort 升序已由建快照保证）重建；定义不存在的悬空位置
        // 跳过（与路由段绑定同口径）。完成后发恰好一条 GLOBAL_PLUGIN/UPDATE 事件
        //（changedType=global-plugin → 网关全量重载；事务回滚则 AFTER_COMMIT 不广播）。
        for (SnapshotSharedPlacement sp : sharedChain) {
            if (sp.pluginId() == null || !pluginById.containsKey(sp.pluginId())) {
                continue; // 插件已不存在，位置无法恢复
            }
            bindingMapper.insert(RoutePluginBinding.builder()
                    .routeId(null)
                    .pluginId(sp.pluginId())
                    .sortOrder(sp.sortOrder() != null ? sp.sortOrder() : 0)
                    .bindingConfig(sp.bindingConfig() != null ? sp.bindingConfig() : "{}")
                    .build());
        }
        if (hasSharedChain) {
            eventPublisher.publishEvent(
                    new ConfigChangeEvent(this, "GLOBAL_PLUGIN", null, null, "UPDATE"));
        }
        for (SnapshotRoute sr : all) {
            Long routeId = idByName.get(sr.routeName());
            if (routeId == null) {
                continue;
            }
            if (sr.conditions() != null) {
                for (SnapshotCondition c : sr.conditions()) {
                    Long targetId = c.targetRouteName() != null
                            ? idByName.get(c.targetRouteName()) : null;
                    if (targetId == null) {
                        continue; // 目标路由缺失（如悬空引用被置空），条件无法挂接
                    }
                    conditionMapper.insert(RouteCondition.builder()
                            .routeId(routeId)
                            .targetRouteId(targetId)
                            .conditionType(c.conditionType() != null ? c.conditionType() : "PATH")
                            .operator(c.operator() != null ? c.operator() : "EQ")
                            .conditionKey(c.conditionKey())
                            .conditionValue(c.conditionValue())
                            .priority(c.priority() != null ? c.priority() : 0)
                            .build());
                }
            }
            if (sr.bindings() != null) {
                for (SnapshotBinding b : sr.bindings()) {
                    if (b.pluginId() == null || !pluginById.containsKey(b.pluginId())) {
                        continue; // 插件已不存在，绑定无法恢复
                    }
                    bindingMapper.insert(RoutePluginBinding.builder()
                            .routeId(routeId)
                            .pluginId(b.pluginId())
                            .sortOrder(b.sortOrder() != null ? b.sortOrder() : 0)
                            .bindingConfig(b.bindingConfig() != null ? b.bindingConfig() : "{}")
                            .build());
                }
            }
            // S13-B2：还原 SCG 谓词/过滤器行（删旧插新、sort_order 从 0，相对顺序 = 快照
            // 声明顺序）。旧快照兼容口径：predicates/filters 为 null（旧快照无该字段）
            // → 不写任何 SCG 行，与 S13-B2 之前的行为完全一致。
            if (sr.predicates() != null) {
                routeScgService.replacePredicates(routeId, sr.predicates());
            }
            if (sr.filters() != null) {
                routeScgService.replaceFilters(routeId, sr.filters());
            }
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("restored", restored);
        return result;
    }

    private Long insertRoute(SnapshotRoute sr, Long parentRouteId) {
        Route route = Route.builder()
                .routeName(sr.routeName())
                .routeType(sr.routeType() != null ? sr.routeType() : "BACKEND")
                .path(sr.path())
                .upstreamUrl(sr.upstreamUrl())
                .status(sr.status() != null ? sr.status() : "DRAFT")
                .parentRouteId(parentRouteId)
                .sortOrder(sr.sortOrder() != null ? sr.sortOrder() : 0)
                .remark(sr.remark())
                .tags(sr.tags())
                // S13-B2：还原快照 metadata；旧快照无该字段（null）→ 缺省 "{}"
                .metadata(sr.metadata() != null ? sr.metadata() : "{}")
                // T5（P2-2 遗留）：回滚还原快照原路由环境；旧快照无 environment 字段
                // （反序列化为 null）时归一 default，与迁移前存量行为一致
                .environment(Route.environmentOr(sr.environment()))
                .build();
        routeService.save(route);
        eventPublisher.publishEvent(new ConfigChangeEvent(this, "ROUTE", route.getId(),
                route.getConfigVersion(), "CREATE"));
        return route.getId();
    }

    /** 装载结果：快照行（元信息）+ 解析后的包体。 */
    private record LoadedSnapshot(ImportSnapshot snapshot, SnapshotPackage pkg) {
    }

    /** S20-B3 CPD 提取：取快照行 + 解析包体（不存在/损坏的统一出口，带因上抛）。 */
    private LoadedSnapshot loadSnapshotPackage(Long snapshotId) {
        ImportSnapshot snapshot = snapshotMapper.selectById(snapshotId);
        if (snapshot == null) {
            throw new BusinessException(ErrorCode.SNAPSHOT_NOT_FOUND, String.valueOf(snapshotId));
        }
        try {
            return new LoadedSnapshot(snapshot,
                    JsonUtils.parseObject(snapshot.getSnapshotData(), SnapshotPackage.class));
        } catch (Exception e) {
            // S20-B4 错误码卫生：数据损坏不是同步失败 → SNAPSHOT_CORRUPTED(10620)，不再借 10605
            throw new BusinessException(ErrorCode.SNAPSHOT_CORRUPTED, String.valueOf(e.getMessage()), e);
        }
    }

}
