package fun.commons.gateway4j.engine.config.sync;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.function.Supplier;

/**
 * Decides when the engine should reload configuration from the DB.
 *
 * <p>Historical defect: the supplier delivered {@code max(config_version)} and a
 * reload only fired when the DB max was strictly greater than the local value.
 * Because config_version increments per row (publish/offline +1 on that row), a
 * brand-new route's first publish (v1) could stay below an existing global max —
 * the global max never moved and the reload never fired: "published but the
 * gateway never picks it up, silently".</p>
 *
 * <p>Fix: the supplier now delivers a <b>content fingerprint</b> of the whole
 * config set — a stable fold over every gw_route / gw_plugin row of
 * (id, status, config_version, updated_at). Any insert, publish/offline
 * (version bump), row update (updated_at trigger) or delete changes the
 * fingerprint, so every change is picked up by the 30s poll within one cycle,
 * regardless of per-row version numbers. Per-row config_version semantics are
 * untouched, which keeps the admin side unchanged.</p>
 */
public class ConfigSyncService {

    private static final Logger log = LoggerFactory.getLogger(ConfigSyncService.class);

    private final Supplier<Long> configFingerprintSupplier;
    private volatile long localFingerprint = 0;

    /**
     * S19-B5 打回②：最近一次成功<b>同步检查</b>的墙钟毫秒（0 = 从未检查）。「成功」=
     * {@link #checkVersion()} 正常返回（指纹取到了，无论是否有变化/是否触发 reload）——
     * DB 读失败（supplier 抛异常）不标记。刷新路径：60s 指纹轮询、配置推送处理
     * （handler 先 checkVersion）、启动首载前的种子检查——三者都收敛到 checkVersion。
     * {@code gateway4j_config_sync_watermark_seconds} gauge 读它：>120s = 连续两次
     * 轮询未成功（写侧心跳 TTL 120s），空闲网关不再因「没有变化所以永不 reload」
     * 而单调增长误报。
     */
    private final java.util.concurrent.atomic.AtomicLong lastSuccessfulSyncCheckAtMs =
            new java.util.concurrent.atomic.AtomicLong(0L);

    public ConfigSyncService(Supplier<Long> configFingerprintSupplier) {
        this.configFingerprintSupplier = configFingerprintSupplier;
    }

    public boolean checkVersion() {
        Long fingerprint = configFingerprintSupplier.get();
        if (fingerprint == null) {
            return false;
        }
        // 指纹取到 = 本次同步检查成功（无论是否有变化）→ 刷新水位年龄的时间戳。
        // supplier 抛异常（DB 不可达）时走不到这里，gauge 继续增长。
        lastSuccessfulSyncCheckAtMs.set(System.currentTimeMillis());
        if (fingerprint != localFingerprint) {
            log.info("Config fingerprint changed: local={}, db={}, triggering refresh",
                    localFingerprint, fingerprint);
            localFingerprint = fingerprint;
            return true;
        }
        return false;
    }

    public void updateLocalVersion(long version) {
        this.localFingerprint = version;
    }

    public long getLocalVersion() {
        return localFingerprint;
    }

    public void forceRefresh() {
        localFingerprint = 0;
    }

    /** 最近一次成功同步检查的墙钟毫秒（0 = 从未；gauge 侧据此报 -1）。 */
    public long getLastSuccessfulSyncCheckAtMs() {
        return lastSuccessfulSyncCheckAtMs.get();
    }
}
