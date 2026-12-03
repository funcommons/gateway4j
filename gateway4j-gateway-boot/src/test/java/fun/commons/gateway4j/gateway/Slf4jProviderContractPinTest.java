package fun.commons.gateway4j.gateway;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URL;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * S20-B2 运维残留清理①：SLF4J 单 provider 契约钉。
 *
 * <p>背景：pom 曾声明 {@code spring-boot-starter-log4j2}（历史遗留，实际门面是
 * logback——framework4j-redis 传递引入 {@code spring-boot-starter → starter-logging}
 * 在前，两侧 {@code logback-spring.xml} 才是真正的日志配置），class path 上同时存在
 * logback 与 log4j2 两个 {@code SLF4JServiceProvider}，每次启动都打
 * {@code SLF4J(W): Class path contains multiple SLF4J providers}（容器日志里也有）。
 * S20-B2 摘除三处 pom 的 log4j2 starter 后本钉固化结果：class path 上
 * {@code META-INF/services/org.slf4j.spi.SLF4JServiceProvider} 资源<b>恰好 1 个</b>
 * 且内容是 logback 的 {@code LogbackServiceProvider}——再有人把第二家 SLF4J 实现
 * （log4j2 / slf4j-simple / slf4j-nop …）带进 boot 模块 class path 时这里变红。</p>
 */
class Slf4jProviderContractPinTest {

    private static final String PROVIDER_RESOURCE =
            "META-INF/services/org.slf4j.spi.SLF4JServiceProvider";

    @Test
    void classpathCarriesExactlyOneSlf4jProviderAndItIsLogback() throws IOException {
        ClassLoader cl = Slf4jProviderContractPinTest.class.getClassLoader();
        Enumeration<URL> resources = cl.getResources(PROVIDER_RESOURCE);
        List<String> providerClasses = new ArrayList<>();
        List<String> providerSources = new ArrayList<>();
        while (resources.hasMoreElements()) {
            URL url = resources.nextElement();
            try (var in = url.openStream()) {
                providerClasses.add(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).trim());
            }
            providerSources.add(url.toString());
        }

        assertThat(providerSources)
                .as("class path 上的 SLF4J provider 资源必须恰好 1 个（多 provider 会触发"
                        + "『Class path contains multiple SLF4J providers』启动告警，"
                        + "实际命中的资源: %s）", providerSources)
                .hasSize(1);
        assertThat(providerClasses.get(0))
                .as("唯一的 SLF4J provider 必须是 logback（logback-spring.xml 是两侧 boot"
                        + " 模块的真实日志配置）")
                .contains("ch.qos.logback.classic.spi.LogbackServiceProvider");
    }
}
