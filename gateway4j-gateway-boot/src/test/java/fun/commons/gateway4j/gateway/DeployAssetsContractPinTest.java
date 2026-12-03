package fun.commons.gateway4j.gateway;

import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * S19-B5 打回①（二次实播）部署资产契约钉：logback 文件日志落在 tmpfs /app/logs，
 * 而 tmpfs 挂载会盖掉镜像里 mkdir+chown 预建的目录——属主/权限不在 compose 里显式
 * 给（uid/gid 对齐 Dockerfile 的 10001、mode=）就是内核 tmpfs 缺省 root:root 0755，
 * 非 root 的 gw4j 写入 Permission denied → 容器 exit 1 重启循环（RestartCount=8
 * 实播）。本钉断言 admin/gateway 两侧 tmpfs 路径 == 两侧 logback-spring.xml 缺省
 * 文件名的目录部分、uid/gid == Dockerfile groupadd/useradd 的 N、条目含 mode=。
 * 改 uid 不改 compose 即红。
 */
class DeployAssetsContractPinTest {

    @Test
    @SuppressWarnings("unchecked")
    void tmpfsMustMatchLogbackDirAndDockerfileUid() throws IOException {
        Map<String, Object> compose = new Yaml().load(Files.readString(repoRoot().resolve("deploy/docker-compose.yml")));
        Map<String, Object> services = (Map<String, Object>) compose.get("services");
        for (String svc : List.of("admin", "gateway")) {
            List<String> tmpfs = (List<String>) ((Map<String, Object>) services.get(svc)).get("tmpfs");
            assertThat(tmpfs).as("%s 服务必须挂 /app/logs tmpfs", svc).isNotNull().hasSize(1);
            int gid = Integer.parseInt(firstGroup(dockerfile(svc), "groupadd\\s+--gid\\s+(\\d+)"));
            int uid = Integer.parseInt(firstGroup(dockerfile(svc), "useradd\\s+--uid\\s+(\\d+)"));

            String[] parts = tmpfs.get(0).split(":", 2);
            assertThat(parts[0]).as("%s tmpfs 路径必须以 logback 缺省目录收尾（logs）", svc)
                    .endsWith("/" + logbackDefaultDir(svc));
            assertThat(parts.length > 1 ? parts[1] : "")
                    .as("%s tmpfs 必须显式给属主与权限（tmpfs 盖镜像目录）", svc)
                    .contains("uid=" + uid).contains("gid=" + gid).contains("mode=");
        }
    }

    @SuppressWarnings("unchecked")
    private static String logbackDefaultDir(String svc) throws IOException {
        String xml = Files.readString(repoRoot().resolve(
                "gateway4j-" + svc + "-boot/src/main/resources/logback-spring.xml"));
        Matcher m = Pattern.compile("defaultValue=\"([^\"]+)\"").matcher(xml);
        assertThat(m.find()).as(svc + " logback 必须有 springProperty defaultValue").isTrue();
        int slash = m.group(1).lastIndexOf('/');
        return slash < 0 ? "." : m.group(1).substring(0, slash);
    }

    private static String dockerfile(String svc) throws IOException {
        return Files.readString(repoRoot().resolve("deploy/Dockerfile." + svc));
    }

    private static String firstGroup(String text, String regex) {
        Matcher m = Pattern.compile(regex).matcher(text);
        assertThat(m.find()).as("Dockerfile 必须含 " + regex).isTrue();
        return m.group(1);
    }

    private static Path repoRoot() {
        return List.of(Path.of(".."), Path.of(".")).stream()
                .filter(p -> p.resolve("deploy/docker-compose.yml").toFile().exists())
                .findFirst().orElseThrow();
    }
}
