package fun.commons.gateway4j.admin.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import fun.commons.gateway4j.common.constant.ErrorCode;
import fun.commons.gateway4j.common.constant.GatewayConstants;
import fun.commons.gateway4j.common.exception.BusinessException;
import fun.commons.gateway4j.common.mapper.RouteMapper;
import fun.commons.gateway4j.common.model.Route;
import fun.commons.gateway4j.common.util.RoutePathUtils;
import fun.commons.gateway4j.engine.route.matcher.RoutePathMatcher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * S13-B3：路由<b>遮蔽诊断</b>（只读，不改仲裁行为）——回答「我这条路由发布后，
 * 会不会被排在前面的路由先接走」。
 *
 * <p><b>同引擎口径的排序</b>（{@code DynamicRouteLocator} 逐字一致）：DISPATCH 恒在前
 * （order = -1_000_000 + sort_order），BACKEND 按 sort_order；并列按 id 升序；引擎取
 * <b>第一个</b>全部谓词命中的路由。因此「排在我前面」= 对方的引擎 order 更小，
 * 或 order 相同且 id 更小（草稿无 id 时，同 order 的库存路由视为在前——新路由发布后
 * 拿到的雪花 id 恒大于存量 id）。</p>
 *
 * <p><b>遮蔽判定口径</b>（对方 = 已参与比较的路由，我 = 待查路由）：</p>
 * <ul>
 *   <li><b>certain</b>：对方排在我前面、对方 path 与我相同或为我的<b>超集</b>
 *       （前缀 + {@code /**} / {@code {*x}} 尾），且对方<b>无额外 SCG 谓词</b>
 *       → 任何命中我的请求都必然先命中对方。</li>
 *   <li><b>possible</b>：对方排在我前面且路径<b>部分重叠</b>（段级结构判定：逐段
 *       字面量需相等、通配段互相兼容、{@code /**} 吞掉余段），但不是上面的「全量
 *       覆盖」——例如对方还有额外谓词（是否命中取决于请求）、或两条 pattern 只在
 *       部分请求上重合；对方 path 为 null（不按路径限制）也判 possible。</li>
 *   <li>其余（排在我后面 / 路径无重叠）→ 不产生告警。</li>
 * </ul>
 *
 * <p><b>参与比较的路由</b>：仅同环境的 PUBLISHED 路由（DISPATCH 与 BACKEND 都算，
 * DISPATCH 恒在前）；DRAFT / OFFLINE 不遮蔽别人，但可以作为待查对象；<b>待查路由的
 * 祖先链</b>（parent_route_id 传递闭包，≤{@link GatewayConstants#MAX_DISPATCH_DEPTH}
 * 层）不参与——子路由经父分发路由接住是设计本身，不是遮蔽。对比集合 &gt; 500 条时
 * 跳过判定返回空告警 + 一行 INFO 日志（防路由树规模失控时的 O(n²) 结构比对）。</p>
 *
 * <p><b>SQL 纪律</b>：路由一次查询 + 复用 {@link RouteScgService#loadDefinitionsByRoute}
 * 两条 IN 查询拿谓词/过滤器（禁 N+1）；列表树与详情的 {@code shadow_warnings} 和
 * {@code POST /v1/routes/scg-shadow-check} 共用本服务（逻辑单源）。空 path 的待查
 * 路由不做遮蔽判定（无路径锚点，返回空告警）。</p>
 */
@Service
public class ShadowCheckService {

    private static final Logger log = LoggerFactory.getLogger(ShadowCheckService.class);

    /** 与 DynamicRouteLocator 的 DISPATCH_ORDER_BASE 同值（DISPATCH order = base + sort_order）。 */
    static final int DISPATCH_ORDER_BASE = -1_000_000;

    /** 参与比较的已发布路由上限（超过即跳过判定，INFO 一行）。 */
    static final int MAX_PARTICIPANTS = 500;

    private static final String STATUS_PUBLISHED = "PUBLISHED";
    private static final String TYPE_DISPATCH = "DISPATCH";
    private static final String TYPE_BACKEND = "BACKEND";

    private final RouteMapper routeMapper;
    private final RouteScgService routeScgService;

    public ShadowCheckService(RouteMapper routeMapper, RouteScgService routeScgService) {
        this.routeMapper = routeMapper;
        this.routeScgService = routeScgService;
    }

    /** 待查主体：id 可为 null（未保存草稿）；ancestors = 祖先链（父分发路由经父接住是设计，不判遮蔽）。 */
    private record Subject(Long id, String path, String routeType, int order, String environment,
                           Set<Long> ancestors) {}

    /**
     * {@code POST /v1/routes/scg-shadow-check}：route_id 与草稿字段可同时给——以库存
     * 路由为底、草稿字段覆盖对应值；只给草稿字段时 route_type 缺省 BACKEND、order
     * 缺省 1（创建接口的缺省 sort_order）、environment 缺省 default。
     * {@code parentRouteId}（可选）：未保存草稿若打算挂在某分发路由下，前端会带上——
     * 该分发路由及其祖先不参与遮蔽判定（子路由经父分发路由接住是设计本身）。
     *
     * @return 告警列表（按对方引擎顺序），每条
     * {@code {route_id, route_name, path, route_type, level, message}}
     */
    public List<Map<String, Object>> check(Long routeId, String path, String routeType,
                                           Integer order, String environment, Long parentRouteId) {
        Route inventory = null;
        if (routeId != null) {
            inventory = routeMapper.selectById(routeId);
            if (inventory == null) {
                throw new BusinessException(ErrorCode.ROUTE_NOT_FOUND);
            }
        }
        String subjectPath = firstNonBlank(path, inventory == null ? null : inventory.getPath());
        if (subjectPath == null) {
            // 无 path 的路由不做遮蔽判定（无路径锚点；SCG 里这类路由靠谓词匹配，静态无法锚定）
            return List.of();
        }
        String subjectType = firstNonBlank(routeType,
                inventory == null ? null : inventory.getRouteType());
        int subjectOrder = order != null ? order
                : inventory != null && inventory.getSortOrder() != null ? inventory.getSortOrder() : 1;
        String env = Route.environmentOr(firstNonBlank(environment,
                inventory == null ? null : inventory.getEnvironment()));
        Long ancestorStart = parentRouteId != null ? parentRouteId
                : inventory == null ? null : inventory.getParentRouteId();
        Subject subject = new Subject(routeId, subjectPath,
                subjectType == null ? TYPE_BACKEND : subjectType, subjectOrder, env,
                ancestorsOf(ancestorStart));
        return compute(subject, loadParticipants(subject.id(), subject.ancestors(), env));
    }

    /** 详情 {@code GET /v1/routes/{id}}：仅已发布 BACKEND 路由有告警，其余恒空数组。 */
    public List<Map<String, Object>> warningsForRoute(Route route) {
        if (route == null || route.getId() == null
                || !STATUS_PUBLISHED.equals(route.getStatus())
                || !TYPE_BACKEND.equals(route.getRouteType())) {
            return List.of();
        }
        Subject subject = new Subject(route.getId(), route.getPath(), TYPE_BACKEND,
                route.getSortOrder() != null ? route.getSortOrder() : 0,
                Route.environmentOr(route.getEnvironment()),
                ancestorsOf(route.getParentRouteId()));
        if (subject.path() == null) {
            return List.of();
        }
        return compute(subject, loadParticipants(subject.id(), subject.ancestors(), subject.environment()));
    }

    /**
     * 祖先链（{@code parent_route_id} 传递闭包，≤ {@link GatewayConstants#MAX_DISPATCH_DEPTH}
     * 层，与引擎分发的深度上限同口径；带环保护）：起点本身也在集合里（调用方给的是
     * 「直接父」，父与祖先一并排除）。
     */
    private Set<Long> ancestorsOf(Long startParentId) {
        Set<Long> ancestors = new java.util.LinkedHashSet<>();
        Long current = startParentId;
        int depth = 0;
        while (current != null && depth < GatewayConstants.MAX_DISPATCH_DEPTH
                && !ancestors.contains(current)) {
            ancestors.add(current);
            Route parent = routeMapper.selectById(current);
            current = parent == null ? null : parent.getParentRouteId();
            depth++;
        }
        return ancestors;
    }

    /**
     * 列表树：每个节点补 {@code shadow_warnings}（<b>恒存在</b>的键；仅已发布 BACKEND
     * 节点非空）。全部节点共享一次路由查询 + 一次批量定义装载（禁 N+1）；祖先链来自
     * 树形嵌套（零额外 SQL）；每环境参与者超 {@link #MAX_PARTICIPANTS} → 该环境节点
     * 空数组 + 一行 INFO。
     */
    public void attachToTree(List<Map<String, Object>> tree) {
        List<NodeWithAncestors> nodes = new ArrayList<>();
        collectNodes(tree, new java.util.HashSet<>(), nodes);
        if (nodes.isEmpty()) {
            return;
        }
        Set<String> environments = new java.util.HashSet<>();
        for (NodeWithAncestors entry : nodes) {
            environments.add(Route.environmentOr(asString(entry.node().get("environment"))));
        }
        // 一次查询拿全部相关环境的已发布路由，内存按环境分组（SQL 只做 status + IN 过滤）
        List<Route> published = routeMapper.selectList(new LambdaQueryWrapper<Route>()
                .eq(Route::getStatus, STATUS_PUBLISHED)
                .in(Route::getEnvironment, environments));
        Map<String, List<Route>> byEnvironment = new LinkedHashMap<>();
        for (Route route : published) {
            if (!STATUS_PUBLISHED.equals(route.getStatus())) {
                continue;
            }
            byEnvironment.computeIfAbsent(Route.environmentOr(route.getEnvironment()),
                    k -> new ArrayList<>()).add(route);
        }
        // 每环境预算（与单查路径同一口径）：超限 → 该环境所有节点空告警 + INFO 一行
        Set<String> overBudget = new java.util.HashSet<>();
        for (Map.Entry<String, List<Route>> entry : byEnvironment.entrySet()) {
            if (entry.getValue().size() > MAX_PARTICIPANTS) {
                overBudget.add(entry.getKey());
                log.info("Shadow warnings skipped for tree nodes in environment '{}': {} published "
                                + "routes exceed the {}-participant budget", entry.getKey(),
                        entry.getValue().size(), MAX_PARTICIPANTS);
            }
        }
        Map<Long, RouteScgService.ScgDefinitions> defsByRoute = overBudget.isEmpty()
                ? routeScgService.loadDefinitionsByRoute(published.stream().map(Route::getId)
                        .filter(Objects::nonNull).toList())
                : Map.of();
        for (NodeWithAncestors entry : nodes) {
            String env = Route.environmentOr(asString(entry.node().get("environment")));
            entry.node().put("shadow_warnings", overBudget.contains(env)
                    ? List.of() : warningsForNode(entry.node(), entry.ancestors(),
                            byEnvironment, defsByRoute));
        }
    }

    /** 单节点的告警：非已发布 BACKEND 节点恒空数组；祖先链（树形嵌套）内的路由不参与。 */
    private List<Map<String, Object>> warningsForNode(Map<String, Object> node,
                                                      Set<Long> ancestors,
                                                      Map<String, List<Route>> byEnvironment,
                                                      Map<Long, RouteScgService.ScgDefinitions> defsByRoute) {
        if (!TYPE_BACKEND.equals(node.get("route_type"))
                || !STATUS_PUBLISHED.equals(node.get("status"))) {
            return List.of();
        }
        String env = Route.environmentOr(asString(node.get("environment")));
        List<Route> participants = byEnvironment.getOrDefault(env, List.of());
        Long selfId = asLong(node.get("id"));
        if (selfId == null) {
            return List.of();
        }
        Object path = node.get("path");
        if (path == null || path.toString().isBlank()) {
            return List.of();
        }
        Object sortOrder = node.get("sort_order");
        Subject subject = new Subject(selfId, path.toString(), TYPE_BACKEND,
                sortOrder instanceof Number number ? number.intValue() : 0, env, ancestors);
        return compute(subject, participants, defsByRoute);
    }

    /**
     * 装载参与比较的路由（SQL 过滤 status/environment/自身，内存兜底再过滤：剔除祖先链 +
     * 超限保护——超限返回空集由调用方短路）。
     */
    private List<Route> loadParticipants(Long subjectId, Set<Long> ancestors, String environment) {
        LambdaQueryWrapper<Route> wrapper = new LambdaQueryWrapper<Route>()
                .eq(Route::getStatus, STATUS_PUBLISHED)
                .eq(Route::getEnvironment, environment);
        if (subjectId != null) {
            wrapper.ne(Route::getId, subjectId);
        }
        List<Route> participants = routeMapper.selectList(wrapper);
        // 内存兜底再过滤：SQL 条件是主口径，这里挡住脏数据与 wrapper 语义漂移
        List<Route> filtered = new ArrayList<>();
        for (Route participant : participants) {
            if (!STATUS_PUBLISHED.equals(participant.getStatus())
                    || !environment.equals(Route.environmentOr(participant.getEnvironment()))
                    || participant.getId() == null
                    || participant.getId().equals(subjectId)
                    || ancestors.contains(participant.getId())) {
                continue;
            }
            filtered.add(participant);
        }
        if (filtered.size() > MAX_PARTICIPANTS) {
            log.info("Shadow check skipped: {} published routes in environment '{}' exceed the "
                    + "{}-participant budget, no warnings computed", filtered.size(), environment,
                    MAX_PARTICIPANTS);
            return List.of();
        }
        return filtered;
    }

    /** 共用核心：按引擎顺序找「排在我前面」的路由并逐个判遮蔽（participants 已过滤/未排序）。 */
    private List<Map<String, Object>> compute(Subject subject, List<Route> participants) {
        if (participants.isEmpty()) {
            // 空参与集合（含超限短路）不装载任何谓词/过滤器
            return List.of();
        }
        Map<Long, RouteScgService.ScgDefinitions> defsByRoute = routeScgService
                .loadDefinitionsByRoute(participants.stream().map(Route::getId)
                        .filter(Objects::nonNull).toList());
        return compute(subject, participants, defsByRoute);
    }

    /** 共用核心（定义已批量装载）：按 (引擎 order, id) 升序扫，前面的才可能遮蔽；祖先链不参与。 */
    private List<Map<String, Object>> compute(Subject subject, List<Route> participants,
                                              Map<Long, RouteScgService.ScgDefinitions> defsByRoute) {
        List<Route> ordered = new ArrayList<>(participants.stream()
                .filter(route -> route.getId() != null && !subject.ancestors().contains(route.getId()))
                .toList());
        ordered.sort(Comparator.comparingLong(ShadowCheckService::engineOrder)
                .thenComparing(Route::getId, Comparator.nullsLast(Comparator.naturalOrder())));
        long subjectEngineOrder = TYPE_DISPATCH.equals(subject.routeType())
                ? DISPATCH_ORDER_BASE + subject.order() : subject.order();
        List<Map<String, Object>> warnings = new ArrayList<>();
        for (Route participant : ordered) {
            long participantOrder = engineOrder(participant);
            boolean ahead = participantOrder < subjectEngineOrder
                    || (participantOrder == subjectEngineOrder
                    && (subject.id() == null || participant.getId().compareTo(subject.id()) < 0));
            if (!ahead) {
                break;
            }
            RouteScgService.ScgDefinitions defs =
                    defsByRoute.getOrDefault(participant.getId(), RouteScgService.ScgDefinitions.EMPTY);
            Map<String, Object> warning = evaluate(subject, participant, defs.predicates());
            if (warning != null) {
                warnings.add(warning);
            }
        }
        return warnings;
    }

    /** 引擎 order（DynamicRouteLocator 同款：DISPATCH = -1_000_000 + sort_order，BACKEND = sort_order）。 */
    private static long engineOrder(Route route) {
        int sortOrder = route.getSortOrder() != null ? route.getSortOrder() : 0;
        return TYPE_DISPATCH.equals(route.getRouteType()) ? DISPATCH_ORDER_BASE + sortOrder : sortOrder;
    }

    /**
     * 遮蔽判定（见类 javadoc 的 certain / possible 口径）：无告警返回 null。
     */
    private Map<String, Object> evaluate(Subject subject, Route participant,
                                         List<String> participantPredicates) {
        String otherPath = participant.getPath();
        if (otherPath == null) {
            return warning(participant, "possible",
                    describe(participant) + "排在本路由之前且不限定路径（按谓词匹配）："
                            + "可能接走本路由（path=" + subject.path() + "）的部分请求，需人工确认");
        }
        boolean superset = pathSuperset(otherPath, subject.path());
        if (!superset && !patternsOverlap(subject.path(), otherPath)) {
            return null;
        }
        boolean noExtraPredicates = participantPredicates == null || participantPredicates.isEmpty();
        if (superset && noExtraPredicates) {
            boolean dispatch = TYPE_DISPATCH.equals(participant.getRouteType());
            String tail = dispatch
                    ? "（分发后若无子路由命中，请求会失败）"
                    : "（先转发到其上游 " + participant.getUpstreamUrl() + "）";
            return warning(participant, "certain",
                    describe(participant) + "排在本路由之前且路径完全覆盖本路由（对方无额外谓词）："
                            + "命中本路由（path=" + subject.path() + "）的请求都会先被它接走" + tail);
        }
        if (superset) {
            return warning(participant, "possible",
                    describe(participant) + "排在本路由之前且路径覆盖本路由，但它还有 "
                            + participantPredicates.size() + " 条额外谓词：命中本路由（path="
                            + subject.path() + "）的请求可能被它先接走（取决于这些谓词是否命中）");
        }
        return warning(participant, "possible",
                describe(participant) + "排在本路由之前且路径部分重叠（例如 "
                        + exampleOverlap(subject.path(), otherPath)
                        + " 两者都命中）：可能接走本路由（path=" + subject.path()
                        + "）的部分请求，需人工确认");
    }

    private static String describe(Route participant) {
        String kind = TYPE_DISPATCH.equals(participant.getRouteType()) ? "分发路由" : "路由";
        return "已发布" + kind + "「" + participant.getRouteName() + "」(id=" + participant.getId()
                + ", path=" + participant.getPath() + ")";
    }

    private static Map<String, Object> warning(Route participant, String level, String message) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("route_id", participant.getId() == null ? null : String.valueOf(participant.getId()));
        row.put("route_name", participant.getRouteName());
        row.put("path", participant.getPath());
        row.put("route_type", participant.getRouteType());
        row.put("level", level);
        row.put("message", message);
        return row;
    }

    // ==================== path 结构判定 ====================

    /**
     * 对方 path 是否为我的<b>超集</b>（我的每个命中请求都命中对方）：
     * ① 归一后相等；② 对方以 {@code /**} 或 {@code {*x}} 收尾且我的 pattern 落在
     * 其前缀之内（前缀相同段、或位于前缀之下的子路径）。前缀相等的情形用真
     * {@link RoutePathMatcher} 判定（{@code {*x}} 可能不命中零段，不猜）。
     */
    static boolean pathSuperset(String other, String mine) {
        String o = RoutePathUtils.normalizePath(other);
        String m = RoutePathUtils.normalizePath(mine);
        if (o.equals(m)) {
            return true;
        }
        String prefix = catchAllPrefix(o);
        if (prefix == null) {
            return false;
        }
        if (prefix.isEmpty() || "/".equals(prefix)) {
            return true;
        }
        return m.equals(prefix) && RoutePathMatcher.matches(o, prefix)
                || m.startsWith(prefix + "/");
    }

    /** catch-all 收尾（{@code /**} 或 {@code /{*x}}）时返回去掉尾巴的前缀，否则 null。 */
    private static String catchAllPrefix(String pattern) {
        if (pattern.endsWith("/**")) {
            return stripTail(pattern, 3);
        }
        if (pattern.endsWith("}") && pattern.contains("/{*")) {
            int brace = pattern.lastIndexOf('/');
            return stripTail(pattern, pattern.length() - brace);
        }
        return null;
    }

    private static String stripTail(String pattern, int tailLength) {
        String prefix = pattern.substring(0, pattern.length() - tailLength);
        while (prefix.length() > 1 && prefix.endsWith("/")) {
            prefix = prefix.substring(0, prefix.length() - 1);
        }
        return prefix;
    }

    /**
     * 两条 pattern 是否<b>至少在一个请求路径上重合</b>（段级结构判定）：逐段比较——
     * 字面量段需相等，通配段（{@code *} / {@code {x}} / 含语法）互相兼容；
     * {@code /**} / {@code {*x}} 吞掉其余段。保守取向：拿不准的语法一律按兼容算
     * （只会多报 possible，不会漏报），不影响 certain 的判音。
     */
    static boolean patternsOverlap(String left, String right) {
        List<String> a = RoutePathUtils.extractPathSegments(left);
        List<String> b = RoutePathUtils.extractPathSegments(right);
        boolean aCatch = !a.isEmpty() && isCatchAll(a.get(a.size() - 1));
        boolean bCatch = !b.isEmpty() && isCatchAll(b.get(b.size() - 1));
        if (!aCatch && !bCatch && a.size() != b.size()) {
            return false;
        }
        int common = Math.min(a.size(), b.size());
        for (int i = 0; i < common; i++) {
            if (!segmentCompatible(a.get(i), b.get(i))) {
                return false;
            }
        }
        return true;
    }

    /** {@code /**} 或 {@code {*x}} 段。 */
    private static boolean isCatchAll(String segment) {
        return "**".equals(segment) || (segment.startsWith("{*") && segment.endsWith("}"));
    }

    /** 段级兼容：字面量对字面量需相等；任一侧是通配/捕获段即兼容。 */
    private static boolean segmentCompatible(String a, String b) {
        if (isCatchAll(a) || isCatchAll(b)) {
            return true;
        }
        boolean aWildcard = "*".equals(a) || a.startsWith("{");
        boolean bWildcard = "*".equals(b) || b.startsWith("{");
        return aWildcard || bWildcard || a.equals(b);
    }

    /** 构造一个同时命中两条 pattern 的示例请求路径（供人话 message；仅结构判定成立时调用）。 */
    private static String exampleOverlap(String left, String right) {
        List<String> a = RoutePathUtils.extractPathSegments(left);
        List<String> b = RoutePathUtils.extractPathSegments(right);
        List<String> example = new ArrayList<>();
        int common = Math.min(a.size(), b.size());
        for (int i = 0; i < common; i++) {
            String segment;
            if (a.get(i).equals(b.get(i))) {
                segment = a.get(i);
            } else if (!"*".equals(a.get(i)) && !a.get(i).startsWith("{") && !isCatchAll(a.get(i))) {
                segment = a.get(i);
            } else if (!"*".equals(b.get(i)) && !b.get(i).startsWith("{") && !isCatchAll(b.get(i))) {
                segment = b.get(i);
            } else {
                segment = "v1";
            }
            if (isCatchAll(segment)) {
                break;
            }
            example.add(segment);
        }
        return "/" + String.join("/", example);
    }

    // ==================== 小工具 ====================

    /** 树节点 + 其祖先链（来自树形嵌套，零额外 SQL；不含自身——自身已在参与集合里排除）。 */
    private record NodeWithAncestors(Map<String, Object> node, Set<Long> ancestors) {}

    private static void collectNodes(List<Map<String, Object>> tree, Set<Long> ancestors,
                                     List<NodeWithAncestors> out) {
        if (tree == null) {
            return;
        }
        for (Map<String, Object> node : tree) {
            out.add(new NodeWithAncestors(node, ancestors));
            Set<Long> childAncestors = new java.util.HashSet<>(ancestors);
            Long id = asLong(node.get("id"));
            if (id != null) {
                childAncestors.add(id);
            }
            Object children = node.get("children");
            if (children instanceof List<?> list) {
                List<Map<String, Object>> childNodes = new ArrayList<>();
                for (Object child : list) {
                    if (child instanceof Map<?, ?> map) {
                        @SuppressWarnings("unchecked")
                        Map<String, Object> typed = (Map<String, Object>) map;
                        childNodes.add(typed);
                    }
                }
                collectNodes(childNodes, childAncestors, out);
            }
        }
    }

    private static String firstNonBlank(String candidate, String fallback) {
        return candidate != null && !candidate.isBlank() ? candidate : fallback;
    }

    private static String asString(Object value) {
        return value == null ? null : value.toString();
    }

    private static Long asLong(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        try {
            return value == null ? null : Long.parseLong(value.toString());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
