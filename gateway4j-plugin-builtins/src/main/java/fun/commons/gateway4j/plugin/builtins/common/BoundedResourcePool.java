package fun.commons.gateway4j.plugin.builtins.common;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * S24-B5 资源类插件共用底座（契约 §16.7 目标模型 6）：按<b>生效配置串</b>各建一份资源
 * 的有界 LRU 池——键 = 资源键（生效配置串的稳定哈希，{@link #configHash}），上限
 * {@code limit}（防恶意配置组合无限建生产者 / 线程 / 桶），超限 {@code log.warn} +
 * 逐出最旧（LRU，access-order）。逐出与 {@link #closeAll()} 经 {@code closer} 回收资源
 * （KafkaProducer.close / ES 管道停线程冲缓冲 / CircuitBreaker.reset；令牌桶、WebClient
 * 等无需回收传 no-op）。定义变更（onConfigChange）→ {@code closeAll()} 后懒重建；
 * onDestroy → {@code closeAll()}。
 *
 * <p>并发同键竞态：未命中时在池锁外建资源（工厂可能起线程 / 连元数据，不得持锁），
 * {@code putIfAbsent} 定赢家，输家立即经 closer 回收。get 触碰 LRU 访问序（synchronizedMap
 * 包装的 access-order LinkedHashMap，与 {@link PluginConfigs#boundedLruMap} 同款手写底座）。</p>
 */
public final class BoundedResourcePool<V> {

    private static final Logger log = LoggerFactory.getLogger(BoundedResourcePool.class);

    private final Consumer<V> closer;
    private final Map<String, V> pool;

    /**
     * @param limit  资源条目上限（超限逐出最旧并告警；固化进 LRU 表本身）
     * @param closer 回收动作（逐出 / closeAll 时执行；无需回收的资源传 no-op）
     */
    public BoundedResourcePool(int limit, Consumer<V> closer) {
        this.closer = closer;
        this.pool = Collections.synchronizedMap(lruMap(limit, closer));
    }

    /** 有界 LRU（access-order，超限告警 + 逐出最旧并回收）——静态工厂规避内部类/外部方法二义。 */
    private static <V> LinkedHashMap<String, V> lruMap(int limit, Consumer<V> closer) {
        return new LinkedHashMap<>(64, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, V> eldest) {
                if (size() > limit) {
                    log.warn("Bounded resource pool reached limit={}, evicting oldest resource (key hash={})",
                            limit, eldest.getKey());
                    closer.accept(eldest.getValue());
                    return true;
                }
                return false;
            }
        };
    }

    /** 取或建：命中返回既有资源（触碰 LRU）；未命中锁外建、putIfAbsent 定赢家（输家立即回收）。工厂收到资源键（可带进资源命名）。 */
    public V getOrCreate(String key, Function<String, V> factory) {
        V existing = pool.get(key);
        if (existing != null) {
            return existing;
        }
        V created = factory.apply(key);
        V winner = pool.putIfAbsent(key, created);
        if (winner != null) {
            closer.accept(created);
            return winner;
        }
        return created;
    }

    /** 全关（onConfigChange 定义变更 / onDestroy）：回收全部条目后清空。 */
    public void closeAll() {
        List<V> values;
        synchronized (pool) {
            values = new ArrayList<>(pool.values());
            pool.clear();
        }
        values.forEach(closer);
    }

    /** 当前条目数（测试观察用）。 */
    public int size() {
        return pool.size();
    }

    /** 对全部在池资源执行动作（如测试钩子 forceOpen；快照迭代，不回调 close）。 */
    public void forEachValue(Consumer<V> action) {
        List<V> values;
        synchronized (pool) {
            values = new ArrayList<>(pool.values());
        }
        values.forEach(action);
    }

    /**
     * 生效配置串 → 稳定短哈希（SHA-256 前 16 位十六进制）：资源池键与 cache key 后缀共用
     * 的口径——不同生效配置的位置互不共享资源；JVM 必有 SHA-256（不可达分支按异常抛出）。
     */
    public static String configHash(String configJson) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(configJson.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash).substring(0, 16);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
