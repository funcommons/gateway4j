package fun.commons.gateway4j.engine.plugin.runtime;

import fun.commons.gateway4j.common.model.Plugin;
import fun.commons.gateway4j.plugin.api.GatewayPlugin;
import fun.commons.gateway4j.plugin.api.PluginConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Maps the plugin_id persisted in gw_plugin to the runtime {@link GatewayPlugin}
 * instance that implements it, and pushes DB config rows into the instances
 * (via {@link GatewayPlugin#onConfigChange(PluginConfig)}) whenever the engine
 * reloads configuration.
 *
 * <p>Plugin rows whose plugin_id has no registered instance (GROOVY / JAR
 * plugins, or unknown builtin ids) are skipped with a warning: fail-open, they
 * simply do not execute. This is the single point where "config world" meets
 * "runtime world" for plugins.</p>
 */
public class PluginInstanceRegistry {

    private static final Logger log = LoggerFactory.getLogger(PluginInstanceRegistry.class);

    private final Map<String, GatewayPlugin> instances = new ConcurrentHashMap<>();

    /**
     * S24 位置模型：每个 plugin_id 最近一次被推的 {@link PluginConfig}（= 该定义行的
     * 定义配置）。GROUP 成员执行时由此取「成员自己定义行的配置」（目标模型 7）；
     * B4/B5 起也是内置插件「定义配置兜底」的来源。
     */
    private final Map<String, PluginConfig> lastConfigs = new ConcurrentHashMap<>();

    public void register(GatewayPlugin plugin) {
        instances.put(plugin.pluginId(), plugin);
    }

    /**
     * Removes a runtime instance (dynamic GROOVY/JAR plugins: the loader
     * unregisters when a row is disabled/changed/removed, closing its
     * classloader). Builtins are never unregistered. No-op when absent.
     * The last-pushed config snapshot for the id is dropped with it (a
     * re-registered instance gets a fresh push from the next reload).
     *
     * @return the previously registered instance, or {@code null}
     */
    public GatewayPlugin unregister(String pluginId) {
        if (pluginId == null) {
            return null;
        }
        lastConfigs.remove(pluginId);
        return instances.remove(pluginId);
    }

    /**
     * S24 位置模型：该 plugin_id 最近一次被推的定义配置（{@link #applyPluginConfigs}
     * 推送时顺手记录）；无记录 → {@code null}（调用方原样透传）。
     */
    public PluginConfig lastConfig(String pluginId) {
        if (pluginId == null) {
            return null;
        }
        return lastConfigs.get(pluginId);
    }

    public GatewayPlugin find(String pluginId) {
        if (pluginId == null) {
            return null;
        }
        return instances.get(pluginId);
    }

    public boolean isRegistered(String pluginId) {
        return pluginId != null && instances.containsKey(pluginId);
    }

    /**
     * Stable (plugin_id ordered) snapshot of all registered instances — used for
     * runtime inventory reporting (e.g. the Redis runtime catalog), not for lookup.
     */
    public java.util.LinkedHashMap<String, GatewayPlugin> instances() {
        return instances.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .collect(java.util.stream.Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue,
                        (a, b) -> a, java.util.LinkedHashMap::new));
    }

    /**
     * Push the persisted config of every plugin row into the matching runtime
     * instance. Rows without a registered instance are logged (once per reload)
     * and skipped; config parse failures are fail-open (instance keeps its
     * previous config).
     */
    public void applyPluginConfigs(List<Plugin> pluginRows) {
        if (pluginRows == null) {
            return;
        }
        for (Plugin row : pluginRows) {
            GatewayPlugin instance = find(row.getPluginId());
            if (instance == null) {
                if (!"ENABLED".equals(row.getStatus())) {
                    continue;
                }
                log.warn("Plugin row {} (plugin_id={}, type={}) has no runtime instance, it will not execute",
                        row.getId(), row.getPluginId(), row.getPluginType());
                continue;
            }
            try {
                long version = row.getConfigVersion() != null ? row.getConfigVersion() : 0L;
                PluginConfig pushed = new PluginConfig(row.getPluginId(), row.getConfig(), version);
                instance.onConfigChange(pushed);
                // S24-B2a（A2 收口）：记住「最近一次成功推送」的定义配置（GROUP 成员取
                // 自己定义行的配置用；内置插件定义配置兜底同源）——必须放在推送成功之后，
                // 推配置抛异常时不应记住新配置（否则成员拿到一份定义行自己都没吃下的配置）
                lastConfigs.put(row.getPluginId(), pushed);
            } catch (Exception e) {
                log.warn("Failed to apply config to plugin {} (fail-open): {}",
                        row.getPluginId(), e.getMessage());
            }
        }
    }
}
