package fun.commons.gateway4j.gateway;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * S19-B5 打回①：logback-spring.xml 与 Spring 标准 {@code logging.file.name} 的契约钉。
 *
 * <p>背景：compose 冒烟 FAIL——容器内非 root 用户下 logback 建不了 {@code /app/logs}
 * 目录，Boot 把日志配置错误判致命 → 容器 exit 1 重启循环。修复分三层：Dockerfile 预建
 * 目录、compose 挂 tmpfs、文件路径改走 {@code <springProperty source="logging.file.name">}
 * （运维可用标准 logging.file.name 覆盖/关闭文件日志）。本钉断言两侧 xml 都用了
 * springProperty 且 RollingFile 的 {@code <file>} 引用 {@code ${LOG_FILE}}——路径机制
 * 被改回硬编码时变红。</p>
 */
class LogbackContractPinTest {

    @Test
    void fileAppenderPathMustComeFromSpringLoggingFileName() throws IOException {
        for (String bootModule : List.of("gateway4j-gateway-boot", "gateway4j-admin-boot")) {
            String xml = Files.readString(locateXml(bootModule));
            assertThat(xml)
                    .as(bootModule + " 的 logback-spring.xml 必须经 springProperty 暴露"
                            + " logging.file.name（运维可用标准属性覆盖文件日志路径）")
                    .contains("source=\"logging.file.name\"");
            assertThat(xml)
                    .as(bootModule + " 的 RollingFile <file> 必须引用 ${LOG_FILE}")
                    .containsPattern("(?s)<file>\\$\\{LOG_FILE\\}</file>");
            assertThat(xml)
                    .as(bootModule + " 的缺省文件名必须指向 logs/gateway4j-" + appShortName(bootModule) + ".log")
                    .contains("defaultValue=\"logs/gateway4j-" + appShortName(bootModule) + ".log\"");
            // 滚动策略保持 30 天 / 1GB 量级契约
            assertThat(xml).contains("<maxHistory>30</maxHistory>").contains("<totalSizeCap>1GB</totalSizeCap>");
            assertThat(xml).as("pattern 必须带 traceId MDC").contains("%X{traceId:-}");
        }
    }

    private static String appShortName(String bootModule) {
        return bootModule.contains("admin") ? "admin" : "gateway";
    }

    private static Path locateXml(String bootModule) throws IOException {
        List<Path> candidates = List.of(
                Path.of("..", bootModule, "src", "main", "resources", "logback-spring.xml"),
                Path.of(bootModule, "src", "main", "resources", "logback-spring.xml"));
        return candidates.stream()
                .filter(Files::exists)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("找不到 " + bootModule + " 的 logback-spring.xml"));
    }
}
