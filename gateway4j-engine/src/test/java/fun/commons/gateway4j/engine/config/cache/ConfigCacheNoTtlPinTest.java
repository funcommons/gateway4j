package fun.commons.gateway4j.engine.config.cache;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * S20-B5 钉子：四个配置缓存一律「无 {@code expireAfterWrite}」。
 *
 * <p>背景（实播 2026-12-04，dev 网关 9300）：最后一次配置 reload 后空闲 6m21s，
 * 同一请求仍被 SCG 路由表转发（502），但 LoggingPlugin 零日志、metrics 计数不再
 * 递增——全局插件链被 5 分钟 expireAfterWrite 静默清空。60s 指纹轮询只在指纹
 * <b>变化</b>时 reload（S19-B5 起空闲网关不再 reload），过期条目永远等不到刷新；
 * SCG 自己的 {@code CachingRouteLocator} 还留着路由表，转发照常，故极隐蔽。
 * 详见 ADR-021。</p>
 *
 * <p>钉法：结构钉——断言 {@code policy().expireAfterWrite()} 为 {@code Optional.empty()}
 * （修复前为 {@code Optional[PT5M]}，本测试在修复前必红）；同时钉 {@code maximumSize(10_000)}
 * 内存上限仍在（无 TTL 不等于无界）。行为钉（刷新语义不依赖 TTL）见
 * {@code ConfigServiceTest}——Caffeine {@code Ticker} 注入需给缓存类加构造参数，
 * 未做（说明见 ADR-021），无 TTL 结构钉 + 刷新语义钉已覆盖该缺陷面。</p>
 */
class ConfigCacheNoTtlPinTest {

    private static final int MEMORY_CAP = 10_000;

    @Test
    void routeConfigCacheHasNoExpireAfterWrite() {
        RouteConfigCache cache = new RouteConfigCache();
        assertTrue(cache.caffeineCache().policy().expireAfterWrite().isEmpty(),
                "RouteConfigCache 不得配置 expireAfterWrite（空闲即静默丢路由/分发条件，S20-B5 / ADR-021）");
        assertEquals(MEMORY_CAP, cache.caffeineCache().policy().eviction().orElseThrow().getMaximum(),
                "内存上限 maximumSize 必须保留（无 TTL != 无界）");
    }

    @Test
    void pluginConfigCacheHasNoExpireAfterWrite() {
        PluginConfigCache cache = new PluginConfigCache();
        assertTrue(cache.caffeineCache().policy().expireAfterWrite().isEmpty(),
                "PluginConfigCache 不得配置 expireAfterWrite（空闲即静默丢全局插件链，S20-B5 / ADR-021）");
        assertEquals(MEMORY_CAP, cache.caffeineCache().policy().eviction().orElseThrow().getMaximum(),
                "内存上限 maximumSize 必须保留（无 TTL != 无界）");
    }

    @Test
    void routePredicateCacheHasNoExpireAfterWrite() {
        RoutePredicateCache cache = new RoutePredicateCache();
        assertTrue(cache.caffeineCache().policy().expireAfterWrite().isEmpty(),
                "RoutePredicateCache 不得配置 expireAfterWrite（空闲即静默丢路由级谓词，S20-B5 / ADR-021）");
        assertEquals(MEMORY_CAP, cache.caffeineCache().policy().eviction().orElseThrow().getMaximum(),
                "内存上限 maximumSize 必须保留（无 TTL != 无界）");
    }

    @Test
    void routeFilterCacheHasNoExpireAfterWrite() {
        RouteFilterCache cache = new RouteFilterCache();
        assertTrue(cache.caffeineCache().policy().expireAfterWrite().isEmpty(),
                "RouteFilterCache 不得配置 expireAfterWrite（空闲即静默丢路由级 filter，S20-B5 / ADR-021）");
        assertEquals(MEMORY_CAP, cache.caffeineCache().policy().eviction().orElseThrow().getMaximum(),
                "内存上限 maximumSize 必须保留（无 TTL != 无界）");
    }
}
