package fun.commons.gateway4j.plugin.builtins.watermark;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.expression.Expression;
import org.springframework.expression.ParserContext;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.expression.spel.support.SimpleEvaluationContext;
import org.springframework.http.HttpCookie;
import org.springframework.http.HttpHeaders;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.web.server.ServerWebExchange;

import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 水印文案标准 SpEL 模板求值器（{@code #{...}} 混排模板 + 只读 {@link SimpleEvaluationContext}）。
 *
 * <p>安全边界：{@code SimpleEvaluationContext.forReadOnlyDataBinding()} 天然禁用
 * {@code T(...)} 静态类访问、构造器调用与任意方法反射，只允许访问显式注入的只读变量和
 * 白名单静态工具函数（{@code #urlDecode} / {@code #maskName} / {@code #maskMobile} / {@code #crc16}）。</p>
 */
public final class WatermarkSpelEvaluator {

    private static final Logger log = LoggerFactory.getLogger(WatermarkSpelEvaluator.class);

    private static final SpelExpressionParser PARSER = new SpelExpressionParser();
    private static final int MAX_CACHE_SIZE = 256;
    private static final ConcurrentHashMap<String, Expression> CACHE = new ConcurrentHashMap<>();

    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final DateTimeFormatter NOW_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final LocalDate EPOCH_2000 = LocalDate.of(2000, 1, 1);

    private static final Method FN_URL_DECODE = requireMethod("urlDecode", String.class);
    private static final Method FN_MASK_NAME = requireMethod("maskName", String.class);
    private static final Method FN_MASK_MOBILE = requireMethod("maskMobile", String.class);
    private static final Method FN_CRC16 = requireMethod("crc16", String.class);

    private WatermarkSpelEvaluator() {}

    /**
     * 对 SpEL 模板求值；模板不含 {@code #{...}} 时直接原样返回；语法错误或求值异常时回退 {@code fallback}。
     */
    public static String evaluate(String template, ServerWebExchange exchange,
                                  WatermarkPluginConfig cfg, String fallback) {
        if (template == null || template.isBlank()) {
            return fallback;
        }
        if (!template.contains("#{")) {
            return template;
        }
        try {
            Expression expr = parseCached(template);
            SimpleEvaluationContext ctx = buildContext(exchange, cfg);
            Object result = expr.getValue(ctx);
            return result == null ? "" : String.valueOf(result);
        } catch (Exception e) {
            log.warn("[水印插件] SpEL 模板求值失败（template={}），回退默认文案: {}", template, e.getMessage());
            return fallback;
        }
    }

    private static Expression parseCached(String template) {
        Expression cached = CACHE.get(template);
        if (cached != null) {
            return cached;
        }
        Expression parsed = PARSER.parseExpression(template, ParserContext.TEMPLATE_EXPRESSION);
        if (CACHE.size() >= MAX_CACHE_SIZE) {
            CACHE.clear();
        }
        CACHE.putIfAbsent(template, parsed);
        return parsed;
    }

    private static SimpleEvaluationContext buildContext(ServerWebExchange exchange, WatermarkPluginConfig cfg) {
        SimpleEvaluationContext ctx = SimpleEvaluationContext.forReadOnlyDataBinding().build();

        ServerHttpRequest request = exchange != null ? exchange.getRequest() : null;
        Map<String, String> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        Map<String, String> cookies = new HashMap<>();
        Map<String, String> query = new HashMap<>();

        String host = "";
        String path = "";
        String clientIp = "";
        String traceId = "";

        if (request != null) {
            HttpHeaders httpHeaders = request.getHeaders();
            httpHeaders.forEach((k, vals) -> {
                if (vals != null && !vals.isEmpty() && vals.get(0) != null) {
                    headers.put(k, vals.get(0));
                }
            });
            request.getCookies().forEach((k, vals) -> {
                if (vals != null && !vals.isEmpty()) {
                    HttpCookie first = vals.get(0);
                    if (first != null && first.getValue() != null) {
                        cookies.put(k, first.getValue());
                    }
                }
            });
            request.getQueryParams().forEach((k, vals) -> {
                if (vals != null && !vals.isEmpty() && vals.get(0) != null) {
                    query.put(k, vals.get(0));
                }
            });
            host = headers.getOrDefault("Host", request.getURI().getHost() != null ? request.getURI().getHost() : "");
            path = request.getPath().value();
            clientIp = resolveClientIp(request, headers);
            traceId = headers.getOrDefault("X-Trace-Id", "");
        }
        if (traceId.isEmpty()) {
            String mdcTrace = MDC.get("traceId");
            if (mdcTrace != null) {
                traceId = mdcTrace;
            }
        }

        LocalDateTime now = LocalDateTime.now();
        ctx.setVariable("org", cfg != null && cfg.getOrg() != null ? cfg.getOrg() : "");
        ctx.setVariable("header", Collections.unmodifiableMap(headers));
        ctx.setVariable("cookie", Collections.unmodifiableMap(cookies));
        ctx.setVariable("query", Collections.unmodifiableMap(query));
        ctx.setVariable("host", host);
        ctx.setVariable("path", path);
        ctx.setVariable("clientIp", clientIp);
        ctx.setVariable("traceId", traceId);
        ctx.setVariable("date", now.format(DATE_FMT));
        ctx.setVariable("now", now.format(NOW_FMT));
        ctx.setVariable("daysSince2000", ChronoUnit.DAYS.between(EPOCH_2000, now.toLocalDate()));

        ctx.setVariable("urlDecode", FN_URL_DECODE);
        ctx.setVariable("maskName", FN_MASK_NAME);
        ctx.setVariable("maskMobile", FN_MASK_MOBILE);
        ctx.setVariable("crc16", FN_CRC16);
        return ctx;
    }

    private static String resolveClientIp(ServerHttpRequest request, Map<String, String> headers) {
        String xff = headers.get("X-Forwarded-For");
        if (xff != null && !xff.isBlank()) {
            int comma = xff.indexOf(',');
            return (comma > 0 ? xff.substring(0, comma) : xff).trim();
        }
        String realIp = headers.get("X-Real-IP");
        if (realIp != null && !realIp.isBlank()) {
            return realIp.trim();
        }
        InetSocketAddress remote = request.getRemoteAddress();
        if (remote != null && remote.getAddress() != null) {
            return remote.getAddress().getHostAddress();
        }
        return "";
    }

    private static Method requireMethod(String name, Class<?>... params) {
        try {
            return WatermarkSpelEvaluator.class.getDeclaredMethod(name, params);
        } catch (NoSuchMethodException e) {
            throw new IllegalStateException("Missing SpEL helper method: " + name, e);
        }
    }

    /** UTF-8 URL 解码（用于中文 Header，如 X-User-Nick）。 */
    public static String urlDecode(String value) {
        if (value == null || value.isEmpty()) {
            return value;
        }
        try {
            return URLDecoder.decode(value, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return value;
        }
    }

    /** 姓名脱敏：张三丰 → 张*丰，张三 → 张*。 */
    public static String maskName(String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        String s = name.trim();
        return s.length() >= 2 ? s.charAt(0) + "*" + s.substring(2) : s;
    }

    /** 手机号脱敏：13812345678 → 138****5678。 */
    public static String maskMobile(String mobile) {
        if (mobile == null || mobile.isBlank()) {
            return null;
        }
        String s = mobile.trim();
        return s.length() >= 11 ? s.substring(0, 3) + "****" + s.substring(s.length() - 4) : s;
    }

    /** CRC16（多项式 0xA001，低字节 2 位十六进制大写）。 */
    public static String crc16(String str) {
        if (str == null || str.isEmpty()) {
            return "";
        }
        int crc = 0xFFFF;
        for (int i = 0; i < str.length(); i++) {
            crc ^= str.charAt(i);
            for (int j = 0; j < 8; j++) {
                crc = (crc & 1) != 0 ? (crc >>> 1) ^ 0xA001 : (crc >>> 1);
            }
        }
        return String.format("%02X", crc & 0xFF);
    }
}
