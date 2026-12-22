package fun.commons.gateway4j.admin.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import fun.commons.gateway4j.common.constant.GatewayConstants;
import fun.commons.gateway4j.common.mapper.RouteConditionMapper;
import fun.commons.gateway4j.common.mapper.RoutePluginBindingMapper;
import fun.commons.gateway4j.common.model.Plugin;
import fun.commons.gateway4j.common.model.Route;
import fun.commons.gateway4j.common.model.RouteCondition;
import fun.commons.gateway4j.common.model.RoutePluginBinding;
import fun.commons.gateway4j.common.util.RoutePathUtils;
import fun.commons.gateway4j.engine.plugin.chain.BypassRule;
import fun.commons.gateway4j.engine.plugin.chain.EffectiveConfigs;
import fun.commons.gateway4j.engine.plugin.chain.RequestBypassEvaluator;
import fun.commons.gateway4j.engine.route.ScgDefinitionCheck;
import fun.commons.gateway4j.engine.route.filter.ScgRouteFilterSupport;
import fun.commons.gateway4j.engine.route.matcher.RouteConditionMatcher;
import fun.commons.gateway4j.engine.route.matcher.RoutePathMatcher;
import fun.commons.gateway4j.engine.route.predicate.ScgRoutePredicateSupport;
import fun.commons.gateway4j.engine.route.simulate.SimulatedServerWebExchange;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cloud.gateway.filter.FilterDefinition;
import org.springframework.cloud.gateway.filter.GatewayFilter;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.http.HttpStatusCode;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.util.UriComponentsBuilder;
import reactor.core.publisher.Mono;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

/**
 * 路由模拟（S13-B4 重写）：回答「这个请求会被谁接住」，并给出逐谓词真值表与
 * 转发预览——与数据面 {@code DynamicRouteLocator} 逐字对齐，<b>不做真实转发</b>。
 *
 * <p>对齐口径（禁自研近似）：候选路由先按 {@code toScgRoute} 的准入规则判定
 * {@code registered}（仅 PUBLISHED、非法 path pattern 不注册、无 path 且无有效
 * SCG 谓词不注册、BACKEND 缺/坏上游不注册、未知类型不注册），命中的谓词用引擎
 * {@code ScgRoutePredicateSupport#buildPredicate} 构造的<b>同一个</b>
 * {@code AsyncPredicate} 对模拟 exchange 逐条求值（坏定义串按引擎 fail-open
 * 跳过不参与 AND；已知名坏参恒不匹配参与 AND）。转发地址镜像 SCG
 * {@code RouteToRequestUrlFilter}（request URI 换上游 scheme/host/port，
 * path/query 保留过滤器改写后的形态）。</p>
 *
 * <ul>
 *   <li>排序仲裁：DISPATCH（-1_000_000+sort_order）→ sort_order 升序 → id 升序；
 *       候选草稿无 id 时并列排在库存路由之后（与 B3 遮蔽检查同口径）；</li>
 *   <li>DISPATCH 命中后条件求值委托引擎 {@code RouteConditionMatcher}（对同一
 *       模拟 exchange：HEADER/QUERY/PATH/HOST/METHOD/AFTER/BEFORE/BETWEEN/
 *       REMOTE_ADDR 现场求值；BODY/GROOVY/COOKIE 维持 Trace-lite 跳过）；
 *       WEIGHT 非请求谓词，仅列候选不掷点；</li>
 *   <li>转发预览：候选路由的 SCG 过滤器链（{@code ScgRouteFilterSupport} 同一
 *       装配入口）按行序对模拟 exchange 执行——RedirectTo（setComplete）与
 *       恒不放行 DenyFilter（503）会终止链，SetStatus 在 SCG 4.3.1 是
 *       {@code chain.filter(...).then(set status)}（<b>不</b>终止，状态后置写入）。</li>
 * </ul>
 *
 * <p>局限（javadoc 显式声明）：候选按<b>顶层路由</b>参与 SCG 排序与求值；分发
 * 子路由（条件路由）不在本票范围——DISPATCH 候选只回显空 dispatch 段。</p>
 */
@Slf4j
@Service
public class RouteSimulateService {

    private static final String TYPE_BACKEND = "BACKEND";
    private static final String TYPE_DISPATCH = "DISPATCH";
    private static final int DISPATCH_ORDER_BASE = -1_000_000;

    /** 谓词/过滤器求值超时（admin 是 Servlet 线程，允许阻塞；不在 reactor 线程上）。 */
    private static final Duration EVAL_TIMEOUT = Duration.ofSeconds(5);

    /**
     * SCG {@code RouteToRequestUrlFilter#hasAnotherScheme} 的同款正则
     * （schemePattern = {@code [a-zA-Z]([a-zA-Z]|\d|\+|\.|-)*:.*}）。
     */
    private static final Pattern SCHEME_PATTERN = Pattern.compile("[a-zA-Z]([a-zA-Z]|\\d|\\+|\\.|-)*:.*");

    private final RouteService routeService;
    private final RouteConditionMapper conditionMapper;
    private final RoutePluginBindingMapper bindingMapper;
    private final PluginService pluginService;
    private final RouteScgService routeScgService;
    private final ScgRoutePredicateSupport predicateSupport;
    private final ScgRouteFilterSupport filterSupport;
    /** S23-B4b：链路项 stages 的目录来源（内置类型 → 目录口径）。 */
    private final BuiltinPluginTypeRegistry builtinPluginTypeRegistry;
    /** S24-B3：共享段「位置 + 定义」来源（取数收口在 B2b 的共享段服务）。 */
    private final SharedChainService sharedChainService;
    private final RouteConditionMatcher conditionMatcher = new RouteConditionMatcher();

    public RouteSimulateService(RouteService routeService,
                                RouteConditionMapper conditionMapper,
                                RoutePluginBindingMapper bindingMapper,
                                PluginService pluginService,
                                RouteScgService routeScgService,
                                ScgRoutePredicateSupport predicateSupport,
                                ScgRouteFilterSupport filterSupport,
                                BuiltinPluginTypeRegistry builtinPluginTypeRegistry,
                                SharedChainService sharedChainService) {
        this.routeService = routeService;
        this.conditionMapper = conditionMapper;
        this.bindingMapper = bindingMapper;
        this.pluginService = pluginService;
        this.routeScgService = routeScgService;
        this.predicateSupport = predicateSupport;
        this.filterSupport = filterSupport;
        this.builtinPluginTypeRegistry = builtinPluginTypeRegistry;
        this.sharedChainService = sharedChainService;
    }

    /** 未保存草稿候选（S13-B4）：按顶层路由参与引擎排序；上游取自身或 routeId 指向路由的 upstream_url。 */
    public record Candidate(Long routeId, String routeName, String routeType, String path,
                            List<String> predicates, List<String> filters, Integer order,
                            String parentRouteId, String upstreamUrl) {
    }

    /**
     * 模拟一次请求的路由命中与插件链装配（兼容入口：DebugReplayService 原样内嵌）。
     *
     * @param path    请求路径（如 /api/user/1）
     * @param method  HTTP 方法（空/缺省按 GET）
     * @param headers 模拟请求头（SCG Host/Header 谓词 + DISPATCH HEADER/HOST 条件求值输入）
     * @param query   模拟查询参数（SCG Query 谓词 + DISPATCH QUERY 条件求值输入）
     */
    public Map<String, Object> simulate(String path, String method,
                                        Map<String, String> headers, Map<String, String> query) {
        return simulate(path, method, headers, query, null, null);
    }

