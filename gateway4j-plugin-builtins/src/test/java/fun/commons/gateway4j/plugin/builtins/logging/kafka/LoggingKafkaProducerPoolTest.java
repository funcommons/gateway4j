package fun.commons.gateway4j.plugin.builtins.logging.kafka;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import fun.commons.gateway4j.plugin.api.DefaultPluginContext;
import fun.commons.gateway4j.plugin.api.PluginChain;
import fun.commons.gateway4j.plugin.api.PluginConfig;
import fun.commons.gateway4j.plugin.api.PluginContext;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * S24-B5 位置模型契约：logging-kafka 生产者按<b>生效配置串</b>各建一份（有界池，上限
 * 64，超限告警 + 逐出最旧并 close）；定义变更（onConfigChange）→ close 全部懒重建；
 * onDestroy → close 全部；旧签名退回定义配置（键 = def）；采集失败不阻断链（fail-open）。
 * 生产者经工厂缝（{@code createProducer} 覆写）注入 Mockito 替身——不连任何真实 broker。
 */
class LoggingKafkaProducerPoolTest {

    private static final PluginChain PASS_THROUGH = exchange -> Mono.empty();

    /** 工厂缝桩：替身生产者 + 建造计数 + 建造时的 cfg 快照（末次）。 */
    private static final class SeamPlugin extends LoggingKafkaPlugin {
        final List<KafkaProducer<String, String>> created = new java.util.ArrayList<>();
        final AtomicInteger creations = new AtomicInteger();
        final AtomicReference<KafkaLogConfig> lastCfg = new AtomicReference<>();

        @Override
        protected KafkaProducer<String, String> createProducer(KafkaLogConfig cfg) {
            creations.incrementAndGet();
            lastCfg.set(cfg);
            KafkaProducer<String, String> producer = mock(KafkaProducer.class);
            created.add(producer);
            return producer;
        }
    }

    private ListAppender<ILoggingEvent> logAppender;
    private Logger pluginLogger;
    private Logger poolLogger;

    @BeforeEach
    void setUp() {
        pluginLogger = (Logger) LoggerFactory.getLogger(LoggingKafkaPlugin.class);
        // 逐出告警发自 BoundedResourcePool 的 logger（超限测试断言用它）
        poolLogger = (Logger) LoggerFactory.getLogger(
                fun.commons.gateway4j.plugin.builtins.common.BoundedResourcePool.class);
        logAppender = new ListAppender<>();
        logAppender.start();
        pluginLogger.addAppender(logAppender);
        poolLogger.addAppender(logAppender);
    }

    @AfterEach
    void tearDown() {
        pluginLogger.detachAppender(logAppender);
        poolLogger.detachAppender(logAppender);
        logAppender.stop();
    }

    private static PluginConfig kafkaConfig(String json) {
        return new PluginConfig("logging-kafka", json, 1);
    }

    private static PluginContext ctx(MockServerWebExchange exchange, String effectiveJson) {
        return new DefaultPluginContext(exchange, new PluginConfig("p", effectiveJson, 2));
    }

    private static MockServerWebExchange get(String path) {
        return MockServerWebExchange.builder(MockServerHttpRequest.get(path).build()).build();
    }

    private static String cfgWithTopic(String topic) {
        return "{\"enabled\":true,\"bootstrapServer\":\"127.0.0.1:1\",\"topic\":\"" + topic + "\"}";
    }

    private static int poolSize(LoggingKafkaPlugin plugin) {
        try {
            java.lang.reflect.Field f = LoggingKafkaPlugin.class.getDeclaredField("producers");
            f.setAccessible(true);
            return ((fun.commons.gateway4j.plugin.builtins.common.BoundedResourcePool<KafkaProducer<String, String>>)
                    f.get(plugin)).size();
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("缺少生产者池字段 producers（S24-B5 未实现？）", e);
        }
    }

    @Test
    void producersArePooledPerEffectiveConfigAndSameConfigSharesOne() {
        SeamPlugin plugin = new SeamPlugin();
        plugin.onConfigChange(kafkaConfig(cfgWithTopic("def-topic")));

        StepVerifier.create(plugin.execute(ctx(get("/x"), cfgWithTopic("t-b")), PASS_THROUGH)).verifyComplete();
        StepVerifier.create(plugin.execute(ctx(get("/x"), cfgWithTopic("t-c")), PASS_THROUGH)).verifyComplete();
        assertEquals(2, plugin.creations.get(), "两份生效配置必须各建一份生产者");

        StepVerifier.create(plugin.execute(ctx(get("/x"), cfgWithTopic("t-b")), PASS_THROUGH)).verifyComplete();
        assertEquals(2, plugin.creations.get(), "同一配置串必须复用同一生产者");
        assertEquals(2, plugin.created.size());
        plugin.onDestroy();
    }

    @Test
    @SuppressWarnings("unchecked")
    void sendGoesToTopicFromEffectiveConfig() {
        SeamPlugin plugin = new SeamPlugin();
        plugin.onConfigChange(kafkaConfig(cfgWithTopic("def-topic")));

        StepVerifier.create(plugin.execute(ctx(get("/x"), cfgWithTopic("t-b")), PASS_THROUGH)).verifyComplete();
        org.mockito.ArgumentCaptor<ProducerRecord<String, String>> captor =
                org.mockito.ArgumentCaptor.forClass(ProducerRecord.class);
        verify((KafkaProducer<String, String>) plugin.created.get(0)).send(captor.capture());
        assertEquals("t-b", captor.getValue().topic(), "topic 必须取生效配置");
        plugin.onDestroy();
    }

