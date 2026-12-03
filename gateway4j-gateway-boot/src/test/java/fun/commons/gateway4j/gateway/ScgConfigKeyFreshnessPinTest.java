package fun.commons.gateway4j.gateway;

import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * S20-B2 运维残留清理②：SCG 4.3 配置键新前缀契约钉。
 *
 * <p>背景：Spring Cloud Gateway 4.3 起 webflux 侧配置键整体改名
 * {@code spring.cloud.gateway.* → spring.cloud.gateway.server.webflux.*}
 * （jar 内 {@code spring-configuration-metadata.json} 全部标
 * {@code deprecation(replacement=…, since=4.3.0)}）。兼容仅靠 SCG 自己的
 * {@code GatewayServerWebfluxPropertiesMigrationListener} 临时映射
 * （{@code routes}/{@code default-filters} 两个列表键，class path 无
 * spring-boot-properties-migrator 时其余旧键<b>根本不绑定</b>），启动日志会打
 * 「The use of configuration keys that have been renamed was found…」告警，
 * 下次升版即断。S20-B2 已把 {@code application.yml} 的 {@code routes: []}
 * 搬进新前缀，本钉防回潮：</p>
 *
 * <ol>
 *   <li><b>静态契约</b>：两侧 boot 的 {@code application.yml} 里，凡挂在
 *       {@code spring.cloud.gateway.} 下的键必须位于
 *       {@code spring.cloud.gateway.server.webflux.} 子空间——SCG 4.3.2 元数据里
 *       该子空间外的一切 {@code spring.cloud.gateway.*} 属性都已弃用并指名
 *       server.webflux 替代键，无一例外；</li>
 *   <li><b>防空转</b>：两侧 yml 至少要真的有一个 server.webflux 键（防止整段
 *       误删让断言空过）；</li>
 *   <li>运行时钉（旧键无遗留映射 property source）见
 *       {@code GatewayBootApplicationSmokeTest}/{@code AdminBootApplicationSmokeTest}。</li>
 * </ol>
 *
 * <p>注意边界：<b>用户粘贴导入的 SCG YAML 格式</b>（前端 {@code scgYaml.ts} 解析、
 * 管理面导入/模拟器的「原生 SCG 路由」形态）沿用 {@code spring.cloud.gateway.routes}
 * 旧前缀是<b>产品对外契约</b>（用户习惯写法，导入时逐键翻译），不在本钉射程内——
 * 本钉只看两个 boot 模块的进程级 {@code application.yml}。</p>
 */
class ScgConfigKeyFreshnessPinTest {

    private static final String GATEWAY_NS = "spring.cloud.gateway.";
    private static final String NEW_WEBFLUX_NS = "spring.cloud.gateway.server.webflux.";

    @Test
    void bootApplicationYmlsCarryNoDeprecatedScgKeys() throws IOException {
        for (String bootModule : List.of("gateway4j-gateway-boot", "gateway4j-admin-boot")) {
            Path yml = locateYml(bootModule);
            Map<String, Object> flat = new TreeMap<>();
            flatten("", new Yaml().load(Files.readString(yml)), flat);

            List<String> gatewayKeys = flat.keySet().stream()
                    .filter(k -> k.startsWith(GATEWAY_NS))
                    .toList();

            assertThat(gatewayKeys)
                    .as("%s 的 application.yml 必须真的配置了 SCG（防整段误删让本钉空过）",
                            bootModule)
                    .isNotEmpty();

            assertThat(gatewayKeys)
                    .as("%s 的 application.yml 中 spring.cloud.gateway.* 键必须全部落在新前缀"
                            + "%s 下（SCG 4.3 弃用旧前缀，兼容只是临时迁移映射，下次升版即断；"
                            + "违规键: %s）",
                            bootModule, NEW_WEBFLUX_NS,
                            gatewayKeys.stream().filter(k -> !k.startsWith(NEW_WEBFLUX_NS)).toList())
                    .allMatch(k -> k.startsWith(NEW_WEBFLUX_NS));
        }
    }

    /** 点分展平：map 递归；list/scalar 视为叶子（boot yml 里无 list-of-map 键配置）。 */
    @SuppressWarnings("unchecked")
    private static void flatten(String prefix, Object node, Map<String, Object> out) {
        if (node instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> e : ((LinkedHashMap<?, ?>) map).entrySet()) {
                String key = prefix.isEmpty() ? String.valueOf(e.getKey())
                        : prefix + "." + e.getKey();
                flatten(key, e.getValue(), out);
            }
        } else if (node != null) {
            out.put(prefix, node);
        }
    }

    private static Path locateYml(String bootModule) {
        List<Path> candidates = List.of(
                Path.of("..", bootModule, "src", "main", "resources", "application.yml"),
                Path.of(bootModule, "src", "main", "resources", "application.yml"));
        return candidates.stream()
                .filter(Files::exists)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("找不到 " + bootModule + " 的 application.yml"));
    }
}
