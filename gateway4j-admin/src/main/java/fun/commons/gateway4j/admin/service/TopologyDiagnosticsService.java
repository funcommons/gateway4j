package fun.commons.gateway4j.admin.service;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import fun.commons.gateway4j.common.mapper.PluginMapper;
import fun.commons.gateway4j.common.mapper.RouteConditionMapper;
import fun.commons.gateway4j.common.mapper.RouteMapper;
import fun.commons.gateway4j.common.mapper.RoutePluginBindingMapper;
import fun.commons.gateway4j.common.model.Plugin;
import fun.commons.gateway4j.common.model.Route;
import fun.commons.gateway4j.common.model.RouteCondition;
import fun.commons.gateway4j.common.model.RoutePluginBinding;
import fun.commons.gateway4j.common.util.JsonUtils;
import fun.commons.gateway4j.engine.plugin.chain.BypassRule;
import fun.commons.gateway4j.engine.plugin.chain.EffectiveConfigs;
import fun.commons.gateway4j.engine.plugin.chain.RequestBypassEvaluator;
import io.swagger.v3.oas.annotations.media.Schema;
import org.springframework.stereotype.Service;
import org.springframework.util.AntPathMatcher;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 拓扑主动护栏诊断服务（Feature #6：Active Guardrails）。
 *
 * <p>扫描全部路由、分发条件、插件定义与插件绑定，仅检测 4 条真正的生产级红线：</p>
 * <ol>
 *   <li>{@code DRAFT_OR_OFFLINE_TARGET}：已发布路由的分发条件指向草稿或已下线目标路由（线上必出 50202）；</li>
 *   <li>{@code DINGTALK_INCOMPLETE_CONFIG}：已启用的钉钉认证插件绑定（或全局绑定）缺少 {@code loginServer}/
 *       {@code corpId}/{@code appKey}/{@code appSecret} 或使用了弱/默认/空白的 {@code jwtSecret}/{@code stateSecret}；</li>
 *   <li>{@code OVERLY_BROAD_BYPASS}：已启用插件的生效 {@code bypassRules} 包含仅由 {@code URL PREFIX /}、
 *       {@code URL ANT /**} 或 {@code URL REGEX .*} 构成的启用放行规则（导致插件对全部请求失效）；</li>
 *   <li>{@code PATH_SHADOWING}：同一父节点下的两条已发布同级路由存在完全相同或通配遮蔽路径，且更宽泛的通配路由
 *       优先级更高（{@code sort_order} 更小）。</li>
 * </ol>
 */
@Service
public class TopologyDiagnosticsService {

    public static final String CODE_DRAFT_OR_OFFLINE_TARGET = "DRAFT_OR_OFFLINE_TARGET";
    public static final String CODE_DINGTALK_INCOMPLETE_CONFIG = "DINGTALK_INCOMPLETE_CONFIG";
    public static final String CODE_OVERLY_BROAD_BYPASS = "OVERLY_BROAD_BYPASS";
    public static final String CODE_PATH_SHADOWING = "PATH_SHADOWING";

    public static final String SEVERITY_ERROR = "ERROR";
    public static final String SEVERITY_WARN = "WARN";

    private static final int MIN_SECRET_LENGTH = 16;
    private static final Set<String> WEAK_SECRET_TOKENS = Set.of(
            "secret", "changeme", "change-me", "change_me", "default", "password",
            "123456", "12345678", "test", "demo", "example", "placeholder",
            "your-secret", "your_secret", "jwt-secret", "state-secret"
    );
    private static final AntPathMatcher ANT_MATCHER = new AntPathMatcher();

    private final RouteMapper routeMapper;
    private final RouteConditionMapper conditionMapper;
    private final RoutePluginBindingMapper bindingMapper;
    private final PluginMapper pluginMapper;

    public TopologyDiagnosticsService(RouteMapper routeMapper,
                                      RouteConditionMapper conditionMapper,
                                      RoutePluginBindingMapper bindingMapper,
                                      PluginMapper pluginMapper) {
        this.routeMapper = routeMapper;
        this.conditionMapper = conditionMapper;
        this.bindingMapper = bindingMapper;
        this.pluginMapper = pluginMapper;
    }

    // ==================== 响应契约 ====================

    @Schema(description = "拓扑主动护栏诊断结果")
    public record DiagnosticsResult(
            @JsonProperty("total")
            @Schema(description = "诊断出的风险总数")
            int total,
            @JsonProperty("by_route")
            @Schema(description = "按路由 ID 分组的风险列表")
            Map<String, List<DiagnosticItem>> byRoute,
            @JsonProperty("global")
            @Schema(description = "全局（共享段）风险列表")
            List<DiagnosticItem> global
    ) {}

    @Schema(description = "单条诊断告警项")
    public record DiagnosticItem(
            @JsonProperty("code")
            @Schema(description = "红线错误码", allowableValues = {
                    CODE_DRAFT_OR_OFFLINE_TARGET,
                    CODE_DINGTALK_INCOMPLETE_CONFIG,
                    CODE_OVERLY_BROAD_BYPASS,
                    CODE_PATH_SHADOWING
            })
            String code,
            @JsonProperty("severity")
            @Schema(description = "严重级别：ERROR / WARN", allowableValues = {"ERROR", "WARN"})
            String severity,
            @JsonProperty("route_id")
            @Schema(description = "关联路由 ID（全局风险为 null）")
            String routeId,
            @JsonProperty("plugin_id")
            @Schema(description = "关联插件 ID（路由级非插件风险为 null）")
            String pluginId,
            @JsonProperty("title")
            @Schema(description = "简短告警标题")
            String title,
            @JsonProperty("detail")
            @Schema(description = "详细说明")
            String detail,
            @JsonProperty("suggestion")
            @Schema(description = "修复建议")
            String suggestion
    ) {}

    // ==================== 诊断入口 ====================

    public DiagnosticsResult diagnose() {
        List<Route> routes = safeList(routeMapper.selectList(null));
        List<RouteCondition> conditions = safeList(conditionMapper.selectList(null));
        List<RoutePluginBinding> bindings = safeList(bindingMapper.selectList(null));
        List<Plugin> plugins = safeList(pluginMapper.selectList(null));

        Map<Long, Route> routeById = new HashMap<>();
        for (Route r : routes) {
            if (r.getId() != null) {
                routeById.put(r.getId(), r);
            }
        }
        Map<Long, Plugin> pluginById = new HashMap<>();
        for (Plugin p : plugins) {
            if (p.getId() != null) {
                pluginById.put(p.getId(), p);
            }
        }

        Map<String, List<DiagnosticItem>> byRoute = new LinkedHashMap<>();
        List<DiagnosticItem> global = new ArrayList<>();

        checkDraftOrOfflineTargets(routeById, conditions, byRoute);
        checkDingTalkIncompleteConfig(routeById, bindings, pluginById, byRoute, global);
        checkOverlyBroadBypass(routeById, bindings, pluginById, byRoute, global);
        checkPathShadowing(routes, byRoute);

        int total = global.size();
        for (List<DiagnosticItem> items : byRoute.values()) {
            total += items.size();
        }
        return new DiagnosticsResult(total, byRoute, global);
    }

    // ==================== 红线 1: DRAFT_OR_OFFLINE_TARGET ====================

    private void checkDraftOrOfflineTargets(Map<Long, Route> routeById,
                                            List<RouteCondition> conditions,
                                            Map<String, List<DiagnosticItem>> byRoute) {
        for (RouteCondition cond : conditions) {
            if (cond.getRouteId() == null) {
                continue;
            }
            Route source = routeById.get(cond.getRouteId());
            if (source == null || !"PUBLISHED".equalsIgnoreCase(source.getStatus())) {
                continue;
            }
            Route target = cond.getTargetRouteId() != null ? routeById.get(cond.getTargetRouteId()) : null;
            if (target != null && "PUBLISHED".equalsIgnoreCase(target.getStatus())) {
                continue;
            }
            String routeIdStr = String.valueOf(source.getId());
            String targetStatus = target == null ? "不存在/已删除"
                    : ("DRAFT".equalsIgnoreCase(target.getStatus()) ? "草稿 (DRAFT)" : "已下线 (OFFLINE)");
            String targetName = target != null && target.getRouteName() != null
                    ? target.getRouteName() : ("#" + cond.getTargetRouteId());
            addRouteItem(byRoute, routeIdStr, new DiagnosticItem(
                    CODE_DRAFT_OR_OFFLINE_TARGET,
                    SEVERITY_ERROR,
                    routeIdStr,
                    null,
                    "分发目标路由未发布",
                    "已发布路由「" + source.getRouteName() + "」的分发条件指向" + targetStatus
                            + "状态的目标路由「" + targetName + "」，线上流量命中该分支将返回 50202。",
                    "请先发布目标路由「" + targetName + "」，或调整/移除指向该目标的分发条件。"
            ));
        }
    }

    // ==================== 红线 2: DINGTALK_INCOMPLETE_CONFIG ====================

    private void checkDingTalkIncompleteConfig(Map<Long, Route> routeById,
                                               List<RoutePluginBinding> bindings,
                                               Map<Long, Plugin> pluginById,
                                               Map<String, List<DiagnosticItem>> byRoute,
                                               List<DiagnosticItem> global) {
        for (RoutePluginBinding binding : bindings) {
            Plugin plugin = binding.getPluginId() != null ? pluginById.get(binding.getPluginId()) : null;
            if (plugin == null || !"ENABLED".equalsIgnoreCase(plugin.getStatus())) {
                continue;
            }
            if (!"dingtalk".equalsIgnoreCase(plugin.getPluginId())) {
                continue;
            }
            // 若绑定在已删除的路由上，忽略悬空绑定
            if (binding.getRouteId() != null && !routeById.containsKey(binding.getRouteId())) {
                continue;
            }

            String effectiveJson = EffectiveConfigs.merge(plugin.getConfig(), binding.getBindingConfig());
            JsonNode cfg = parseJsonObject(effectiveJson);
            if (cfg != null && cfg.has("enabled") && cfg.get("enabled").isBoolean() && !cfg.get("enabled").asBoolean()) {
                continue;
            }

            List<String> missingCore = new ArrayList<>();
            if (isBlankField(cfg, "loginServer")) missingCore.add("loginServer");
            if (isBlankField(cfg, "corpId")) missingCore.add("corpId");
            if (isBlankField(cfg, "appKey")) missingCore.add("appKey");
            if (isBlankField(cfg, "appSecret")) missingCore.add("appSecret");

            List<String> weakSecrets = new ArrayList<>();
            if (isWeakOrBlankSecret(cfg, "jwtSecret")) weakSecrets.add("jwtSecret");
            if (isWeakOrBlankSecret(cfg, "stateSecret")) weakSecrets.add("stateSecret");

            if (missingCore.isEmpty() && weakSecrets.isEmpty()) {
                continue;
            }

            String routeIdStr = binding.getRouteId() != null ? String.valueOf(binding.getRouteId()) : null;
            String pluginIdStr = String.valueOf(plugin.getId());
            String scopeLabel = routeIdStr == null
                    ? "全局共享链"
                    : ("路由「" + routeById.get(binding.getRouteId()).getRouteName() + "」");

            List<String> reasons = new ArrayList<>();
            if (!missingCore.isEmpty()) {
                reasons.add("缺少必填配置项: " + String.join(", ", missingCore));
            }
            if (!weakSecrets.isEmpty()) {
                reasons.add("密钥缺失或强度不足: " + String.join(", ", weakSecrets));
            }

            // 缺少核心接入字段导致 SSO 不可用 → ERROR；仅密钥弱/未独立配置 → WARN
            String severity = !missingCore.isEmpty() ? SEVERITY_ERROR : SEVERITY_WARN;
            DiagnosticItem item = new DiagnosticItem(
                    CODE_DINGTALK_INCOMPLETE_CONFIG,
                    severity,
                    routeIdStr,
                    pluginIdStr,
                    "钉钉认证插件配置不完整或密钥过弱",
                    scopeLabel + "上的「" + plugin.getPluginName() + "」" + String.join("；", reasons) + "。",
                    "请补齐 loginServer / corpId / appKey / appSecret，并配置不少于 16 位的高强度随机 jwtSecret 与 stateSecret。"
            );
            if (routeIdStr == null) {
                global.add(item);
            } else {
                addRouteItem(byRoute, routeIdStr, item);
            }
        }
    }

    // ==================== 红线 3: OVERLY_BROAD_BYPASS ====================

    private void checkOverlyBroadBypass(Map<Long, Route> routeById,
                                        List<RoutePluginBinding> bindings,
                                        Map<Long, Plugin> pluginById,
                                        Map<String, List<DiagnosticItem>> byRoute,
                                        List<DiagnosticItem> global) {
        for (RoutePluginBinding binding : bindings) {
            Plugin plugin = binding.getPluginId() != null ? pluginById.get(binding.getPluginId()) : null;
            if (plugin == null || !"ENABLED".equalsIgnoreCase(plugin.getStatus())) {
                continue;
            }
            if (binding.getRouteId() != null && !routeById.containsKey(binding.getRouteId())) {
                continue;
            }
            String effectiveJson = EffectiveConfigs.merge(plugin.getConfig(), binding.getBindingConfig());
            JsonNode cfg = parseJsonObject(effectiveJson);
            if (cfg != null && cfg.has("enabled") && cfg.get("enabled").isBoolean() && !cfg.get("enabled").asBoolean()) {
                continue;
            }

            List<BypassRule> enabledRules = RequestBypassEvaluator.parseEnabledRules(effectiveJson);
            for (BypassRule rule : enabledRules) {
                String broadDesc = describeOverlyBroadCondition(rule);
                if (broadDesc == null) {
                    continue;
                }
                String routeIdStr = binding.getRouteId() != null ? String.valueOf(binding.getRouteId()) : null;
                String pluginIdStr = String.valueOf(plugin.getId());
                String ruleName = rule.getName() != null && !rule.getName().isBlank() ? rule.getName() : "未命名规则";
                DiagnosticItem item = new DiagnosticItem(
                        CODE_OVERLY_BROAD_BYPASS,
                        SEVERITY_ERROR,
                        routeIdStr,
                        pluginIdStr,
                        "放行规则过于宽泛导致插件失效",
                        "插件「" + plugin.getPluginName() + "」的放行规则「" + ruleName + "」仅包含全量放行条件 ("
                                + broadDesc + ")，将导致该插件对所有请求跳过执行。",
                        "请收窄该放行规则的路径范围，增加 Method / Header / ClientIP 等限定条件，或停用该规则。"
                );
                if (routeIdStr == null) {
                    global.add(item);
                } else {
                    addRouteItem(byRoute, routeIdStr, item);
                }
            }
        }
    }

    /**
     * 判断一条启用放行规则是否仅由全量放行条件构成（URL PREFIX /、URL ANT /**、URL REGEX .*）。
     */
    static String describeOverlyBroadCondition(BypassRule rule) {
        if (rule == null || !rule.isEnabled()) {
            return null;
        }
        // 若规则限定了特定域名，则并非对全局所有域名生效——但仍可检查 target 为空或 * 的情形
        String target = rule.getTarget();
        if (target != null && !target.isBlank() && !"*".equals(target.trim())) {
            return null;
        }
        List<BypassRule.BypassCondition> conds = rule.getConditions();
        if (conds == null || conds.size() != 1) {
            return null;
        }
        BypassRule.BypassCondition c = conds.get(0);
        if (c == null || c.getType() == null) {
            return null;
        }
        String type = c.getType().trim().toUpperCase(Locale.ROOT);
        if (!"URL".equals(type) && !"PATH".equals(type)) {
            return null;
        }
        String op = c.getOperator() != null && !c.getOperator().isBlank()
                ? c.getOperator().trim().toUpperCase(Locale.ROOT) : "PREFIX";
        String val = c.getValue() != null ? c.getValue().trim() : "";

        if ("PREFIX".equals(op) && "/".equals(val)) {
            return "URL PREFIX /";
        }
        if ("ANT".equals(op) && ("/**".equals(val) || "**".equals(val))) {
            return "URL ANT " + val;
        }
        if ("REGEX".equals(op) && (".*".equals(val) || "^.*$".equals(val) || "^/.*".equals(val))) {
            return "URL REGEX " + val;
        }
        return null;
    }

    // ==================== 红线 4: PATH_SHADOWING ====================

    private void checkPathShadowing(List<Route> routes, Map<String, List<DiagnosticItem>> byRoute) {
        // 仅检查 PUBLISHED 路由，按 (environment, parentRouteId) 分组为同级兄弟集合
        record SiblingGroupKey(String environment, Long parentRouteId) {}

        Map<SiblingGroupKey, List<Route>> groups = new LinkedHashMap<>();
        for (Route r : routes) {
            if (r.getId() == null || !"PUBLISHED".equalsIgnoreCase(r.getStatus())) {
                continue;
            }
            if (r.getPath() == null || r.getPath().isBlank()) {
                continue;
            }
            SiblingGroupKey key = new SiblingGroupKey(Route.environmentOr(r.getEnvironment()), r.getParentRouteId());
            groups.computeIfAbsent(key, k -> new ArrayList<>()).add(r);
        }

        for (List<Route> siblings : groups.values()) {
            if (siblings.size() < 2) {
                continue;
            }
            siblings.sort(Comparator
                    .comparingInt((Route r) -> r.getSortOrder() != null ? r.getSortOrder() : 0)
                    .thenComparing(Route::getId));

            for (int i = 0; i < siblings.size(); i++) {
                Route earlier = siblings.get(i);
                for (int j = i + 1; j < siblings.size(); j++) {
                    Route later = siblings.get(j);
                    if (!hostsOverlap(earlier.getHost(), later.getHost())) {
                        continue;
                    }
                    if (!pathShadows(earlier.getPath(), later.getPath())) {
                        continue;
                    }
                    int earlierOrder = earlier.getSortOrder() != null ? earlier.getSortOrder() : 0;
                    int laterOrder = later.getSortOrder() != null ? later.getSortOrder() : 0;
                    String laterIdStr = String.valueOf(later.getId());
                    addRouteItem(byRoute, laterIdStr, new DiagnosticItem(
                            CODE_PATH_SHADOWING,
                            SEVERITY_WARN,
                            laterIdStr,
                            null,
                            "路径被同级高优先级路由遮蔽",
                            "同级已发布路由「" + earlier.getRouteName() + "」(path=" + earlier.getPath()
                                    + ", sort_order=" + earlierOrder + ") 优先级高于当前路由「" + later.getRouteName()
                                    + "」(path=" + later.getPath() + ", sort_order=" + laterOrder + ")，将抢先拦截本路由流量。",
                            "请调小当前路由的 sort_order 使其优先于「" + earlier.getRouteName() + "」，或收窄前者的路径通配范围。"
                    ));
                }
            }
        }
    }

    /**
     * 判断排在前面的路由路径 {@code earlierPath} 是否完全相同或以更宽泛通配符遮蔽 {@code laterPath}。
     */
    static boolean pathShadows(String earlierPath, String laterPath) {
        if (earlierPath == null || laterPath == null) {
            return false;
        }
        String a = earlierPath.trim();
        String b = laterPath.trim();
        if (a.isEmpty() || b.isEmpty()) {
            return false;
        }
        if (a.equals(b)) {
            return true;
        }
        // /** 遮蔽一切路径
        if ("/**".equals(a)) {
            return true;
        }
        // 前缀 + /** 遮蔽同前缀的任意子路径或更窄通配
        if (a.endsWith("/**")) {
            String prefix = a.substring(0, a.length() - 3);
            if (b.equals(prefix) || b.startsWith(prefix + "/")) {
                return true;
            }
        }
        // 单段通配或 Ant 模式覆盖（如 /api/* 遮蔽 /api/users）
        if (a.contains("*")) {
            String probe = b;
            if (probe.endsWith("/**")) {
                probe = probe.substring(0, probe.length() - 3) + "/sample";
            } else if (probe.endsWith("/*")) {
                probe = probe.substring(0, probe.length() - 2) + "/sample";
            }
            return ANT_MATCHER.match(a, probe) && !b.endsWith("/**");
        }
        return false;
    }

    static boolean hostsOverlap(String hostA, String hostB) {
        String a = hostA == null ? "" : hostA.trim().toLowerCase(Locale.ROOT);
        String b = hostB == null ? "" : hostB.trim().toLowerCase(Locale.ROOT);
        if (a.isEmpty() || "*".equals(a) || b.isEmpty() || "*".equals(b)) {
            return true;
        }
        if (a.equals(b)) {
            return true;
        }
        if (a.startsWith("*.")) {
            String suffix = a.substring(1);
            return b.endsWith(suffix) && b.length() > suffix.length();
        }
        if (b.startsWith("*.")) {
            String suffix = b.substring(1);
            return a.endsWith(suffix) && a.length() > suffix.length();
        }
        return false;
    }

    // ==================== 内部辅助 ====================

    private static void addRouteItem(Map<String, List<DiagnosticItem>> byRoute, String routeId, DiagnosticItem item) {
        byRoute.computeIfAbsent(routeId, k -> new ArrayList<>()).add(item);
    }

    private static JsonNode parseJsonObject(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            JsonNode node = JsonUtils.mapper().readTree(json);
            return node != null && node.isObject() ? node : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean isBlankField(JsonNode cfg, String field) {
        if (cfg == null || !cfg.has(field) || cfg.get(field).isNull()) {
            return true;
        }
        String val = cfg.get(field).asText("");
        return val.isBlank();
    }

    static boolean isWeakOrBlankSecret(JsonNode cfg, String field) {
        if (isBlankField(cfg, field)) {
            return true;
        }
        String raw = cfg.get(field).asText("").trim();
        if (raw.length() < MIN_SECRET_LENGTH) {
            return true;
        }
        String lower = raw.toLowerCase(Locale.ROOT);
        for (String token : WEAK_SECRET_TOKENS) {
            if (lower.equals(token) || lower.contains("changeme") || lower.contains("change-me")
                    || lower.contains("change_me") || lower.startsWith("your-") || lower.startsWith("your_")) {
                return true;
            }
        }
        return false;
    }

    private static <T> List<T> safeList(List<T> list) {
        return list != null ? list : List.of();
    }
}
