package fun.commons.gateway4j.plugin.builtins.logging.elasticsearch;

import fun.commons.gateway4j.common.util.JsonUtils;
import fun.commons.gateway4j.plugin.api.GatewayPlugin;
import fun.commons.gateway4j.plugin.api.PluginConfig;
import fun.commons.gateway4j.plugin.api.PluginContext;
import fun.commons.gateway4j.plugin.builtins.BuiltinPluginConstants;
import fun.commons.gateway4j.plugin.builtins.logging.AbstractExternalLoggingPlugin;
import fun.commons.gateway4j.plugin.builtins.logging.ExternalLogConfig;
import fun.commons.gateway4j.plugin.builtins.logging.LogDesensitizers;
import fun.commons.gateway4j.plugin.builtins.common.BoundedResourcePool;
import fun.commons.gateway4j.plugin.builtins.common.PluginConfigs;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.reactive.function.client.WebClient;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Elasticsearch 日志插件（S24-B5 位置模型，ADR-023）：按<b>生效配置串</b>各建一份
 * 「管道」（WebClient + 单线程调度器 + 5 万缓冲 + 脱敏器 + running），不同配置的位置
 * 互不共享缓冲与刷写线程；刷写任务捕获自己那份管道的 cfg（{@code indexName}）与 client。
 * 定义变更（onConfigChange）→ 停全部清空、懒重建；onDestroy → 停全部。管道懒建：
 * collectLog 首次命中某生效配置时才起线程。旧签名退回定义配置（键 = 规范化配置 JSON）。
 */
public class LoggingElasticsearchPlugin extends AbstractExternalLoggingPlugin {

    private static final Logger log = LoggerFactory.getLogger(LoggingElasticsearchPlugin.class);
    private static final int BATCH_SIZE = 100;
    private static final long FLUSH_INTERVAL_MS = 100;
    private static final int DEFAULT_BUFFER_SIZE = 50000;

    private volatile ElasticsearchLogConfig config;
    /** 管道池：键 = 生效配置的规范化 JSON 哈希，上限 64（超限停最旧管道），逐出 / closeAll 时 stop。 */
    private final BoundedResourcePool<EsPipeline> pipelines =
            new BoundedResourcePool<>(64, EsPipeline::stop);

    /** S23-B3 单链合并：单实例（AROUND），成对的 logging-es-post 已删除。 */
    public LoggingElasticsearchPlugin() {
        super(BuiltinPluginConstants.LOGGING_ES, "Elasticsearch日志插件", GatewayPlugin.PHASE_AROUND, 7);
    }

    /** 生效配置（定义 ‖ 位置覆盖浅合并；无配置 ctx 退回定义配置兜底）。 */
    @Override
    protected ExternalLogConfig getLogConfig(PluginContext ctx) {
        return PluginConfigs.get(ctx, ElasticsearchLogConfig.class, () -> config);
    }

    @Override
    protected void collectLog(ExternalLogConfig externalCfg, Map<String, Object> logData) {
        if (!(externalCfg instanceof ElasticsearchLogConfig cfg)) {
            log.warn("ES logging received non-ES config (type={}), dropping log entry",
                    externalCfg != null ? externalCfg.getClass().getSimpleName() : "null");
            return;
        }
        // 资源键 = 生效配置的规范化 JSON（同配置串 → 同键共享一份管道）
        String resourceKey = BoundedResourcePool.configHash(JsonUtils.toCompactJson(cfg));
        EsPipeline pipeline = pipelines.getOrCreate(resourceKey, key -> createPipeline(cfg));
        if (pipeline == null) {
            return;
        }
        pipeline.offer(logData);
    }

    /** 管道工厂缝（测试经覆写注入替身；生产 = 真管道，含 host 为空时 client 缺省跳过刷写）。 */
    protected EsPipeline createPipeline(ElasticsearchLogConfig cfg) {
        return new EsPipeline(cfg);
    }

    @Override
    public void onConfigChange(PluginConfig pluginConfig) {
        ElasticsearchLogConfig newConfig = JsonUtils.parseObject(pluginConfig.config(), ElasticsearchLogConfig.class);
        this.config = newConfig;
        // 定义变更 → 停全部管道（冲缓冲 + 停线程）清空（懒重建，键随生效配置）
        pipelines.closeAll();
    }

    @Override
    public void onDestroy() {
        pipelines.closeAll();
    }

    /**
     * 一份生效配置一条管道：缓冲 / 刷写线程 / WebClient / 脱敏器 / indexName 全部随自己
     * 那份 cfg 定——刷写任务读 {@code this.cfg}（入口捕获），不回读插件实例字段（ADR-022）。
     * 脱敏器由生效配置经 B4 工厂（{@link LogDesensitizers#of}）构造，按规则串缓存。
     */
    static final class EsPipeline {

