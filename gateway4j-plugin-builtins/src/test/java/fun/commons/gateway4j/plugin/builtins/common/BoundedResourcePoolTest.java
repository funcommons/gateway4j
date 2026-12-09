package fun.commons.gateway4j.plugin.builtins.common;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * S24-B5 资源池底座单测：按键缓存（同键同实例 / 异键异实例）、有界 LRU（超限告警 +
 * 逐出最旧并回收）、closeAll 全回收、并发同键竞态只留赢家（输家立即回收）、
 * configHash 稳定短哈希。
 */
class BoundedResourcePoolTest {

    private ListAppender<ILoggingEvent> logAppender;
    private Logger poolLogger;

    @BeforeEach
    void setUp() {
        poolLogger = (Logger) LoggerFactory.getLogger(BoundedResourcePool.class);
        logAppender = new ListAppender<>();
        logAppender.start();
        poolLogger.addAppender(logAppender);
    }

    @AfterEach
    void tearDown() {
        poolLogger.detachAppender(logAppender);
        logAppender.stop();
    }

    private List<String> warnLines() {
        return logAppender.list.stream()
                .filter(e -> e.getLevel().toString().equals("WARN"))
                .map(ILoggingEvent::getFormattedMessage)
                .toList();
    }

    @Test
    void sameKeySharesInstanceDistinctKeysGetDistinctInstances() {
        BoundedResourcePool<Object> pool = new BoundedResourcePool<>(8, v -> {
        });
        AtomicInteger created = new AtomicInteger();
        Object a = pool.getOrCreate("k1", key -> {
            created.incrementAndGet();
            return new Object();
        });
        assertSame(a, pool.getOrCreate("k1", key -> new Object()), "同键必须复用同一资源");
        assertEquals(1, created.get(), "同键工厂只执行一次");
        assertNotSame(a, pool.getOrCreate("k2", key -> new Object()), "异键必须各建一份");
        assertEquals(2, pool.size());
    }

    @Test
    void evictsOldestWithWarnAndClosesItWhenLimitExceeded() {
        List<Object> closed = new ArrayList<>();
        BoundedResourcePool<Object> pool = new BoundedResourcePool<>(2, closed::add);

        Object oldest = pool.getOrCreate("k1", key -> new Object());
        pool.getOrCreate("k2", key -> new Object());
        pool.getOrCreate("k3", key -> new Object());

        assertEquals(2, pool.size(), "超限逐出最旧");
        assertTrue(closed.contains(oldest), "被逐出的最旧资源必须经 closer 回收");
        assertEquals(1, warnLines().size(), "超限必须告警一次");
        assertTrue(warnLines().get(0).contains("limit=2"), "告警带池上限");
    }

    @Test
    void closeAllClosesEveryResourceAndClears() {
        List<Object> closed = new ArrayList<>();
        BoundedResourcePool<Object> pool = new BoundedResourcePool<>(8, closed::add);
        Object a = pool.getOrCreate("k1", key -> new Object());
        Object b = pool.getOrCreate("k2", key -> new Object());

        pool.closeAll();

        assertEquals(0, pool.size());
        assertEquals(2, closed.size());
        assertTrue(closed.contains(a) && closed.contains(b), "closeAll 必须回收全部资源");
    }

    /** 并发同键：工厂可能在锁外被多次执行，但池里只留赢家，输家立即经 closer 回收。 */
    @Test
    void concurrentSameKeyKeepsSingleWinnerAndClosesLosers() throws Exception {
        AtomicInteger closed = new AtomicInteger();
        BoundedResourcePool<Object> pool = new BoundedResourcePool<>(8, v -> closed.incrementAndGet());
        AtomicInteger created = new AtomicInteger();
        int threads = 8;
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<Object>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(executor.submit(() -> {
                    start.await();
                    return pool.getOrCreate("race", key -> {
                        created.incrementAndGet();
                        try {
                            Thread.sleep(20); // 放大窗口：确保多线程都在锁外建资源
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                        return new Object();
                    });
                }));
            }
            start.countDown();
            List<Object> results = new ArrayList<>();
            for (Future<Object> f : futures) {
                results.add(f.get(5, TimeUnit.SECONDS));
            }
            Object winner = results.get(0);
            assertTrue(results.stream().allMatch(r -> r == winner), "全部调用方必须拿到同一赢家");
            assertEquals(1, pool.size());
            assertEquals(created.get() - 1, closed.get(), "除赢家外的工厂产物必须全部回收");
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void forEachValueTouchesAllWithoutClosing() {
        List<Object> closed = new ArrayList<>();
        BoundedResourcePool<Object> pool = new BoundedResourcePool<>(8, closed::add);
        AtomicReference<String> seen = new AtomicReference<>();
        pool.getOrCreate("k1", key -> "a");
        pool.forEachValue(v -> seen.set((String) v + "!"));
        assertEquals("a!", seen.get());
        assertEquals(1, pool.size(), "forEachValue 不改池");
        assertTrue(closed.isEmpty(), "forEachValue 不触发 closer");
    }

    @Test
    void configHashIsStableShortHexAndDistinctPerString() {
        String json = "{\"limit\":5,\"periodMs\":1000}";
        String h1 = BoundedResourcePool.configHash(json);
        String h2 = BoundedResourcePool.configHash(json);
        assertEquals(h1, h2, "同串同哈希");
        assertEquals(16, h1.length(), "16 位十六进制");
        assertTrue(h1.matches("[0-9a-f]{16}"));
        assertNotEquals(h1, BoundedResourcePool.configHash("{\"limit\":6,\"periodMs\":1000}"), "异串异哈希");
    }
}
