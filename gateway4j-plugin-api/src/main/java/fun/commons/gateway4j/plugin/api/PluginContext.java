package fun.commons.gateway4j.plugin.api;

import org.springframework.web.server.ServerWebExchange;

import java.util.Map;

/**
 * 插件执行上下文：exchange attributes 的薄封装（get/set）+ <b>当前链位置的生效配置</b>
 * （S24 位置模型 / ADR-023）。
 *
 * <p>runner 在每次链执行时建一个请求级 ctx（无配置）；每个链位置的生效配置由引擎的
 * {@code ConfiguredPlugin} 经 {@link #withConfig(PluginConfig)} 以<b>不可变视图</b>绑定——
 * 洋葱后置段在内层位置跑完后才执行，实现必须不能共享「当前配置」可变字段。</p>
 */
public interface PluginContext {

    <T> T get(String key, Class<T> type);

    void set(String key, Object value);

    ServerWebExchange exchange();

    /**
     * 当前链位置的生效配置（定义配置 ‖ 位置覆盖配置）；请求级 ctx（runner 直接持有）
     * 无配置 → {@code null}。
     */
    PluginConfig config();

    /**
     * 返回共享同一 exchange、携带给定生效配置的新视图（get/set 语义不变，原 ctx 不受影响）。
     */
    default PluginContext withConfig(PluginConfig config) {
        return new DefaultPluginContext(exchange(), config);
    }
}
