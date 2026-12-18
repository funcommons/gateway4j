package fun.commons.gateway4j.engine.config;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.mock.env.MockEnvironment;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * S19-B1 {@link StartupSecretGuard} 单元测试（不启 Spring 上下文，直接喂
 * {@link MockEnvironment}）。
 *
 * <p>口径（docs/archive/ui-v2/实施契约.md §16.2 S19-B1）：
 * ① prod + 任一密钥=开发缺省 → 拒，消息列出 env 键名、不含任何值、附「设置 env」指引；
 * ② prod + 全部非缺省且长度 ≥ 8 → 放行；③ 宽松环境（dev/default/local/test）+ 全缺省
 * → 放行 + INFO 一行；④ 弱口令规则（&lt;8 或常见弱值）在 prod 下拒；⑤
 * {@code gateway4j.import.signing-key} 为空在 prod 下 WARN 不拒。
 * 另含：占位符展开路径（env 变量覆盖 yml 缺省）、置空跳过、属性缺失跳过、
 * 账号规则只比相等不看长度、严格判定对任意非宽松取值生效、以及「常量表缺省值 =
 * 两侧 yml 占位缺省值」防漂移钉。</p>
 */
class StartupSecretGuardTest {

    private final StartupSecretGuard guard = new StartupSecretGuard();
    private final MockEnvironment env = new MockEnvironment();
    private ListAppender<ILoggingEvent> logAppender;
    private Logger logbackLogger;

    @BeforeEach
    void setUpLogCapture() {
        logbackLogger = (Logger) LoggerFactory.getLogger(StartupSecretGuard.class);
        logAppender = new ListAppender<>();
        logAppender.start();
        logbackLogger.addAppender(logAppender);
        logbackLogger.setLevel(Level.DEBUG);
    }

    @AfterEach
    void tearDownLogCapture() {
        logbackLogger.detachAppender(logAppender);
    }

    // ---- 测试数据 ------------------------------------------------------------

    /** 全部被检属性键 → 非缺省、≥8 位、非常见弱值的强值（每键不同）。 */
    private static Map<String, String> strongValues() {
        Map<String, String> props = new HashMap<>();
        props.put("framework4j.datasource.datasources.default.password", "pr0d-db-Passw0rd!");
        props.put("framework4j.datasource.datasources.default.username", "ops_gateway4j");
        props.put("framework4j.access-token.secret-key", "pr0d-jwt-secret-0123456789abcdef0123456789");
        props.put("framework4j.access-token.hash-salt", "pr0d-jwt-hash-salt-value");
        props.put("gateway4j.open-api.app-secret", "pr0d-open-api-secret-value");
        props.put("gateway4j.debug.shadow-token", "pr0d-shadow-token-value");
        return props;
    }

    /** 全部被检属性键 → yml 里的开发缺省字面量（= 表中 devDefault）。 */
    private static Map<String, String> devDefaultValues() {
        Map<String, String> props = new HashMap<>();
        for (StartupSecretGuard.SecretSpec spec : StartupSecretGuard.SPECS) {
            props.put(spec.propertyKey(), spec.devDefault());
        }
        return props;
    }

    // ---- ① prod + 开发缺省 → 拒 --------------------------------------------

