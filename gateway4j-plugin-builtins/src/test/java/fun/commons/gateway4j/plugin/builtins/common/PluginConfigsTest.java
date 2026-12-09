package fun.commons.gateway4j.plugin.builtins.common;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import fun.commons.gateway4j.plugin.api.DefaultPluginContext;
import fun.commons.gateway4j.plugin.api.PluginConfig;
import fun.commons.gateway4j.plugin.api.PluginContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;

import java.util.Map;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;

/**
 * S24-B4 位置模型：解析缓存助手 {@link PluginConfigs} 的契约——
 * null ctx / 无配置 / 空白配置串一律退回 fallback（旧签名直接调用 = 定义配置兜底）；
 * 同一「类型 + 配置串」只解析一次（缓存命中同实例）；解析失败退回 fallback 且每个键
 * 只告警一次；缓存与 LRU 都有界（超限逐出最早访问项，不 OOM）。
 */
class PluginConfigsTest {

    /** 解析目标类型（最简 POJO）。 */
    public static class Sample {

        private String name;

        public String getName() { return name; }
        public void setName(String name) { this.name = name; }
    }

    private static final Supplier<Sample> FALLBACK = () -> {
        Sample s = new Sample();
        s.setName("fallback");
        return s;
    };

    private ListAppender<ILoggingEvent> appender;
    private Logger logger;

    @BeforeEach
    void setUp() {
        logger = (Logger) LoggerFactory.getLogger(PluginConfigs.class);
        appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
    }

    @AfterEach
    void tearDown() {
        logger.detachAppender(appender);
        appender.stop();
    }

    private static PluginContext ctx(String json) {
        ServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/t").build()).build();
        return json == null
                ? new DefaultPluginContext(exchange)
                : new DefaultPluginContext(exchange, new PluginConfig("t", json, 1));
    }

    @Test
    void hitParsesEffectiveConfig() {
        assertEquals("hit", PluginConfigs.get(ctx("{\"name\":\"hit\"}"), Sample.class, FALLBACK).getName());
    }

    @Test
    void nullCtxFallsBack() {
        assertEquals("fallback", PluginConfigs.get(null, Sample.class, FALLBACK).getName());
    }

    @Test
    void configlessCtxFallsBack() {
        assertEquals("fallback", PluginConfigs.get(ctx(null), Sample.class, FALLBACK).getName());
    }

    @Test
    void blankConfigFallsBack() {
        assertEquals("fallback", PluginConfigs.get(ctx("   "), Sample.class, FALLBACK).getName());
        assertEquals("fallback", PluginConfigs.get(ctx(""), Sample.class, FALLBACK).getName());
    }

    /**
     * JSON {@code null} 字面量（S24-F 钉实现分叉）：Jackson 解析成功得 null（非异常）→
     * 返回 null 而非 fallback——调用方按既有 {@code config == null} 口径「无配置直通」，
     * 28 个迁移类的 execute 全部有 null 守卫（G 步 grep 复核）；解析结果不占缓存行
     * （退化态每次重解析，不挤占正常位置）。可达状态上与 fallback 同果：生效串为
     * {@code null} 时定义配置也必然同为退化（引擎合并对象浅合并出不了对象 → null）。
     */
    @Test
    void jsonNullLiteralParsesToNullWithoutCaching() {
        int before = PluginConfigs.cachedEntries();
        assertNull(PluginConfigs.get(ctx("null"), Sample.class, FALLBACK),
                "JSON null 字面量 → null（调用方按无配置直通），不退 fallback");
        assertEquals(before, PluginConfigs.cachedEntries(), "null 解析结果不得占据缓存行");
    }

    @Test
    void parseFailureFallsBackAndWarnsOnce() {
        String bad = "{\"name\":";
        assertEquals("fallback", PluginConfigs.get(ctx(bad), Sample.class, FALLBACK).getName());
        assertEquals("fallback", PluginConfigs.get(ctx(bad), Sample.class, FALLBACK).getName());
        long warns = appender.list.stream()
                .filter(e -> e.getFormattedMessage().contains("Failed to parse plugin effective config"))
                .count();
        assertEquals(1, warns, "同一个（类型 + 配置串）解析失败只告警一次");
    }

    @Test
    void sameConfigStringIsParsedOnce() {
        Sample first = PluginConfigs.get(ctx("{\"name\":\"x\"}"), Sample.class, FALLBACK);
        Sample second = PluginConfigs.get(ctx("{\"name\":\"x\"}"), Sample.class, FALLBACK);
        assertSame(first, second, "同一「类型 + 配置串」必须命中缓存（同实例）");
        assertEquals("x", second.getName());
    }

    @Test
    void differentConfigStringsParseSeparately() {
        Sample a = PluginConfigs.get(ctx("{\"name\":\"a\"}"), Sample.class, FALLBACK);
        Sample b = PluginConfigs.get(ctx("{\"name\":\"b\"}"), Sample.class, FALLBACK);
        assertNotSame(a, b);
        assertEquals("a", a.getName());
        assertEquals("b", b.getName());
    }

    @Test
    void cacheStaysBounded() {
        for (int i = 0; i < 600; i++) {
            PluginConfigs.get(ctx("{\"name\":\"n" + i + "\"}"), Sample.class, FALLBACK);
        }
        assertTrue(PluginConfigs.cachedEntries() <= 512, "解析缓存必须有界（≤512）");
        // 最早条目被逐出后再解析同串：行为不丢（等值新实例）
        assertEquals("n0", PluginConfigs.get(ctx("{\"name\":\"n0\"}"), Sample.class, FALLBACK).getName());
        assertTrue(PluginConfigs.cachedEntries() <= 512, "逐出后重填仍不得超界");
    }

    @Test
    void boundedLruMapEvictsLeastRecentlyUsed() {
        Map<String, String> lru = PluginConfigs.boundedLruMap(3);
        lru.put("a", "1");
        lru.put("b", "2");
        lru.put("c", "3");
        lru.get("a"); // a 变为最近使用
        lru.put("d", "4"); // 逐出 b
        assertFalse(lru.containsKey("b"), "最少使用的条目必须被逐出");
        assertTrue(lru.containsKey("a"), "刚访问过的条目必须保留");
        assertEquals(3, lru.size(), "缓存不得超界");
    }
}