    /**
     * 全量模拟（S13-B4）：remote_address 驱动 RemoteAddr 谓词与 DISPATCH REMOTE_ADDR
     * 条件；candidate 为未保存草稿（逐谓词真值表 + 转发预览同样适用）。
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> simulate(String path, String method, Map<String, String> headers,
                                        Map<String, String> query, String remoteAddress,
                                        Candidate candidate) {
        // 匹配用归一 = 只补前导 "/"、不剥尾斜杠（SCG matchTrailingSlash=true 口径），
        // 与 engine 分发层 / SCG 注册层同源；条件求值用同一路径。
        String requestPath = RoutePathUtils.normalizeRequestPath(path);
        String normalizedMethod = method == null || method.isBlank() ? "GET" : method.toUpperCase(Locale.ROOT);
        Map<String, String> safeHeaders = headers == null ? Map.of() : headers;
        Map<String, String> safeQuery = query == null ? Map.of() : query;
        SimulatedServerWebExchange exchange =
                SimulatedServerWebExchange.create(requestPath, normalizedMethod, safeHeaders, safeQuery, remoteAddress);

        Route candidateRoute = toCandidateRoute(candidate);
        List<Route> published = orderedPublishedRoutes();
        if (candidateRoute != null && candidateRoute.getId() != null) {
            published.stream().filter(r -> candidateRoute.getId().equals(r.getId())).findFirst()
                    .ifPresent(inventory -> {
                        if (isBlank(candidateRoute.getUpstreamUrl())) {
                            candidateRoute.setUpstreamUrl(inventory.getUpstreamUrl());
                        }
                    });
        }

        // 路由级 SCG 定义串：恰好两条 IN 查询批量装载（禁 N+1）
        Map<Long, Route> routeById = new LinkedHashMap<>();
        List<Long> routeIds = new ArrayList<>();
        for (Route route : published) {
            routeIds.add(route.getId());
            if (route.getId() != null) {
                routeById.put(route.getId(), route);
            }
        }
        if (candidateRoute != null && candidateRoute.getId() != null) {
            routeIds.add(candidateRoute.getId());
        }
        Map<Long, RouteScgService.ScgDefinitions> definitions = routeScgService.loadDefinitionsByRoute(routeIds);

        // 候选按引擎 order 插入同一比较序列（无 id → 并列时排在库存之后）
        List<Route> entries = new ArrayList<>(published);
        if (candidateRoute != null) {
            entries.add(candidateRoute);
        }
        entries.sort(Comparator.comparingInt(this::routeOrder)
                .thenComparing(route -> route.getId() != null ? route.getId() : Long.MAX_VALUE));

        Route matched = null;
        EntryPlan matchedPlan = null;
        List<Map<String, Object>> evaluated = new ArrayList<>();
        for (Route route : entries) {
            EntryPlan plan = planOf(route, definitions, routeById, candidateRoute == route); // NOPMD CompareObjectsWithEquals 候选对象同一性判断（equals 会误合不同实例）
            TruthTable truth = predicateTruth(plan, exchange);
            boolean canWin = plan.registered() && truth.allValidMatched();
            boolean winner = canWin && matched == null;
            if (winner) {
                matched = route;
                matchedPlan = plan;
            }
            evaluated.add(evaluatedItem(plan, truth, winner, requestPath));
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("matched", matched != null);
        result.put("route", matched != null ? routeSummary(matched, candidateRoute == matched) : null); // NOPMD CompareObjectsWithEquals 同上：同一性判断
        result.put("evaluated", evaluated);
        Route resolvedDispatchTarget = null;
        List<Route> dispatchHops = List.of();
        if (matched != null && TYPE_DISPATCH.equals(matched.getRouteType())) {
            if (candidateRoute == matched) { // NOPMD CompareObjectsWithEquals 候选同一性判断 // NOPMD CompareObjectsWithEquals 同上
                result.put("dispatch", emptyDispatch());
            } else {
                DispatchResolution resolution = resolveDispatch(matched, exchange, remoteAddress);
                result.put("dispatch", resolution.section());
                resolvedDispatchTarget = resolution.targetRoute();
                dispatchHops = resolution.hops();
            }
        }
        // S24-B3：plugins 单列表（共享段在前、路由段在后）+ 顶层 overridden（被本路由
        // 覆盖的共享段位置，与 plugin-chain 同口径）
        RouteSimulateService.ChainPreview preview =
                collectPlugins(matched, candidateRoute == matched, resolvedDispatchTarget); // NOPMD CompareObjectsWithEquals 候选同一性判断
        result.put("plugins", preview.plugins());
        result.put("overridden", preview.overridden());
        Map<String, Object> forwardPreview = null;
        List<String> skippedFilters = List.of();
        if (matched != null && matchedPlan != null && TYPE_BACKEND.equals(matched.getRouteType())
                && matchedPlan.registered()) {
            forwardPreview = forwardPreview(matchedPlan, exchange);
            skippedFilters = (List<String>) forwardPreview.getOrDefault("skipped_filters", List.of());
        }
        result.put("forward_preview", forwardPreview);
        result.put("skipped_filters", skippedFilters);

        // Full Dry-Run Trace 诊断字段（matched_chain / url_transform / plugin_trace）
        List<Route> matchedRouteChain = resolveMatchedRouteChain(matched, dispatchHops, published);
        result.put("matched_chain", buildMatchedChain(matchedRouteChain, exchange, requestPath));
        result.put("url_transform", buildUrlTransform(matchedRouteChain, candidateRoute, definitions,
                requestPath, exchange));
        result.put("plugin_trace", buildPluginTrace(matchedRouteChain, candidateRoute,
                preview.bindingRoute(), preview.routeBindings(), exchange));

        Map<String, Object> request = new LinkedHashMap<>();
        request.put("path", requestPath);
        request.put("method", normalizedMethod);
        request.put("remote_address", remoteAddress);
        result.put("request", request);
        return result;
    }

    // ==================== 准入（toScgRoute 同口径） ====================

    /** 一条参与仲裁的路由的预计算：定义串 + 引擎准入结论。 */
    private record EntryPlan(Route route, List<String> predicates, List<String> filters,
                             boolean registered, String note, boolean candidate) {
    }

    /**
     * 与 {@code DynamicRouteLocator#toScgRoute} 的不注册分支逐条同口径（只读复刻，
     * 不改引擎）：非法 path pattern / 无 path 且无有效 SCG 谓词 / BACKEND 缺或坏上游 /
     * 未知类型 → registered=false + note。候选草稿视为已发布参与（用户问的是
     * 「若发布，这个请求会归它吗」）。
     */
    private EntryPlan planOf(Route route, Map<Long, RouteScgService.ScgDefinitions> definitions,
                             Map<Long, Route> routeById, boolean isCandidate) {
        List<String> rawPredicates;
        List<String> filters;
        if (isCandidate) {
            rawPredicates = route.getPredicates() == null ? List.of() : route.getPredicates();
            filters = route.getFilters() == null ? List.of() : route.getFilters();
        } else {
            RouteScgService.ScgDefinitions defs =
                    definitions.getOrDefault(route.getId(), RouteScgService.ScgDefinitions.EMPTY);
            rawPredicates = defs.predicates();
            filters = defs.filters();
        }
        // 与 DynamicRouteLocator#scgPredicates 同口径：把自身或祖先链上的非通配 Route.host 注入为 Host= 谓词
        List<String> predicates = rawPredicates;
        String effectiveHost = resolveEffectiveHost(route, routeById);
        boolean hasExplicitHostDef = rawPredicates.stream()
                .anyMatch(d -> d != null && d.trim().startsWith("Host="));
        if (effectiveHost != null && !hasExplicitHostDef) {
            List<String> merged = new ArrayList<>(rawPredicates.size() + 1);
            merged.add("Host=" + effectiveHost);
            merged.addAll(rawPredicates);
            predicates = merged;
        }

        boolean registered = true;
        String note = null;
        boolean hasPath = !isBlank(route.getPath());
        if (!hasPath) {
            boolean hasEffectivePredicate = predicates.stream().anyMatch(definition -> {
                ScgDefinitionCheck check = predicateSupport.check(definition);
                return check.status() != ScgDefinitionCheck.Status.UNKNOWN;
            });
            if (!hasEffectivePredicate) {
                registered = false;
                note = "无 path 且无有效 SCG 谓词（engine 不注册：无任何谓词会匹配一切请求）";
            }
        } else {
            try {
                RoutePathMatcher.parsePattern(route.getPath());
            } catch (Exception e) {
                registered = false;
                note = "非法 path pattern '" + route.getPath() + "'：" + e.getMessage() + "（engine 不注册该路由）";
            }
        }
        if (registered && TYPE_BACKEND.equals(route.getRouteType())) {
            if (isBlank(route.getUpstreamUrl())) {
                registered = false;
                note = "BACKEND 路由缺上游 upstream_url（engine 不注册该路由）";
            } else {
                try {
                    URI.create(route.getUpstreamUrl().trim());
                } catch (IllegalArgumentException e) {
                    registered = false;
                    note = "BACKEND 路由上游非法 '" + route.getUpstreamUrl() + "'（engine 不注册该路由）";
                }
            }
        }
        if (registered && !TYPE_BACKEND.equals(route.getRouteType()) && !TYPE_DISPATCH.equals(route.getRouteType())) {
            registered = false;
            note = "未知路由类型 " + route.getRouteType() + "（engine 不注册该路由）";
        }
        return new EntryPlan(route, predicates, filters, registered, note, isCandidate);
    }

