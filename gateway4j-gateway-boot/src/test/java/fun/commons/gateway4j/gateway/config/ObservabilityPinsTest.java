package fun.commons.gateway4j.gateway.config;

import fun.commons.gateway4j.engine.config.event.ConfigLoadedEvent;
import fun.commons.gateway4j.engine.metrics.InFlightRequestTracker;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.Collections;
import java.util.concurrent.RejectedExecutionHandler;
import java.util.concurrent.ThreadPoolExecutor;

import static org.assertj.core.api.Assertions.assertThat;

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
        GatewayObservabilityMetrics metrics = new GatewayObservabilityMetrics(registry, tracker);

        assertThat(registry.get(GatewayObservabilityMetrics.IN_FLIGHT_METRIC).gauge().value())
                .as("初始在途 = 0").isEqualTo(0d);
        assertThat(registry.get(GatewayObservabilityMetrics.WATERMARK_METRIC).gauge().value())
                .as("未装载过配置 → -1（告警 >120 不触发；死进程由 GatewayInstanceDown 覆盖）")
                .isEqualTo(GatewayObservabilityMetrics.WATERMARK_NEVER_LOADED);

        tracker.increment("/api/**");
        tracker.increment("/api/**");
        assertThat(registry.get(GatewayObservabilityMetrics.IN_FLIGHT_METRIC).gauge().value())
                .as("gateway4j_in_flight = 全桶在途合计").isEqualTo(2d);
        assertThat(metrics.inFlight()).isEqualTo(2L);
    }

    @Test
    @DisplayName("ConfigLoadedEvent 刷新水位：装载后 0 ≤ 水位 < 5s")
    void watermarkRefreshesOnConfigLoadedEvent() throws InterruptedException {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        GatewayObservabilityMetrics metrics =
                new GatewayObservabilityMetrics(registry, new InFlightRequestTracker());

        metrics.onConfigLoaded(new ConfigLoadedEvent(this, Collections.emptyList(), 1L));
        double watermark = registry.get(GatewayObservabilityMetrics.WATERMARK_METRIC).gauge().value();

        assertThat(watermark).isGreaterThanOrEqualTo(0d).isLessThan(5d);
        Thread.sleep(20);
        assertThat(registry.get(GatewayObservabilityMetrics.WATERMARK_METRIC).gauge().value())
                .as("水位年龄单调增长").isGreaterThanOrEqualTo(watermark);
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
