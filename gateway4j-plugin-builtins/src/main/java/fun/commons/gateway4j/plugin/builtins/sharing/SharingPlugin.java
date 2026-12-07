package fun.commons.gateway4j.plugin.builtins.sharing;

import fun.commons.gateway4j.plugin.api.AbstractGatewayPlugin;
import fun.commons.gateway4j.plugin.api.GatewayPlugin;
import fun.commons.gateway4j.plugin.api.PluginChain;
import fun.commons.gateway4j.plugin.builtins.BuiltinPluginConstants;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 共享插件（S23-B3 单链合并）。S23-B2 引擎换单链洋葱后，成对的
 * {@code sharing-post} 已无存在必要——本类单实例，前置段把既有插件写入的
 * {@code gw4j:shared:*} 属性以 {@code X-Gw4j-<key>} 请求头<b>真的传播</b>给下游
 * （旧实现 mutate 结果被丢弃，是死代码）。
 *
 * <p><b>排序约束</b>：须排在写入共享数据的插件之后（它只看得到排在它前面的插件的
 * 前置段已写入的数据——洋葱模型里后位插件的前置段晚于前位插件执行，但本插件只
 * 在自己 execute 时读一次属性，之后写入的共享数据它看不见）。</p>
 *
 * <p>{@code phase()=PRE}（F 步裁决落地：实际只在前置段干活，描述性元数据必须如实——
 * AROUND 会误导运行态目录的 {@code stages} 与统计标签）。</p>
 */
public class SharingPlugin extends AbstractGatewayPlugin {

    private static final String SHARED_DATA_PREFIX = "gw4j:shared:";

    public SharingPlugin() {
        super(BuiltinPluginConstants.SHARING, "共享插件", GatewayPlugin.PHASE_PRE, 4);
    }

    @Override
    public Mono<Void> execute(ServerWebExchange exchange, PluginChain chain) {
        List<Map.Entry<String, Object>> shared = new ArrayList<>();
        for (Map.Entry<String, Object> entry : exchange.getAttributes().entrySet()) {
            if (entry.getKey().startsWith(SHARED_DATA_PREFIX)) {
                shared.add(entry);
            }
        }
        // 无共享数据 → 透传原 exchange（不 mutate，零开销锚）
        if (shared.isEmpty()) {
            return chain.execute(exchange);
        }
        // 有共享数据 → 真的传播：X-Gw4j-<key> 头随转发请求到达上游
        ServerWebExchange mutated = exchange.mutate().request(builder -> {
            for (Map.Entry<String, Object> entry : shared) {
                builder.header("X-Gw4j-" + entry.getKey().substring(SHARED_DATA_PREFIX.length()),
                        String.valueOf(entry.getValue()));
            }
        }).build();
        return chain.execute(mutated);
    }

    public static void setSharedData(ServerWebExchange exchange, String key, Object value) {
        exchange.getAttributes().put(SHARED_DATA_PREFIX + key, value);
    }

    @SuppressWarnings("unchecked")
    public static <T> T getSharedData(ServerWebExchange exchange, String key) {
        return (T) exchange.getAttribute(SHARED_DATA_PREFIX + key);
    }
}
