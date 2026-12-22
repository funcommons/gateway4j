package fun.commons.gateway4j.admin.service;

import fun.commons.framework4j.redis.manager.MultiRedisManager;
import fun.commons.framework4j.tracelog.store.TraceLogStore;
import fun.commons.gateway4j.common.logging.RecentErrorLogAppender;
import fun.commons.gateway4j.common.util.JsonUtils;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 最近错误日志与 framework4j-tracelog 链路日志查询服务：
 * <ul>
 *   <li>管理端自身启动时注册 {@link RecentErrorLogAppender}，与网关数据面共同写入共享 Redis。</li>
 *   <li>{@link #listRecentErrors} 提供按级别/服务/关键词筛选的最近错误日志列表。</li>
 *   <li>{@link #queryTraceLogs} 委托 {@link TraceLogStore}（或同键回退）按 traceId 查全链路日志。</li>
 * </ul>
 */
@Service
public class RecentErrorLogService {

    private static final Duration LOG_TTL = Duration.ofHours(24);

    private final ObjectProvider<MultiRedisManager> redisManagers;
    private final ObjectProvider<TraceLogStore> traceLogStoreProvider;
    private final String appName;
    private RecentErrorLogAppender appender;

    public RecentErrorLogService(ObjectProvider<MultiRedisManager> redisManagers,
                                 ObjectProvider<TraceLogStore> traceLogStoreProvider,
                                 @Value("${spring.application.name:gateway4j-admin}") String appName) {
        this.redisManagers = redisManagers;
        this.traceLogStoreProvider = traceLogStoreProvider;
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
    }

    /**
     * 查询最近错误/告警日志（按时间倒序）。
     *
     * @param level   ERROR（仅错误）| WARN（含 WARN+ERROR）| ALL（全部）
     * @param app     服务名过滤（如 gateway4j-gateway / gateway4j-admin），空表示全部
     * @param keyword 关键词过滤（匹配 message/logger/traceId/exception）
     * @param limit   最大返回条数（1~200，默认 50）
     */
    public List<Map<String, Object>> listRecentErrors(String level, String app, String keyword, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, RecentErrorLogAppender.MAX_RECENT_ERRORS));
        MultiRedisManager redis = redisManagers.getIfAvailable();
        if (redis == null) {
            return List.of();
        }
        List<String> rawList;
        try {
            rawList = redis.getStringRedisTemplate("default")
                    .opsForList()
                    .range(RecentErrorLogAppender.REDIS_RECENT_ERRORS_KEY, 0, RecentErrorLogAppender.MAX_RECENT_ERRORS - 1);
        } catch (Exception e) {
            return List.of();
        }
        if (rawList == null || rawList.isEmpty()) {
            return List.of();
        }

        String levelNorm = level == null ? "ERROR" : level.trim().toUpperCase(Locale.ROOT);
        String appNorm = app == null ? "" : app.trim().toLowerCase(Locale.ROOT);
        String kwNorm = keyword == null ? "" : keyword.trim().toLowerCase(Locale.ROOT);

        List<Map<String, Object>> out = new ArrayList<>();
        for (String line : rawList) {
            Map<String, Object> item = parseRow(line);
            if (item == null) {
                continue;
            }
            if (!matchLevel(str(item.get("level")), levelNorm)) {
                continue;
            }
            if (!appNorm.isEmpty() && !matchApp(str(item.get("app")), appNorm)) {
                continue;
            }
            if (!kwNorm.isEmpty() && !matchKeyword(item, kwNorm)) {
                continue;
            }
            out.add(item);
            if (out.size() >= safeLimit) {
                break;
            }
        }
        return out;
    }

    /** 按 traceId 查询完整链路日志（复用 framework4j-tracelog 的 TraceLogStore）。 */
    public List<Map<String, Object>> queryTraceLogs(String traceId, String level, String keyword) {
        if (traceId == null || traceId.isBlank()) {
            return List.of();
        }
        String tid = traceId.trim();
        List<String> lines = null;
        try {
            TraceLogStore store = traceLogStoreProvider.getIfAvailable();
            if (store != null) {
                lines = store.rangeTraceLogs(tid);
            } else {
                MultiRedisManager redis = redisManagers.getIfAvailable();
                if (redis != null) {
                    lines = redis.getStringRedisTemplate("default").opsForList().range("trace_log:" + tid, 0, -1);
                }
            }
        } catch (Exception e) {
            return List.of();
        }
        if (lines == null || lines.isEmpty()) {
            return List.of();
        }

        String levelNorm = level == null || level.isBlank() ? "ALL" : level.trim().toUpperCase(Locale.ROOT);
        String kwNorm = keyword == null ? "" : keyword.trim().toLowerCase(Locale.ROOT);
        List<Map<String, Object>> out = new ArrayList<>();
        for (String line : lines) {
            Map<String, Object> item = parseRow(line);
            if (item == null) {
                continue;
            }
            if (!matchLevel(str(item.get("level")), levelNorm)) {
                continue;
            }
            if (!kwNorm.isEmpty() && !matchKeyword(item, kwNorm)) {
                continue;
            }
            out.add(item);
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> parseRow(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            Map<String, Object> raw = JsonUtils.parseObject(json, Map.class);
            if (raw == null) {
                return null;
            }
            String tsIso = firstNonBlank(raw, "tsIso", "ts_iso", "@timestamp");
            long ts = resolveTimestamp(raw.get("ts"), tsIso);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("ts", ts);
            row.put("ts_iso", tsIso);
            row.put("level", firstNonBlankOrDefault(raw, "INFO", "level"));
            row.put("app", resolveApp(raw));
            row.put("host", firstNonBlankOrDefault(raw, "", "host"));
            row.put("trace_id", firstNonBlank(raw, "traceId", "trace_id"));
            row.put("logger", firstNonBlank(raw, "logger", "logger_name"));
            row.put("thread", firstNonBlank(raw, "thread", "thread_name"));
            row.put("message", raw.getOrDefault("message", ""));
            Object exc = raw.get("exception");
            row.put("exception", exc != null ? exc : raw.get("stack_trace"));
            return row;
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean matchApp(String actual, String appNorm) {
        String a = actual.trim().toLowerCase(Locale.ROOT);
        return a.equals(appNorm) || a.equals("gateway4j-" + appNorm);
    }

    private static long resolveTimestamp(Object rawTs, String tsIso) {
        if (rawTs instanceof Number n && n.longValue() > 0L) {
            return n.longValue();
        }
        if (rawTs instanceof String s && !s.isBlank()) {
            try {
                long parsed = Long.parseLong(s.trim());
                if (parsed > 0L) {
                    return parsed;
                }
            } catch (NumberFormatException ignored) {
                // fallback to ISO parsing
            }
        }
        if (tsIso != null && !tsIso.isBlank()) {
            try {
                return OffsetDateTime.parse(tsIso.trim()).toInstant().toEpochMilli();
            } catch (Exception ignored) {
                try {
                    return Instant.parse(tsIso.trim()).toEpochMilli();
                } catch (Exception ignored2) {
                    return 0L;
                }
            }
        }
        return 0L;
    }

    private static String resolveApp(Map<String, Object> raw) {
        String explicit = firstNonBlank(raw, "app", "app_name", "application");
        if (!explicit.isEmpty()) {
            return explicit;
        }
        String logFile = firstNonBlank(raw, "LOG_FILE", "log_file");
        if (!logFile.isEmpty()) {
            String lower = logFile.toLowerCase(Locale.ROOT);
            if (lower.contains("admin")) {
                return "gateway4j-admin";
            }
            if (lower.contains("gateway")) {
                return "gateway4j-gateway";
            }
        }
        return "";
    }

    private static String firstNonBlank(Map<String, Object> raw, String... keys) {
        for (String key : keys) {
            Object val = raw.get(key);
            if (val != null) {
                String s = String.valueOf(val);
                if (!s.isBlank()) {
                    return s;
                }
            }
        }
        return "";
    }

    private static String firstNonBlankOrDefault(Map<String, Object> raw, String defaultVal, String... keys) {
        String v = firstNonBlank(raw, keys);
        return v.isEmpty() ? defaultVal : v;
    }

    private static boolean matchLevel(String actual, String filter) {
        if ("ALL".equals(filter) || filter.isEmpty()) {
            return true;
        }
        String a = actual.toUpperCase(Locale.ROOT);
        if ("ERROR".equals(filter)) {
            return "ERROR".equals(a);
        }
        if ("WARN".equals(filter)) {
            return "WARN".equals(a) || "ERROR".equals(a);
        }
        return a.equals(filter);
    }

    private static boolean matchKeyword(Map<String, Object> item, String kwLower) {
        return str(item.get("message")).toLowerCase(Locale.ROOT).contains(kwLower)
                || str(item.get("logger")).toLowerCase(Locale.ROOT).contains(kwLower)
                || str(item.get("trace_id")).toLowerCase(Locale.ROOT).contains(kwLower)
                || str(item.get("exception")).toLowerCase(Locale.ROOT).contains(kwLower);
    }

    private static String str(Object v) {
        return v == null ? "" : String.valueOf(v);
    }
}
