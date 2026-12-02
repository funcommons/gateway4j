package fun.commons.gateway4j.gateway;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.cloud.gateway.config.HttpClientProperties;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * S14-B8 数据面默认上游超时的<b>默认值</b>钉子：application.yml 里
 * {@code spring.cloud.gateway.server.webflux.httpclient.connect-timeout=5000}（毫秒，
 * Integer）与 {@code response-timeout: 30s}（Duration）被 SCG 4.3.1 的
 * {@link HttpClientProperties} 真实读到。本类<b>不</b>加任何 httpclient 覆盖属性
 * （DB/Redis 连接串与 schema 迁移除外）——若有人删配置或改错命名空间（如回退到
 * 旧前缀 {@code spring.cloud.gateway.httpclient.*}，4.3.1 已弃用仅作迁移映射），
 * {@code connectTimeout} 回 {@code null}（Netty 渠道默认 30s）、{@code responseTimeout}
 * 回 {@code null}（<b>无限等待</b>，正是 B8 要堵的挂死上游漏洞），本用例立即红灯。
 *
 * <p>被试值生效语义（源码核实，SCG 4.3.1）：
 * {@code HttpClientFactory#createInstance} 把 {@code connectTimeout} 设为共享
 * {@code HttpClient} 的 {@code ChannelOption.CONNECT_TIMEOUT_MILLIS}；
 * {@code responseTimeout} 由 {@code NettyRoutingFilter#getResponseTimeout(route)} 在
 * 每请求读取（路由 metadata {@code response-timeout} 缺省时回退全局）。</p>
 *
 * <p>容器/迁移与 {@link GatewayBootApplicationSmokeTest} 同构。运行方式（需要本机
 * Docker）：
 * <pre>mvn -pl gateway4j-gateway-boot -am test -Dtest=DefaultUpstreamTimeoutDefaultsTest</pre>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class DefaultUpstreamTimeoutDefaultsTest {

    @DynamicPropertySource
    static void overrideFramework4jConnections(DynamicPropertyRegistry registry) {
        // S16-B3-2 共享容器：本类专属全新库 + 独立 Redis db index（值每类不同 → 上下文互不复用）
        registry.add("spring.flyway.enabled", () -> false);
        String dbUrl = SharedContainers.freshDatabaseUrl(DefaultUpstreamTimeoutDefaultsTest.class);
        registry.add("framework4j.datasource.datasources.default.url", () -> dbUrl);
        registry.add("framework4j.datasource.datasources.default.username", SharedContainers::postgresUsername);
        registry.add("framework4j.datasource.datasources.default.password", SharedContainers::postgresPassword);
        registry.add("framework4j.redis.datasources.default.host", SharedContainers::redisHost);
        registry.add("framework4j.redis.datasources.default.port", SharedContainers::redisPort);
        registry.add("framework4j.redis.datasources.default.database",
                () -> SharedContainers.redisDatabase(DefaultUpstreamTimeoutDefaultsTest.class));

        // schema 必须先于任何 bean 初始化存在（configInitializer 启动即查库）——
        // 类专属空库由 holder 按类各跑一遍 admin-boot 迁移（每类一次；空库即全量）
        SharedContainers.migrateSchema(DefaultUpstreamTimeoutDefaultsTest.class);
        // 故意不覆盖任何 spring.cloud.gateway.* —— application.yml 的默认值原样生效。
    }


    @LocalServerPort
    private int serverPort;

    @Autowired
    private HttpClientProperties httpClientProperties;

    @Test
    void applicationYmlDefaultsAreBound() {
        assertThat(httpClientProperties.getConnectTimeout())
                .as("connect-timeout 默认 5000ms（Integer，毫秒）")
                .isEqualTo(5000);
        assertThat(httpClientProperties.getResponseTimeout())
                .as("response-timeout 默认 30s（Duration）")
                .isEqualTo(Duration.ofSeconds(30));
    }
}
