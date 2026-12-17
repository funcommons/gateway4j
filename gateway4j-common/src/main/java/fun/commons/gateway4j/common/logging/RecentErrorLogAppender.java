package fun.commons.gateway4j.common.logging;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.AppenderBase;
import fun.commons.gateway4j.common.util.JsonUtils;
import org.slf4j.LoggerFactory;

import java.net.InetAddress;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.function.BiConsumer;

/**
 * 轻量异步错误日志汇聚 Appender（gateway / admin 双端共用）：
 * <ul>
 *   <li>仅捕获 WARN/ERROR 级别日志，业务线程仅做非阻塞入队（队满直接丢弃，绝不拖慢请求）。</li>
 *   <li>单后台 daemon 线程消费队列，经调用方回调写入共享 Redis（兼容 framework4j-tracelog 的 LogDto JSON 字段）。</li>
 * </ul>
 */
public class RecentErrorLogAppender extends AppenderBase<ILoggingEvent> {

    public static final String REDIS_RECENT_ERRORS_KEY = "gateway4j:tracelog:recent_errors";
    public static final int MAX_RECENT_ERRORS = 200;
    private static final int QUEUE_CAPACITY = 512;
    private static final int MAX_STACK_CHARS = 4000;

    private final String appName;
    private final String hostName;
    private final BiConsumer<String, String> sink;
    private final BlockingQueue<QueuedLog> queue = new ArrayBlockingQueue<>(QUEUE_CAPACITY);
    private volatile boolean running = false;
    private Thread worker;

    private record QueuedLog(String json, String traceId) {}

    public RecentErrorLogAppender(String appName, BiConsumer<String, String> sink) {
        this.appName = (appName == null || appName.isBlank()) ? "gateway4j" : appName;
        this.hostName = resolveHost();
        this.sink = sink;
        setName("GW4J_RECENT_ERROR_LOG");
    }

    /** 编程式挂载到 Logback root logger（零改动 logback.xml，重入安全）。 */
    public static RecentErrorLogAppender attachToRoot(String appName, BiConsumer<String, String> sink) {
        if (!(LoggerFactory.getILoggerFactory() instanceof LoggerContext ctx)) {
            return null;
        }
        Logger root = ctx.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        if (root.getAppender("GW4J_RECENT_ERROR_LOG") instanceof RecentErrorLogAppender existing) {
            return existing;
        }
        RecentErrorLogAppender appender = new RecentErrorLogAppender(appName, sink);
        appender.setContext(ctx);
        appender.start();
        root.addAppender(appender);
        return appender;
    }

    @Override
    public void start() {
        if (isStarted()) {
            return;
        }
        running = true;
        worker = new Thread(this::drainLoop, "gw4j-error-log-writer");
        worker.setDaemon(true);
        worker.start();
        super.start();
    }

    @Override
    public void stop() {
        running = false;
        if (worker != null) {
            worker.interrupt();
        }
        super.stop();
    }

    @Override
    protected void append(ILoggingEvent event) {
        if (!running || event == null || event.getLevel() == null) {
            return;
        }
        if (!event.getLevel().isGreaterOrEqual(Level.WARN)) {
            return;
        }
        String loggerName = event.getLoggerName();
        if (loggerName != null && (loggerName.startsWith("fun.commons.gateway4j.common.logging")
                || loggerName.startsWith("io.lettuce")
                || loggerName.startsWith("org.springframework.data.redis"))) {
            return;
        }

        Map<String, String> mdc = event.getMDCPropertyMap();
        String traceId = extractTraceId(mdc);
        long ts = event.getTimeStamp();

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("ts", ts);
        payload.put("tsIso", Instant.ofEpochMilli(ts).toString());
        payload.put("level", event.getLevel().toString());
        payload.put("logger", loggerName != null ? loggerName : "");
        payload.put("thread", event.getThreadName() != null ? event.getThreadName() : "");
        payload.put("traceId", traceId);
        payload.put("message", event.getFormattedMessage() != null ? event.getFormattedMessage() : "");
        String exceptionText = formatThrowable(event.getThrowableProxy());
        if (exceptionText != null) {
            payload.put("exception", exceptionText);
        }
        payload.put("app", appName);
        payload.put("host", hostName);

        String json = JsonUtils.toCompactJson(payload);
        queue.offer(new QueuedLog(json, traceId));
    }

    private void drainLoop() {
        while (running || !queue.isEmpty()) {
            try {
                QueuedLog item = queue.take();
                try {
                    sink.accept(item.json(), item.traceId());
                } catch (Exception ignored) {
                    // Redis 异常静默吞掉，绝不影响业务日志或造成递归日志风暴
                }
            } catch (InterruptedException e) {
                if (!running) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
    }

    private static String extractTraceId(Map<String, String> mdc) {
        if (mdc == null || mdc.isEmpty()) {
            return "";
        }
        for (String key : new String[]{"traceId", "trace_id", "X-Trace-Id", "x-trace-id"}) {
            String val = mdc.get(key);
            if (val != null && !val.isBlank()) {
                return val.trim();
            }
        }
        return "";
    }

    private static String formatThrowable(IThrowableProxy proxy) {
        if (proxy == null) {
            return null;
        }
        String text = ThrowableProxyUtil.asString(proxy);
        if (text == null || text.isBlank()) {
            return null;
        }
        return text.length() > MAX_STACK_CHARS ? text.substring(0, MAX_STACK_CHARS) + "\n... (truncated)" : text;
    }

    private static String resolveHost() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (Exception e) {
            return "localhost";
        }
    }
}
