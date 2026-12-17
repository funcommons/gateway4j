package fun.commons.gateway4j.gateway.config;

import fun.commons.framework4j.redis.manager.MultiRedisManager;
import fun.commons.gateway4j.common.logging.RecentErrorLogAppender;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * 网关数据面（WebFlux）错误日志汇聚：
 * 将 WARN/ERROR 日志异步写入共享 Redis {@code gateway4j:tracelog:recent_errors}，
 * 带 traceId 的日志同时同步写入 {@code trace_log:{traceId}} 以便与管理端 framework4j-tracelog 联动查询。
 */
@Component
public class GatewayErrorLogCollector {

    private static final Duration LOG_TTL = Duration.ofHours(24);

    private final ObjectProvider<MultiRedisManager> redisManagers;
    private final String appName;
    private RecentErrorLogAppender appender;

    public GatewayErrorLogCollector(ObjectProvider<MultiRedisManager> redisManagers,
                                    @Value("${spring.application.name:gateway4j-gateway}") String appName) {
        this.redisManagers = redisManagers;
        this.appName = appName;
    }

    @PostConstruct
    public void init() {
        this.appender = RecentErrorLogAppender.attachToRoot(appName, this::writeToRedis);
    }

    @PreDestroy
    public void destroy() {
        if (this.appender != null) {
            this.appender.stop();
        }
    }

    private void writeToRedis(String json, String traceId) {
        MultiRedisManager redis = redisManagers.getIfAvailable();
        if (redis == null) {
            return;
        }
        StringRedisTemplate template = redis.getStringRedisTemplate("default");
        template.opsForList().leftPush(RecentErrorLogAppender.REDIS_RECENT_ERRORS_KEY, json);
        template.opsForList().trim(RecentErrorLogAppender.REDIS_RECENT_ERRORS_KEY,
                0, RecentErrorLogAppender.MAX_RECENT_ERRORS - 1);
        template.expire(RecentErrorLogAppender.REDIS_RECENT_ERRORS_KEY, LOG_TTL);

        if (traceId != null && !traceId.isBlank()) {
            String traceKey = "trace_log:" + traceId;
            template.opsForList().rightPush(traceKey, json);
            template.opsForList().trim(traceKey, -500, -1);
            template.expire(traceKey, LOG_TTL);
        }
    }
}
