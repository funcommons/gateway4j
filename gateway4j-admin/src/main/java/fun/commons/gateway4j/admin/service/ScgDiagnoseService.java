package fun.commons.gateway4j.admin.service;

import fun.commons.gateway4j.engine.route.ScgDefinitionCheck;
import fun.commons.gateway4j.engine.route.filter.ScgRouteFilterSupport;
import fun.commons.gateway4j.engine.route.predicate.ScgRoutePredicateSupport;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * S13-B3：SCG 诊断服务——回答「引擎支持哪些谓词与过滤器」「这条定义串合法吗」。
 *
 * <p><b>判定单一事实源</b>：合法性判定全部复用引擎支持类的 {@code check}
 * （{@link ScgRoutePredicateSupport#check} / {@link ScgRouteFilterSupport#check}，
 * 与引擎 build* 共用同一段判定），本服务不自研任何近似判定，只做三件事：</p>
 * <ul>
 *   <li><b>capabilities</b>：supported=true 的名单取自引擎
 *       {@code supportedPredicateNames()}/{@code supportedFilterNames()}（可带可选
 *       note，如 Path= 的单值约束）；并上「SCG 自带但本仓不收」的工厂
 *       （supported=false + reason + alternative?）。
 *       不收名单的<b>事实源</b> = {@code ScgRouteFilterSupport} / {@code ScgRoutePredicateSupport}
 *       类 javadoc 与其 {@code defaultFactories()}——本服务只是把该事实编成常量，
 *       引擎名单变化时以引擎为准。</li>
 *   <li><b>validate</b>：逐条 check，顺序与入参一致；{@code Path=} 在调引擎 check 前
 *       拦截（复用 {@code ScgRouteDefinitionSupport} 的既有 Path 规则，支持单 pattern）；
 *       UNSUPPORTED = 名字命中上面的不收名单（reason 必有，alternative 可无）；
 *       UNKNOWN = 完全不认识（带 suggestion）。</li>
 *   <li><b>degraded 降级</b>：本 JVM classpath 无 spring-cloud-gateway（admin-boot
 *       排除 Reactive 依赖且未补裸 jar）时，SCG 支持类 bean 不存在
 *       （{@code ScgDiagnoseConfiguration} 的 {@code @ConditionalOnClass} 守卫），
 *       响应带 {@code degraded=true} + 一句原因，<b>不假装空数据是事实</b>。</li>
 * </ul>
 */
@Service
public class ScgDiagnoseService {

    /** scg-validate 单类定义串上限（超出 10100）。 */
    static final int MAX_DEFINITIONS_PER_KIND = 100;

    /** 降级原因（SCG 支持类 bean 缺席时随响应给出）。 */
    static final String DEGRADED_REASON =
            "管理端 JVM 无 spring-cloud-gateway（admin-boot 排除 Reactive 依赖），"
                    + "SCG 能力清单与语义校验在本 JVM 不可用";

    /**
     * SCG 自带但<b>本仓不收</b>的谓词工厂（事实源 = ScgRoutePredicateSupport 类 javadoc
     * 与 SCG 4.3.1 工厂全集的差集）：ReadBody / Weight（需额外装配）、
     * CloudFoundryRouteService（CF 平台专用）。<b>Path 不在此列</b>——管理端写路径就是
     * 让用户写 {@code Path=} 再抽取进 path 字段（ScgRouteDefinitionSupport），它是
     * 支持的（见 {@link #SUPPORTED_NOTES}）。value = reason。
     */
    private static final Map<String, String> UNSUPPORTED_PREDICATES = Map.of(
            "ReadBody", "需要读请求体缓存装配，定义串表达不了",
            "Weight", "需要 Weight 分组装配，定义串表达不了",
            "CloudFoundryRouteService", "Cloud Foundry 平台专用谓词，本仓场景不装配");

    /** 上表条目的本仓等价写法/插件（null = 无等价物）。 */
    private static final Map<String, String> UNSUPPORTED_PREDICATE_ALTERNATIVES = Map.of();

    /**
     * supported=true 名单里需要附加说明的条目（capability 行的可选 note；
     * reason 仍只给 supported=false）。Path= 由管理面落进 path 字段，支持但要说明约束。
     */
    private static final Map<String, String> SUPPORTED_NOTES = Map.of(
            "Path", "落在路由的 path 字段：一条路由只能有一个 Path=，不支持 /a,/b 多 pattern");

    /** Path= 谓词前缀（与 ScgRouteDefinitionSupport 同一常量口径）。 */
    private static final String PATH_PREDICATE_PREFIX = "Path=";

    /**
     * SCG 自带但<b>本仓不收</b>的 filter 工厂（事实源 = ScgRouteFilterSupport 类 javadoc
     * 的「不注册」段 + SCG 4.3.1 工厂全集差集）：CircuitBreaker（SpringCloudCircuitBreaker
     * 抽象基类 NAME，需 CircuitBreakerFactory bean）、RequestRateLimiter（需
     * RateLimiter/KeyResolver bean）、LocalResponseCache（需 ResponseCacheManager +
     * Caffeine 装配）、ModifyRequestBody / ModifyResponseBody（config 含 RewriteFunction
     * lambda）、TokenRelay（需 OAuth2 上下文）、JsonToGrpc（需 gRPC SSL 配置）、
     * RemoveJsonAttributesResponseBody / RequestHeaderToRequestUri（SCG 自带、可无参构造
     * 但本仓不收）。value = reason。
     */
    private static final Map<String, String> UNSUPPORTED_FILTERS = Map.ofEntries(
            Map.entry("CircuitBreaker", "需要 CircuitBreakerFactory bean，定义串装配不出来"),
            Map.entry("RequestRateLimiter", "需要 RateLimiter/KeyResolver bean，定义串装配不出来"),
            Map.entry("LocalResponseCache", "需要 ResponseCacheManager + Caffeine 装配，定义串表达不了"),
            Map.entry("ModifyRequestBody", "config 含 RewriteFunction lambda，定义串表达不了"),
            Map.entry("ModifyResponseBody", "config 含 RewriteFunction lambda，定义串表达不了"),
            Map.entry("TokenRelay", "需要 OAuth2 上下文，定义串装配不出来"),
            Map.entry("JsonToGrpc", "需要 gRPC 通道与 SSL 配置，定义串装配不出来"),
            Map.entry("RemoveJsonAttributesResponseBody", "SCG 自带但本仓未收录该工厂"),
            Map.entry("RequestHeaderToRequestUri", "SCG 自带但本仓未收录该工厂"));

    /** 上表条目的本仓等价插件（null = 无等价物）。 */
    private static final Map<String, String> UNSUPPORTED_FILTER_ALTERNATIVES = Map.ofEntries(
            Map.entry("CircuitBreaker", "熔断插件（circuit-breaker）/ Sentinel插件（sentinel）"),
            Map.entry("RequestRateLimiter", "限流插件（rate-limiter）"),
            Map.entry("LocalResponseCache", "缓存插件（cache，响应缓存）"),
            Map.entry("ModifyRequestBody", "请求改写插件（request）/ 参数映射插件（param-mapping）"
                    + "/ 请求加密插件（cryptor-request）"),
            Map.entry("ModifyResponseBody", "响应改写插件（modify-response）"),
            Map.entry("TokenRelay", "OAuth2插件（oauth2）"),
            Map.entry("RemoveJsonAttributesResponseBody", "响应改写插件（modify-response）"));

    /** SCG 支持类单例（admin-boot 无 SCG classpath 时 getIfAvailable() = null → degraded）。 */
    private final ObjectProvider<ScgRoutePredicateSupport> predicateSupport;
    private final ObjectProvider<ScgRouteFilterSupport> filterSupport;

    public ScgDiagnoseService(ObjectProvider<ScgRoutePredicateSupport> predicateSupport,
                              ObjectProvider<ScgRouteFilterSupport> filterSupport) {
        this.predicateSupport = predicateSupport;
        this.filterSupport = filterSupport;
    }

    /**
     * {@code GET /v1/routes/scg-capabilities} 的数据段：
     * {@code {degraded, reason?, predicates:[{name,supported,reason?,alternative?}],
     * filters:[同形]}}。supported=true 的条目无 reason/alternative。
     */
    public Map<String, Object> capabilities() {
        Map<String, Object> data = new LinkedHashMap<>();
        ScgRoutePredicateSupport predicates = predicateSupport.getIfAvailable();
        ScgRouteFilterSupport filters = filterSupport.getIfAvailable();
        if (predicates == null || filters == null) {
            data.put("degraded", true);
            data.put("reason", DEGRADED_REASON);
            data.put("predicates", List.of());
            data.put("filters", List.of());
            return data;
        }
        data.put("degraded", false);
        data.put("predicates", capabilityEntries(predicates.supportedPredicateNames(),
                UNSUPPORTED_PREDICATES, UNSUPPORTED_PREDICATE_ALTERNATIVES, SUPPORTED_NOTES));
        // S13-B5：SUPPORTED_NOTES（Path=）只作用于谓词名单——filters 名单不得补入引擎
        // 没有的 Path（scg-validate 对过滤器 Path=/x 判 UNKNOWN，名单标 supported=true 是自相矛盾）
        data.put("filters", capabilityEntries(filters.supportedFilterNames(),
                UNSUPPORTED_FILTERS, UNSUPPORTED_FILTER_ALTERNATIVES, Map.of()));
        return data;
    }

    /**
     * supported 名单（true + 可选 note）+ 不收名单（false + reason + alternative?），按名字升序。
     * {@code supportedNotes} 里不在引擎名单的条目（如 Path——引擎不持 Path 工厂，但管理面
     * 支持 Path= 且落 path 字段）作为 supported=true + note 补进行单；<b>只对谓词名单生效</b>
     * （filters 传空 Map）。
     */
    private List<Map<String, Object>> capabilityEntries(List<String> supportedNames,
                                                        Map<String, String> unsupported,
                                                        Map<String, String> alternatives,
                                                        Map<String, String> supportedNotes) {
        List<Map<String, Object>> entries = new ArrayList<>();
        for (String name : supportedNames.stream().sorted().toList()) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("name", name);
            entry.put("supported", true);
            String note = supportedNotes.get(name);
            if (note != null) {
                entry.put("note", note);
            }
            entries.add(entry);
        }
        for (String name : supportedNotes.keySet().stream().sorted().toList()) {
            if (supportedNames.contains(name) || unsupported.containsKey(name)) {
                continue;
            }
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("name", name);
            entry.put("supported", true);
            entry.put("note", supportedNotes.get(name));
            entries.add(entry);
        }
        for (String name : unsupported.keySet().stream().sorted().toList()) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("name", name);
            entry.put("supported", false);
            entry.put("reason", unsupported.get(name));
            String alternative = alternatives.get(name);
            if (alternative != null) {
                entry.put("alternative", alternative);
            }
            entries.add(entry);
        }
        // 全列表按名字重排（补入的 note 条目与引擎名单混排）
        entries.sort(java.util.Comparator.comparing(e -> (String) e.get("name")));
        return entries;
    }

    /**
     * {@code POST /v1/routes/scg-validate} 的数据段：
     * {@code {degraded, reason?, results:[{kind,definition,name,status,message?,suggestion?,alternative?}]}}
     * ——results = predicates 逐条（入参顺序）后接 filters 逐条（入参顺序）。
     *
     * <p>UNSUPPORTED = 名字命中不收名单（带 alternative，不再给 suggestion）；
     * UNKNOWN = 完全不认识（带 suggestion）；INVALID = 名字支持但参数坏（message 带原因，
     * 由引擎 check 的中文一句话给出）。</p>
     */
    public Map<String, Object> validate(ValidateRequest request) {
        Map<String, Object> data = new LinkedHashMap<>();
        ScgRoutePredicateSupport predicates = predicateSupport.getIfAvailable();
        ScgRouteFilterSupport filters = filterSupport.getIfAvailable();
        if (predicates == null || filters == null) {
            data.put("degraded", true);
            data.put("reason", DEGRADED_REASON);
            data.put("results", List.of());
            return data;
        }
        List<String> predicateDefinitions = request.predicates() == null ? List.of() : request.predicates();
        List<String> filterDefinitions = request.filters() == null ? List.of() : request.filters();
        if (predicateDefinitions.size() > MAX_DEFINITIONS_PER_KIND
                || filterDefinitions.size() > MAX_DEFINITIONS_PER_KIND) {
            throw ScgRouteDefinitionSupport.paramError("一次最多校验 " + MAX_DEFINITIONS_PER_KIND + " 条"
                    + "（谓词与过滤器各自 ≤" + MAX_DEFINITIONS_PER_KIND + " 条）");
        }
        List<Map<String, Object>> results = new ArrayList<>();
        for (String definition : predicateDefinitions) {
            results.add(validateOne("predicate", definition,
                    checkPredicate(predicates, definition), UNSUPPORTED_PREDICATES,
                    UNSUPPORTED_PREDICATE_ALTERNATIVES));
        }
        for (String definition : filterDefinitions) {
            results.add(validateOne("filter", definition,
                    filters.check(definition, null), UNSUPPORTED_FILTERS,
                    UNSUPPORTED_FILTER_ALTERNATIVES));
        }
        data.put("degraded", false);
        data.put("results", results);
        return data;
    }

    /**
     * 谓词定义串校验（S13-B3 V 审读修正）：{@code Path=} 在<b>调引擎 check 之前</b>拦截，
     * 判定复用 {@link ScgRouteDefinitionSupport} 的既有 Path 规则（单一事实源）——
     * 单个合法 pattern → OK；空/非法 pattern → INVALID（文案 = 既有规则裸文案）；
     * {@code Path=/a,/b} 多 pattern → INVALID（单值列不支持，请拆路由）。
     * 其余定义串照常走引擎 {@code check}。
     */
    private ScgDefinitionCheck checkPredicate(ScgRoutePredicateSupport predicates, String definition) {
        String trimmed = definition == null ? "" : definition.trim();
        if (trimmed.startsWith(PATH_PREDICATE_PREFIX)) {
            String pattern = trimmed.substring(PATH_PREDICATE_PREFIX.length());
            String problem = ScgRouteDefinitionSupport.pathPatternProblem(pattern);
            if (problem == null) {
                return ScgDefinitionCheck.ok(definition, "Path");
            }
            String message = problem.contains("不支持多 pattern")
                    ? "Path= 只支持一个路径模式（/a,/b 多模式请拆成多条路由）：" + pattern.trim()
                    : problem.startsWith("的 ") ? problem.substring(2) : problem;
            return ScgDefinitionCheck.invalid(definition, "Path", message);
        }
        return predicates.check(definition);
    }

    /** 一条定义串的校验结果行（键齐全，可选值为 null 时仍带键——与 Route 瞬态字段同口径）。 */
    private Map<String, Object> validateOne(String kind, String definition, ScgDefinitionCheck check,
                                            Map<String, String> unsupported,
                                            Map<String, String> alternatives) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("kind", kind);
        row.put("definition", definition);
        row.put("name", check.name());
        if (check.status() == ScgDefinitionCheck.Status.UNKNOWN
                && unsupported.containsKey(check.name())) {
            // 名字命中「SCG 自带但本仓不收」→ UNSUPPORTED（reason 必有；alternative 可无——
            // 两者独立，不能拿「有没有等价物」决定状态）
            String alternative = alternatives.get(check.name());
            row.put("status", "UNSUPPORTED");
            row.put("message", unsupported.get(check.name()));
            row.put("suggestion", null);
            row.put("alternative", alternative);
            return row;
        }
        row.put("status", check.status().name());
        row.put("message", check.message());
        row.put("suggestion", check.suggestion());
        row.put("alternative", null);
        return row;
    }

    /** scg-validate 入参（snake_case 绑定由全局命名策略处理）。 */
    public record ValidateRequest(List<String> predicates, List<String> filters) {}
}
