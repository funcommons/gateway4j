package fun.commons.gateway4j.gateway.config;

import fun.commons.gateway4j.engine.config.event.ConfigLoadedEvent;
import fun.commons.gateway4j.engine.config.sync.ConfigSyncService;
import fun.commons.gateway4j.engine.metrics.InFlightRequestTracker;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.RejectedExecutionHandler;
import java.util.concurrent.ThreadPoolExecutor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * S19-B5 钉：① {@link ConfigPushSubscriber} 的 RedisMessageListenerContainer 不再用
 * 缺省 {@code SimpleAsyncTaskExecutor}（每条消息新起线程，S18 风暴时冲到 222+），改
 * 有界 {@link ThreadPoolTaskExecutor}（core 2 / max 4 / queue 200 / CallerRuns）；②
 * {@link GatewayObservabilityMetrics} 注册 {@code gateway4j.in_flight} 与配置水位
 * {@code gateway4j.config.sync.watermark.seconds} 两个 gauge（Prometheus 序列
 * {@code gateway4j_in_flight} / {@code gateway4j_config_sync_watermark_seconds}）。
 */
class ObservabilityPinsTest {

    // ==================== 有界监听线程池 ====================

    @Test
    @DisplayName("config push executor：ThreadPoolTaskExecutor、core2/max4/queue200、CallerRuns")
    void configPushExecutorIsBounded() {
        ThreadPoolTaskExecutor executor = ConfigPushSubscriber.configPushTaskExecutor();
        try {
            assertThat(executor).isInstanceOf(ThreadPoolTaskExecutor.class);
            assertThat(executor.getCorePoolSize()).isEqualTo(2);
            assertThat(executor.getMaxPoolSize()).isEqualTo(4);
            assertThat(executor.getThreadPoolExecutor().getQueue().remainingCapacity())
                    .as("队列容量 200（吸收推送风暴积压）").isEqualTo(200);
            RejectedExecutionHandler rejected = executor.getThreadPoolExecutor().getRejectedExecutionHandler();
            assertThat(rejected).as("CallerRuns：订阅线程自跑 handler，天然反压零丢失")
                    .isInstanceOf(ThreadPoolExecutor.CallerRunsPolicy.class);
            assertThat(executor.getThreadNamePrefix()).isEqualTo("gw4j-config-push-");
        } finally {
            executor.shutdown();
        }
    }

    @Test
    @DisplayName("队列打满时 CallerRuns 生效（任务不丢、由提交线程同步执行）")
    void callerRunsPolicyExecutesOnSubmitterWhenSaturated() throws Exception {
        ThreadPoolTaskExecutor executor = ConfigPushSubscriber.configPushTaskExecutor();
        try {
            // 占满 core（2 个 hang 任务）+ 填满队列（200 个）。此后提交先扩线程（max=4，
            // 2 个空位），扩满才拒绝 → CallerRuns 把任务回提交线程同步执行
            Object gate = new Object();
            for (int i = 0; i < 2; i++) {
                executor.execute(() -> awaitUninterruptedly(gate));
            }
            for (int i = 0; i < 200; i++) {
                executor.execute(() -> { });
            }
            java.util.concurrent.atomic.AtomicBoolean ranOnSubmitter =
                    new java.util.concurrent.atomic.AtomicBoolean(false);
            for (int extra = 0; extra < 5 && !ranOnSubmitter.get(); extra++) {
                executor.execute(() -> ranOnSubmitter.set(true));
            }
            assertThat(ranOnSubmitter.get())
                    .as("扩满 4 线程后的超额任务由 CallerRuns 在提交线程同步执行，绝不抛 RejectedExecutionException")
                    .isTrue();
            assertThat(executor.getThreadPoolExecutor().getActiveCount()).isLessThanOrEqualTo(4);
            synchronized (gate) {
                gate.notifyAll();
            }
        } finally {
            executor.shutdown();
        }
    }

