package fun.commons.gateway4j.admin.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ObjectNode;
import fun.commons.gateway4j.admin.mapper.RouteVersionMapper;
import fun.commons.gateway4j.admin.model.RouteVersion;
import fun.commons.gateway4j.common.constant.ErrorCode;
import fun.commons.gateway4j.common.exception.BusinessException;
import fun.commons.gateway4j.common.mapper.PluginMapper;
import fun.commons.gateway4j.common.mapper.RouteConditionMapper;
import fun.commons.gateway4j.common.mapper.RouteMapper;
import fun.commons.gateway4j.common.mapper.RoutePluginBindingMapper;
import fun.commons.gateway4j.common.model.Plugin;
import fun.commons.gateway4j.common.model.Route;
import fun.commons.gateway4j.common.model.RouteCondition;
import fun.commons.gateway4j.common.model.RoutePluginBinding;
import fun.commons.gateway4j.common.util.JsonUtils;
import fun.commons.gateway4j.engine.config.event.ConfigChangeEvent;
import fun.commons.gateway4j.engine.plugin.chain.BypassRule;
import fun.commons.gateway4j.engine.plugin.chain.EffectiveConfigs;
import fun.commons.gateway4j.engine.plugin.chain.RequestBypassEvaluator;
import io.swagger.v3.oas.annotations.media.Schema;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * 路由版本快照服务：
 * <ul>
 *   <li>在路由发布/下线/回滚时写入完整快照到 {@code gw_route_version}；</li>
 *   <li>{@code publish-diff}：将路由当前 DB 状态（含 SCG 谓词/过滤器、分发条件与路由级插件绑定及
 *       生效 {@code binding_config} / {@code bypassRules}）与最近一次已发布快照对比，生成中文可读变更明细；</li>
 *   <li>{@code listVersions}：返回最近版本时间线；</li>
 *   <li>{@code rollbackToVersion}：将路由一键回滚到指定历史版本并立即生效。</li>
 * </ul>
 */
@Service
public class RouteVersionService {

