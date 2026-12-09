package fun.commons.gateway4j.plugin.builtins.common;

import fun.commons.gateway4j.common.util.JsonUtils;
import fun.commons.gateway4j.plugin.api.PluginContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

/**
 * S24 位置模型（ADR-023）内置插件取<b>生效配置</b>的统一入口。
 *
 * <p>引擎的 {@code ConfiguredPlugin} 每次执行把当前链位置的生效配置（定义配置 ‖ 位置
 * 覆盖配置，JSON 浅合并）经 {@code ctx.withConfig(effective)} 绑给插件；本助手把它解析
 * 成类型化 POJO 并按「类型 + 配置串」有界缓存（同一串只解析一次）。请求级 ctx / 无配置
 * / 空白配置串一律退回 {@code fallback}——即 {@code onConfigChange} 推来的<b>定义配置</b>
 * （旧签名 {@code execute(exchange, chain)} 直接调用、第三方调用方与既有单测的兜底语义，
 * 契约 §16.7 目标模型 5）。</p>
 *
 * <p>解析失败不炸请求：退回 fallback 并按「类型 + 配置串」只告警一次（WARN 集合同样有
 * 界，键被逐出后同一坏配置可能再告警一次——防泄漏优先）。洋葱后置段语义（ADR-022）由
 * 调用方保证：在 execute 入口解析成局部 {@code cfg} 并传入内部类 / lambda / 装饰器，
 * 不在闭包里回读实例字段。</p>
 */
public final class PluginConfigs {

    private static final Logger log = LoggerFactory.getLogger(PluginConfigs.class);

    /** 解析缓存上限（有界 LRU，access-order；键 = 类型名 + '\n' + 生效配置串）。 */
    private static final int CACHE_LIMIT = 512;

    /** WARN 一次性去重上限（有界；键被逐出后同一坏配置可能再告警一次）。 */
    private static final int WARN_LIMIT = 256;

    private static final Map<String, Object> CACHE = boundedLruMap(CACHE_LIMIT);

    private static final Map<String, Boolean> WARNED = boundedLruMap(WARN_LIMIT);

    private PluginConfigs() {
    }

    /**
     * 取当前链位置的生效配置并解析为类型化 POJO：ctx 为 null / {@code ctx.config()} 为
     * null / 配置串空白 → {@code fallback.get()}；缓存未命中 → {@link JsonUtils#parseObject}
     * 解析（命中返回同一实例）；解析失败 → 只告警一次并退回 {@code fallback.get()}。
     */
    public static <T> T get(PluginContext ctx, Class<T> type, Supplier<T> fallback) {
        String json = json(ctx);
        if (json == null) {
            return fallback.get();
        }
        String key = type.getName() + '\n' + json;
        Object cached = CACHE.get(key);
        if (cached != null) {
            return type.cast(cached);
        }
        try {
            T parsed = JsonUtils.parseObject(json, type);
            if (parsed != null) {
                CACHE.put(key, parsed);
            }
            return parsed;
        } catch (Exception e) {
            warnOnce(key, "Failed to parse plugin effective config for " + type.getSimpleName()
                    + " (falling back to definition config): " + e.getMessage());
            return fallback.get();
        }
    }

    /** 当前链位置的生效配置串；请求级 ctx / 无配置 / 空白一律 null（= 走定义配置兜底）。 */
    public static String json(PluginContext ctx) {
        if (ctx == null || ctx.config() == null) {
            return null;
        }
        String config = ctx.config().config();
        return config == null || config.isBlank() ? null : config;
    }

    /**
     * 有界 LRU Map（access-order，超限逐出最早访问项）——解析缓存、rewrite 预编译
     * Pattern、脱敏器缓存等「按配置串派生对象」的共用底座（builtins 模块内部，非 SDK 面；
     * 无 Caffeine 依赖——builtins 不传递依赖它，手写等价实现）。
     */
    public static <K, V> Map<K, V> boundedLruMap(int limit) {
        return Collections.synchronizedMap(new LinkedHashMap<>(64, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<K, V> eldest) {
                return size() > limit;
            }
        });
    }

    /** 同一 key 只告警一次（有界；键被逐出后可能再告警一次，防泄漏优先）。 */
    public static void warnOnce(String key, String message) {
        if (WARNED.put(key, Boolean.TRUE) == null) {
            log.warn(message);
        }
    }

    /** 解析缓存条目数（仅测试观察用，包内可见）。 */
    static int cachedEntries() {
        return CACHE.size();
    }
}
