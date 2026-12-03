package fun.commons.gateway4j.gateway.config;

import org.springframework.core.env.Environment;

import java.net.InetAddress;
import java.util.Locale;

/**
 * S19-B4 多实例一致性：数据面实例标识（{@code MetricsSnapshotPublisher} 的 Redis
 * field 后缀 / {@code ConfigSyncStatusPublisher} 的 field 名）。多实例部署下每实例
 * 必须写自己的 field，后写不得覆盖他实例。
 *
 * <p>解析顺序（每次发布时调用——不是构造期一次性解析）：</p>
 * <ol>
 *   <li>{@code gateway4j.instance-id} 显式覆盖（多实例共用宿主/容器的部署形态、以及
 *       {@code server.port=0} 的测试都靠它拿稳定且互异的 id）；</li>
 *   <li>{@code local.server.port}（Web 服务器初始化后由 Boot 写进 Environment 的真实
 *       监听端口——随机端口场景的正确值；首次装载发生在端口就绪前，取不到）；</li>
 *   <li>{@code server.port} 配置值；缺省 {@code 9300}（与原 ConfigSyncStatusPublisher
 *       的 {@code resolveInstanceId} 口径一致）。</li>
 * </ol>
 *
 * <p>{@code #} 是 {@code MetricsSnapshotPublisher} 的 field 分隔符（{@code path#id}），
 * 实例标识里的 {@code #} 一律替换成 {@code _}，保证 field 解析无双义。</p>
 */
final class DataPlaneInstanceId {

    /** 显式覆盖属性键（yml / 启动参数 / env 均可）。 */
    static final String PROPERTY = "gateway4j.instance-id";

    private DataPlaneInstanceId() {}

    /** 解析实例标识（每次发布调用；详见类注释的顺序与 sanitize 规则）。 */
    static String resolve(Environment environment) {
        String override = environment != null ? environment.getProperty(PROPERTY) : null;
        if (override != null && !override.isBlank()) {
            return sanitize(override);
        }
        String host;
        try {
            host = InetAddress.getLocalHost().getHostName();
        } catch (Exception e) {
            host = "unknown-host";
        }
        String port = environment != null ? environment.getProperty("local.server.port") : null;
        if (port == null || port.isBlank()) {
            port = environment != null ? environment.getProperty("server.port") : null;
        }
        if (port == null || port.isBlank()) {
            port = "9300";
        }
        return sanitize(host + ":" + port);
    }

    /** {@code #}（field 分隔符）替换为 {@code _}，去首尾空白；空白 id 兜底 {@code unknown}。 */
    static String sanitize(String id) {
        String cleaned = id == null ? "" : id.trim().replace("#", "_");
        return cleaned.isEmpty() ? "unknown" : cleaned.toLowerCase(Locale.ROOT);
    }
}
