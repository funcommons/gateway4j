package fun.commons.gateway4j.gateway;

import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.MapPropertySource;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * S19-B1 gateway-boot 启动密钥守卫钉（docs/archive/ui-v2/实施契约.md §16.2 S19-B1；与
 * admin-boot 的 {@code StartupSecretGuardFailFastTest} 同口径，数据面侧被检键少
 * JWT secret / hash salt——gateway-boot 的 yml 不配置 framework4j.access-token）。
 *
 * <p><b>拒启时机</b>：守卫是 {@code EnvironmentPostProcessor}，在
 * {@code SpringApplication.prepareEnvironment} 阶段抛异常——早于 ServerAutoConfiguration
 * 的 configInitializer 查库 / 连 Redis / Netty 监听端口，所以拒启用例<b>不需要
 * Testcontainers</b>。违规键用命令行参数显式钉成开发缺省值（命令行参数在 EPP 阶段
 * 可见且优先级最高；{@code SpringApplicationBuilder.properties(...)} 落在
 * defaultProperties 最低优先级，会被 yml 占位覆盖，不用）。</p>
 *
 * <p><b>放行态</b>：prod + 全部被检键非缺省长值 → 必须能真实起来。容器与迁移复用
 * {@link SharedContainers}（与 {@link GatewayBootApplicationSmokeTest} 同源：
 * 类专属空库 + Flyway filesystem 迁移 + 独立 Redis db index），连接串经
 * {@code ApplicationContextInitializer} 以 addFirst 注入——initializer 在
 * prepareContext（EPP 之后）才执行，守卫看到的仍是命令行里的强值（放行），
 * refresh 连库用的是容器真实凭据（admin/test@2026）。</p>
 */
class StartupSecretGuardFailFastTest {

    /**
     * prod + 两侧共用被检键全部保持开发缺省 → 启动期拒启（不触库/Redis/端口）。
     * 没有守卫的话，本用例会走到 configInitializer 查库阶段抛别的异常——断言的
     * 键名清单保证红的原因是守卫本身。
     */
    @Test
    void prodWithDevDefaultsMustRefuseStartupBeforeAnyInfrastructure() {
        assertThatThrownBy(() -> new SpringApplicationBuilder(Gateway4jGatewayApplication.class)
                .run(
                        "--gateway4j.env=prod",
                        "--server.port=0",
                        // 显式钉住违规态：数据面被检键 = 开发缺省字面量（与 yml 占位同源）
                        "--framework4j.datasource.datasources.default.password=test@2026",
                        "--framework4j.datasource.datasources.default.username=admin",
                        "--gateway4j.open-api.app-secret=dev-test-secret-key",
                        "--gateway4j.debug.shadow-token=local-debug-shadow"))
                .isInstanceOf(IllegalStateException.class)
                .hasStackTraceContaining("GATEWAY4J_DB_PASSWORD")
                .hasStackTraceContaining("GATEWAY4J_DB_USERNAME")
                .hasStackTraceContaining("GATEWAY4J_OPEN_API_SECRET")
                .hasStackTraceContaining("GATEWAY4J_SHADOW_TOKEN")
                .hasStackTraceContaining("设置 env")
                // 消息绝不回显值（守卫异常不被 Boot 包裹，top message 即守卫消息）
                .hasMessageNotContainingAny("test@2026", "dev-test-secret-key");
    }

    /**
     * 放行态：prod + 全部被检键为非缺省长值 → 上下文真实起来（含启动期 loadAllConfig
     * 查库与 Redis 订阅），证明 fail-fast 只拦违规态、不误伤合规生产形态。
     */
    @Test
    void prodWithStrongSecretsBootsUpAgainstSharedContainers() {
        // schema 必须先于 refresh 存在（configInitializer 启动即查 gw_route/gw_plugin）：
        // 类专属空库按类各跑一遍 admin-boot 迁移（与冒烟测试同法）
        SharedContainers.migrateSchema(StartupSecretGuardFailFastTest.class);
        String dbUrl = SharedContainers.freshDatabaseUrl(StartupSecretGuardFailFastTest.class);
        ConfigurableApplicationContext context =
                new SpringApplicationBuilder(Gateway4jGatewayApplication.class)
                        .initializers(ctx -> {
                            // EPP 之后才注入：守卫看不到它，refresh 连接用它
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
                                "--spring.flyway.enabled=false",
                                "--gateway4j.env=prod",
                                // 全部被检键 = 非缺省长值（守卫放行）；DB 用户/口令对
                                // 连接不生效（被上面的 initializer 覆盖回容器凭据）
                                "--framework4j.datasource.datasources.default.username=ops_gateway4j",
                                "--framework4j.datasource.datasources.default.password=pr0d-db-Passw0rd!",
                                "--gateway4j.open-api.app-secret=pr0d-open-api-secret-value",
                                "--gateway4j.debug.shadow-token=pr0d-shadow-token-value");
        try (context) {
            assertThat(context.isRunning()).as("prod 合规形态必须能起来").isTrue();
        }
    }
}