        private final ElasticsearchLogConfig cfg;
        private final WebClient client;
        private final fun.commons.gateway4j.plugin.builtins.logging.LogDesensitizer desensitizer;
        private final BlockingQueue<Map<String, Object>> buffer = new LinkedBlockingQueue<>(DEFAULT_BUFFER_SIZE);
        private final AtomicBoolean running = new AtomicBoolean(false);
        /**
         * 停运闸（S24-F 复核补钉）：closeAll / 池逐出停掉本管道后，在途请求的后置段采集
         * （collectLog → offer）仍可能拿着本实例到达——running CAS 单闸会让 offer 重新拉起
         * 调度线程，而本管道已不在池里、永远无人再 stop = 线程 + 定时器泄漏。closed 一旦
         * 置位：offer 直接丢件、ensureStarted 拒绝复活，不可逆。
         */
        private volatile boolean closed;
        /** start/stop 互斥：防「ensureStarted 起线程」与「stop 关线程」交错留下无主调度线程。 */
        private final Object startStopLock = new Object();
        private volatile ScheduledExecutorService scheduler;

        EsPipeline(ElasticsearchLogConfig cfg) {
            this.cfg = cfg;
            this.client = buildClient(cfg);
            this.desensitizer = LogDesensitizers.of(cfg.getDesensitizeRules());
        }

        private static WebClient buildClient(ElasticsearchLogConfig cfg) {
            if (cfg.getHost() == null) {
                return null; // host 缺省：管道照建（缓冲照收），刷写时跳过（旧口径）
            }
            WebClient.Builder builder = WebClient.builder()
                    .baseUrl(cfg.getHost() + ":" + (cfg.getPort() != null ? cfg.getPort() : 9200));
            if (cfg.getUsername() != null && cfg.getPassword() != null) {
                builder.defaultHeaders(headers -> headers.setBasicAuth(cfg.getUsername(), cfg.getPassword()));
            }
            return builder.build();
        }

        /** 采集入缓冲（先脱敏）；已停管道丢件（不复活），缓冲满丢这条日志（旧口径）。 */
        void offer(Map<String, Object> logData) {
            if (closed) {
                log.debug("ES pipeline stopped, dropping late log entry");
                return;
            }
            for (Map.Entry<String, Object> entry : logData.entrySet()) {
                if (entry.getValue() instanceof String strVal) {
                    entry.setValue(desensitizer != null ? desensitizer.desensitize(strVal) : strVal);
                }
            }
            if (!buffer.offer(logData)) {
                log.warn("ES log buffer full, dropping log entry");
            }
            ensureStarted();
        }

        /** 首次入缓冲起刷写线程（懒建）；stop 后不再重启（closed 闸，见字段注释）。 */
        private void ensureStarted() {
            synchronized (startStopLock) {
                if (closed || running.get()) {
                    return;
                }
                running.set(true);
                scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
                    Thread t = new Thread(r, "es-log-consumer");
                    t.setDaemon(true);
                    return t;
                });
                scheduler.scheduleAtFixedRate(this::flushBuffer, FLUSH_INTERVAL_MS, FLUSH_INTERVAL_MS, TimeUnit.MILLISECONDS);
                log.info("ES log consumer started");
            }
        }

        /** 停管道：closed 先落（在途 offer 丢件不复活）→ 停线程 → 冲一次缓冲 → 清缓冲（旧 stopConsumer 语义，按管道）。 */
        void stop() {
            ScheduledExecutorService current;
            boolean wasRunning;
            synchronized (startStopLock) {
                closed = true;
                current = scheduler;
                scheduler = null;
                wasRunning = running.getAndSet(false);
                if (current != null) {
                    current.shutdown();
                }
            }
            if (wasRunning || !buffer.isEmpty()) {
                flushBuffer();
                buffer.clear();
            }
            if (wasRunning) {
                log.info("ES log consumer stopped");
            }
        }

        private void flushBuffer() {
            List<Map<String, Object>> batch = new ArrayList<>(BATCH_SIZE);
            buffer.drainTo(batch, BATCH_SIZE);
            if (batch.isEmpty()) return;

            try {
                sendToElasticsearch(batch);
            } catch (Exception e) {
                log.warn("Failed to send logs to Elasticsearch: {}", e.getMessage());
            }
        }

        private void sendToElasticsearch(List<Map<String, Object>> logs) {
            if (client == null) {
                log.debug("ES WebClient not initialized, skipping {} log entries", logs.size());
                return;
            }

            String indexName = cfg.getIndexName() != null ? cfg.getIndexName() : "gateway4j-access-logs";
            String indexWithDate = indexName + "-" + Instant.now().toString().substring(0, 10);

            StringBuilder bulkBody = new StringBuilder();
            for (Map<String, Object> logEntry : logs) {
                bulkBody.append("{\"index\":{\"_index\":\"").append(indexWithDate).append("\"}}\n");
                bulkBody.append(JsonUtils.toCompactJson(logEntry)).append("\n");
            }

            client.post()
                    .uri("/_bulk")
                    .header("Content-Type", "application/x-ndjson")
                    .bodyValue(bulkBody.toString())
                    .retrieve()
                    .bodyToMono(String.class)
                    .doOnNext(response -> log.debug("ES bulk indexed {} logs", logs.size()))
                    .doOnError(e -> log.warn("ES bulk indexing failed: {}", e.getMessage()))
                    .subscribe();
        }
    }
}
