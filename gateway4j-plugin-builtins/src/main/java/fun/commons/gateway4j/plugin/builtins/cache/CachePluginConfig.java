package fun.commons.gateway4j.plugin.builtins.cache;

import java.util.List;

/**
 * 缓存插件配置（S23-B3 安全护栏——缓存自本批起才真正会写入条目）：
 * <ul>
 *   <li>{@code methods}：允许缓存的请求方法（缺省 GET，其余直接透传不查不存）；</li>
 *   <li>{@code statusCodes}：允许写入缓存的响应状态码（缺省 200）；</li>
 *   <li>{@code keyHeaders}：参与 cache key 的请求头（缺省 Authorization/Cookie——
 *       有则参与、无则不计：匿名请求共享、带凭据按凭据隔离；显式 {@code []} 关闭
 *       身份隔离）；</li>
 *   <li>{@code respectCacheHeaders}：响应带 Set-Cookie 或 Cache-Control 含
 *       no-store/no-cache/private 时不写缓存（缺省 true）；</li>
 *   <li>{@code maxEntries}：本地模式条目上限（缺省 10000；超出先清过期项，仍超则
 *       整体清空——旧实现本地 map 只增不删）；</li>
 *   <li>{@code cacheKeyTemplate}：保留字段（现状未被使用，不实现）。</li>
 * </ul>
 */
public class CachePluginConfig {

    private int ttlSeconds = 300;
    private int maxBodySize = 1024 * 1024;
    private String cacheKeyTemplate;
    private String mode;
    private List<String> methods;
    private List<Integer> statusCodes;
    private List<String> keyHeaders;
    private boolean respectCacheHeaders = true;
    private int maxEntries = 10000;

    public int getTtlSeconds() { return ttlSeconds; }
    public void setTtlSeconds(int ttlSeconds) { this.ttlSeconds = ttlSeconds; }
    public int getMaxBodySize() { return maxBodySize; }
    public void setMaxBodySize(int maxBodySize) { this.maxBodySize = maxBodySize; }
    public String getCacheKeyTemplate() { return cacheKeyTemplate; }
    public void setCacheKeyTemplate(String cacheKeyTemplate) { this.cacheKeyTemplate = cacheKeyTemplate; }
    public String getMode() { return mode; }
    public void setMode(String mode) { this.mode = mode; }

    /** 允许缓存的请求方法；null → ["GET"]（缺省只缓存 GET）。 */
    public List<String> getMethods() { return methods != null ? methods : List.of("GET"); }
    public void setMethods(List<String> methods) { this.methods = methods; }

    /** 允许写入缓存的响应状态码；null → [200]（缺省只缓存 200）。 */
    public List<Integer> getStatusCodes() { return statusCodes != null ? statusCodes : List.of(200); }
    public void setStatusCodes(List<Integer> statusCodes) { this.statusCodes = statusCodes; }

    /**
     * 参与 cache key 的请求头；null → ["Authorization","Cookie"]（有则参与、无则不计），
     * 显式 {@code []} 关闭身份隔离（所有调用者共享同一缓存条目）。
     */
    public List<String> getKeyHeaders() { return keyHeaders != null ? keyHeaders : List.of("Authorization", "Cookie"); }
    public void setKeyHeaders(List<String> keyHeaders) { this.keyHeaders = keyHeaders; }

    /** 响应带 Set-Cookie 或 Cache-Control 含 no-store/no-cache/private 时不写缓存；缺省 true。 */
    public boolean isRespectCacheHeaders() { return respectCacheHeaders; }
    public void setRespectCacheHeaders(boolean respectCacheHeaders) { this.respectCacheHeaders = respectCacheHeaders; }

    /** 本地模式条目上限；缺省 10000（超出先清过期项，仍超则整体清空）。 */
    public int getMaxEntries() { return maxEntries; }
    public void setMaxEntries(int maxEntries) { this.maxEntries = maxEntries; }
}