    // ==================== 逐谓词真值表 ====================

    /** 真值表结果：逐条 items + path 谓词结果 + 有效谓词是否全中（skip 的坏定义串不计入）。 */
    private record TruthTable(List<Map<String, Object>> items, boolean pathMatched, boolean allValidMatched) {
    }

    /**
     * 首项 path 谓词 {@code Path=<path>}（path=null 的路由无此项），其后每个 SCG
     * 定义串用 {@code buildPredicate(单条)} 构造并对模拟 exchange 求值（<b>不用</b>
     * buildPredicates 聚合——聚合拿不到逐条真值）。坏定义串不参与 AND（引擎
     * fail-open 跳过）；已知名坏参恒不匹配且<b>参与</b> AND（与引擎一致）。
     */
    private TruthTable predicateTruth(EntryPlan plan, ServerWebExchange exchange) {
        List<Map<String, Object>> items = new ArrayList<>();
        boolean pathMatched = true;
        boolean allValidMatched = true;

        Route route = plan.route();
        if (!isBlank(route.getPath())) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("definition", "Path=" + route.getPath());
            boolean hit = false;
            try {
                hit = RoutePathMatcher.parsePattern(route.getPath())
                        .matches(exchange.getRequest().getPath().pathWithinApplication());
                item.put("matched", hit);
                item.put("status", "OK");
            } catch (Exception e) {
                item.put("matched", false);
                item.put("status", "INVALID");
                item.put("note", "非法 path pattern：" + e.getMessage() + "（引擎不注册该路由）");
            }
            pathMatched = hit;
            if (!hit) {
                allValidMatched = false;
            }
            items.add(item);
        }

