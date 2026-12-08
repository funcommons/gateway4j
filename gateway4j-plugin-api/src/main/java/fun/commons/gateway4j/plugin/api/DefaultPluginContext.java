package fun.commons.gateway4j.plugin.api;

import org.springframework.web.server.ServerWebExchange;

public class DefaultPluginContext implements PluginContext {

    private final ServerWebExchange exchange;
    /** 当前链位置的生效配置（S24 位置模型）；请求级 ctx 为 null。 */
    private final PluginConfig config;

    public DefaultPluginContext(ServerWebExchange exchange) {
        this(exchange, null);
    }

    /**
     * S24 位置模型：带生效配置的构造（引擎 {@code ConfiguredPlugin} 经
     * {@link #withConfig(PluginConfig)} 创建每位置的不可变视图）。
     */
    public DefaultPluginContext(ServerWebExchange exchange, PluginConfig config) {
        this.exchange = exchange;
        this.config = config;
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T get(String key, Class<T> type) {
        Object value = exchange.getAttributes().get(key);
        if (value == null) {
            return null;
        }
        if (!type.isInstance(value)) {
            throw new ClassCastException(
                    "PluginContext value for key '" + key + "' is " + value.getClass().getName()
                            + ", expected " + type.getName());
        }
        return (T) value;
    }

    @Override
    public void set(String key, Object value) {
        exchange.getAttributes().put(key, value);
    }

    @Override
    public ServerWebExchange exchange() {
        return exchange;
    }

    @Override
    public PluginConfig config() {
        return config;
    }
}