    @Test
    @SuppressWarnings("unchecked")
    void legacySignatureFallsBackToDefinitionConfigProducer() {
        SeamPlugin plugin = new SeamPlugin();
        plugin.onConfigChange(kafkaConfig(cfgWithTopic("def-topic")));

        StepVerifier.create(plugin.execute(get("/x"), PASS_THROUGH)).verifyComplete();
        assertEquals(1, plugin.creations.get(), "旧签名按定义配置建生产者");
        assertEquals("def-topic", plugin.lastCfg.get().getTopic());

        org.mockito.ArgumentCaptor<ProducerRecord<String, String>> captor =
                org.mockito.ArgumentCaptor.forClass(ProducerRecord.class);
        verify((KafkaProducer<String, String>) plugin.created.get(0)).send(captor.capture());
        assertEquals("def-topic", captor.getValue().topic(), "旧签名 topic 取定义配置");
        plugin.onDestroy();
    }

    @Test
    @SuppressWarnings("unchecked")
    void onConfigChangeClosesAllProducersAndLazilyRebuilds() {
        SeamPlugin plugin = new SeamPlugin();
        plugin.onConfigChange(kafkaConfig(cfgWithTopic("old")));
        StepVerifier.create(plugin.execute(ctx(get("/x"), cfgWithTopic("t-b")), PASS_THROUGH)).verifyComplete();
        assertEquals(1, poolSize(plugin));

        // 定义变更 → 全部 close 清空
        plugin.onConfigChange(kafkaConfig(cfgWithTopic("new")));
        assertEquals(0, poolSize(plugin), "定义变更必须清空生产者池");
        verify((KafkaProducer<String, String>) plugin.created.get(0)).close();

        // 懒重建：同一位置配置再次采集 → 新生产者
        StepVerifier.create(plugin.execute(ctx(get("/x"), cfgWithTopic("t-b")), PASS_THROUGH)).verifyComplete();
        assertEquals(2, plugin.creations.get(), "定义变更后必须懒重建");
        plugin.onDestroy();
    }

    @Test
    void onDestroyClosesAllProducers() {
        SeamPlugin plugin = new SeamPlugin();
        plugin.onConfigChange(kafkaConfig(cfgWithTopic("t")));
        StepVerifier.create(plugin.execute(ctx(get("/x"), cfgWithTopic("t-b")), PASS_THROUGH)).verifyComplete();
        StepVerifier.create(plugin.execute(ctx(get("/x"), cfgWithTopic("t-c")), PASS_THROUGH)).verifyComplete();

        plugin.onDestroy();
        assertEquals(0, poolSize(plugin));
        for (KafkaProducer<String, String> producer : plugin.created) {
            verify(producer).close();
        }
    }

    /** 资源上限：65 份不同生效配置 → 池停在 64，最旧被逐出并 close，超限告警。 */
    @Test
    @SuppressWarnings("unchecked")
    void producerPoolEvictsOldestBeyondLimitWithWarn() {
        SeamPlugin plugin = new SeamPlugin();
        plugin.onConfigChange(kafkaConfig(cfgWithTopic("t")));

        for (int i = 0; i < 65; i++) {
            String cfg = "{\"enabled\":true,\"bootstrapServer\":\"127.0.0.1:1\",\"topic\":\"t-" + i + "\"}";
            StepVerifier.create(plugin.execute(ctx(get("/x"), cfg), PASS_THROUGH)).verifyComplete();
        }
        KafkaProducer<String, String> first = plugin.created.get(0);

        assertEquals(64, poolSize(plugin), "池上限 64");
        verify(first).close();
        assertTrue(logAppender.list.stream().map(ILoggingEvent::getFormattedMessage)
                        .anyMatch(msg -> msg.contains("evicting oldest resource")),
                "超限必须告警");
        plugin.onDestroy();
    }

    /** send 抛错（死 broker / 替身抛）→ 采集异常吞并，链照常完成（fail-open）。 */
    @Test
    void sendFailureIsSwallowedAndChainCompletes() {
        LoggingKafkaPlugin plugin = new LoggingKafkaPlugin() {
            @Override
            protected KafkaProducer<String, String> createProducer(KafkaLogConfig cfg) {
                KafkaProducer<String, String> producer = mock(KafkaProducer.class);
                when(producer.send(any())).thenThrow(new IllegalStateException("broker down"));
                return producer;
            }
        };
        plugin.onConfigChange(kafkaConfig(cfgWithTopic("t")));
        AtomicInteger delegations = new AtomicInteger();
        PluginChain chain = ex -> {
            delegations.incrementAndGet();
            return Mono.empty();
        };
        StepVerifier.create(plugin.execute(ctx(get("/x"), cfgWithTopic("t-b")), chain)).verifyComplete();
        assertEquals(1, delegations.get(), "采集失败不得阻断链");
        plugin.onDestroy();
    }

    @Test
    void disabledEffectiveConfigSkipsCollection() {
        SeamPlugin plugin = new SeamPlugin();
        plugin.onConfigChange(kafkaConfig("{\"enabled\":true,\"bootstrapServer\":\"127.0.0.1:1\"}"));
        // 位置配置 enabled=false → 不采集、不建生产者
        StepVerifier.create(plugin.execute(ctx(get("/x"),
                "{\"enabled\":false,\"bootstrapServer\":\"127.0.0.1:1\"}"), PASS_THROUGH)).verifyComplete();
        assertEquals(0, plugin.creations.get(), "位置配置 disabled 必须生效（不建生产者）");
        plugin.onDestroy();
    }
}
