package fun.commons.gateway4j.plugin.builtins.sentinel;

import com.alibaba.csp.sentinel.Entry;
import com.alibaba.csp.sentinel.SphU;
import com.alibaba.csp.sentinel.slots.block.BlockException;
import com.alibaba.csp.sentinel.slots.block.degrade.DegradeRule;
import com.alibaba.csp.sentinel.slots.block.degrade.DegradeRuleManager;
import com.alibaba.csp.sentinel.slots.block.flow.FlowRule;
import com.alibaba.csp.sentinel.slots.block.flow.FlowRuleManager;
import fun.commons.gateway4j.common.util.JsonUtils;
import fun.commons.gateway4j.plugin.api.AbstractGatewayPlugin;
import fun.commons.gateway4j.plugin.api.DefaultPluginContext;
import fun.commons.gateway4j.plugin.api.PluginChain;
import fun.commons.gateway4j.plugin.api.PluginConfig;
import fun.commons.gateway4j.plugin.api.PluginContext;
import fun.commons.gateway4j.plugin.builtins.BuiltinPluginConstants;
import fun.commons.gateway4j.plugin.builtins.common.PluginConfigs;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.ArrayList;
import java.util.List;

/**
 * Sentinel 熔断限流插件（S24-B5 位置模型，ADR-023）。Sentinel 规则是 JVM 全局静态注册表
 * （{@code FlowRuleManager} / {@code DegradeRuleManager}），<b>只取定义配置</b>——
 * 位置覆盖配置对规则不生效（契约 §16.7 目标模型 6 的例外口径，多位置共享一份规则）；
 * 执行期的资源名选择（{@code resourceMode}）跟随本链位置的生效配置。定义变更
 * （onConfigChange）→ 重新 loadRules。
 */
public class SentinelPlugin extends AbstractGatewayPlugin {

    private static final Logger log = LoggerFactory.getLogger(SentinelPlugin.class);

    private volatile SentinelPluginConfig config;

    public SentinelPlugin() {
        super(BuiltinPluginConstants.SENTINEL, "Sentinel熔断限流插件", "PRE", 4);
    }

    /** S24 位置模型：resourceMode 按生效配置；规则只认定义配置（见类 javadoc）。 */
    @Override
    public Mono<Void> execute(PluginContext ctx, PluginChain chain) {
        SentinelPluginConfig cfg = PluginConfigs.get(ctx, SentinelPluginConfig.class, () -> config);
        ServerWebExchange exchange = ctx.exchange();
        if (cfg == null) {
            return chain.execute(exchange);
        }

        String resourceName = resolveResource(exchange, cfg);
        Entry entry = null; // NOPMD CloseResource Entry 在 finally 中 exit()，规则无法识别该释放路径
        try {
            entry = SphU.entry(resourceName);
            return chain.execute(exchange);
        } catch (BlockException e) {
            log.warn("Sentinel blocked request for resource: {}, rule: {}", resourceName, e.getRule());
            exchange.getResponse().setStatusCode(HttpStatus.TOO_MANY_REQUESTS);
            return exchange.getResponse().setComplete();
        } finally {
            if (entry != null) {
                entry.exit();
            }
        }
    }

    /** 旧签名：无配置 ctx → 兜底定义配置（既有单测 / 第三方调用方语义不变）。 */
    @Override
    public Mono<Void> execute(ServerWebExchange exchange, PluginChain chain) {
        return execute(new DefaultPluginContext(exchange), chain);
    }

    @Override
    public void onConfigChange(PluginConfig config) {
        this.config = JsonUtils.parseObject(config.config(), SentinelPluginConfig.class);
        loadRules();
    }

    @Override
    public void onDestroy() {
        FlowRuleManager.loadRules(new ArrayList<>());
        DegradeRuleManager.loadRules(new ArrayList<>());
    }

    private String resolveResource(ServerWebExchange exchange, SentinelPluginConfig cfg) {
        if (cfg != null && cfg.getResourceMode() != null) {
            return switch (cfg.getResourceMode()) {
                case "ROUTE" -> exchange.getRequest().getPath().value();
                case "IP" -> {
                    var addr = exchange.getRequest().getRemoteAddress();
                    yield addr != null ? addr.getAddress().getHostAddress() : "unknown";
                }
                default -> "gateway4j";
            };
        }
        return "gateway4j";
    }

    private void loadRules() {
        if (config == null) return;

        List<FlowRule> flowRules = new ArrayList<>();
        if (config.getFlowRules() != null) {
            for (SentinelFlowRule fr : config.getFlowRules()) {
                FlowRule rule = new FlowRule(fr.getResource() != null ? fr.getResource() : "gateway4j")
                        .setCount(fr.getCount())
                        .setGrade(fr.getGrade() != null ? fr.getGrade() : 1);
                if (fr.getLimitApp() != null) {
                    rule.setLimitApp(fr.getLimitApp());
                }
                flowRules.add(rule);
            }
        }
        FlowRuleManager.loadRules(flowRules);

        List<DegradeRule> degradeRules = new ArrayList<>();
        if (config.getDegradeRules() != null) {
            for (SentinelDegradeRule dr : config.getDegradeRules()) {
                DegradeRule rule = new DegradeRule(dr.getResource() != null ? dr.getResource() : "gateway4j")
                        .setGrade(dr.getGrade() != null ? dr.getGrade() : 0)
                        .setCount(dr.getCount())
                        .setTimeWindow(dr.getTimeWindow() != null ? dr.getTimeWindow().intValue() : 10);
                if (dr.getMinRequestAmount() != null) {
                    rule.setMinRequestAmount(dr.getMinRequestAmount());
                }
                if (dr.getStatIntervalMs() != null) {
                    rule.setStatIntervalMs(dr.getStatIntervalMs());
                }
                degradeRules.add(rule);
            }
        }
        DegradeRuleManager.loadRules(degradeRules);
    }
}
