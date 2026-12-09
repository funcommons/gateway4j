package fun.commons.gateway4j.plugin.builtins.logging.kafka;

import fun.commons.gateway4j.common.util.JsonUtils;
import fun.commons.gateway4j.plugin.api.GatewayPlugin;
import fun.commons.gateway4j.plugin.api.PluginConfig;
import fun.commons.gateway4j.plugin.api.PluginContext;
import fun.commons.gateway4j.plugin.builtins.BuiltinPluginConstants;
import fun.commons.gateway4j.plugin.builtins.logging.AbstractExternalLoggingPlugin;
import fun.commons.gateway4j.plugin.builtins.logging.ExternalLogConfig;
import fun.commons.gateway4j.plugin.builtins.common.BoundedResourcePool;
import fun.commons.gateway4j.plugin.builtins.common.PluginConfigs;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringSerializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;
import java.util.Properties;

/**
 * Kafka 日志插件（S24-B5 位置模型，ADR-023）：生产者按<b>生效配置串</b>各建一份
 * （有界 LRU 池，上限 64，超限告警 + 逐出最旧并 close）——不同配置的位置互不共享
 * 生产者；定义变更（onConfigChange）→ close 全部清空、懒重建；onDestroy → close 全部。
 * 生产者懒建：{@code collectLog} 首次命中某生效配置时才 {@code new KafkaProducer}（构造
 * 不连网，元数据懒拉取；send 侧 {@code max.block.ms} 收口 2s——采集是响应后置段，死
 * broker 不得阻塞事件循环，超时即丢这条日志）。旧签名退回定义配置（键 = def）。
 */
public class LoggingKafkaPlugin extends AbstractExternalLoggingPlugin {

    private static final Logger log = LoggerFactory.getLogger(LoggingKafkaPlugin.class);

    /** send 阻塞上限（ms）：后置段采集路径不得因死 broker 长阻塞响应线程。 */
    private static final String MAX_BLOCK_MS = "2000";

    private volatile KafkaLogConfig config;
    /** 生产者池：键 = 生效配置串哈希（旧签名 = def），上限 64，逐出即 close。 */
    private final BoundedResourcePool<KafkaProducer<String, String>> producers =
            new BoundedResourcePool<>(64, KafkaProducer::close);

    /** S23-B3 单链合并：单实例（AROUND），成对的 logging-kafka-post 已删除。 */
    public LoggingKafkaPlugin() {
        super(BuiltinPluginConstants.LOGGING_KAFKA, "Kafka日志插件", GatewayPlugin.PHASE_AROUND, 6);
    }

    /** 生效配置（定义 ‖ 位置覆盖浅合并；无配置 ctx 退回定义配置兜底）。 */
    @Override
    protected ExternalLogConfig getLogConfig(PluginContext ctx) {
        return PluginConfigs.get(ctx, KafkaLogConfig.class, () -> config);
    }

    @Override
    protected void collectLog(ExternalLogConfig externalCfg, Map<String, Object> logData) {
        if (!(externalCfg instanceof KafkaLogConfig cfg)) {
            log.warn("Kafka logging received non-Kafka config (type={}), dropping log entry",
                    externalCfg != null ? externalCfg.getClass().getSimpleName() : "null");
            return;
        }
        // 未配 bootstrapServer（或禁用门控外的兜底路径）→ 不建生产者，静默丢这条日志（旧口径）
        if (cfg.getBootstrapServer() == null) {
            return;
        }
        // 资源键 = 生效配置的规范化 JSON（同配置串 → 同键共享一份生产者）
        String resourceKey = BoundedResourcePool.configHash(JsonUtils.toCompactJson(cfg));
        KafkaProducer<String, String> producer = producers.getOrCreate(resourceKey, key -> createProducer(cfg)); // NOPMD CloseResource producer 生命周期由池统一管理（逐出 / closeAll / onDestroy 时 close）
        try {
            String json = JsonUtils.toCompactJson(logData);
            String topic = cfg.getTopic() != null ? cfg.getTopic() : "gateway4j-access-logs";
            producer.send(new ProducerRecord<>(topic, json));
        } catch (Exception e) {
            log.warn("Failed to send log to Kafka: {}", e.getMessage());
        }
    }

    /**
     * 生产者工厂缝（测试经覆写注入替身）：props 里 {@code max.block.ms} 收口
     * {@value MAX_BLOCK_MS}ms（懒建后 send 在响应后置段执行，死 broker 不得长阻塞）。
     */
    protected KafkaProducer<String, String> createProducer(KafkaLogConfig cfg) {
        Properties props = new Properties();
        props.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, cfg.getBootstrapServer());
        props.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        props.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        props.put(ProducerConfig.MAX_BLOCK_MS_CONFIG, MAX_BLOCK_MS);
        if (cfg.getCompressAlg() != null && !cfg.getCompressAlg().isEmpty()) {
            props.put(ProducerConfig.COMPRESSION_TYPE_CONFIG, cfg.getCompressAlg());
        }
        return new KafkaProducer<>(props);
    }

    @Override
    public void onConfigChange(PluginConfig pluginConfig) {
        KafkaLogConfig newConfig = JsonUtils.parseObject(pluginConfig.config(), KafkaLogConfig.class);
        this.config = newConfig;
        // 定义变更 → 全部生产者关闭清空（懒重建，键随生效配置）
        producers.closeAll();
    }

    @Override
    public void onDestroy() {
        producers.closeAll();
    }
}
