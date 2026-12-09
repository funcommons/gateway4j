package fun.commons.gateway4j.plugin.builtins.logging;

import fun.commons.gateway4j.common.util.JsonUtils;
import fun.commons.gateway4j.plugin.builtins.common.PluginConfigs;

import java.util.List;
import java.util.Map;

/**
 * LogDesensitizer 的按规则串缓存工厂（S24-B4 位置模型）。位置模型下脱敏器必须跟随
 * <b>生效</b>配置的规则而不是实例字段（定义配置）——按规则列表的 compact JSON 串有界
 * 缓存（规则列表只读、LogDesensitizer 无状态，同串共享同一实例）。null / 空规则 →
 * null（不脱敏，既有口径）。S24-B5 起外部日志插件（kafka / es）同样经此取脱敏器。
 */
public final class LogDesensitizers {

    private static final Map<String, LogDesensitizer> CACHE = PluginConfigs.boundedLruMap(64);

    private LogDesensitizers() {
    }

    /** 按规则列表取（带缓存）脱敏器；null / 空规则 → null（不脱敏，既有口径）。 */
    public static LogDesensitizer of(List<LoggingPluginConfig.DesensitizeRule> rules) {
        if (rules == null || rules.isEmpty()) {
            return null;
        }
        String key = JsonUtils.toCompactJson(rules);
        LogDesensitizer cached = CACHE.get(key);
        if (cached != null) {
            return cached;
        }
        LogDesensitizer created = new LogDesensitizer(rules);
        CACHE.put(key, created);
        return created;
    }
}