        for (String definition : plan.predicates()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("definition", definition);
            ScgDefinitionCheck check = predicateSupport.check(definition);
            if (check.status() == ScgDefinitionCheck.Status.OK) {
                String failure = null;
                Boolean hit = null;
                try {
                    hit = Mono.from(predicateSupport.buildPredicate(definition).apply(exchange))
                            .block(EVAL_TIMEOUT);
                } catch (Exception e) {
                    failure = e.getMessage();
                }
                boolean matched = hit != null && hit;
                item.put("matched", matched);
                item.put("status", "OK");
                if (hit == null) {
                    item.put("note", "谓词求值" + (failure != null ? "异常：" + failure : "超时")
                            + "（按不命中处理）");
                }
                if (!matched) {
                    allValidMatched = false;
                }
            } else if (check.status() == ScgDefinitionCheck.Status.UNKNOWN) {
                // 引擎 fail-open 跳过：不参与 AND，其余谓词照常生效
                item.put("matched", false);
                item.put("status", "INVALID");
                item.put("note", describeCheck(check) + "；引擎跳过（fail-open）：不参与 AND，其余谓词照常生效");
            } else {
                // 已知名坏参 → 引擎装 neverMatch：参与 AND → 整条路由不可命中
                item.put("matched", false);
                item.put("status", "INVALID");
                item.put("note", describeCheck(check) + "；已知谓词参数坏 → 恒不匹配（参与 AND，整条路由不可命中）");
                allValidMatched = false;
            }
            items.add(item);
        }
        return new TruthTable(items, pathMatched, allValidMatched);
    }

    private static String describeCheck(ScgDefinitionCheck check) {
        if (check.message() == null || check.message().isBlank()) {
            return "定义串非法";
        }
        return check.message() + (check.suggestion() == null ? "" : "（最接近的支持名：" + check.suggestion() + "）");
    }

    // ==================== 转发预览 ====================

    /** 行内单元：定义串 + 其装配产物（未知名 → null，引擎 buildFilters 同为跳过）。 */
    private record FilterUnit(String definition, GatewayFilter filter) {
    }

    /**
     * 转发预览（赢家为已注册 BACKEND 时）：SCG 过滤器链按行序对模拟 exchange 执行，
     * 链尾计算转发地址——镜像 SCG {@code RouteToRequestUrlFilter}（request URI 换
     * 上游 scheme/host/port，path/query 用过滤器改写后的形态）：
     * <pre>
     * URI requestUrl = exchange.getRequest().getURI();
     * boolean encoded = ServerWebExchangeUtils.containsEncodedParts(requestUrl);
     * URI uri = route.getUri();  // hasAnotherScheme → schemePrefix + schemeSpecificPart
     * URI mergedUrl = UriComponentsBuilder.fromUri(requestUrl)
     *         .scheme(uri.getScheme()).host(uri.getHost()).port(uri.getPort())
     *         .build(encoded).toUri();
     * </pre>
     * 终止态：RedirectTo（3xx + Location + setComplete）与恒不放行 DenyFilter（503）
     * 不调 chain → 链止于此；SetStatus 在 SCG 4.3.1 是 {@code chain.filter().then(set status)}
     * ——不终止（链尾可达），状态在链完成后写入响应。
     */
    private Map<String, Object> forwardPreview(EntryPlan plan, SimulatedServerWebExchange start) {
        String routeId = plan.route().getId() != null ? String.valueOf(plan.route().getId()) : "candidate";
        List<FilterUnit> units = new ArrayList<>();
        for (String definition : plan.filters()) {
            GatewayFilter filter = null;
            try {
                filter = filterSupport.buildFilter(definition, routeId);
            } catch (Exception e) {
                // 未知名/无法解析 → 引擎 buildFilters 同口径跳过（fail-open + WARN 已由支持类打）
                log.debug("forward preview skips filter '{}': {}", definition, e.getMessage());
            }
            units.add(new FilterUnit(definition, filter));
        }

        int n = units.size();
        boolean[] executed = new boolean[n];
        boolean[] chainInvoked = new boolean[n];
        AtomicReference<ServerWebExchange> last = new AtomicReference<>(start);

        GatewayFilterChain[] chains = new GatewayFilterChain[n + 1];
        chains[n] = exchange -> {
            last.set(exchange);
            return Mono.empty();
        };
        for (int i = n - 1; i >= 0; i--) {
            final GatewayFilter filter = units.get(i).filter();
            final GatewayFilterChain next = chains[i + 1];
            final int index = i;
            chains[i] = exchange -> {
                executed[index] = true;
                last.set(exchange);
                return filter.filter(exchange, inner -> {
                    chainInvoked[index] = true;
                    return next.filter(inner);
                });
            };
        }

        String chainError = null;
        if (n > 0) {
            try {
                chains[0].filter(start).block(EVAL_TIMEOUT);
            } catch (Exception e) {
                chainError = rootMessage(e);
            }
        }

        Map<String, Object> preview = new LinkedHashMap<>();
        List<String> applied = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        int terminator = -1;
        for (int i = 0; i < n; i++) {
            if (executed[i] && !chainInvoked[i]) {
                terminator = i;
                break;
            }
        }
        // applied = 实际执行过的；skipped = 未执行的（终止之后的 + 装配期被引擎跳过的未知名）
        for (int i = 0; i < n; i++) {
            if (executed[i]) {
                applied.add(units.get(i).definition());
            } else {
                skipped.add(units.get(i).definition());
            }
        }

        if (terminator >= 0) {
            preview.put("target_url", null);
            preview.put("terminated_by", filterName(units.get(terminator).definition()));
        } else {
            // 无终止：链尾（或空过滤器链 → 请求原样）按 RouteToRequestUrlFilter 语义合并
            preview.put("target_url", mergedForwardUrl(plan, last.get()));
        }
        if (chainError != null) {
            preview.put("note", "过滤器链执行异常：" + chainError + "（其后过滤器按未执行处理）");
        }
        HttpStatusCode status = start.getResponse().getStatusCode();
        if (status != null) {
            preview.put("status", status.value());
        }
        String location = start.getResponse().getHeaders().getFirst("Location");
        if (location != null) {
            preview.put("location", location);
        }
        preview.put("applied_filters", applied);
        preview.put("skipped_filters", skipped);
        return preview;
    }

    /** RouteToRequestUrlFilter 的转发地址镜像（逐字语义，见方法 javadoc）。 */
    private static String mergedForwardUrl(EntryPlan plan, ServerWebExchange current) {
        URI requestUrl = current.getRequest().getURI();
        boolean encoded = org.springframework.cloud.gateway.support.ServerWebExchangeUtils
                .containsEncodedParts(requestUrl);
        URI upstream;
        try {
            upstream = URI.create(plan.route().getUpstreamUrl().trim());
        } catch (IllegalArgumentException e) {
            return null;
        }
        if (hasAnotherScheme(upstream)) {
            upstream = URI.create(upstream.getSchemeSpecificPart());
        }
        if ("lb".equalsIgnoreCase(upstream.getScheme()) && upstream.getHost() == null) {
            // SCG 同款：IllegalStateException("Unable to find instance for ...") → 不转发
            return null;
        }
        URI merged = UriComponentsBuilder.fromUri(requestUrl)
                .scheme(upstream.getScheme())
                .host(upstream.getHost())
                .port(upstream.getPort())
                .build(encoded)
                .toUri();
        return merged.toString();
    }

    /** 与 SCG {@code RouteToRequestUrlFilter#hasAnotherScheme} 逐字同判定。 */
    private static boolean hasAnotherScheme(URI uri) {
        return SCHEME_PATTERN.matcher(uri.getSchemeSpecificPart()).matches()
                && uri.getHost() == null
                && uri.getRawPath() == null;
    }

    /** 定义串的过滤器名（FilterDefinition 解析失败回落 recoverName）。 */
    private static String filterName(String definition) {
        try {
            String name = new FilterDefinition(definition).getName();
            return name == null ? definition : name.trim();
        } catch (RuntimeException e) {
            return ScgRoutePredicateSupport.recoverName(definition == null ? "" : definition.trim());
        }
    }

    private static String rootMessage(Throwable throwable) {
        Throwable current = throwable;
        while (current.getCause() != null && current.getCause() != current) { // NOPMD CompareObjectsWithEquals cause 链防环 guard（引用同一性）
            current = current.getCause();
        }
        return current.getMessage() == null ? current.getClass().getSimpleName() : current.getMessage();
    }

    // ==================== evaluated 条目与汇总 ====================

    private Map<String, Object> evaluatedItem(EntryPlan plan, TruthTable truth, boolean winner, String requestPath) {
        Route route = plan.route();
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("route_id", route.getId() != null ? String.valueOf(route.getId()) : null);
        item.put("route_name", route.getRouteName());
        item.put("route_type", route.getRouteType());
        if (plan.candidate()) {
            item.put("candidate", true);
        }
        item.put("registered", plan.registered());
        if (!plan.registered()) {
            item.put("note", plan.note());
        }
        // matched = 实际接住请求（engine 取顺序第一个命中者），path_matched 仅 path 谓词结果
        item.put("matched", winner);
        item.put("path_matched", truth.pathMatched());
        item.put("predicates", truth.items());
        item.put("filters", plan.filters());
        item.put("reason", reasonOf(plan, truth, winner, requestPath));
        return item;
    }

    private String reasonOf(EntryPlan plan, TruthTable truth, boolean winner, String requestPath) {
        Route route = plan.route();
        if (!plan.registered()) {
            return plan.note();
        }
        if (!isBlank(route.getPath()) && !truth.pathMatched()) {
            return "path 不匹配：路由 " + route.getPath() + " vs 请求 " + requestPath;
        }
        if (!truth.allValidMatched()) {
            return "path" + (isBlank(route.getPath()) ? "" : " 匹配")
                    + "但路由级 SCG 谓词未全命中（engine AND 链不中）";
        }
        if (winner) {
            return "path 匹配且排序最前（命中）";
        }
        return "path 匹配但已被更早路由命中（engine 取顺序第一个）";
    }

    private Map<String, Object> routeSummary(Route route, boolean candidate) {
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("id", route.getId() != null ? String.valueOf(route.getId()) : null);
        summary.put("route_name", route.getRouteName());
        summary.put("route_type", route.getRouteType());
        summary.put("path", route.getPath());
        summary.put("upstream_url", route.getUpstreamUrl());
        if (candidate) {
            summary.put("candidate", true);
            // parent_route_id 只回显（候选是分发子路由的草稿时定位用，不参与本票求值）
            summary.put("parent_route_id",
                    route.getParentRouteId() != null ? String.valueOf(route.getParentRouteId()) : null);
        }
        return summary;
    }

    /** 候选 DISPATCH 的空 dispatch 段（无 DB 条件可求值；分发子路由不在本票范围）。 */
    private Map<String, Object> emptyDispatch() {
        Map<String, Object> dispatch = new LinkedHashMap<>();
        dispatch.put("conditions", List.of());
        dispatch.put("weight_candidates", List.of());
        dispatch.put("resolved_target", null);
        return dispatch;
    }

    /**
     * 与 DynamicRouteLocator.getOrder 同序：DISPATCH（-1e6+sort）在前，BACKEND 按 sort；
     * sort_order 相同时按 id 升序兜底（S12-2：结果不依赖 DB 返回顺序）。
     */
    private List<Route> orderedPublishedRoutes() {
        List<Route> routes = new ArrayList<>(routeService.listRoutes(null, "PUBLISHED", null));
        routes.sort(Comparator.comparingInt(this::routeOrder)
                .thenComparing(route -> route.getId() != null ? route.getId() : Long.MAX_VALUE));
        return routes;
    }

    private int routeOrder(Route route) {
        int sortOrder = route.getSortOrder() != null ? route.getSortOrder() : 0;
        if (!TYPE_DISPATCH.equals(route.getRouteType())) {
            return sortOrder;
        }
        if (route.getParentRouteId() != null) {
            return DISPATCH_ORDER_BASE + 500_000 + sortOrder;
        }
        String h = route.getHost() != null ? route.getHost().trim() : "";
        boolean explicitHost = !h.isEmpty() && !"*".equals(h);
        if (explicitHost) {
            return DISPATCH_ORDER_BASE + sortOrder;
        }
        String p = route.getPath() != null ? route.getPath().trim() : "";
        boolean catchAll = p.isEmpty() || "/**".equals(p);
        return DISPATCH_ORDER_BASE + (catchAll ? 200_000 : 100_000) + sortOrder;
    }

    /** 与 DynamicRouteLocator#resolveEffectiveHost 同口径：自身或祖先链上的非 * host。 */
    private static String resolveEffectiveHost(Route route, Map<Long, Route> routeById) {
        if (route == null) {
            return null;
        }
        if (route.getHost() != null && !route.getHost().isBlank()) {
            String h = route.getHost().trim();
            return "*".equals(h) ? null : h;
        }
        if (routeById == null || routeById.isEmpty()) {
            return null;
        }
        java.util.Set<Long> seen = new java.util.HashSet<>();
        Long parentId = route.getParentRouteId();
        while (parentId != null && seen.add(parentId)) {
            Route parent = routeById.get(parentId);
            if (parent == null) {
                break;
            }
            if (parent.getHost() != null && !parent.getHost().isBlank()) {
                String h = parent.getHost().trim();
                return "*".equals(h) ? null : h;
            }
            parentId = parent.getParentRouteId();
        }
        return null;
    }

    // ==================== DISPATCH 条件求值（引擎 matcher 委托） ====================

    /**
     * DISPATCH 条件求值 trace：priority 升序逐条求值，命中即锁定目标（与
     * RouteDispatcher「首个匹配且目标可解析者胜出」一致）；WEIGHT 仅列候选。
     * 求值语义委托引擎 {@code RouteConditionMatcher}（对模拟 exchange 现场求值，
     * 与数据面同一份实现）；BODY/GROOVY/COOKIE 维持 Trace-lite 跳过；
     * REMOTE_ADDR 有 remote_address 输入时现场求值，缺失仍标记跳过。
     *
     * <p>返回 trace 段 + 解析到的目标子路由（S14-B4：插件装配段需要同一条
     * 解析结论，避免二次求值；targetRoute 为 null = 引擎将 404）。</p>
     */
    private record DispatchResolution(Map<String, Object> section, Route targetRoute, List<Route> hops) {
    }

    private DispatchResolution resolveDispatch(Route dispatchRoute, SimulatedServerWebExchange exchange,
                                               String remoteAddress) {
        List<Route> allPublished = routeService.listRoutes(null, "PUBLISHED", null);
        Map<Long, Route> publishedMap = new LinkedHashMap<>();
        for (Route route : allPublished) {
            publishedMap.put(route.getId(), route);
        }
        // S17-U2 S-5：目标名取全量路由表（含草稿）——草稿目标此前 target_route_name
        // 恒 null（前端预览显「—」）；target_resolvable 仍按已发布表判定（草稿在引擎
        // 不可解析 → false，与 S17-B2 的真实 502/50202 同口径）。
        Map<Long, String> nameById = new LinkedHashMap<>();
        for (Route route : routeService.listRoutes(null, null, null)) {
            if (route.getId() != null) {
                nameById.put(route.getId(), route.getRouteName());
            }
        }

        List<Map<String, Object>> trace = new ArrayList<>();
        List<Map<String, Object>> weightCandidates = new ArrayList<>();
        List<Route> hops = new ArrayList<>();
        java.util.Set<Long> visited = new java.util.HashSet<>();
        if (dispatchRoute.getId() != null) {
            visited.add(dispatchRoute.getId());
        }

        resolveDispatchRecursive(dispatchRoute, exchange, remoteAddress, publishedMap, nameById,
                visited, 0, trace, weightCandidates, hops);

        Route resolvedTargetRoute = hops.isEmpty() ? null : hops.get(hops.size() - 1);
        Map<String, Object> resolvedTarget = resolvedTargetRoute != null
                ? routeSummary(resolvedTargetRoute, false)
                : null;

        Map<String, Object> dispatch = new LinkedHashMap<>();
        dispatch.put("conditions", trace);
        dispatch.put("weight_candidates", weightCandidates);
        dispatch.put("resolved_target", resolvedTarget);
        return new DispatchResolution(dispatch, resolvedTargetRoute, hops);
    }

    /**
     * 递归求值多跳 DISPATCH 分发链（DEF-05）：命中目标仍为 DISPATCH 时继续求值其条件，
     * 与数据面语义对齐；含 {@code visited} 环保护与 {@link GatewayConstants#MAX_DISPATCH_DEPTH} 上限。
     */
    private void resolveDispatchRecursive(Route dispatchRoute,
                                          SimulatedServerWebExchange exchange,
                                          String remoteAddress,
                                          Map<Long, Route> publishedMap,
                                          Map<Long, String> nameById,
                                          java.util.Set<Long> visited,
                                          int depth,
                                          List<Map<String, Object>> trace,
                                          List<Map<String, Object>> weightCandidates,
                                          List<Route> hops) {
        List<RouteCondition> conditions = conditionMapper.selectList(
                new LambdaQueryWrapper<RouteCondition>()
                        .eq(RouteCondition::getRouteId, dispatchRoute.getId())
                        .orderByAsc(RouteCondition::getPriority));

        Route hopTarget = null;
        for (RouteCondition condition : conditions) {
            if ("WEIGHT".equals(condition.getConditionType())) {
                Map<String, Object> candidate = conditionItem(condition, false,
                        "WEIGHT 非请求谓词（加权随机通道，Trace-lite 不掷点）");
                candidate.put("weight", condition.getConditionKey());
                weightCandidates.add(candidate);
                continue;
            }
            Evaluation evaluation = evaluateCondition(condition, exchange, remoteAddress);
            Map<String, Object> item = conditionItem(condition, evaluation.matched(), evaluation.reason());
            Long targetId = condition.getTargetRouteId();
            Route target = targetId == null ? null : publishedMap.get(targetId);
            item.put("target_route_id", targetId != null ? String.valueOf(targetId) : null);
            item.put("target_route_name", targetId != null
                    ? nameById.getOrDefault(targetId, target != null ? target.getRouteName() : null)
                    : null);
            item.put("target_resolvable", target != null);
            if (evaluation.matched() && hopTarget == null) {
                if (target == null) {
                    // S17-B2 后引擎真实出口：条件命中的未注册目标 → 502/50202（不再
                    // continue 到低优先级分支），预览 reason 与真实错误同口径。
                    item.put("reason", evaluation.reason() + "，但目标路由缺失/未发布（实际会 502/50202）");
                } else {
                    hopTarget = target;
                }
            }
            trace.add(item);
        }

        if (hopTarget != null) {
            hops.add(hopTarget);
            if (TYPE_DISPATCH.equals(hopTarget.getRouteType())
                    && depth + 1 < GatewayConstants.MAX_DISPATCH_DEPTH
                    && (hopTarget.getId() == null || visited.add(hopTarget.getId()))) {
                resolveDispatchRecursive(hopTarget, exchange, remoteAddress, publishedMap, nameById,
                        visited, depth + 1, trace, weightCandidates, hops);
            }
        }
    }

    private Map<String, Object> conditionItem(RouteCondition condition, boolean matched, String reason) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("condition_type", condition.getConditionType());
        item.put("operator", condition.getOperator());
        item.put("condition_key", condition.getConditionKey());
        item.put("condition_value", condition.getConditionValue());
        item.put("priority", condition.getPriority());
        item.put("matched", matched);
        item.put("reason", reason);
        return item;
    }

    /**
     * 求值语义委托引擎 {@code RouteConditionMatcher#match}（与数据面同一份实现）。
     * BODY/GROOVY/COOKIE 需要模拟没有的输入，在调引擎前即跳过（<b>绝不把用户
     * Groovy 脚本拿到管理 JVM 执行</b>）；REMOTE_ADDR 缺失输入仍标记跳过，
     * 有 remote_address 时现场 CIDR 判定。
     */
    private Evaluation evaluateCondition(RouteCondition condition, ServerWebExchange exchange,
                                         String remoteAddress) {
        String type = condition.getConditionType();
        switch (type) {
            case "BODY":
                return new Evaluation(false, "BODY 条件需真实请求体（Trace-lite 不模拟 body，跳过求值）");
            case "GROOVY":
                return new Evaluation(false, "GROOVY 条件需真实请求上下文（Trace-lite 不执行脚本，跳过求值）");
            case "COOKIE":
                return new Evaluation(false,
                        "COOKIE 条件需结构化 Cookie 输入（模拟请求模型无 cookie 字段，Trace-lite 跳过求值）");
            case "REMOTE_ADDR":
                if (remoteAddress == null || remoteAddress.isBlank()) {
                    return new Evaluation(false,
                            "REMOTE_ADDR 条件需客户端地址输入（模拟请求模型无 remoteAddress 字段，Trace-lite 跳过求值）");
                }
                break;
            default:
                break;
        }
        boolean hit;
        try {
            hit = conditionMatcher.match(exchange, condition);
        } catch (Exception e) {
            return new Evaluation(false, "条件求值异常：" + rootMessage(e) + "（按不命中处理）");
        }
        String detail = switch (type) {
            case "HOST" -> {
                String host = exchange.getRequest().getHeaders().getFirst("Host");
                yield "Host 头实际值=" + (host == null ? null : host.trim().toLowerCase(Locale.ROOT))
                        + "，未命中 pattern=" + condition.getConditionValue()
                        + "（engine 口径：Host 头/条件值缺失判 false，不回落 remote address）";
            }
            case "REMOTE_ADDR" ->
                    "engine RouteConditionMatcher 现场求值：remote_address=" + remoteAddress
                            + " vs " + condition.getConditionValue() + "（CIDR）→ " + (hit ? "命中" : "不命中");
            default -> "engine RouteConditionMatcher 现场求值：type=" + type
                    + ", key=" + condition.getConditionKey()
                    + ", value=" + condition.getConditionValue() + " → " + (hit ? "命中" : "不命中");
        };
        return new Evaluation(hit, detail);
    }

    // ==================== 候选草稿与插件装配 ====================

    /** 候选草稿 → 顶层 Route（status=PUBLISHED 语义：用户问「若发布，会归它吗」）。 */
    private Route toCandidateRoute(Candidate candidate) {
        if (candidate == null) {
            return null;
        }
        Route.RouteBuilder builder = Route.builder()
                .id(candidate.routeId())
                .routeName(isBlank(candidate.routeName()) ? "候选草稿" : candidate.routeName())
                .routeType(isBlank(candidate.routeType()) ? TYPE_BACKEND : candidate.routeType())
                .path(isBlank(candidate.path()) ? null : candidate.path())
                .upstreamUrl(isBlank(candidate.upstreamUrl()) ? null : candidate.upstreamUrl())
                .status("PUBLISHED")
                .sortOrder(candidate.order() == null ? Integer.valueOf(0) : candidate.order());
        if (!isBlank(candidate.parentRouteId())) {
            try {
                builder.parentRouteId(Long.valueOf(candidate.parentRouteId().trim()));
            } catch (NumberFormatException e) {
                // parent_route_id 只回显，非法值不阻断模拟
            }
        }
        Route route = builder.build();
        route.setPredicates(candidate.predicates() == null ? List.of() : candidate.predicates());
        route.setFilters(candidate.filters() == null ? List.of() : candidate.filters());
        return route;
    }

    /**
     * 链路装配预览结果（S24-B3）：plugins 单链 + overridden（被覆盖的共享段位置）。
     *
     * @param plugins   单链有序列表（共享段未被覆盖项在前、路由段在后）
     * @param overridden 被路由段同名定义覆盖掉的共享段位置（plugin-chain 同形状：
     *                   {@code plugin_id/plugin_name/binding_id/sort_order}）
     */
    private record ChainPreview(List<Map<String, Object>> plugins,
                                List<Map<String, Object>> overridden,
                                Route bindingRoute,
                                List<RoutePluginBinding> routeBindings) {
    }

    /**
     * 插件链装配预览（S24-B3 与引擎 {@code PluginExecutionFilter#compose} 同口径的
     * <b>单链有序列表</b>，外→内序）：共享段位置（listPlacements：位置序、悬空已剔，
     * 只取 ENABLED 定义）在前，路由段位置（绑定 sort_order 升序、同值 binding id
     * 升序）在后，终点是转发。
     *
     * <ul>
     *   <li>BACKEND 赢家 → 绑定段 = 自身的路由级绑定；</li>
     *   <li>DISPATCH 赢家 → 引擎把 {@code ROUTE_ID_KEY} 置为<b>解析到的目标子路由</b>
     *       id（DispatchRoutingFilter#forward），插件链只装该子路由的绑定；未解析出
     *       目标时引擎 404、插件链不执行 → 绑定段为空；</li>
     *   <li>S24-B3 覆盖规则（与 plugin-chain / 引擎 composeChain 同口径）：匹配路由的
     *       路由段里有同名定义 → 共享段项不出现、列进顶层 overridden；DISPATCH 取
     *       目标子路由的路由段（与绑定段同一路由）。</li>
     * </ul>
     *
     * <p>项内字段：共享段 = {@code id/plugin_name/plugin_id/plugin_type/plugin_status/
     * sort_order(位置的)/binding_id/binding_config/effective_config/stages}，绑定行 =
     * {@code plugin_id/plugin_name/plugin_type/plugin_status/sort_order/binding_config/
     * effective_config/bound_route_id/bound_route_name/stages}；{@code stages} 内置类型
     * → 目录口径（{@link BuiltinPluginTypeRegistry}），JAR / Groovy / GROUP 等自定义
     * → 空数组（前端不画阶段徽章）。候选草稿无绑定 → 绑定段为空。</p>
     */
    private ChainPreview collectPlugins(Route matched, boolean candidate, Route dispatchTarget) {
        List<Map<String, Object>> chain = new ArrayList<>();
        List<Map<String, Object>> overridden = new ArrayList<>();
        // 覆盖判定与绑定段同一路由：BACKEND = 匹配路由；DISPATCH = 解析目标子路由；
        // 候选草稿无路由段 → 无覆盖
        Route bindingRoute = null;
        if (matched != null && !candidate && matched.getId() != null) {
            bindingRoute = TYPE_DISPATCH.equals(matched.getRouteType()) ? dispatchTarget : matched;
        }
        List<RoutePluginBinding> routeBindings = bindingRoute == null ? List.of()
                : bindingMapper.selectList(new LambdaQueryWrapper<RoutePluginBinding>()
                        .eq(RoutePluginBinding::getRouteId, bindingRoute.getId())
                        .orderByAsc(RoutePluginBinding::getSortOrder)
                        .orderByAsc(RoutePluginBinding::getId));
        java.util.Set<Long> routeSegmentDefinitionIds = new java.util.HashSet<>();
        for (RoutePluginBinding binding : routeBindings) {
            if (binding.getPluginId() != null) {
                routeSegmentDefinitionIds.add(binding.getPluginId());
            }
        }
        // 共享段在前（执行的外→内序：listPlacements 已按位置序给出，悬空已剔）
        for (SharedChainService.SharedPlacement placement : sharedChainService.listPlacements()) {
            Plugin plugin = placement.definition();
            if (!"ENABLED".equals(plugin.getStatus())) {
                continue; // DISABLED 定义不进链（与引擎装配一致）
            }
            if (routeSegmentDefinitionIds.contains(plugin.getId())) {
                // 被本路由覆盖：共享段项不出现，列进 overridden（按共享段序）
                RoutePluginBinding position = placement.position();
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("plugin_id", String.valueOf(plugin.getId()));
                item.put("plugin_name", plugin.getPluginName());
                item.put("binding_id", String.valueOf(position.getId()));
                item.put("sort_order", position.getSortOrder());
                overridden.add(item);
                continue;
            }
            RoutePluginBinding position = placement.position();
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", String.valueOf(plugin.getId()));
            item.put("plugin_name", plugin.getPluginName());
            item.put("plugin_id", plugin.getPluginId());
            item.put("plugin_type", plugin.getPluginType());
            item.put("plugin_status", plugin.getStatus());
            item.put("sort_order", position.getSortOrder());
            item.put("binding_id", String.valueOf(position.getId()));
            String bindingConfig = position.getBindingConfig() != null ? position.getBindingConfig() : "{}";
            item.put("binding_config", bindingConfig);
            item.put("effective_config",
                    fun.commons.gateway4j.engine.plugin.chain.EffectiveConfigs.merge(
                            plugin.getConfig(), position.getBindingConfig()));
            item.put("stages", stagesOf(plugin));
            chain.add(item);
        }
        // 路由绑定行在后（含 DISPATCH 解析目标子路由的绑定）
        for (RoutePluginBinding binding : routeBindings) {
            appendRouteBinding(bindingRoute, binding, chain);
        }
        return new ChainPreview(chain, overridden, bindingRoute, routeBindings);
    }

    private void appendRouteBinding(Route route, RoutePluginBinding binding, List<Map<String, Object>> out) {
        Plugin plugin = binding.getPluginId() == null ? null
                : pluginService.getById(binding.getPluginId());
        // S24-B2a：任何绑定都是合法路由段位置；S24-B3：行新增 effective_config
        //（= 定义 config ‖ binding_config 浅合并；定义悬空时退化为位置覆盖配置）
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("plugin_id", binding.getPluginId() != null ? String.valueOf(binding.getPluginId()) : null);
        item.put("plugin_name", plugin != null ? plugin.getPluginName() : null);
        item.put("plugin_type", plugin != null ? plugin.getPluginType() : null);
        item.put("plugin_status", plugin != null ? plugin.getStatus() : null);
        item.put("sort_order", binding.getSortOrder());
        item.put("binding_config", binding.getBindingConfig());
        item.put("effective_config", fun.commons.gateway4j.engine.plugin.chain.EffectiveConfigs.merge(
                plugin != null ? plugin.getConfig() : null, binding.getBindingConfig()));
        item.put("bound_route_id", String.valueOf(route.getId()));
        item.put("bound_route_name", route.getRouteName());
        item.put("stages", stagesOf(plugin));
        out.add(item);
    }

    /**
     * 链路项的阶段（S23-B4b）：内置类型 → 目录 {@code stages}（插件在哪一段产生效果，
     * 链页徽章用）；JAR / Groovy / GROUP 等自定义，或内置行 plugin_id 不在目录（历史
     * 遗留行 / 目录未收录）→ 空数组（前端不显示徽章）。S23-B6 起口径收口在
     * {@link BuiltinPluginTypeRegistry#stagesOf}（plugin-chain / 路由树节点同源）。
     */
    private List<String> stagesOf(Plugin plugin) {
        return builtinPluginTypeRegistry.stagesOf(plugin);
    }

    // ==================== Full Dry-Run Trace（matched_chain / url_transform / plugin_trace） ====================

    /**
     * 解析命中路由的完整层级链（domain -> path -> service）：
     * 沿 {@code parentRouteId} 向上回溯祖先路由（含环保护），再拼入 {@code matched}
     * 与 DISPATCH 逐跳解析出的 {@code dispatchHops}。
     */
    private List<Route> resolveMatchedRouteChain(Route matched, List<Route> dispatchHops,
                                                 List<Route> published) {
        if (matched == null) {
            return List.of();
        }
        Map<Long, Route> byId = new LinkedHashMap<>();
        for (Route r : published) {
            if (r != null && r.getId() != null) {
                byId.put(r.getId(), r);
            }
        }
        List<Route> ancestors = new ArrayList<>();
        java.util.Set<Long> visited = new java.util.HashSet<>();
        if (matched.getId() != null) {
            visited.add(matched.getId());
        }
        Long parentId = matched.getParentRouteId();
        int guard = 0;
        while (parentId != null && !visited.contains(parentId) && guard++ < 16) {
            visited.add(parentId);
            Route parent = byId.get(parentId);
            if (parent == null) {
                parent = routeService.getById(parentId);
            }
            if (parent == null) {
                break;
            }
            ancestors.add(parent);
            parentId = parent.getParentRouteId();
        }
        java.util.Collections.reverse(ancestors);

        List<Route> chain = new ArrayList<>(ancestors);
        chain.add(matched);
        if (dispatchHops != null) {
            for (Route hop : dispatchHops) {
                if (hop != null && (hop.getId() == null || visited.add(hop.getId()))) {
                    chain.add(hop);
                }
            }
        }
        return chain;
    }

    /** 构造 matched_chain：gateway -> domain -> path -> service。 */
    private List<Map<String, Object>> buildMatchedChain(List<Route> routeChain,
                                                        ServerWebExchange exchange,
                                                        String requestPath) {
        if (routeChain.isEmpty()) {
            return List.of();
        }
        List<Map<String, Object>> nodes = new ArrayList<>(routeChain.size() + 1);
        String hostHeader = exchange.getRequest().getHeaders().getFirst("Host");
        Map<String, Object> gw = new LinkedHashMap<>();
        gw.put("id", "gateway");
        gw.put("route_name", "Gateway");
        gw.put("route_type", "GATEWAY");
        gw.put("host", (hostHeader == null || hostHeader.isBlank()) ? null : hostHeader.trim());
        gw.put("path", requestPath);
        gw.put("upstream_url", null);
        nodes.add(gw);

        for (Route r : routeChain) {
            Map<String, Object> node = new LinkedHashMap<>();
            node.put("id", r.getId() != null ? String.valueOf(r.getId()) : "candidate");
            node.put("route_name", r.getRouteName());
            node.put("route_type", r.getRouteType());
            node.put("host", r.getHost());
            node.put("path", r.getPath());
            node.put("upstream_url", r.getUpstreamUrl());
            nodes.add(node);
        }
        return nodes;
    }

    /**
     * 构造 url_transform：沿命中链路顺序评估 StripPrefix / PrefixPath / RewritePath / SetPath，
     * 输出 original_path、rewritten_path、applied_filters 与 final_upstream_url。
     */
    private Map<String, Object> buildUrlTransform(List<Route> routeChain,
                                                  Route candidateRoute,
                                                  Map<Long, RouteScgService.ScgDefinitions> definitions,
                                                  String originalPath,
                                                  ServerWebExchange exchange) {
        String currentPath = originalPath;
        List<String> appliedFilters = new ArrayList<>();
        String effectiveUpstream = null;

        for (Route r : routeChain) {
            if (!isBlank(r.getUpstreamUrl())) {
                effectiveUpstream = r.getUpstreamUrl().trim();
            }
            List<String> routeFilters;
            if (candidateRoute == r) { // NOPMD CompareObjectsWithEquals 候选同一性判断
                routeFilters = r.getFilters() == null ? List.of() : r.getFilters();
            } else if (r.getId() != null) {
                routeFilters = definitions.getOrDefault(r.getId(), RouteScgService.ScgDefinitions.EMPTY).filters();
            } else {
                routeFilters = List.of();
            }
            for (String def : routeFilters) {
                if (isBlank(def)) {
                    continue;
                }
                String transformed = applyPathFilter(currentPath, def);
                if (transformed != null) {
                    currentPath = transformed;
                    appliedFilters.add(def);
                }
            }
        }

        String finalUpstreamUrl = null;
        if (effectiveUpstream != null) {
            String base = effectiveUpstream.endsWith("/")
                    ? effectiveUpstream.substring(0, effectiveUpstream.length() - 1)
                    : effectiveUpstream;
            String normalizedRewritten = currentPath.startsWith("/") ? currentPath : "/" + currentPath;
            String rawQuery = exchange.getRequest().getURI().getRawQuery();
            finalUpstreamUrl = base + normalizedRewritten
                    + (rawQuery != null && !rawQuery.isBlank() ? "?" + rawQuery : "");
        }

        Map<String, Object> transform = new LinkedHashMap<>();
        transform.put("original_path", originalPath);
        transform.put("rewritten_path", currentPath);
        transform.put("applied_filters", appliedFilters);
        transform.put("final_upstream_url", finalUpstreamUrl);
        return transform;
    }

    /**
     * 评估单条路径改写过滤器（StripPrefix / PrefixPath / RewritePath / SetPath）；
     * 非路径改写过滤器或参数无效返回 null（不计入 applied_filters）。
     */
    static String applyPathFilter(String currentPath, String definition) {
        FilterDefinition fd;
        try {
            fd = new FilterDefinition(definition.trim());
        } catch (RuntimeException e) {
            return null;
        }
        String name = fd.getName();
        if (name == null) {
            return null;
        }
        Map<String, String> args = fd.getArgs() == null ? Map.of() : fd.getArgs();
        return switch (name) {
            case "StripPrefix" -> {
                String rawParts = args.getOrDefault("parts", args.get("_genkey_0"));
                if (rawParts == null) {
                    yield null;
                }
                int parts;
                try {
                    parts = Integer.parseInt(rawParts.trim());
                } catch (NumberFormatException e) {
                    yield null;
                }
                if (parts <= 0) {
                    yield currentPath;
                }
                String[] segments = org.springframework.util.StringUtils.tokenizeToStringArray(currentPath, "/");
                if (parts >= segments.length) {
                    yield "/";
                }
                StringBuilder sb = new StringBuilder();
                for (int i = parts; i < segments.length; i++) {
                    sb.append('/').append(segments[i]);
                }
                if (currentPath.endsWith("/") && sb.length() > 1) {
                    sb.append('/');
                }
                yield sb.isEmpty() ? "/" : sb.toString();
            }
            case "PrefixPath" -> {
                String prefix = args.getOrDefault("prefix", args.get("_genkey_0"));
                if (prefix == null || prefix.isBlank()) {
                    yield null;
                }
                String p = prefix.trim();
                if (!p.startsWith("/")) {
                    p = "/" + p;
                }
                if (p.endsWith("/") && currentPath.startsWith("/")) {
                    p = p.substring(0, p.length() - 1);
                }
                yield p + (currentPath.startsWith("/") ? currentPath : "/" + currentPath);
            }
            case "RewritePath" -> {
                String regexp = args.getOrDefault("regexp", args.get("_genkey_0"));
                String replacement = args.getOrDefault("replacement", args.get("_genkey_1"));
                if (regexp == null || replacement == null) {
                    yield null;
                }
                String normalizedReplacement = replacement.replace("$\\", "$");
                try {
                    yield currentPath.replaceAll(regexp, normalizedReplacement);
                } catch (RuntimeException e) {
                    yield null;
                }
            }
            case "SetPath" -> {
                String template = args.getOrDefault("template", args.get("_genkey_0"));
                if (template == null || template.isBlank()) {
                    yield null;
                }
                String t = template.trim();
                yield t.startsWith("/") ? t : "/" + t;
            }
            default -> null;
        };
    }

    /**
     * 构造 plugin_trace：按 shared -> domain -> path -> service 顺序装配生效插件
     * （后段同 plugin.id 覆盖前段，与 PluginExecutionFilter / TopologyChainService 同口径），
     * 并对模拟 exchange 现场求值每个插件的 bypassRules，给出 EXECUTE / BYPASS 决策与命中规则名。
     */
    private List<Map<String, Object>> buildPluginTrace(List<Route> routeChain,
                                                       Route candidateRoute,
                                                       Route cachedBindingRoute,
                                                       List<RoutePluginBinding> cachedRouteBindings,
                                                       ServerWebExchange exchange) {
        record TraceCandidate(Long pluginDbId, String pluginId, String pluginName,
                              String scope, String routeId, String effectiveConfig) {}

        List<TraceCandidate> ordered = new ArrayList<>();
        Map<Long, Integer> indexByPluginDbId = new LinkedHashMap<>();

        // 1. SHARED 段（仅 ENABLED）
        for (SharedChainService.SharedPlacement placement : sharedChainService.listPlacements()) {
            Plugin plugin = placement.definition();
            if (plugin == null || !"ENABLED".equals(plugin.getStatus())) {
                continue;
            }
            RoutePluginBinding pos = placement.position();
            String effectiveCfg = EffectiveConfigs.merge(plugin.getConfig(),
                    pos != null ? pos.getBindingConfig() : null);
            String pid = !isBlank(plugin.getPluginId()) ? plugin.getPluginId()
                    : (plugin.getId() != null ? String.valueOf(plugin.getId()) : null);
            int idx = ordered.size();
            ordered.add(new TraceCandidate(plugin.getId(), pid, plugin.getPluginName(),
                    "SHARED", null, effectiveCfg));
            if (plugin.getId() != null) {
                indexByPluginDbId.put(plugin.getId(), idx);
            }
        }

        // 2. ROUTE 段：按 domain -> path -> service 顺序（复用 cachedRouteBindings 避免重复查询）
        for (Route r : routeChain) {
            if (r == null || candidateRoute == r || r.getId() == null) { // NOPMD CompareObjectsWithEquals 候选同一性判断
                continue;
            }
            List<RoutePluginBinding> bindings;
            if (cachedBindingRoute != null && r.getId().equals(cachedBindingRoute.getId())) {
                bindings = cachedRouteBindings == null ? List.of() : cachedRouteBindings;
            } else {
                bindings = bindingMapper.selectList(new LambdaQueryWrapper<RoutePluginBinding>()
                        .eq(RoutePluginBinding::getRouteId, r.getId())
                        .orderByAsc(RoutePluginBinding::getSortOrder)
                        .orderByAsc(RoutePluginBinding::getId));
            }
            for (RoutePluginBinding binding : bindings) {
                Plugin plugin = binding.getPluginId() == null ? null : pluginService.getById(binding.getPluginId());
                if (plugin != null && !"ENABLED".equals(plugin.getStatus())) {
                    continue;
                }
                Long dbId = binding.getPluginId();
                // 覆盖前段（SHARED 或祖先路由）的同定义插件
                if (dbId != null && indexByPluginDbId.containsKey(dbId)) {
                    ordered.set(indexByPluginDbId.get(dbId), null);
                }
                String effectiveCfg = EffectiveConfigs.merge(
                        plugin != null ? plugin.getConfig() : null, binding.getBindingConfig());
                String pid = plugin != null && !isBlank(plugin.getPluginId())
                        ? plugin.getPluginId()
                        : (dbId != null ? String.valueOf(dbId) : null);
                int idx = ordered.size();
                ordered.add(new TraceCandidate(dbId, pid,
                        plugin != null ? plugin.getPluginName() : null,
                        "ROUTE", String.valueOf(r.getId()), effectiveCfg));
                if (dbId != null) {
                    indexByPluginDbId.put(dbId, idx);
                }
            }
        }

        // 3. 对每条生效插件求值 bypassRules
        List<Map<String, Object>> trace = new ArrayList<>();
        for (TraceCandidate c : ordered) {
            if (c == null) {
                continue;
            }
            List<BypassRule> rules = RequestBypassEvaluator.parseEnabledRules(c.effectiveConfig());
            java.util.Optional<BypassRule> hit = RequestBypassEvaluator.findMatchingRule(exchange, rules);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("plugin_id", c.pluginId());
            item.put("plugin_name", c.pluginName());
            item.put("scope", c.scope());
            item.put("route_id", c.routeId());
            item.put("decision", hit.isPresent() ? "BYPASS" : "EXECUTE");
            item.put("matched_bypass_rule", hit.map(r -> isBlank(r.getName()) ? "unnamed" : r.getName()).orElse(null));
            trace.add(item);
        }
        return trace;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    /** 条件求值结果（值对象）。 */
    private record Evaluation(boolean matched, String reason) {
    }
}
