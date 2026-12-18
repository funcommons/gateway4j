package fun.commons.gateway4j.adminboot;

import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.MapPropertySource;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * S19-B1 admin-boot 启动密钥守卫钉（docs/archive/ui-v2/实施契约.md §16.2 S19-B1）。
 *
 * <p><b>拒启时机</b>：守卫是 {@code EnvironmentPostProcessor}，在
 * {@code SpringApplication.prepareEnvironment} 阶段抛异常——早于任何 bean 创建 /
 * 连库 / 连 Redis / 监听端口，所以拒启用例<b>不需要 Testcontainers</b>（违规态也不
 * 依赖测试机的 GATEWAY4J_* 环境变量：违规键全部用命令行参数显式钉成开发缺省值，
 * 命令行参数在 EPP 阶段可见且优先级最高）。命令行参数而非
 * {@code SpringApplicationBuilder.properties(...)}：后者落在
 * {@code defaultProperties}（最低优先级），会被 application.yml 的
 * {@code ${GATEWAY4J_*:…}} 占位覆盖。</p>
 *
 * <p><b>放行态</b>：prod + 全部被检键非缺省长值 → 必须能真实起来。连接串复用
 * {@link SharedContainers}（进程级 postgres:17 + redis:7 单例，与
 * {@link AdminBootApplicationSmokeTest} 同源），经 {@code ApplicationContextInitializer}
 * 以 addFirst 注入——initializer 在 prepareContext（EPP 之后）才执行，所以守卫看到的
 * 仍是命令行里的强值（放行），而 refresh 阶段连库用的是容器真实凭据（admin/test@2026）。</p>
 */
class StartupSecretGuardFailFastTest {

    /**
     * prod + 全部被检键保持开发缺省 → 启动期拒启，异常链消息列出全部 env 键名并附
     * 「设置 env」指引。没有守卫的话，本用例会走到连库阶段（Connection refused 之类
     * 的其它异常）而失败——断言的键名清单保证红的原因是守卫本身。
     */
    @Test
    void prodWithDevDefaultsMustRefuseStartupBeforeAnyInfrastructure() {
        assertThatThrownBy(() -> new SpringApplicationBuilder(Gateway4jAdminBootApplication.class)
                .run(
                        "--gateway4j.env=prod",
                        "--server.port=0",
                        // 显式钉住违规态：全部六键 = 开发缺省字面量（与 yml 占位同源）
                        "--framework4j.datasource.datasources.default.password=test@2026",
                        "--framework4j.datasource.datasources.default.username=admin",
                        "--framework4j.access-token.secret-key=gateway4j-dev-secret-key-0123456789abcdef0123456789",
                        "--framework4j.access-token.hash-salt=gateway4j-dev-hash-salt",
                        "--gateway4j.open-api.app-secret=dev-test-secret-key",
                        "--gateway4j.debug.shadow-token=local-debug-shadow"))
                .isInstanceOf(IllegalStateException.class)
                .hasStackTraceContaining("GATEWAY4J_DB_PASSWORD")
                .hasStackTraceContaining("GATEWAY4J_DB_USERNAME")
                .hasStackTraceContaining("GATEWAY4J_JWT_SECRET")
                .hasStackTraceContaining("GATEWAY4J_JWT_HASH_SALT")
                .hasStackTraceContaining("GATEWAY4J_OPEN_API_SECRET")
                .hasStackTraceContaining("GATEWAY4J_SHADOW_TOKEN")
                .hasStackTraceContaining("设置 env")
                // 消息绝不回显值（守卫异常不被 Boot 包裹，top message 即守卫消息）
                .hasMessageNotContainingAny("test@2026", "gateway4j-dev-secret-key");
    }

    /**
     * S19-B1 补（开关与路由环境解耦）：env=default + startup-check=strict → 无条件
     * 严格校验，缺省密钥照样拒启，且消息注明「由 GATEWAY4J_STARTUP_CHECK=strict
     * 强制」。同样走命令行参数（EPP 阶段可见且优先级最高；properties() 落
     * defaultProperties 会被 yml 占位覆盖——见类注释）。
     */
    @Test
    void strictStartupCheckForcesRefusalEvenOnDefaultEnv() {
        assertThatThrownBy(() -> new SpringApplicationBuilder(Gateway4jAdminBootApplication.class)
                .run(
                        "--gateway4j.env=default",
                        "--gateway4j.security.startup-check=strict",
                        "--server.port=0",
                        // 违规态钉住两键即可证明校验确实发生了（auto 态下 default env 会放行）
                        "--framework4j.datasource.datasources.default.password=test@2026",
                        "--framework4j.access-token.secret-key=gateway4j-dev-secret-key-0123456789abcdef0123456789"))
                .isInstanceOf(IllegalStateException.class)
                .hasStackTraceContaining("GATEWAY4J_DB_PASSWORD")
                .hasStackTraceContaining("GATEWAY4J_JWT_SECRET")
                // strict 强制的注明：default env 被拦的根因是开关而非 env
                .hasStackTraceContaining("GATEWAY4J_STARTUP_CHECK=strict");
    }

    /**
     * 放行态：prod + 全部被检键为非缺省长值 → 上下文真实起来（连库/连 Redis/监听
     * 端口全部走通），证明 fail-fast 只拦违规态、不误伤合规生产形态。
     */
    @Test
    void prodWithStrongSecretsBootsUpAgainstSharedContainers() {
        String dbUrl = SharedContainers.freshDatabaseUrl(StartupSecretGuardFailFastTest.class);
        ConfigurableApplicationContext context =
                new SpringApplicationBuilder(Gateway4jAdminBootApplication.class)
                        .initializers(ctx -> {
                            // EPP 之后才注入：守卫看不到它，refresh 连接用它。
                            // addFirst → 命令行强值对「连接」不生效，避免真拿强值连容器。
                            MapPropertySource connections = new MapPropertySource(
                                    "s19b1-testcontainers-connections",
                                    Map.of(
                                            "framework4j.datasource.datasources.default.url", dbUrl,
                                            "framework4j.datasource.datasources.default.username",
                                            SharedContainers.postgresUsername(),
                                            "framework4j.datasource.datasources.default.password",
                                            SharedContainers.postgresPassword(),
                                            "framework4j.redis.datasources.default.host",
                                            SharedContainers.redisHost(),
                                            "framework4j.redis.datasources.default.port",
                                            SharedContainers.redisPort(),
                                            "framework4j.redis.datasources.default.database",
                                            SharedContainers.redisDatabase(StartupSecretGuardFailFastTest.class)));
                            ctx.getEnvironment().getPropertySources().addFirst(connections);
                        })
                        .run(
                                "--server.port=0",
                                "--gateway4j.env=prod",
                                // 全部被检键 = 非缺省长值（守卫放行）；其中 DB 用户/口令
                                // 对连接不生效（被上面的 initializer 覆盖回容器凭据）
                                "--framework4j.datasource.datasources.default.username=ops_gateway4j",
                                "--framework4j.datasource.datasources.default.password=pr0d-db-Passw0rd!",
                                "--framework4j.access-token.secret-key=pr0d-jwt-secret-0123456789abcdef0123456789",
                                "--framework4j.access-token.hash-salt=pr0d-jwt-hash-salt-value",
                                "--gateway4j.open-api.app-secret=pr0d-open-api-secret-value",
                                "--gateway4j.debug.shadow-token=pr0d-shadow-token-value");
        try (context) {
            assertThat(context.isRunning()).as("prod 合规形态必须能起来").isTrue();
        }
    }
}