    private static void awaitUninterruptedly(Object gate) {
        synchronized (gate) {
            try {
                gate.wait();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    // ==================== 两个自观测 gauge ====================

    @Test
    @DisplayName("gauge 注册：gateway4j.in_flight 随 tracker 变化、水位缺省 -1")
    void gaugesAreRegisteredWithReasonableValues() {
        InFlightRequestTracker tracker = new InFlightRequestTracker();
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ConfigSyncService neverChecked = new ConfigSyncService(() -> 1L);
        GatewayObservabilityMetrics metrics = new GatewayObservabilityMetrics(registry, tracker, neverChecked);

        assertThat(registry.get(GatewayObservabilityMetrics.IN_FLIGHT_METRIC).gauge().value())
                .as("初始在途 = 0").isEqualTo(0d);
        assertThat(registry.get(GatewayObservabilityMetrics.WATERMARK_METRIC).gauge().value())
                .as("从未成功同步检查 → -1（告警 >120 不触发；死进程由 GatewayInstanceDown 覆盖）")
                .isEqualTo(GatewayObservabilityMetrics.WATERMARK_NEVER_LOADED);

        tracker.increment("/api/**");
        tracker.increment("/api/**");
        assertThat(registry.get(GatewayObservabilityMetrics.IN_FLIGHT_METRIC).gauge().value())
                .as("gateway4j_in_flight = 全桶在途合计").isEqualTo(2d);
        assertThat(metrics.inFlight()).isEqualTo(2L);
    }

    /**
     * S19-B5 打回②：水位锚定「最近一次成功同步检查」而非「最近一次装载」——空闲网关
     * 轮询无变化、永不 reload，若锚装载则水位单调增长、健康网关被常态误报（实播实测
     * 112→472）。装载一次后不 reload、模拟两次轮询成功 → gauge 回落 &lt; 5。
     */
    @Test
    @DisplayName("空闲网关：装载一次后两次轮询成功（无 reload）→ 水位回落 < 5s，不再单调增长")
    void idleGatewayWatermarkResetsOnSuccessfulPolls() throws InterruptedException {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        InFlightRequestTracker tracker = new InFlightRequestTracker();
        java.util.concurrent.atomic.AtomicLong dbFingerprint =
                new java.util.concurrent.atomic.AtomicLong(4242L);
        ConfigSyncService syncService = new ConfigSyncService(dbFingerprint::get);
        GatewayObservabilityMetrics metrics = new GatewayObservabilityMetrics(registry, tracker, syncService);

        // 装载一次（启动种子检查 + load）
        syncService.checkVersion();
        metrics.onConfigLoaded(new ConfigLoadedEvent(this, java.util.Collections.emptyList(), 1L));
        Thread.sleep(30);
        double ageAfterLoad = registry.get(GatewayObservabilityMetrics.WATERMARK_METRIC).gauge().value();
        assertThat(ageAfterLoad).isGreaterThanOrEqualTo(0d).isLessThan(5d);

        // 空闲 60ms（模拟到下一次轮询前）→ 两次轮询成功但指纹无变化（不 reload）
        Thread.sleep(60);
        assertThat(syncService.checkVersion()).as("指纹无变化 → 不 reload").isFalse();
        assertThat(syncService.checkVersion()).as("第二次轮询同样无变化").isFalse();
        double ageAfterPolls = registry.get(GatewayObservabilityMetrics.WATERMARK_METRIC).gauge().value();

        assertThat(ageAfterPolls)
                .as("锚定同步检查后，空闲轮询成功即回落（修前单调增长 112→472 常态误报）")
                .isLessThan(5d);
        assertThat(ageAfterPolls).as("两次成功轮询把水位拉回 0 附近").isLessThan(ageAfterLoad + 1d);
    }

    /** S19-B5 打回②：轮询失败（DB 读抛异常）不刷新 → gauge 继续增长（告警要抓的形态）。 */
    @Test
    @DisplayName("轮询抛异常 → 水位继续增长（不被失败刷新）")
    void failedPollDoesNotRefreshWatermark() throws InterruptedException {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ConfigSyncService syncService = new ConfigSyncService(() -> {
            throw new IllegalStateException("db down");
        });
        GatewayObservabilityMetrics metrics =
                new GatewayObservabilityMetrics(registry, new InFlightRequestTracker(), syncService);

        org.assertj.core.api.Assertions.assertThatCode(syncService::checkVersion)
                .as("DB 失败向上抛（调用方兜）").isInstanceOf(IllegalStateException.class);
        Thread.sleep(30);
        double ageBefore = registry.get(GatewayObservabilityMetrics.WATERMARK_METRIC).gauge().value();
        assertThat(ageBefore).as("从未成功检查 → -1").isEqualTo(GatewayObservabilityMetrics.WATERMARK_NEVER_LOADED);

        // 已有成功检查后遭遇失败轮询：时间戳不被覆盖，年龄继续增长
        metrics.onConfigLoaded(new ConfigLoadedEvent(this, java.util.Collections.emptyList(), 1L));
        double age0 = registry.get(GatewayObservabilityMetrics.WATERMARK_METRIC).gauge().value();
        Thread.sleep(60);
        assertThrows(IllegalStateException.class, syncService::checkVersion);
        double age1 = registry.get(GatewayObservabilityMetrics.WATERMARK_METRIC).gauge().value();
        assertThat(age1).as("失败轮询不刷新时间戳").isGreaterThanOrEqualTo(age0);
    }

    @Test
    @DisplayName("Prometheus 序列名约定：gateway4j_in_flight / gateway4j_config_sync_watermark_seconds")
    void prometheusNamesMatchAlertsContract() {
        // micrometer 点号 → Prometheus 下划线；告警规则与 README 按这两个名字写
        assertThat(GatewayObservabilityMetrics.IN_FLIGHT_METRIC.replace('.', '_'))
                .isEqualTo("gateway4j_in_flight");
        assertThat(GatewayObservabilityMetrics.WATERMARK_METRIC.replace('.', '_'))
                .isEqualTo("gateway4j_config_sync_watermark_seconds");
    }
}