    private static final ObjectMapper CANONICAL_MAPPER = new ObjectMapper()
            .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true);

    private final RouteVersionMapper routeVersionMapper;
    private final RouteMapper routeMapper;
    private final RouteConditionMapper conditionMapper;
    private final RoutePluginBindingMapper bindingMapper;
    private final PluginMapper pluginMapper;
    private final RouteScgService routeScgService;
    private final ApplicationEventPublisher eventPublisher;

    public RouteVersionService(RouteVersionMapper routeVersionMapper,
                               RouteMapper routeMapper,
                               RouteConditionMapper conditionMapper,
                               RoutePluginBindingMapper bindingMapper,
                               PluginMapper pluginMapper,
                               RouteScgService routeScgService,
                               ApplicationEventPublisher eventPublisher) {
        this.routeVersionMapper = routeVersionMapper;
        this.routeMapper = routeMapper;
        this.conditionMapper = conditionMapper;
        this.bindingMapper = bindingMapper;
        this.pluginMapper = pluginMapper;
        this.routeScgService = routeScgService;
        this.eventPublisher = eventPublisher;
    }

    // ==================== 响应契约 ====================

    @Schema(description = "发布前变更对比结果")
    public record PublishDiffResult(
            @JsonProperty("is_first_publish")
            @Schema(description = "是否首次发布（尚无已发布历史快照）")
            boolean isFirstPublish,
            @JsonProperty("current_version")
            @Schema(description = "路由当前配置版本号")
            int currentVersion,
            @JsonProperty("changes")
            @Schema(description = "变更明细列表")
            List<DiffItem> changes
    ) {}

    @Schema(description = "单条发布变更明细")
    public record DiffItem(
            @JsonProperty("field")
            @Schema(description = "变更字段标识", example = "upstream_url")
            String field,
            @JsonProperty("label")
            @Schema(description = "中文可读标签", example = "上游地址")
            String label,
            @JsonProperty("type")
            @Schema(description = "变更类型：ADDED / REMOVED / CHANGED", allowableValues = {"ADDED", "REMOVED", "CHANGED"})
            String type,
            @JsonProperty("before")
            @Schema(description = "变更前值摘要（新增时为 null）")
            String before,
            @JsonProperty("after")
            @Schema(description = "变更后值摘要（删除时为 null）")
            String after
    ) {}

    // ==================== 快照结构 ====================

    public record RouteSnapshot(
            String routeName,
            String routeType,
            String host,
            String path,
            String upstreamUrl,
            Long parentRouteId,
            Integer sortOrder,
            String remark,
            String tags,
            String environment,
            String metadata,
            List<String> predicates,
            List<String> filters,
            List<ConditionSnapshot> conditions,
            List<BindingSnapshot> bindings
    ) {
        static RouteSnapshot empty() {
            return new RouteSnapshot(
                    null, null, null, null, null, null, null, null, null, null, null,
                    List.of(), List.of(), List.of(), List.of());
        }
    }

    public record ConditionSnapshot(
            String conditionType,
            String operator,
            String conditionKey,
            String conditionValue,
            Long targetRouteId,
            Integer priority
    ) {}

    public record BindingSnapshot(
            Long pluginId,
            String pluginKey,
            String pluginName,
            Integer sortOrder,
            String bindingConfig,
            String effectiveConfig
    ) {}

    // ==================== 写快照 ====================

    /**
     * 在发布 / 下线 / 回滚事务中记录一条不可变版本快照。
     */
    public RouteVersion recordSnapshot(Route route, String changeType, String changeDescription, String actor) {
        RouteSnapshot snapshot = captureCurrentSnapshot(route);
        String snapshotJson = JsonUtils.toJson(snapshot);
        RouteVersion row = RouteVersion.builder()
                .routeId(route.getId())
                .configVersion(route.getConfigVersion() != null ? route.getConfigVersion() : 0L)
                .changeType(changeType)
                .snapshotData(snapshotJson)
                .changeDescription(changeDescription)
                .actor(actor != null && !actor.isBlank() ? actor : "system")
                .publishedAt(OffsetDateTime.now())
                .build();
        routeVersionMapper.insert(row);
        return row;
    }

    /** 删除指定路由的全部版本快照（路由逻辑删除时级联清理，避免 gw_route_version 遗留孤儿行）。 */
    public void deleteByRouteId(Long routeId) {
        if (routeId == null) {
            return;
        }
        routeVersionMapper.delete(new QueryWrapper<RouteVersion>().eq("route_id", routeId));
    }

    // ==================== 版本列表 ====================

    /**
     * 查询某路由的最近版本历史（按 config_version DESC, id DESC 倒序）。
     */
    public List<Map<String, Object>> listVersions(Long routeId, int limit) {
        Route route = routeMapper.selectById(routeId);
        if (route == null) {
            throw new BusinessException(ErrorCode.ROUTE_NOT_FOUND);
        }
        int safeLimit = Math.max(1, Math.min(limit, 100));
        List<RouteVersion> rows = routeVersionMapper.selectList(
                new QueryWrapper<RouteVersion>()
                        .eq("route_id", routeId)
                        .orderByDesc("config_version", "id")
                        .last("LIMIT " + safeLimit));
        List<Map<String, Object>> result = new ArrayList<>(rows.size());
        for (RouteVersion row : rows) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", row.getId() != null ? String.valueOf(row.getId()) : null);
            item.put("route_id", String.valueOf(row.getRouteId()));
            item.put("config_version", String.valueOf(row.getConfigVersion() != null ? row.getConfigVersion() : 0L));
            item.put("change_type", row.getChangeType());
            item.put("snapshot_data", parseSnapshotMapOrNull(row.getSnapshotData()));
            item.put("change_description", row.getChangeDescription());
            item.put("actor", row.getActor() != null ? row.getActor() : "system");
            item.put("published_at", row.getPublishedAt() != null ? row.getPublishedAt().toInstant().toEpochMilli() : null);
            result.add(item);
        }
        return result;
    }

    // ==================== 发布前变更对比 (publish-diff) ====================

    /**
     * 对比路由当前 DB 状态与最近一次已发布（PUBLISH / ROLLBACK）快照之间的差异。
     */
    public PublishDiffResult publishDiff(Long routeId) {
        Route route = routeMapper.selectById(routeId);
        if (route == null) {
            throw new BusinessException(ErrorCode.ROUTE_NOT_FOUND);
        }
        RouteSnapshot current = captureCurrentSnapshot(route);

        List<RouteVersion> latestPublished = routeVersionMapper.selectList(
                new QueryWrapper<RouteVersion>()
                        .eq("route_id", routeId)
                        .in("change_type", List.of("PUBLISH", "ROLLBACK"))
                        .orderByDesc("config_version", "id")
                        .last("LIMIT 1"));

        boolean isFirstPublish = latestPublished == null || latestPublished.isEmpty();
        RouteSnapshot before = isFirstPublish
                ? RouteSnapshot.empty()
                : parseSnapshot(latestPublished.get(0).getSnapshotData());

        List<DiffItem> changes = computeDiff(before, current, isFirstPublish);
        int currentVersion = route.getConfigVersion() != null ? route.getConfigVersion().intValue() : 0;
        return new PublishDiffResult(isFirstPublish, currentVersion, changes);
    }

    // ==================== 一键回滚 ====================

    /**
     * 将指定路由回滚到历史版本 {@code targetVersion}（恢复基础字段、SCG 谓词/过滤器、分发条件、
     * 路由级插件绑定），递增版本号并立即置为 PUBLISHED，记录一条 ROLLBACK 版本快照并广播配置变更。
     */
    @Transactional
    public Route rollbackToVersion(Long routeId, Long targetVersion, String actor) {
        Route route = routeMapper.selectById(routeId);
        if (route == null) {
            throw new BusinessException(ErrorCode.ROUTE_NOT_FOUND);
        }
        List<RouteVersion> found = routeVersionMapper.selectList(
                new QueryWrapper<RouteVersion>()
                        .eq("route_id", routeId)
                        .eq("config_version", targetVersion)
                        .orderByDesc("id")
                        .last("LIMIT 1"));
        if (found == null || found.isEmpty()) {
            throw new BusinessException(ErrorCode.ROUTE_VERSION_NOT_FOUND);
        }
        RouteSnapshot snapshot = parseSnapshot(found.get(0).getSnapshotData());

        if (snapshot.routeName() != null) {
            route.setRouteName(snapshot.routeName());
        }
        if (snapshot.routeType() != null) {
            route.setRouteType(snapshot.routeType());
        }
        route.setHost(snapshot.host());
        route.setPath(snapshot.path());
        route.setUpstreamUrl(snapshot.upstreamUrl());
        route.setParentRouteId(snapshot.parentRouteId());
        route.setSortOrder(snapshot.sortOrder() != null ? snapshot.sortOrder() : 0);
        route.setRemark(snapshot.remark());
        route.setTags(snapshot.tags() != null ? snapshot.tags() : "");
        route.setEnvironment(Route.environmentOr(snapshot.environment()));
        route.setMetadata(snapshot.metadata() != null ? snapshot.metadata() : "{}");
        route.setStatus("PUBLISHED");
        long nextVersion = (route.getConfigVersion() != null ? route.getConfigVersion() : 0L) + 1L;
        route.setConfigVersion(nextVersion);

        routeMapper.updateById(route);
        // 显式清空可能为 null 的可空列（MyBatis-Plus 默认 NOT_NULL 策略会跳过 null）
        if (snapshot.path() == null || snapshot.host() == null || snapshot.upstreamUrl() == null || snapshot.remark() == null) {
            UpdateWrapper<Route> uw = new UpdateWrapper<Route>().eq("id", routeId);
            if (snapshot.path() == null) uw.set("path", null);
            if (snapshot.host() == null) uw.set("host", null);
            if (snapshot.upstreamUrl() == null) uw.set("upstream_url", null);
            if (snapshot.remark() == null) uw.set("remark", null);
            routeMapper.update(null, uw);
        }

        // 恢复 SCG 谓词与过滤器
        routeScgService.replacePredicates(routeId, snapshot.predicates() != null ? snapshot.predicates() : List.of());
        routeScgService.replaceFilters(routeId, snapshot.filters() != null ? snapshot.filters() : List.of());

        // 恢复分发条件
        conditionMapper.delete(new QueryWrapper<RouteCondition>().eq("route_id", routeId));
        if (snapshot.conditions() != null) {
            for (ConditionSnapshot c : snapshot.conditions()) {
                conditionMapper.insert(RouteCondition.builder()
                        .routeId(routeId)
                        .targetRouteId(c.targetRouteId())
                        .conditionType(c.conditionType())
                        .operator(c.operator())
                        .conditionKey(c.conditionKey())
                        .conditionValue(c.conditionValue())
                        .priority(c.priority() != null ? c.priority() : 0)
                        .build());
            }
        }

        // 恢复路由级插件绑定
        bindingMapper.delete(new QueryWrapper<RoutePluginBinding>().eq("route_id", routeId));
        if (snapshot.bindings() != null) {
            int order = 0;
            for (BindingSnapshot b : snapshot.bindings()) {
                bindingMapper.insert(RoutePluginBinding.builder()
                        .routeId(routeId)
                        .pluginId(b.pluginId())
                        .sortOrder(b.sortOrder() != null ? b.sortOrder() : order)
                        .bindingConfig(b.bindingConfig() != null ? b.bindingConfig() : "{}")
                        .build());
                order++;
            }
        }

        // 记录回滚版本快照并通知数据面热更新
        recordSnapshot(route, "ROLLBACK", "回滚至版本 v" + targetVersion, actor);
        if (eventPublisher != null) {
            eventPublisher.publishEvent(new ConfigChangeEvent(this, "ROUTE", routeId, nextVersion, "PUBLISH"));
        }

        route.setPredicates(snapshot.predicates() != null ? snapshot.predicates() : List.of());
        route.setFilters(snapshot.filters() != null ? snapshot.filters() : List.of());
        return route;
    }

    // ==================== 内部辅助：快照采集 ====================

    RouteSnapshot captureCurrentSnapshot(Route route) {
        Long routeId = route.getId();
        Map<Long, RouteScgService.ScgDefinitions> defsMap = routeScgService.loadDefinitionsByRoute(List.of(routeId));
        RouteScgService.ScgDefinitions defs = defsMap.getOrDefault(routeId, RouteScgService.ScgDefinitions.EMPTY);

        List<RouteCondition> condRows = conditionMapper.selectList(
                new QueryWrapper<RouteCondition>().eq("route_id", routeId).orderByAsc("priority", "id"));
        List<ConditionSnapshot> conditions = new ArrayList<>();
        if (condRows != null) {
            for (RouteCondition c : condRows) {
                conditions.add(new ConditionSnapshot(
                        c.getConditionType(), c.getOperator(), c.getConditionKey(),
                        c.getConditionValue(), c.getTargetRouteId(), c.getPriority()));
            }
        }

        List<RoutePluginBinding> bindRows = bindingMapper.selectList(
                new QueryWrapper<RoutePluginBinding>().eq("route_id", routeId).orderByAsc("sort_order", "id"));
        List<BindingSnapshot> bindings = new ArrayList<>();
        if (bindRows != null && !bindRows.isEmpty()) {
            List<Long> pluginIds = bindRows.stream()
                    .map(RoutePluginBinding::getPluginId)
                    .filter(Objects::nonNull)
                    .distinct()
                    .toList();
            Map<Long, Plugin> pluginMap = new HashMap<>();
            if (!pluginIds.isEmpty()) {
                List<Plugin> plugins = pluginMapper.selectBatchIds(pluginIds);
                if (plugins != null) {
                    for (Plugin p : plugins) {
                        pluginMap.put(p.getId(), p);
                    }
                }
            }
            for (RoutePluginBinding b : bindRows) {
                Plugin p = pluginMap.get(b.getPluginId());
                String bindingCfg = b.getBindingConfig() != null ? b.getBindingConfig() : "{}";
                String effectiveCfg = EffectiveConfigs.merge(p != null ? p.getConfig() : null, bindingCfg);
                bindings.add(new BindingSnapshot(
                        b.getPluginId(),
                        p != null ? p.getPluginId() : null,
                        p != null ? p.getPluginName() : ("#" + b.getPluginId()),
                        b.getSortOrder(),
                        bindingCfg,
                        effectiveCfg));
            }
        }

        return new RouteSnapshot(
                route.getRouteName(),
                route.getRouteType(),
                route.getHost(),
                route.getPath(),
                route.getUpstreamUrl(),
                route.getParentRouteId(),
                route.getSortOrder(),
                route.getRemark(),
                route.getTags(),
                Route.environmentOr(route.getEnvironment()),
                route.getMetadata() != null ? route.getMetadata() : "{}",
                defs.predicates() != null ? defs.predicates() : List.of(),
                defs.filters() != null ? defs.filters() : List.of(),
                conditions,
                bindings);
    }

    // ==================== 内部辅助：差异计算 ====================

    private List<DiffItem> computeDiff(RouteSnapshot before, RouteSnapshot after, boolean isFirstPublish) {
        List<DiffItem> changes = new ArrayList<>();

        diffText(changes, "route_name", "路由名称", before.routeName(), after.routeName());
        diffText(changes, "host", "域名", before.host(), after.host());
        diffText(changes, "path", "路径", before.path(), after.path());
        diffText(changes, "upstream_url", "上游地址", before.upstreamUrl(), after.upstreamUrl());
        if (!isFirstPublish || (after.sortOrder() != null && after.sortOrder() != 0)) {
            diffText(changes, "sort_order", "优先级",
                    before.sortOrder() != null ? String.valueOf(before.sortOrder()) : null,
                    after.sortOrder() != null ? String.valueOf(after.sortOrder()) : null);
        }
        diffText(changes, "remark", "备注", before.remark(), after.remark());
        diffText(changes, "tags", "标签", blankToNull(before.tags()), blankToNull(after.tags()));
        if (!isFirstPublish) {
            diffText(changes, "environment", "环境",
                    Route.environmentOr(before.environment()),
                    Route.environmentOr(after.environment()));
        }
        diffJson(changes, "metadata", "扩展元数据", before.metadata(), after.metadata());
        diffStringList(changes, "predicates", "准入条件", before.predicates(), after.predicates());
        diffStringList(changes, "filters", "过滤器", before.filters(), after.filters());
        diffConditions(changes, before.conditions(), after.conditions());
        diffBindings(changes, before.bindings(), after.bindings());

        return changes;
    }

    private static void diffText(List<DiffItem> changes, String field, String label, String before, String after) {
        String b = blankToNull(before);
        String a = blankToNull(after);
        if (Objects.equals(b, a)) {
            return;
        }
        String type = b == null ? "ADDED" : (a == null ? "REMOVED" : "CHANGED");
        changes.add(new DiffItem(field, label, type, b, a));
    }

    private static void diffJson(List<DiffItem> changes, String field, String label, String beforeJson, String afterJson) {
        String b = normalizeEmptyJsonObject(beforeJson);
        String a = normalizeEmptyJsonObject(afterJson);
        if (Objects.equals(b, a)) {
            return;
        }
        String type = b == null ? "ADDED" : (a == null ? "REMOVED" : "CHANGED");
        changes.add(new DiffItem(field, label, type, b, a));
    }

    private static void diffStringList(List<DiffItem> changes, String field, String label,
                                       List<String> before, List<String> after) {
        List<String> bList = before != null ? before : List.of();
        List<String> aList = after != null ? after : List.of();
        if (bList.equals(aList)) {
            return;
        }
        String bStr = bList.isEmpty() ? null : String.join(", ", bList);
        String aStr = aList.isEmpty() ? null : String.join(", ", aList);
        String type = bStr == null ? "ADDED" : (aStr == null ? "REMOVED" : "CHANGED");
        changes.add(new DiffItem(field, label, type, bStr, aStr));
    }

    private static void diffConditions(List<DiffItem> changes,
                                       List<ConditionSnapshot> before,
                                       List<ConditionSnapshot> after) {
        List<String> bList = formatConditions(before);
        List<String> aList = formatConditions(after);
        diffStringList(changes, "conditions", "分发条件", bList, aList);
    }

    private static List<String> formatConditions(List<ConditionSnapshot> list) {
        if (list == null || list.isEmpty()) {
            return List.of();
        }
        return list.stream()
                .sorted(Comparator.comparing(c -> c.priority() != null ? c.priority() : 0))
                .map(c -> {
                    StringBuilder sb = new StringBuilder();
                    sb.append(c.conditionType() != null ? c.conditionType() : "");
                    if (c.conditionKey() != null && !c.conditionKey().isBlank()) {
                        sb.append('[').append(c.conditionKey()).append(']');
                    }
                    sb.append(' ').append(c.operator() != null ? c.operator() : "");
                    if (c.conditionValue() != null && !c.conditionValue().isBlank()) {
                        sb.append(' ').append(c.conditionValue());
                    }
                    if (c.targetRouteId() != null) {
                        sb.append(" -> #").append(c.targetRouteId());
                    }
                    return sb.toString().trim();
                })
                .toList();
    }

    private static void diffBindings(List<DiffItem> changes,
                                     List<BindingSnapshot> beforeList,
                                     List<BindingSnapshot> afterList) {
        Map<Long, BindingSnapshot> beforeMap = new LinkedHashMap<>();
        if (beforeList != null) {
            for (BindingSnapshot b : beforeList) {
                if (b.pluginId() != null) {
                    beforeMap.put(b.pluginId(), b);
                }
            }
        }
        Map<Long, BindingSnapshot> afterMap = new LinkedHashMap<>();
        if (afterList != null) {
            for (BindingSnapshot b : afterList) {
                if (b.pluginId() != null) {
                    afterMap.put(b.pluginId(), b);
                }
            }
        }

        // 新增或变更的插件绑定
        for (Map.Entry<Long, BindingSnapshot> entry : afterMap.entrySet()) {
            Long pluginId = entry.getKey();
            BindingSnapshot after = entry.getValue();
            BindingSnapshot before = beforeMap.get(pluginId);
            String pluginDisplay = pluginDisplayName(after, before);

            if (before == null) {
                changes.add(new DiffItem(
                        "plugin:" + pluginId,
                        "插件: " + pluginDisplay,
                        "ADDED",
                        null,
                        summarizeBindingConfig(after)));
                String afterBypassSummary = summarizeBypassRules(effectiveJsonOf(after));
                if (afterBypassSummary != null) {
                    changes.add(new DiffItem(
                            "plugin_bypass:" + pluginId,
                            "放行规则: " + pluginDisplay,
                            "ADDED",
                            null,
                            afterBypassSummary));
                }
                continue;
            }

            // 1) 独立比较放行规则（bypassRules）
            String beforeBypassCanon = extractBypassRulesCanonical(effectiveJsonOf(before));
            String afterBypassCanon = extractBypassRulesCanonical(effectiveJsonOf(after));
            if (!Objects.equals(beforeBypassCanon, afterBypassCanon)) {
                String bSummary = summarizeBypassRules(effectiveJsonOf(before));
                String aSummary = summarizeBypassRules(effectiveJsonOf(after));
                String type = bSummary == null ? "ADDED" : (aSummary == null ? "REMOVED" : "CHANGED");
                changes.add(new DiffItem(
                        "plugin_bypass:" + pluginId,
                        "放行规则: " + pluginDisplay,
                        type,
                        bSummary,
                        aSummary));
            }

            // 2) 比较除 bypassRules 外的绑定配置及执行顺序
            String beforeNonBypass = canonicalWithoutBypassRules(before.bindingConfig());
            String afterNonBypass = canonicalWithoutBypassRules(after.bindingConfig());
            boolean orderChanged = !Objects.equals(before.sortOrder(), after.sortOrder());
            if (!Objects.equals(beforeNonBypass, afterNonBypass) || orderChanged) {
                changes.add(new DiffItem(
                        "plugin:" + pluginId,
                        "插件: " + pluginDisplay,
                        "CHANGED",
                        summarizeBindingWithoutBypass(before, beforeNonBypass),
                        summarizeBindingWithoutBypass(after, afterNonBypass)));
            }
        }

        // 解绑的插件
        for (Map.Entry<Long, BindingSnapshot> entry : beforeMap.entrySet()) {
            Long pluginId = entry.getKey();
            if (!afterMap.containsKey(pluginId)) {
                BindingSnapshot before = entry.getValue();
                String pluginDisplay = pluginDisplayName(null, before);
                changes.add(new DiffItem(
                        "plugin:" + pluginId,
                        "插件: " + pluginDisplay,
                        "REMOVED",
                        summarizeBindingConfig(before),
                        null));
                String beforeBypassSummary = summarizeBypassRules(effectiveJsonOf(before));
                if (beforeBypassSummary != null) {
                    changes.add(new DiffItem(
                            "plugin_bypass:" + pluginId,
                            "放行规则: " + pluginDisplay,
                            "REMOVED",
                            beforeBypassSummary,
                            null));
                }
            }
        }
    }

    private static String pluginDisplayName(BindingSnapshot primary, BindingSnapshot fallback) {
        if (primary != null && primary.pluginName() != null && !primary.pluginName().isBlank()) {
            return primary.pluginName();
        }
        if (fallback != null && fallback.pluginName() != null && !fallback.pluginName().isBlank()) {
            return fallback.pluginName();
        }
        Long id = primary != null ? primary.pluginId() : (fallback != null ? fallback.pluginId() : null);
        return id != null ? ("#" + id) : "未知插件";
    }

    private static String effectiveJsonOf(BindingSnapshot b) {
        if (b == null) return "{}";
        if (b.effectiveConfig() != null && !b.effectiveConfig().isBlank()) {
            return b.effectiveConfig();
        }
        return b.bindingConfig() != null ? b.bindingConfig() : "{}";
    }

    private static String summarizeBindingConfig(BindingSnapshot b) {
        String nonBypass = canonicalWithoutBypassRules(b.bindingConfig());
        if (nonBypass == null) {
            return "已绑定 (默认配置)";
        }
        return "已绑定 " + truncate(nonBypass, 160);
    }

    private static String summarizeBindingWithoutBypass(BindingSnapshot b, String nonBypassCanon) {
        String cfg = nonBypassCanon != null ? truncate(nonBypassCanon, 140) : "默认配置";
        if (b.sortOrder() != null) {
            return cfg + " (顺序: " + b.sortOrder() + ")";
        }
        return cfg;
    }

    private static String extractBypassRulesCanonical(String configJson) {
        if (configJson == null || !configJson.contains("bypassRules")) {
            return null;
        }
        try {
            JsonNode root = CANONICAL_MAPPER.readTree(configJson);
            JsonNode node = root != null ? root.get("bypassRules") : null;
            if (node == null || !node.isArray() || node.isEmpty()) {
                return null;
            }
            return CANONICAL_MAPPER.writeValueAsString(CANONICAL_MAPPER.treeToValue(node, Object.class));
        } catch (Exception e) {
            return null;
        }
    }

    private static String summarizeBypassRules(String configJson) {
        List<BypassRule> enabled = RequestBypassEvaluator.parseEnabledRules(configJson);
        if (enabled.isEmpty()) {
            // 若数组非空但全部停用，也标明
            if (extractBypassRulesCanonical(configJson) != null) {
                return "0 条启用规则";
            }
            return null;
        }
        String preview = enabled.stream()
                .limit(3)
                .map(r -> {
                    String name = r.getName() != null && !r.getName().isBlank() ? r.getName() : "未命名规则";
                    String conds = r.getConditions() == null ? "" : r.getConditions().stream()
                            .limit(2)
                            .map(c -> (c.getType() != null ? c.getType() : "") + " "
                                    + (c.getOperator() != null ? c.getOperator() : "") + " "
                                    + (c.getValue() != null ? c.getValue() : ""))
                            .map(String::trim)
                            .collect(Collectors.joining(" & "));
                    return conds.isEmpty() ? name : (name + "[" + conds + "]");
                })
                .collect(Collectors.joining("; "));
        return enabled.size() + " 条启用规则: " + truncate(preview, 180);
    }

    private static String canonicalWithoutBypassRules(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            JsonNode root = CANONICAL_MAPPER.readTree(json);
            if (root == null || !root.isObject()) {
                return null;
            }
            ObjectNode copy = ((ObjectNode) root).deepCopy();
            copy.remove("bypassRules");
            if (copy.isEmpty()) {
                return null;
            }
            return CANONICAL_MAPPER.writeValueAsString(CANONICAL_MAPPER.treeToValue(copy, Object.class));
        } catch (Exception e) {
            return json.trim().equals("{}") ? null : json.trim();
        }
    }

    private static String normalizeEmptyJsonObject(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            JsonNode node = CANONICAL_MAPPER.readTree(json);
            if (node == null || node.isNull() || (node.isObject() && node.isEmpty())) {
                return null;
            }
            return CANONICAL_MAPPER.writeValueAsString(CANONICAL_MAPPER.treeToValue(node, Object.class));
        } catch (Exception e) {
            String trimmed = json.trim();
            return trimmed.equals("{}") ? null : trimmed;
        }
    }

    private RouteSnapshot parseSnapshot(String json) {
        if (json == null || json.isBlank()) {
            return RouteSnapshot.empty();
        }
        try {
            RouteSnapshot parsed = JsonUtils.mapper().readValue(json, RouteSnapshot.class);
            return parsed != null ? parsed : RouteSnapshot.empty();
        } catch (Exception e) {
            throw new BusinessException(ErrorCode.SNAPSHOT_CORRUPTED, "版本快照 JSON 解析失败");
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> parseSnapshotMapOrNull(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return JsonUtils.mapper().readValue(json, Map.class);
        } catch (Exception e) {
            return null;
        }
    }

    private static String blankToNull(String s) {
        return (s == null || s.isBlank()) ? null : s.trim();
    }

    private static String truncate(String s, int maxLen) {
        if (s == null || s.length() <= maxLen) {
            return s;
        }
        return s.substring(0, maxLen) + "…";
    }
}
