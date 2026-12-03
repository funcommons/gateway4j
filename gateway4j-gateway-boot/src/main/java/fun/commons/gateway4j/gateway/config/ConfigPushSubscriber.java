package fun.commons.gateway4j.gateway.config;

import fun.commons.gateway4j.engine.config.sync.ConfigPushHandler;
import fun.commons.framework4j.redis.manager.MultiRedisManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.nio.charset.StandardCharsets;

/**
 * Subscribes the gateway data plane to the config-change push channel
 * {@code gateway4j:config:changed} (contract with the admin side, verbatim:
 * payload {@code {"version":N,"operator":"...","changedType":"route|plugin|global-plugin","at":epoch_ms}}).
 *
 * <p>Deliberately NOT a {@code RedisMessageListenerContainer} @Bean: bean
 * creation must never fail (nor the gateway refuse to boot) because Redis is
 * absent/down. The container is built and started inside
 * {@link SmartInitializingSingleton} with a hard try/catch — any failure
 * degrades to the periodic DB poll (60s), which stays active unconditionally
 * as the correctness fallback. Connection drops are logged via the container
 * error handler; the Lettuce-backed container re-subscribes automatically once
 * Redis is reachable again.</p>
 *
 * <p><b>S19-B5 有界分发线程池</b>：容器缺省用 {@code SimpleAsyncTaskExecutor}——
 * 每条消息新起一个线程（S18 终局推送风暴时冲到 222+ 线程）。改为注入有界
 * {@link ThreadPoolTaskExecutor}（core 2 / max 4 / queue 200，见
 * {@link #configPushTaskExecutor()}），拒绝策略 {@code CallerRunsPolicy}：推送本就
 * 低频、handler 幂等（fingerprint 防抖），风暴时退化为「订阅线程内串行化」的天然
 * 反压而不是消息丢失——丢消息只会白丢一个推送周期（60s 轮询兜底也可恢复），但
 * CallerRuns 在队列打满时零丢失且不给 Redis 消费端无界压力。</p>
 */
public class ConfigPushSubscriber implements SmartInitializingSingleton, DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(ConfigPushSubscriber.class);

    /** Contract with the admin publisher side — do not rename unilaterally. */
    public static final String CONFIG_CHANGED_CHANNEL = "gateway4j:config:changed";

    private final MultiRedisManager redisManager;
    private final ConfigPushHandler pushHandler;

    private volatile RedisMessageListenerContainer container;
    private volatile boolean subscribed;
    private volatile ThreadPoolTaskExecutor taskExecutor;

    public ConfigPushSubscriber(MultiRedisManager redisManager, ConfigPushHandler pushHandler) {
        this.redisManager = redisManager;
        this.pushHandler = pushHandler;
    }

    /**
     * S19-B5：有界分发线程池（诊断/测试可经 {@link #getTaskExecutor()} 钉住类型与容量）。
     * core 2：常态并发；max 4：推送突增的并发上限；queue 200：消息积压缓冲（推送
     * 频率 = 管理端配置变更频率，200 足以吸收风暴）；CallerRuns：队列满后订阅线程
     * 自跑 handler，天然反压、零消息丢失（语义见类注释）。
     */
    static ThreadPoolTaskExecutor configPushTaskExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(2);
        executor.setMaxPoolSize(4);
        executor.setQueueCapacity(200);
        executor.setThreadNamePrefix("gw4j-config-push-");
        executor.setDaemon(true);
        executor.setRejectedExecutionHandler(new java.util.concurrent.ThreadPoolExecutor.CallerRunsPolicy());
        executor.initialize();
        return executor;
    }

    @Override
    public void afterSingletonsInstantiated() {
        try {
            RedisConnectionFactory connectionFactory =
                    redisManager.getStringRedisTemplate().getRequiredConnectionFactory();
            ThreadPoolTaskExecutor executor = configPushTaskExecutor();
            RedisMessageListenerContainer c = new RedisMessageListenerContainer();
            c.setConnectionFactory(connectionFactory);
            c.setTaskExecutor(executor);
            c.setErrorHandler(t -> log.error(
                    "Config push subscription error (channel={}) - degraded to poll-only until reconnect",
                    CONFIG_CHANGED_CHANNEL, t));
            c.afterPropertiesSet();
            c.addMessageListener(new org.springframework.data.redis.connection.MessageListener() {
                @Override
                public void onMessage(org.springframework.data.redis.connection.Message message, byte[] pattern) {
                    String payload = message.getBody() == null
                            ? ""
                            : new String(message.getBody(), StandardCharsets.UTF_8);
                    pushHandler.onMessage(CONFIG_CHANGED_CHANNEL, payload);
                }
            }, new ChannelTopic(CONFIG_CHANGED_CHANNEL));
            c.start();
            this.container = c;
            this.taskExecutor = executor;
            this.subscribed = true;
            log.info("Subscribed to Redis config push channel '{}' - config changes now apply within seconds; "
                            + "the DB fingerprint poll stays active as fallback", CONFIG_CHANGED_CHANNEL);
        } catch (Exception e) {
            this.subscribed = false;
            log.error("Config push subscribe FAILED (channel={}) - running in poll-only mode "
                    + "(config changes apply within one poll interval): {}", CONFIG_CHANGED_CHANNEL, e.getMessage(), e);
        }
    }

    /** Subscription health for diagnostics/monitoring: true once the container started successfully. */
    public boolean isSubscribed() {
        return subscribed;
    }

    /** S19-B5：容器实际使用的分发 executor（诊断/测试钉类型与容量）。 */
    public ThreadPoolTaskExecutor getTaskExecutor() {
        return taskExecutor;
    }

    @Override
    public void destroy() {
        RedisMessageListenerContainer c = this.container;
        if (c != null) {
            try {
                // 先同步 stop（等待订阅任务退出）再 destroy——否则优雅停机时 Lettuce
                // 共享资源先于订阅容器关闭，会打出 CommandExpiryWriter
                // "cannot be started once stopped" WARN 栈（销毁顺序竞态，无实害但脏）
                c.stop();
            } catch (Exception e) {
                log.warn("Error stopping config push subscriber: {}", e.getMessage());
            }
            try {
                c.destroy();
            } catch (Exception e) {
                log.warn("Error destroying config push subscriber: {}", e.getMessage());
            }
        }
        ThreadPoolTaskExecutor executor = this.taskExecutor;
        if (executor != null) {
            try {
                executor.shutdown();
            } catch (Exception e) {
                log.warn("Error shutting down config push executor: {}", e.getMessage());
            }
        }
    }
}