    @Test
    void prodWithSingleDevDefaultMustRefuseAndListKeyName() {
        env.setProperty("gateway4j.env", "prod");
        strongValues().forEach(env::setProperty);
        // 仅 DB 口令回落到开发缺省（env 未设置时占位展开的结果）
        env.setProperty("framework4j.datasource.datasources.default.password", "test@2026");

        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> guard.postProcessEnvironment(env, null));
        assertTrue(ex.getMessage().contains("GATEWAY4J_DB_PASSWORD"),
                "消息必须列出 env 键名：" + ex.getMessage());
        assertTrue(ex.getMessage().contains("设置 env"),
                "消息必须附「设置 env XXX」指引：" + ex.getMessage());
        // 不含任何值（缺省字面量与其它键的强值都不许回显）
        assertFalse(ex.getMessage().contains("test@2026"));
        assertFalse(ex.getMessage().contains("local-debug-shadow"));
        assertFalse(ex.getMessage().contains("pr0d-db-Passw0rd"));
        // 其余合规键不在违规清单里点名
        assertFalse(ex.getMessage().contains("GATEWAY4J_SHADOW_TOKEN"));
    }

    @Test
    void prodWithAllDefaultsRefusesListingAllKeysWithoutLeakingValues() {
        env.setProperty("gateway4j.env", "prod");
        devDefaultValues().forEach(env::setProperty);

        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> guard.postProcessEnvironment(env, null));
        for (StartupSecretGuard.SecretSpec spec : StartupSecretGuard.SPECS) {
            assertTrue(ex.getMessage().contains(spec.envName()),
                    "消息必须列出 " + spec.envName() + "：" + ex.getMessage());
            assertFalse(ex.getMessage().contains(spec.devDefault()),
                    "消息不得回显开发缺省值：" + ex.getMessage());
        }
        assertEquals(6, ex.getMessage().split("\n- ", -1).length - 1, "六个键全部点名");
    }

    // ---- ② prod + 全强值 → 放行 --------------------------------------------

    @Test
    void prodWithAllStrongSecretsPasses() {
        env.setProperty("gateway4j.env", "prod");
        strongValues().forEach(env::setProperty);
        assertDoesNotThrow(() -> guard.postProcessEnvironment(env, null));
    }

    @Test
    void envVarOverridingYmlPlaceholderMakesProdPass() {
        env.setProperty("gateway4j.env", "prod");
        // 模拟真实链路：属性键的值是 yml 占位符，env 变量把它覆盖成强值
        env.setProperty("GATEWAY4J_DB_PASSWORD", "pr0d-db-Passw0rd!");
        env.setProperty("framework4j.datasource.datasources.default.password",
                "${GATEWAY4J_DB_PASSWORD:test@2026}");
        strongValues().forEach((k, v) -> {
            if (!"framework4j.datasource.datasources.default.password".equals(k)) {
                env.setProperty(k, v);
            }
        });
        assertDoesNotThrow(() -> guard.postProcessEnvironment(env, null));
    }

    // ---- ③ 宽松环境 + 全缺省 → 放行 + INFO 一行 ------------------------------

    @Test
    void lenientEnvsPassWithDefaultsAndLogInfoLine() {
        for (String lenient : List.of("dev", "default", "local", "test")) {
            MockEnvironment lenientEnv = new MockEnvironment();
            lenientEnv.setProperty("gateway4j.env", lenient);
            devDefaultValues().forEach(lenientEnv::setProperty);
            assertDoesNotThrow(() -> guard.postProcessEnvironment(lenientEnv, null),
                    "宽松环境 " + lenient + " + 全缺省必须放行");
        }
        // INFO 一行（以 dev 那一轮的输出为准）
        assertTrue(logAppender.list.stream()
                        .filter(e -> e.getLevel() == Level.INFO)
                        .map(ILoggingEvent::getFormattedMessage)
                        .anyMatch(msg -> msg.contains("跳过启动密钥校验")),
                "宽松环境必须打一行 INFO");
    }

    // ---- ④ 弱口令规则 -------------------------------------------------------

    @Test
    void prodWithTooShortSecretRejected() {
        env.setProperty("gateway4j.env", "prod");
        strongValues().forEach(env::setProperty);
        env.setProperty("gateway4j.debug.shadow-token", "ab123"); // 5 位
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> guard.postProcessEnvironment(env, null));
        assertTrue(ex.getMessage().contains("GATEWAY4J_SHADOW_TOKEN"));
    }

    @Test
    void prodWithCommonWeakValueRejected() {
        env.setProperty("gateway4j.env", "prod");
        strongValues().forEach(env::setProperty);
        // 长度 ≥ 8 但落在常见弱值表 → 同样拒
        env.setProperty("gateway4j.open-api.app-secret", "password");
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> guard.postProcessEnvironment(env, null));
        assertTrue(ex.getMessage().contains("GATEWAY4J_OPEN_API_SECRET"));
        assertFalse(ex.getMessage().contains("password123"), "不得回显值");
    }

    // ---- DB 账号规则（只比相等，不看长度）-----------------------------------

    @Test
    void prodWithForbiddenDbUsernameRejectedValueFree() {
        env.setProperty("gateway4j.env", "prod");
        strongValues().forEach(env::setProperty);
        env.setProperty("framework4j.datasource.datasources.default.username", "admin");
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> guard.postProcessEnvironment(env, null));
        assertTrue(ex.getMessage().contains("GATEWAY4J_DB_USERNAME"),
                "账号违规同样要列 env 键名：" + ex.getMessage());
    }

    @Test
    void prodWithNonDefaultShortUsernamePasses() {
        env.setProperty("gateway4j.env", "prod");
        strongValues().forEach(env::setProperty);
        // 账号名不受长度/弱值规则约束（只比「是否等于禁止账号」）
        env.setProperty("framework4j.datasource.datasources.default.username", "ops");
        assertDoesNotThrow(() -> guard.postProcessEnvironment(env, null));
    }

    // ---- ⑤ signing-key 为空在 prod 下 WARN 不拒 -----------------------------

    @Test
    void prodWithEmptySigningKeyWarnsButPasses() {
        env.setProperty("gateway4j.env", "prod");
        strongValues().forEach(env::setProperty); // 管理面形态（含 access-token 标记属性）
        assertDoesNotThrow(() -> guard.postProcessEnvironment(env, null));
        assertTrue(logAppender.list.stream()
                        .filter(e -> e.getLevel() == Level.WARN)
                        .map(ILoggingEvent::getFormattedMessage)
                        .anyMatch(msg -> msg.contains("gateway4j.import.signing-key")),
                "prod + signing-key 为空必须 WARN 一次（诚实降级口径）");
    }

    @Test
    void gatewayShapeWithoutAdminMarkerDoesNotWarnSigningKey() {
        env.setProperty("gateway4j.env", "prod");
        // 数据面形态：无 access-token 键，只有两侧都有的键
        env.setProperty("framework4j.datasource.datasources.default.password", "pr0d-db-Passw0rd!");
        env.setProperty("framework4j.datasource.datasources.default.username", "ops_gateway4j");
        env.setProperty("gateway4j.open-api.app-secret", "pr0d-open-api-secret-value");
        env.setProperty("gateway4j.debug.shadow-token", "pr0d-shadow-token-value");
        assertDoesNotThrow(() -> guard.postProcessEnvironment(env, null));
        assertFalse(logAppender.list.stream()
                .filter(e -> e.getLevel() == Level.WARN)
                .map(ILoggingEvent::getFormattedMessage)
                .anyMatch(msg -> msg.contains("signing-key")),
                "数据面 JVM 没有导入功能，不应提示 signing-key WARN");
    }

    // ---- 跳过语义与严格判定 --------------------------------------------------

    @Test
    void blankSecretValueIsSkippedAsExplicitDisable() {
        env.setProperty("gateway4j.env", "prod");
        strongValues().forEach(env::setProperty);
        // 显式置空 = 关闭影子链路（admin yml 注释口径），不算违规
        env.setProperty("gateway4j.debug.shadow-token", "");
        assertDoesNotThrow(() -> guard.postProcessEnvironment(env, null));
    }

    @Test
    void missingKeysAreSkippedOnGatewayShape() {
        env.setProperty("gateway4j.env", "prod");
        // gateway-boot 的 yml 不含 framework4j.access-token —— 属性缺失整键跳过
        env.setProperty("framework4j.datasource.datasources.default.password", "pr0d-db-Passw0rd!");
        env.setProperty("framework4j.datasource.datasources.default.username", "ops_gateway4j");
        env.setProperty("gateway4j.open-api.app-secret", "pr0d-open-api-secret-value");
        env.setProperty("gateway4j.debug.shadow-token", "pr0d-shadow-token-value");
        assertDoesNotThrow(() -> guard.postProcessEnvironment(env, null));
    }

    @Test
    void anyNonLenientEnvValueIsStrict() {
        env.setProperty("gateway4j.env", "staging");
        devDefaultValues().forEach(env::setProperty);
        assertThrows(IllegalStateException.class, () -> guard.postProcessEnvironment(env, null),
                "宽松集合之外的一切取值都按生产口径 fail-fast");
    }

    // ---- S19-B1 补：三态开关 × env=default/prod 矩阵 -------------------------
    // gateway4j.env 同时是数据面路由环境标识（ConfigService.ENV_PROPERTY），校验与否
    // 必须由独立的 gateway4j.security.startup-check（env 名 GATEWAY4J_STARTUP_CHECK）
    // 三态开关控制：auto（缺省=现行为）/ strict（无条件严格）/ off（永不）。

    @Test
    void matrixAutoWithDefaultEnvSkipsChecks() {
        env.setProperty("gateway4j.env", "default");
        env.setProperty(StartupSecretGuard.STARTUP_CHECK_PROPERTY, "auto");
        devDefaultValues().forEach(env::setProperty);
        assertDoesNotThrow(() -> guard.postProcessEnvironment(env, null),
                "auto + default（宽松 env）必须放行（现行为不变）");
        assertLenientSkipInfoLogged();
    }

    @Test
    void matrixAutoWithProdEnvAndDefaultsRefuses() {
        env.setProperty("gateway4j.env", "prod");
        env.setProperty(StartupSecretGuard.STARTUP_CHECK_PROPERTY, "auto");
        devDefaultValues().forEach(env::setProperty);
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> guard.postProcessEnvironment(env, null),
                "auto + prod + 缺省密钥必须拒启（现行为不变）");
        assertTrue(ex.getMessage().contains("GATEWAY4J_DB_PASSWORD"));
        // auto 态不注明「开关强制」（强制只发生在 strict 态）
        assertFalse(ex.getMessage().contains("强制"));
    }

    @Test
    void matrixStrictForcesChecksEvenOnDefaultEnv() {
        env.setProperty("gateway4j.env", "default");
        env.setProperty(StartupSecretGuard.STARTUP_CHECK_PROPERTY, "strict");
        devDefaultValues().forEach(env::setProperty);
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> guard.postProcessEnvironment(env, null),
                "strict 必须无视宽松 env 强制校验——「想严格校验」不再被迫路由环境");
        // 守卫文案注明严格态是被开关强制的
        assertTrue(ex.getMessage().contains("GATEWAY4J_STARTUP_CHECK=strict"),
                "strict 强制时消息必须注明：" + ex.getMessage());
        assertTrue(ex.getMessage().contains("GATEWAY4J_DB_PASSWORD"));
    }

    @Test
    void matrixStrictPassesStrongSecretsOnDefaultEnv() {
        env.setProperty("gateway4j.env", "default");
        env.setProperty(StartupSecretGuard.STARTUP_CHECK_PROPERTY, "strict");
        strongValues().forEach(env::setProperty);
        assertDoesNotThrow(() -> guard.postProcessEnvironment(env, null),
                "strict + 合规密钥照常放行");
    }

    @Test
    void matrixOffNeverChecksEvenOnProd() {
        env.setProperty("gateway4j.env", "prod");
        env.setProperty(StartupSecretGuard.STARTUP_CHECK_PROPERTY, "off");
        devDefaultValues().forEach(env::setProperty);
        assertDoesNotThrow(() -> guard.postProcessEnvironment(env, null),
                "off 显式逃生口：prod + 全缺省也不拒启");
        assertTrue(logAppender.list.stream()
                        .filter(e -> e.getLevel() == Level.INFO)
                        .map(ILoggingEvent::getFormattedMessage)
                        .anyMatch(msg -> msg.contains("=off")),
                "off 态必须打一行 INFO 说明校验已关闭");
    }

    @Test
    void lenientEnvInfoMentionsRouteEnvironmentCoupling() {
        env.setProperty("gateway4j.env", "dev");
        devDefaultValues().forEach(env::setProperty);
        assertDoesNotThrow(() -> guard.postProcessEnvironment(env, null));
        assertLenientSkipInfoLogged();
        assertTrue(logAppender.list.stream()
                        .map(ILoggingEvent::getFormattedMessage)
                        .anyMatch(msg -> msg.contains("GATEWAY4J_STARTUP_CHECK=strict")),
                "宽松态 INFO 必须提示「只想要严格校验请设 GATEWAY4J_STARTUP_CHECK=strict」");
    }

    @Test
    void unrecognizedStartupCheckValueFallsBackToAutoWithWarn() {
        env.setProperty("gateway4j.env", "prod");
        env.setProperty(StartupSecretGuard.STARTUP_CHECK_PROPERTY, "STRICK");
        devDefaultValues().forEach(env::setProperty);
        // 拼写错误回退 auto：prod 仍严格（不会意外放行），且 WARN 一行
        assertThrows(IllegalStateException.class, () -> guard.postProcessEnvironment(env, null));
        assertTrue(logAppender.list.stream()
                        .filter(e -> e.getLevel() == Level.WARN)
                        .map(ILoggingEvent::getFormattedMessage)
                        .anyMatch(msg -> msg.contains("无法识别")),
                "无法识别的取值必须 WARN");
    }

    private void assertLenientSkipInfoLogged() {
        assertTrue(logAppender.list.stream()
                        .filter(e -> e.getLevel() == Level.INFO)
                        .map(ILoggingEvent::getFormattedMessage)
                        .anyMatch(msg -> msg.contains("跳过启动密钥校验")),
                "宽松形态必须打一行跳过 INFO");
    }

    // ---- 防漂移钉：常量表缺省值 = 两侧 yml 占位缺省值 -------------------------

    /**
     * 解析 admin-boot / gateway-boot 的 application.yml，要求：表中每个键只要出现在
     * yml 里，其 {@code ${GATEWAY4J_X:缺省}} 的缺省段必须与常量表完全一致；且 admin
     * 侧六个 env 占位齐全、gateway 侧两侧共用键齐全——占位被改名/漏写/换缺省值时本钉变红。
     */
    @Test
    void devDefaultsInTableMustMatchYmlPlaceholders() throws IOException {
        Path adminYml = locateYml("gateway4j-admin-boot");
        Path gatewayYml = locateYml("gateway4j-gateway-boot");
        String admin = Files.readString(adminYml);
        String gateway = Files.readString(gatewayYml);

        List<String> adminMustHave = List.of("GATEWAY4J_DB_PASSWORD", "GATEWAY4J_DB_USERNAME",
                "GATEWAY4J_JWT_SECRET", "GATEWAY4J_JWT_HASH_SALT",
                "GATEWAY4J_OPEN_API_SECRET", "GATEWAY4J_SHADOW_TOKEN");
        List<String> gatewayMustHave = List.of("GATEWAY4J_DB_PASSWORD", "GATEWAY4J_DB_USERNAME",
                "GATEWAY4J_OPEN_API_SECRET", "GATEWAY4J_SHADOW_TOKEN");

        for (StartupSecretGuard.SecretSpec spec : StartupSecretGuard.SPECS) {
            Pattern placeholder = Pattern.compile(
                    "\\$\\{" + Pattern.quote(spec.envName()) + ":([^}]*)\\}");
            Matcher adminMatch = placeholder.matcher(admin);
            if (adminMatch.find()) {
                assertEquals(spec.devDefault(), adminMatch.group(1),
                        adminYml + " 的 " + spec.envName() + " 缺省值与守卫常量表漂移");
            }
            Matcher gatewayMatch = placeholder.matcher(gateway);
            if (gatewayMatch.find()) {
                assertEquals(spec.devDefault(), gatewayMatch.group(1),
                        gatewayYml + " 的 " + spec.envName() + " 缺省值与守卫常量表漂移");
            }
        }
        for (String envName : adminMustHave) {
            assertTrue(admin.contains(envName + ":"), adminYml + " 必须有 " + envName + " 占位");
        }
        for (String envName : gatewayMustHave) {
            assertTrue(gateway.contains(envName + ":"), gatewayYml + " 必须有 " + envName + " 占位");
        }
        // S19-B1 补：三态开关占位两侧齐全，缺省段恒为 auto（改名/换缺省直接红）
        Pattern startupCheck = Pattern.compile(
                "\\$\\{GATEWAY4J_STARTUP_CHECK:([^}]*)\\}");
        Matcher adminCheck = startupCheck.matcher(admin);
        Matcher gatewayCheck = startupCheck.matcher(gateway);
        assertTrue(adminCheck.find(), adminYml + " 必须有 GATEWAY4J_STARTUP_CHECK 占位");
        assertTrue(gatewayCheck.find(), gatewayYml + " 必须有 GATEWAY4J_STARTUP_CHECK 占位");
        assertEquals("auto", adminCheck.group(1), "admin 侧开关缺省必须是 auto");
        assertEquals("auto", gatewayCheck.group(1), "gateway 侧开关缺省必须是 auto");
    }

    private static Path locateYml(String bootModule) throws IOException {
        List<Path> candidates = List.of(
                Path.of("..", bootModule, "src", "main", "resources", "application.yml"),
                Path.of(bootModule, "src", "main", "resources", "application.yml"));
        return candidates.stream()
                .filter(Files::exists)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException(
                        "找不到 " + bootModule + " 的 application.yml（防漂移钉按文件系统相对路径解析）"));
    }
}
