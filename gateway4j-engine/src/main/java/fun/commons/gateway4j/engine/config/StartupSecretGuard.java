package fun.commons.gateway4j.engine.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * S19-B1 启动密钥守卫（fail-fast）：生产形态（{@code gateway4j.env} 不属于宽松集合）
 * 启动时检出「开发缺省密钥 / 弱口令 / 禁用账号」直接拒绝启动，并在消息里【列出 env
 * 键名、绝不回显值】、附「设置 env XXX」指引。宽松环境（dev/default/local/test）
 * 放行并打一行 INFO——本机开发与 E2E 零 env 照常可跑。
 *
 * <p><b>S19-B1 补：校验开关与路由环境解耦</b>——{@code gateway4j.env} 同时是数据面
 * 路由环境标识（{@code ConfigService.ENV_PROPERTY}，prod 值下网关只装载
 * {@code environment=prod} 的路由），「想严格校验」不能被迫路由环境。新增三态开关
 * {@link #STARTUP_CHECK_PROPERTY}（env 名 {@link #STARTUP_CHECK_ENV_NAME}）：
 * <ul>
 *   <li>{@code auto}（缺省，= 原 B1 行为）：env ∉ {dev,default,local,test} 则严格；</li>
 *   <li>{@code strict}：无条件严格（env=default 也可强制校验——不用环境功能的
 *       生产部署推荐，deploy/.env.example 同口径注释）；</li>
 *   <li>{@code off}：永不校验（显式逃生口，仅建议临时排障用）。</li>
 * </ul>
 * 无法识别的取值按 {@code auto} 处理并 WARN 一行（宁缺勿滥，不因拼写错误意外放行
 * 或拒绝）。
 *
 * <p><b>时机依据（Spring Boot 3.5.4 源码核对）</b>：本类实现
 * {@link EnvironmentPostProcessor}，经 {@code META-INF/spring.factories} 注册（engine
 * jar 在 admin-boot / gateway-boot 的 classpath 上，Boot 会合并所有 jar 的
 * spring.factories，无需组件扫描）。{@code getOrder()} 返回
 * {@link Ordered#LOWEST_PRECEDENCE}——必须晚于
 * {@code ConfigDataEnvironmentPostProcessor}（其 {@code ORDER} =
 * {@code Ordered.HIGHEST_PRECEDENCE + 10}，application.yml 在它那里才加载进
 * Environment），LOWEST 保证它是最后一批 EPP，读到的是占位符展开后的<b>最终值</b>。
 * 拒启发生在 {@code SpringApplication.prepareEnvironment} 阶段——早于任何 bean
 * 创建 / 连库 / 连 Redis / 监听端口，所以 boot 级拒启测试不需要容器。</p>
 *
 * <p><b>被检键与开发缺省字面量</b>（同一张常量表 {@link #SPECS}，缺省值与两侧
 * application.yml 的 {@code ${GATEWAY4J_*:dev 缺省}} 占位同源；漂移由
 * engine 的 {@code StartupSecretGuardTest#devDefaultsInTableMustMatchYmlPlaceholders}
 * 钉住——直接解析两个 yml 比对）：</p>
 * <ul>
 *   <li>{@code GATEWAY4J_DB_PASSWORD}（framework4j.datasource…password，两侧）</li>
 *   <li>{@code GATEWAY4J_DB_USERNAME}（framework4j.datasource…username，两侧；prod
 *       下不得等于 {@code admin}——只做「等于即拒」，不看长度）</li>
 *   <li>{@code GATEWAY4J_JWT_SECRET} / {@code GATEWAY4J_JWT_HASH_SALT}
 *       （framework4j.access-token…，仅 admin 侧 yml 配置；属性缺失的 JVM 自动跳过）</li>
 *   <li>{@code GATEWAY4J_OPEN_API_SECRET}（gateway4j.open-api.app-secret，两侧）</li>
 *   <li>{@code GATEWAY4J_SHADOW_TOKEN}（gateway4j.debug.shadow-token，两侧）</li>
 * </ul>
 *
 * <p>规则（仅严格环境）：密钥值等于 yml 开发缺省 = 没设 env，拒；非缺省但长度
 * &lt; 8 或落在常见弱值表 = 弱口令，拒；值留空 = 显式关闭（如影子链路置空禁用），
 * 跳过不算违规。{@code gateway4j.import.signing-key} 为空在严格环境下只 WARN 不拒
 * （可选功能，与 {@code ImportPackageGuard} 的 WARN-once 诚实降级同口径；仅在检测到
 * 管理面标记属性 {@link #ADMIN_SIDE_MARKER} 的 JVM 上提示——数据面没有导入功能）。</p>
 *
 * <p>本类故意不带任何 Spring stereotype 注解：EPP 由 spring.factories 实例化，
 * 组件扫描注册的实例不会被 Boot 调用，只会白造一个 bean。</p>
 */
public class StartupSecretGuard implements EnvironmentPostProcessor, Ordered {

    private static final Logger log = LoggerFactory.getLogger(StartupSecretGuard.class);

    /** fail-fast 判定键（事实 4：{@code GATEWAY4J_ENV}，缺省 {@code default}）。 */
    public static final String ENV_KEY = "gateway4j.env";

    /**
     * 校验三态开关属性键（S19-B1 补）：{@code gateway4j.security.startup-check}，
     * 取值 {@code auto}（缺省）/ {@code strict} / {@code off}，语义见类注释。
     * 放在 {@code gateway4j.security} 前缀下与出站守卫（blocked-cidrs）同组。
     */
    public static final String STARTUP_CHECK_PROPERTY = "gateway4j.security.startup-check";

    /** 开关的 env 变量名（两侧 yml 占位 / compose / .env.example 与此对齐）。 */
    public static final String STARTUP_CHECK_ENV_NAME = "GATEWAY4J_STARTUP_CHECK";

    /** 开关取值：缺省，按 gateway4j.env 是否宽松判定（原 B1 行为）。 */
    static final String MODE_AUTO = "auto";
    /** 开关取值：无条件严格（env=default 也校验）。 */
    static final String MODE_STRICT = "strict";
    /** 开关取值：永不校验（显式逃生口）。 */
    static final String MODE_OFF = "off";

    /**
     * 宽松环境集合：这些取值下跳过校验（INFO 一行）。其余任何取值（prod、production、
     * staging…）都按生产口径严格校验；未配置按 {@code default}（宽松）处理。
     */
    static final Set<String> LENIENT_ENVS = Set.of("dev", "default", "local", "test");

    /** 常见弱口令黑名单（严格环境下一票拒）。 */
    static final Set<String> WEAK_VALUES = Set.of("admin", "password", "123456", "changeme");

    /** 强口令最小长度（严格环境下，密钥值低于该长度即拒）。 */
    static final int MIN_STRONG_LENGTH = 8;

    /** 禁用账号：prod 下 DB 用户名等于它即拒（只比对相等，不看长度）。 */
    static final String FORBIDDEN_DB_USERNAME = "admin";

    /** 可选导入验签密钥（严格环境下为空 → WARN 不拒）。 */
    static final String SIGNING_KEY_PROPERTY = "gateway4j.import.signing-key";

    /**
     * 管理面标记属性：admin-boot 的 yml 配置了 framework4j.access-token，gateway-boot
     * 没有。用「属性是否存在」判定当前 JVM 是否管理面，从而只在有导入功能的侧提示
     * signing-key WARN（数据面没有该功能，不制造噪音）。
     */
    static final String ADMIN_SIDE_MARKER = "framework4j.access-token.secret-key";

    /**
     * 被检密钥表：env 键名 → 属性键 → yml 开发缺省字面量。缺省值必须与两侧
     * application.yml 占位完全一致（engine 测试钉住防漂移）。
     *
     * @param envName      运维实际设置的 env 变量名（出现在拒启消息里）
     * @param propertyKey  Environment 里读最终值的属性键
     * @param devDefault   开发缺省字面量（= 对应 yml 占位 {@code ${ENV:缺省}} 的缺省段）
     * @param usernameRule true = 只做「等于 {@link #FORBIDDEN_DB_USERNAME} 即拒」，
     *                     不做长度/弱值检查（账号名如 ops 合法）
     */
    record SecretSpec(String envName, String propertyKey, String devDefault, boolean usernameRule) {
    }

    static final List<SecretSpec> SPECS = List.of(
            new SecretSpec("GATEWAY4J_DB_PASSWORD",
                    "framework4j.datasource.datasources.default.password", "test@2026", false),
            new SecretSpec("GATEWAY4J_DB_USERNAME",
                    "framework4j.datasource.datasources.default.username", FORBIDDEN_DB_USERNAME, true),
            new SecretSpec("GATEWAY4J_JWT_SECRET",
                    "framework4j.access-token.secret-key",
                    "gateway4j-dev-secret-key-0123456789abcdef0123456789", false),
            new SecretSpec("GATEWAY4J_JWT_HASH_SALT",
                    "framework4j.access-token.hash-salt", "gateway4j-dev-hash-salt", false),
            new SecretSpec("GATEWAY4J_OPEN_API_SECRET",
                    "gateway4j.open-api.app-secret", "dev-test-secret-key", false),
            new SecretSpec("GATEWAY4J_SHADOW_TOKEN",
                    "gateway4j.debug.shadow-token", "local-debug-shadow", false));

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        String env = environment.getProperty(ENV_KEY, "").trim();
        String effective = env.isEmpty() ? "default" : env.toLowerCase(Locale.ROOT);
        String mode = resolveMode(environment);
        if (MODE_OFF.equals(mode)) {
            info("[启动密钥守卫] " + STARTUP_CHECK_PROPERTY + "=off，启动密钥校验已显式"
                    + "关闭（逃生口，仅建议临时排障使用；生产常态不建议）");
            return;
        }
        // strict：无条件严格——gateway4j.env 只是路由环境标识，不再影响校验与否；
        // auto（含无法识别取值回退）：env ∉ 宽松集合才严格（原 B1 行为）
        boolean strict = MODE_STRICT.equals(mode) || !LENIENT_ENVS.contains(effective);
        if (!strict) {
            info("[启动密钥守卫] gateway4j.env=" + effective + "（开发/默认形态），跳过启动密钥"
                    + "校验；生产部署设置 GATEWAY4J_ENV=prod 启用 fail-fast。注意 gateway4j.env"
                    + " 同时决定数据面装载哪个 environment 的路由（ConfigService.ENV_PROPERTY）——"
                    + "只想要严格校验请设 " + STARTUP_CHECK_ENV_NAME + "=strict");
            return;
        }

        List<String> violations = new ArrayList<>();
        List<String> envNames = new ArrayList<>();
        int checked = 0;
        for (SecretSpec spec : SPECS) {
            String value = environment.getProperty(spec.propertyKey());
            if (value == null || value.isBlank()) {
                // 属性缺失（该侧 yml 未配置，如 gateway 侧无 access-token）或显式置空
                // （如影子链路置空禁用）都不算违规。
                continue;
            }
            checked++;
            String trimmed = value.trim();
            if (spec.usernameRule()) {
                if (FORBIDDEN_DB_USERNAME.equals(trimmed)) {
                    violations.add("- " + spec.envName() + "（" + spec.propertyKey()
                            + "）= 与禁止的开发缺省账号相同");
                    envNames.add(spec.envName());
                }
                continue;
            }
            if (spec.devDefault().equals(trimmed)) {
                violations.add("- " + spec.envName() + "（" + spec.propertyKey() + "）= 仍是开发缺省值");
                envNames.add(spec.envName());
            } else if (trimmed.length() < MIN_STRONG_LENGTH || WEAK_VALUES.contains(trimmed)) {
                violations.add("- " + spec.envName() + "（" + spec.propertyKey()
                        + "）= 弱口令（长度 < " + MIN_STRONG_LENGTH + " 或常见弱值）");
                envNames.add(spec.envName());
            }
        }

        if (!violations.isEmpty()) {
            String settings = String.join("、",
                    envNames.stream().map(name -> name + "=<强随机值>").toList());
            // strict 态注明是开关强制（env=default 的部署看到这句话就知道为什么被拦）
            String forcedNote = MODE_STRICT.equals(mode)
                    ? "（本次严格校验由 " + STARTUP_CHECK_ENV_NAME + "=strict 强制，与 "
                    + ENV_KEY + "=" + effective + " 无关）\n" : "";
            String message = "[启动密钥守卫] gateway4j.env=" + effective + " 检测到 "
                    + violations.size() + " 个未合规密钥，拒绝启动：\n"
                    + String.join("\n", violations) + "\n"
                    + forcedNote
                    + "生产部署必须设置 env：" + settings + "\n"
                    + "（生成命令见 docs/operations/runbook.md §2：DB 口令 openssl rand -base64 24，"
                    + "JWT openssl rand -hex 32，其余 openssl rand -hex 16）";
            // 此刻 slf4j 尚无 appender（见 info/warn 的说明），必须 System.err 直打才
            // 保证运维看到键名清单——消息本身不含任何密钥值，打印是安全的。
            System.err.println(message); // NOPMD SystemPrintln slf4j 尚无 appender，必须直打（见上注释）
            log.error("启动密钥守卫拒绝启动：{} 个未合规密钥（{}）", violations.size(),
                    String.join(", ", envNames));
            throw new IllegalStateException(message);
        }

        if (environment.containsProperty(ADMIN_SIDE_MARKER)) {
            String signingKey = environment.getProperty(SIGNING_KEY_PROPERTY);
            if (signingKey == null || signingKey.isBlank()) {
                warn("[启动密钥守卫] gateway4j.import.signing-key 未配置，导入包 "
                        + "X-Package-Signature 验签不强制（诚实降级，与 ImportPackageGuard "
                        + "同口径）；生产建议配置");
            }
        }
        info("[启动密钥守卫] gateway4j.env=" + effective + " 严格校验通过（" + checked
                + " 个被检密钥均非开发缺省/弱口令）");
    }

    /**
     * 解析三态开关：读占位展开后的属性（yml 占位 {@code ${GATEWAY4J_STARTUP_CHECK:auto}}
     * + env 变量优先），缺省/空 = {@code auto}；无法识别取值回退 {@code auto} 并 WARN
     * 一行（不因拼写错误意外改变行为）。
     */
    private static String resolveMode(ConfigurableEnvironment environment) {
        // getProperty(key, default) 恒非 null（缺省返回 ""），无需判空（SpotBugs RCN）
        String raw = environment.getProperty(STARTUP_CHECK_PROPERTY, "");
        String mode = raw.trim().toLowerCase(Locale.ROOT);
        if (mode.isEmpty()) {
            return MODE_AUTO;
        }
        if (MODE_AUTO.equals(mode) || MODE_STRICT.equals(mode) || MODE_OFF.equals(mode)) {
            return mode;
        }
        warn("[启动密钥守卫] " + STARTUP_CHECK_PROPERTY + "='" + raw + "' 无法识别（合法取值 "
                + MODE_AUTO + "/" + MODE_STRICT + "/" + MODE_OFF + "，env 名 "
                + STARTUP_CHECK_ENV_NAME + "），按 " + MODE_AUTO + " 处理");
        return MODE_AUTO;
    }

    /**
     * EPP 阶段早于 Boot 的日志装配（LoggingApplicationListener order =
     * HIGHEST_PRECEDENCE+20，晚于触发 EPP 的监听器 H+10）——此刻 logback LoggerContext
     * 还没有任何 appender，slf4j 消息会被静默丢弃（实播实证：拒启消息 System.err 可见、
     * slf4j 不可见）。所以 INFO/WARN 同时直接打 System.out/err，保证运维在任何启动
     * 形态下都能看到守卫结论；slf4j 侧照发（单元测试经 ListAppender 钉住级别与文案）。
     */
    private static void info(String message) {
        System.out.println(message); // NOPMD SystemPrintln slf4j 无 appender 阶段的兜底通道（类注释载明）
        log.info(message);
    }

    private static void warn(String message) {
        System.err.println(message); // NOPMD SystemPrintln 同 info：启动早期兜底通道
        log.warn(message);
    }

    /**
     * LOWEST_PRECEDENCE：排在 {@code ConfigDataEnvironmentPostProcessor}
     * （order = HIGHEST_PRECEDENCE + 10，application.yml 在此加载）之后运行，
     * 保证读到的属性是占位符展开后的最终值。
     */
    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }
}
