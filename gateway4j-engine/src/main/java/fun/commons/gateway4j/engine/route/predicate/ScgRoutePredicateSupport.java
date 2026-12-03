package fun.commons.gateway4j.engine.route.predicate;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.bind.handler.IgnoreTopLevelConverterNotFoundBindHandler;
import org.springframework.boot.context.properties.source.ConfigurationPropertySource;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.cloud.gateway.handler.AsyncPredicate;
import org.springframework.cloud.gateway.handler.predicate.AfterRoutePredicateFactory;
import org.springframework.cloud.gateway.handler.predicate.BeforeRoutePredicateFactory;
import org.springframework.cloud.gateway.handler.predicate.BetweenRoutePredicateFactory;
import org.springframework.cloud.gateway.handler.predicate.CookieRoutePredicateFactory;
import org.springframework.cloud.gateway.handler.predicate.HeaderRoutePredicateFactory;
import org.springframework.cloud.gateway.handler.predicate.HostRoutePredicateFactory;
import org.springframework.cloud.gateway.handler.predicate.MethodRoutePredicateFactory;
import org.springframework.cloud.gateway.handler.predicate.PredicateDefinition;
import org.springframework.cloud.gateway.handler.predicate.QueryRoutePredicateFactory;
import org.springframework.cloud.gateway.handler.predicate.RemoteAddrRoutePredicateFactory;
import org.springframework.cloud.gateway.handler.predicate.RoutePredicateFactory;
import org.springframework.cloud.gateway.handler.predicate.XForwardedRemoteAddrRoutePredicateFactory;
import fun.commons.gateway4j.engine.route.ScgDefinitionCheck;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.springframework.cloud.gateway.support.ConfigurationService;
import org.springframework.cloud.gateway.support.StringToZonedDateTimeConverter;
import org.springframework.core.convert.ConversionService;
import org.springframework.core.convert.support.DefaultConversionService;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.web.server.ServerWebExchange;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 路由级 SCG 原生谓词支持（S12-1）。
 *
 * <p>本类是「路由级谓词」与 Spring Cloud Gateway 之间的唯一接缝：</p>
 * <ul>
 *   <li><b>定义串解析</b>用 SCG 自己的 {@link PredicateDefinition}（其构造器就是
 *       SCG YAML {@code predicates:} 的解析器：{@code name=value} + 逗号切参）；</li>
 *   <li><b>shortcut 归一化</b>用 SCG 自己的
 *       {@link org.springframework.cloud.gateway.support.ShortcutConfigurable.ShortcutType#normalize}
 *       （GATHER_LIST 收拢成列表 / DEFAULT 按 shortcutFieldOrder 逐位映射）；</li>
 *   <li><b>Config 绑定</b>优先走 SCG 自己的
 *       {@link ConfigurationService#with(org.springframework.cloud.gateway.support.ShortcutConfigurable)}
 *       （即 {@code RouteDefinitionRouteLocator#lookup} 的同款路径），不可用时退回内置
 *       绑定器——后者逐字复刻 {@code ConfigurationService.bindOrCreate}
 *       （同 MapConfigurationPropertySource + IgnoreTopLevelConverterNotFoundBindHandler
 *       + Binder.bindOrCreate）；</li>
 *   <li><b>匹配语义</b>100% 由 SCG 自己的 {@code RoutePredicateFactory#apply(config)} 决定，
 *       本类不实现任何一条匹配规则。</li>
 * </ul>
 *
 * <p>支持的谓词（名字口径 = SCG {@code RoutePredicateFactory#name()}）：
 * After / Before / Between / Cookie / Header / Host / Method / Query / RemoteAddr /
 * XForwardedRemoteAddr。Path 不在此列——路由自身的 {@code path} 列已经是 Path 谓词
 * （尾斜杠口径统一由 S12-2 处理）；ReadBody / Weight / CloudFoundry 需要额外装配，
 * 同样不在此列。</p>
 *
 * <p><b>失败语义分两类</b>（主 agent 裁决，2026-11-23）：</p>
 * <ul>
 *   <li><b>格式非法 / 未知谓词名</b>（{@code Foo=bar}、{@code =bar}、名字拼错等）
 *       → <b>跳过该谓词 + WARN</b>，其余谓词照常生效。SCG 那边是启动期
 *       ValidationException / "Unable to find RoutePredicateFactory"（整条路由不注册），
 *       我们降级为跳过：未知谓词名多半是版本/拼写问题，跳过不影响同路由其它谓词。</li>
 *   <li><b>已知谓词但缺必填参数 / 参数值非法</b>（{@code Cookie=session} 缺 regexp、
 *       {@code Host} 无 {@code =}、{@code Method=} 空值、{@code After=not-a-date} 等）
 *       → <b>该谓词恒不匹配 + WARN</b>。SCG 的口径是 shortcut 绑定时 Config 的
 *       {@code @NotEmpty}/{@code @NotNull} 校验失败 → 整条路由加载失败 → 不注册 →
 *       永不被匹配（fail-closed 于路由准入层）；这里用「谓词恒 false」达到<b>效果
 *       等价</b>（AND 链短路 → 整条路由不匹配），但保留 gateway4j 的网关级 fail-safe
 *       （不炸网关、不影响其它路由）。</li>
 * </ul>
 *
 * <p>要点：<b>配置写错绝不放宽准入条件</b>——已知谓词写错时路由不服务，而不是
 * 「少了限制照常服务」。</p>
 */
public class ScgRoutePredicateSupport {

    private static final Logger log = LoggerFactory.getLogger(ScgRoutePredicateSupport.class);

    /**
     * 恒不匹配谓词：已知谓词但定义串缺必填参数/参数值非法时使用。
     *
     * <p>与 SCG 等价：SCG 在 shortcut 绑定失败时让整条路由加载失败 → 不注册 →
     * 永不被匹配；这里用「谓词恒 false」达到同一效果（AND 链短路 → 整条路由不匹配），
     * 但保留网关级 fail-safe（不炸网关、不影响其它路由）。</p>
     */
    private static final AsyncPredicate<ServerWebExchange> NEVER_MATCH =
            AsyncPredicate.from(exchange -> false);

    /** SCG 原生谓词工厂：名字 → 工厂。 */
    private final Map<String, RoutePredicateFactory<?>> factories;

    /** SCG 自己的 ConfigurationService（可选）：走 SCG 原生 shortcut 绑定。 */
    private final ConfigurationService configurationService;

    /** 内置绑定器用的转换服务（SCG 同款 ZonedDateTime/KeyValue 转换器 + Spring 默认转换器）。 */
    private final ConversionService conversionService;

    /** jakarta 校验器（SCG Config 的注解口径；provider 缺席时为 null → 跳过校验）。 */
    private final Validator validator;

    private final SpelExpressionParser spelParser = new SpelExpressionParser();

    public ScgRoutePredicateSupport() {
        this(null, true);
    }

    public ScgRoutePredicateSupport(ConfigurationService configurationService) {
        this(configurationService, true);
    }

    /**
     * @param configurationService SCG 自己的 ConfigurationService（可为 null → 用内置绑定器）
     * @param hostIncludePort      Host 谓词是否含端口，口径同 SCG
     *                             {@code spring.cloud.gateway.server.webflux.predicate.host.include-port}
     *                             （默认 true：读原始 Host 头）
     */
    public ScgRoutePredicateSupport(ConfigurationService configurationService, boolean hostIncludePort) {
        this(configurationService, defaultFactories(hostIncludePort));
    }

    public ScgRoutePredicateSupport(ConfigurationService configurationService,
                                    Map<String, RoutePredicateFactory<?>> factories) {
        this.configurationService = configurationService;
        this.factories = Map.copyOf(factories);
        this.conversionService = buildConversionService();
        this.validator = lazyValidator();
    }

    /** SCG 内置谓词工厂清单（名字 = {@code RoutePredicateFactory#name()}）。 */
    public static Map<String, RoutePredicateFactory<?>> defaultFactories(boolean hostIncludePort) {
        Map<String, RoutePredicateFactory<?>> factories = new LinkedHashMap<>();
        register(factories, new AfterRoutePredicateFactory());
        register(factories, new BeforeRoutePredicateFactory());
        register(factories, new BetweenRoutePredicateFactory());
        register(factories, new CookieRoutePredicateFactory());
        register(factories, new HeaderRoutePredicateFactory());
        register(factories, new HostRoutePredicateFactory(hostIncludePort));
        register(factories, new MethodRoutePredicateFactory());
        register(factories, new QueryRoutePredicateFactory());
        register(factories, new RemoteAddrRoutePredicateFactory());
        register(factories, new XForwardedRemoteAddrRoutePredicateFactory());
        return factories;
    }

    private static void register(Map<String, RoutePredicateFactory<?>> factories, RoutePredicateFactory<?> factory) {
        factories.put(factory.name(), factory);
    }

    /**
     * 内置绑定器的转换服务：Spring 默认转换器 + SCG 在
     * {@code GatewayAutoConfiguration} 里声明的三个转换器——
     * {@link StringToZonedDateTimeConverter}（ISO-8601 时刻与 epoch 毫秒）、
     * {@code support.KeyValueConverter}（deprecated，String → AddRequestHeadersIfNotPresent
     * 的 KeyValue）与 {@code support.config.KeyValueConverter}（String → config.KeyValue）。
     * 不注册 KeyValue 转换器时，内置绑定器绑不出
     * {@code AddRequestHeadersIfNotPresent=X-Foo:bar}（key-values 绑定失败），与网关侧
     * （SCG ConfigurationService 带 auto-config 转换器）口径不一致。
     */
    /** 供 {@code ScgRouteFilterSupport}（S12-7a）复用的转换服务构造入口。 */
    public static ConversionService buildConversionService() {
        DefaultConversionService conversionService = new DefaultConversionService();
        conversionService.addConverter(new StringToZonedDateTimeConverter());
        conversionService.addConverter(new org.springframework.cloud.gateway.support.KeyValueConverter());
        conversionService.addConverter(
                new org.springframework.cloud.gateway.support.config.KeyValueConverter());
        return conversionService;
    }

    /** 支持的谓词名（诊断/管理面展示用）。 */
    public List<String> supportedPredicateNames() {
        return List.copyOf(factories.keySet());
    }

    /**
     * 定义串 → SCG 原生谓词。
     *
     * <p>失败分类（见类 javadoc）：</p>
     * <ul>
     *   <li>未知谓词名 / 名字不可知的语法坏 → 抛 {@link IllegalArgumentException}
     *       （调用方据此跳过该谓词，其余谓词照常生效）；</li>
     *   <li>已知谓词但缺必填参数 / 参数值非法 / 含 SpEL → 返回<b>恒不匹配</b>谓词
     *       + WARN（与 SCG「路由加载失败 → 不注册」效果等价）。</li>
     * </ul>
     *
     * <p>S13-B3 起：判定段抽入 {@link #diagnose}，与 {@link #check} 共用（build*
     * 对外语义与日志逐字不变）。</p>
     *
     * @throws IllegalArgumentException 未知谓词名或无法识别的语法
     */
    public AsyncPredicate<ServerWebExchange> buildPredicate(String definition) {
        if (definition == null || definition.isBlank()) {
            throw new IllegalArgumentException("blank SCG route predicate definition");
        }
        Diagnosis diagnosis = diagnose(definition.trim());
        if (diagnosis.kind() == Kind.UNKNOWN) {
            throw new IllegalArgumentException(diagnosis.reasonText());
        }
        if (diagnosis.kind() == Kind.INVALID) {
            return neverMatch(definition, diagnosis.reasonText());
        }
        return applyConfig(diagnosis.factory(), diagnosis.config());
    }

    /** 应用 SCG 原生谓词（bind 成功后的 config 直通 applyAsync，与原 applyFactory 同段）。 */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static AsyncPredicate<ServerWebExchange> applyConfig(RoutePredicateFactory<?> factory,
                                                                 Object config) {
        return ((RoutePredicateFactory) factory).applyAsync(config);
    }

    // ==================== S13-B3：无副作用 check（与 build* 共用判定段） ====================

    /** 判定失败的两类：UNKNOWN = 名字不在支持名单；INVALID = 名字支持但参数坏。 */
    private enum Kind { UNKNOWN, INVALID, OK }

    /** 判定失败的细分原因码（{@link #describe} 据此给中文一句话）。 */
    private enum Reason { NO_ARG, UNPARSABLE, UNKNOWN_NAME, SPEL, NORMALIZE, MISSING_ARG, BIND }

    /**
     * 判定段共用结果：build*（抛 IAE / neverMatch+WARN / applyAsync）与 check*
     * （UNKNOWN / INVALID 中文 message / OK）都只消费这一个结果，判定逻辑单一来源。
     */
    private record Diagnosis(Kind kind, Reason reason, String reasonText, String name,
                             RoutePredicateFactory<?> factory, Object config) {}

    /**
     * 与 {@code buildPredicate} 逐字同判定的判定段：<b>只读、无副作用</b>——不打
     * WARN（neverMatch 不在此处）、不缓存、不注册；绑定（{@link #bind}）只发生一次，
     * 成功时 config 直接供 {@code applyAsync} 复用。
     */
    private Diagnosis diagnose(String text) {
        // 1) SCG 原生 shortcut 解析（name=value + 逗号切参）
        PredicateDefinition parsed;
        try {
            parsed = new PredicateDefinition(text);
        } catch (RuntimeException e) {
            // 语法坏（无 '=' 等）：若名字仍可恢复且是已知谓词 → 缺参；否则名字不可知。
            String recovered = recoverName(text);
            if (factories.containsKey(recovered)) {
                return new Diagnosis(Kind.INVALID, Reason.NO_ARG,
                        "no argument for SCG route predicate '" + recovered + "'", recovered, null, null);
            }
            return new Diagnosis(Kind.UNKNOWN, Reason.UNPARSABLE,
                    "unparsable SCG route predicate definition: " + text, recovered, null, null);
        }
        String name = parsed.getName() == null ? "" : parsed.getName().trim();
        RoutePredicateFactory<?> factory = factories.get(name);
        if (factory == null) {
            return new Diagnosis(Kind.UNKNOWN, Reason.UNKNOWN_NAME,
                    "unknown SCG route predicate: '" + name + "' (supported: " + factories.keySet() + ")",
                    name, null, null);
        }

        // 2) 禁止 SpEL：定义串来自数据库，不接受 #{...} 求值（fail-closed）
        for (String arg : parsed.getArgs().values()) {
            if (arg != null && arg.trim().startsWith("#{")) {
                return new Diagnosis(Kind.INVALID, Reason.SPEL,
                        "SpEL expression is not allowed in a route predicate definition", name, factory, null);
            }
        }

        // 3) SCG 原生 shortcut 归一化（GATHER_LIST / DEFAULT）
        Map<String, Object> normalized;
        try {
            normalized = factory.shortcutType().normalize(parsed.getArgs(), factory, spelParser, null);
        } catch (RuntimeException e) {
            return new Diagnosis(Kind.INVALID, Reason.NORMALIZE,
                    "cannot be normalized: " + e.getMessage(), name, factory, null);
        }

        // 4) 必填参数齐备（对齐 SCG Config 上的 @NotEmpty/@NotNull 约束所覆盖的同名字段）
        String incomplete = findIncompleteArgument(factory, normalized);
        if (incomplete != null) {
            return new Diagnosis(Kind.INVALID, Reason.MISSING_ARG,
                    "missing required argument '" + incomplete + "'", name, factory, normalized);
        }

        // 5) 绑定 Config（绑定失败 = 参数值非法，如 After=not-a-date）+ jakarta 校验
        //    （S13-B5：@AssertTrue 跨字段校验的唯一执行点，两条绑定路径口径一致）
        Object config;
        try {
            config = bind(factory, normalized, parsed);
            validateConfig(config);
        } catch (Exception e) {
            return new Diagnosis(Kind.INVALID, Reason.BIND,
                    "cannot be bound: " + e.getMessage(), name, factory, null);
        }
        return new Diagnosis(Kind.OK, null, null, name, factory, config);
    }

    /**
     * S13-B3：无副作用诊断一条谓词定义串——<b>不打 WARN、不缓存、不注册</b>，
     * 与 {@link #buildPredicate} 共用同一段判定（见 {@link #diagnose}）。
     *
     * <p>状态口径：OK = 名字在支持名单且参数齐备可绑定；UNKNOWN = 名字不在支持名单
     * （{@code suggestion} 给编辑距离最近的支持名）；INVALID = 名字支持但参数坏
     * （{@code message} 中文一句话），空白串同为 INVALID。</p>
     */
    public ScgDefinitionCheck check(String definition) {
        if (definition == null || definition.isBlank()) {
            return ScgDefinitionCheck.invalid(definition == null ? "" : definition, "",
                    "谓词定义串为空（空白不是合法的谓词定义）");
        }
        String text = definition.trim();
        Diagnosis diagnosis = diagnose(text);
        String name = diagnosis.name() == null ? "" : diagnosis.name();
        return switch (diagnosis.kind()) {
            case OK -> ScgDefinitionCheck.ok(definition, name);
            case UNKNOWN -> ScgDefinitionCheck.unknown(definition, name,
                    "未知的谓词名「" + name + "」（不在引擎支持名单）", supportedPredicateNames());
            case INVALID -> ScgDefinitionCheck.invalid(definition, name,
                    describe(diagnosis.reason(), diagnosis.reasonText(), name));
        };
    }

    /** 判定失败原因码 → 中文一句话（带具体原因，供管理面 scg-validate 展示）。 */
    private static String describe(Reason reason, String reasonText, String name) {
        return switch (reason) {
            case NO_ARG -> "谓词「" + name + "」缺少参数（定义串须形如 Name=参数，不能只有名字）";
            case UNPARSABLE -> "谓词定义串无法解析（没有可恢复的谓词名）";
            case SPEL -> "谓词定义串不允许 SpEL 表达式（#{...}）";
            case NORMALIZE -> "谓词参数无法归一化：" + afterPrefix(reasonText, "cannot be normalized: ");
            case MISSING_ARG -> "谓词缺少必填参数「" + quoted(reasonText) + "」"
                    + "（对齐 SCG Config 的 @NotEmpty/@NotNull 约束）";
            case BIND -> "谓词参数值非法，绑定配置失败：" + afterPrefix(reasonText, "cannot be bound: ");
            default -> "谓词定义串非法";
        };
    }

    /** 取「reasonText」里单引号包裹的首个字段名（missing required argument 'x'）。 */
    private static String quoted(String reasonText) {
        java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("'([^']+)'")
                .matcher(reasonText == null ? "" : reasonText);
        return matcher.find() ? matcher.group(1) : "";
    }

    /** 去掉英文原因前缀，保留细节（cannot be bound: xxx → xxx）。 */
    private static String afterPrefix(String reasonText, String prefix) {
        String text = reasonText == null ? "" : reasonText;
        return text.startsWith(prefix) ? text.substring(prefix.length()) : text;
    }

    /**
     * 批量构建。
     *
     * <p>两类失败语义不同（见类 javadoc）：</p>
     * <ul>
     *   <li><b>格式非法 / 未知谓词名</b> → 跳过该谓词 + WARN（其余谓词照常生效）；</li>
     *   <li><b>已知谓词但缺必填参数 / 参数值非法</b> → 该谓词恒不匹配 + WARN
     *       （与 SCG「路由加载失败 → 不注册」效果等价）。</li>
     * </ul>
     */
    public List<AsyncPredicate<ServerWebExchange>> buildPredicates(List<String> definitions) {
        if (definitions == null || definitions.isEmpty()) {
            return List.of();
        }
        List<AsyncPredicate<ServerWebExchange>> predicates = new ArrayList<>(definitions.size());
        for (String definition : definitions) {
            try {
                predicates.add(buildPredicate(definition));
            } catch (Exception e) {
                log.warn("Skip invalid SCG route predicate '{}': {}", definition, e.getMessage());
            }
        }
        return predicates;
    }

    /** 从定义串恢复谓词名（用于「无 '=' 」场景的分类：取第一个 '=' 之前的部分）。 */
    public static String recoverName(String text) {
        int eq = text.indexOf('=');
        if (eq > 0) {
            return text.substring(0, eq).trim();
        }
        if (eq < 0) {
            return text.trim();
        }
        return "";
    }

    /**
     * 恒不匹配谓词：已知谓词但定义串不完整/非法时使用。
     *
     * <p>语义与 SCG 等价：SCG 在 shortcut 绑定失败（{@code @NotEmpty}/{@code @NotNull}
     * 校验不通过）时让<b>整条路由加载失败 → 不注册 → 永不被匹配</b>；这里用「谓词恒
     * false」达到同一效果（AND 链短路 → 整条路由不匹配），但保留网关级 fail-safe
     * （不炸网关、不影响其它路由）。</p>
     */
    private AsyncPredicate<ServerWebExchange> neverMatch(String definition, String reason) {
        log.warn("SCG route predicate '{}' is invalid ({}): the route will never match "
                + "(aligned with SCG: invalid predicate → route not registered)", definition, reason);
        return NEVER_MATCH;
    }

    /**
     * 必填参数齐备性检查（S13-B5 收口）：<b>只</b>对「SCG Config 上带 jakarta 必填注解
     * （{@code @NotEmpty}/{@code @NotNull}/{@code @NotBlank}）」的字段报缺失；其余字段的
     * 可选性交回 SCG 自己的 Config 校验（{@link #validateConfig}，jakarta 校验为唯一判据）。
     *
     * <p>旧启发式要求 shortcutFieldOrder 每个字段都非空——比 SCG 严：SCG 4.3.1 的
     * {@code Query} 是 {@code [param, regexp, predicate]}，第三位 {@code Predicate<String>}
     * 在定义串里表达不了、SCG 自己留 null，可选性由 Config 的 {@code @AssertTrue isValid()}
     * 治理（regexp 缺省 = param 存在性匹配）→ 旧启发式把一切 {@code Query=} 判成
     * 「缺少必填参数」→ 恒不匹配。修后：Config 带跨字段校验（@AssertTrue 方法）的工厂，
     * 未注解字段的缺失不再按缺参拒；不带跨字段校验的工厂（如 Method/Host/Cookie，SCG
     * 对缺失字段既无注解也无校验、绑定结果在求值期会炸）仍按 gateway4j fail-closed
     * 口径报缺参 → 恒不匹配（与「配置写错绝不放宽准入」契约一致，build* 行为逐字不变）。</p>
     *
     * @return 第一个缺失/为空且按口径应报缺参的字段名；全部齐备时返回 null
     */
    private static String findIncompleteArgument(RoutePredicateFactory<?> factory, Map<String, Object> normalized) {
        Class<?> configClass = factory.getConfigClass();
        boolean validatorGoverned = hasCrossFieldValidation(configClass);
        for (String field : factory.shortcutFieldOrder()) {
            if (normalized.containsKey(field) && !isBlankValue(normalized.get(field))) {
                continue;
            }
            if (requiresArgument(configClass, field)) {
                return field;
            }
            if (!validatorGoverned) {
                return field;
            }
            // 校验器治理（@AssertTrue 跨字段校验，如 Query.isValid）→ 缺失合法，
            // 是否非法交给 bind 后的 validateConfig 判定
        }
        return null;
    }

    /** jakarta 必填注解（Config 字段级）：命中才报「缺少必填参数 X」。 */
    private static final List<Class<? extends java.lang.annotation.Annotation>> REQUIRED_ANNOTATIONS = List.of(
            jakarta.validation.constraints.NotEmpty.class,
            jakarta.validation.constraints.NotNull.class,
            jakarta.validation.constraints.NotBlank.class);

    /** Config 字段是否带必填注解；字段不存在（罕见）视为非必填（交给绑定/校验兜底）。 */
    private static boolean requiresArgument(Class<?> configClass, String field) {
        try {
            for (java.lang.annotation.Annotation annotation
                    : configClass.getDeclaredField(field).getAnnotations()) {
                if (REQUIRED_ANNOTATIONS.contains(annotation.annotationType())) {
                    return true;
                }
            }
            return false;
        } catch (NoSuchFieldException e) {
            return false;
        }
    }

    /** Config 是否自带跨字段校验（jakarta {@code @AssertTrue} 方法，如 Query.isValid）。 */
    private static boolean hasCrossFieldValidation(Class<?> configClass) {
        for (java.lang.reflect.Method method : configClass.getMethods()) {
            if (method.isAnnotationPresent(jakarta.validation.constraints.AssertTrue.class)) {
                return true;
            }
        }
        return false;
    }

    /**
     * jakarta 校验（S13-B5：SCG 生产路径由 ConfigurationService 的
     * ValidationBindHandler 执行 Config 上的注解校验，内置绑定器无 validator →
     * bind 后统一兜底，保证两条路径语义一致——这是 @AssertTrue 跨字段校验（如
     * Query.isValid）的唯一执行点）。provider 缺席（validator == null）时跳过。
     */
    private void validateConfig(Object config) {
        if (validator == null || config == null) {
            return;
        }
        Set<jakarta.validation.ConstraintViolation<Object>> violations =
                validator.validate(config);
        if (!violations.isEmpty()) {
            throw new IllegalArgumentException("config violates SCG constraints: "
                    + violations.iterator().next().getPropertyPath() + " "
                    + violations.iterator().next().getMessage());
        }
    }

    /**
     * jakarta 校验器：SCG Config（含 {@code @AssertTrue} isValid 等）的口径。
     * provider（hibernate-validator）缺席时为 null → 跳过校验（缺参判定退化为
     * 注解反射 + bind 失败，与「无 ValidationProvider 的 SCG」一致）。
     */
    private static Validator lazyValidator() {
        try {
            jakarta.validation.Configuration<?> configuration =
                    Validation.byDefaultProvider().configure();
            return configuration.buildValidatorFactory().getValidator();
        } catch (Throwable t) { // NOPMD AvoidCatchingThrowable 同 ScgRouteFilterSupport：provider 初始化降级
            log.warn("Jakarta Validation provider unavailable, SCG predicate configs will not be "
                    + "bean-validated (missing-arg detection falls back to bind failures): {}", t.toString());
            return null;
        }
    }

    /** 归一化后的参数值是否为空（null/空白串/空集合/空数组）——filter 支持类共用。 */
    public static boolean isBlankValue(Object value) {
        if (value == null) {
            return true;
        }
        if (value instanceof CharSequence sequence) {
            return sequence.toString().isBlank();
        }
        if (value instanceof Collection<?> collection) {
            return collection.isEmpty();
        }
        if (value instanceof Object[] array) {
            return array.length == 0;
        }
        return false;
    }

    /**
     * Config 绑定：优先 SCG 自己的 ConfigurationService（与
     * {@code RouteDefinitionRouteLocator#lookup} 同款路径）；其不可用或抛错时退回内置
     * 绑定器（逐字复刻 {@code ConfigurationService.bindOrCreate}）。
     */
    private <C> C bind(RoutePredicateFactory<C> factory, Map<String, Object> normalized,
                        PredicateDefinition parsed) {
        if (configurationService != null) {
            try {
                return configurationService.with(factory)
                        .name(parsed.getName().trim())
                        .properties(parsed.getArgs())
                        .bind();
            } catch (Exception e) {
                log.debug("SCG ConfigurationService binding failed for predicate '{}', "
                        + "falling back to the built-in binder: {}", parsed.getName(), e.toString());
            }
        }
        return bindBuiltin(factory, normalized);
    }

    /** 内置绑定器：与 {@code ConfigurationService.bindOrCreate} 同口径。 */
    private <C> C bindBuiltin(RoutePredicateFactory<C> factory, Map<String, Object> normalized) {
        Bindable<C> bindable = Bindable.of(factory.getConfigClass());
        List<ConfigurationPropertySource> propertySources =
                Collections.singletonList(new MapConfigurationPropertySource(normalized));
        return new Binder(propertySources, null, conversionService)
                .bindOrCreate(factory.shortcutFieldPrefix(), bindable,
                        new IgnoreTopLevelConverterNotFoundBindHandler());
    }
}
