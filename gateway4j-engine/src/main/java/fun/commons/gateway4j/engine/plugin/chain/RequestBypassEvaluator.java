package fun.commons.gateway4j.engine.plugin.chain;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import groovy.lang.Binding;
import groovy.lang.GroovyClassLoader;
import groovy.lang.Script;
import org.codehaus.groovy.control.CompilerConfiguration;
import org.codehaus.groovy.control.customizers.SecureASTCustomizer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.expression.Expression;
import org.springframework.expression.ExpressionParser;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.expression.spel.support.SimpleEvaluationContext;
import org.springframework.http.HttpCookie;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.server.ServerWebExchange;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * 通用插件动态放行条件求值器（线程安全、支持所有插件共用）。
 *
 * <p>特性：</p>
 * <ul>
 *   <li>规则之间为 OR（命中任意一条启用规则即跳过当前插件）；单条规则内支持 AND / OR 短路求值。</li>
 *   <li>先执行廉价的 URL / HOST / METHOD / HEADER / QUERY / COOKIE / CLIENT_IP 条件，最后执行 SPEL / GROOVY。</li>
 *   <li>Groovy 脚本按 SHA-256 缓存编译后的 {@link Script} 类（上限 128 防 Metaspace 泄漏），并启用
 *       {@link SecureASTCustomizer} 沙箱禁止 System/Runtime/ProcessBuilder/File 等危险调用。</li>
 *   <li>任何表达式或脚本异常均 fail-closed 返回 {@code false}（不放行），避免报错绕过安全插件。</li>
 * </ul>
 */
public final class RequestBypassEvaluator {

    private static final Logger log = LoggerFactory.getLogger(RequestBypassEvaluator.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final AntPathMatcher ANT_MATCHER = new AntPathMatcher();
    private static final ExpressionParser SPEL_PARSER = new SpelExpressionParser();

    private static final int MAX_SCRIPT_LENGTH = 4000;
    private static final int MAX_CACHE_SIZE = 128;

    private static final Map<String, Pattern> REGEX_CACHE = new ConcurrentHashMap<>();
    private static final Map<String, Expression> SPEL_CACHE = new ConcurrentHashMap<>();
    private static final Map<String, Class<? extends Script>> GROOVY_CACHE = new ConcurrentHashMap<>();

    private static final List<String> BLOCKED_GROOVY_PATTERNS = List.of(
            "System.exit", "Runtime.getRuntime", "ProcessBuilder", "java.io.File",
            "java.nio.file", "Class.forName", "ClassLoader", "Thread.sleep"
    );

    private static final GroovyClassLoader SANDBOX_LOADER = createSandboxLoader();

    private RequestBypassEvaluator() {}

    /**
     * 从生效插件配置 JSON 中提取全部 {@code bypassRules}（包含未启用的规则，供测试与诊断使用）。
     */
    public static List<BypassRule> parseAllRules(String configJson) {
        if (configJson == null || !configJson.contains("bypassRules")) {
            return List.of();
        }
        try {
            JsonNode root = MAPPER.readTree(configJson);
            JsonNode node = root != null ? root.get("bypassRules") : null;
            if (node == null || !node.isArray() || node.isEmpty()) {
                return List.of();
            }
            List<BypassRule> all = MAPPER.convertValue(node, new TypeReference<>() {});
            if (all == null || all.isEmpty()) {
                return List.of();
            }
            List<BypassRule> cleaned = new ArrayList<>();
            for (BypassRule r : all) {
                if (r != null) {
                    cleaned.add(r);
                }
            }
            return cleaned.isEmpty() ? List.of() : List.copyOf(cleaned);
        } catch (Exception e) {
            log.warn("Failed to parse bypassRules from plugin config: {}", e.getMessage());
            return List.of();
        }
    }

    /**
     * 将原始 Map 列表转换为 {@link BypassRule} 列表（供在线规则测试接口使用）。
     */
    public static List<BypassRule> parseRulesFromList(List<Map<String, Object>> rawRules) {
        if (rawRules == null || rawRules.isEmpty()) {
            return List.of();
        }
        try {
            List<BypassRule> parsed = MAPPER.convertValue(rawRules, new TypeReference<>() {});
            if (parsed == null || parsed.isEmpty()) {
                return List.of();
            }
            List<BypassRule> cleaned = new ArrayList<>();
            for (BypassRule r : parsed) {
                if (r != null) {
                    cleaned.add(r);
                }
            }
            return cleaned.isEmpty() ? List.of() : List.copyOf(cleaned);
        } catch (Exception e) {
            log.warn("Failed to convert raw bypassRules list: {}", e.getMessage());
            return List.of();
        }
    }

    /**
     * 从生效插件配置 JSON 中提取已启用的 {@code bypassRules}（装配期调用一次）。
     */
    public static List<BypassRule> parseEnabledRules(String configJson) {
        List<BypassRule> all = parseAllRules(configJson);
        if (all.isEmpty()) {
            return List.of();
        }
        List<BypassRule> enabled = new ArrayList<>();
        for (BypassRule r : all) {
            if (r.isEnabled() && r.getConditions() != null && !r.getConditions().isEmpty()) {
                enabled.add(r);
            }
        }
        return enabled.isEmpty() ? List.of() : List.copyOf(enabled);
    }

    /**
     * 判断当前请求是否命中单条放行规则（禁用或条件为空直接返回 false）。
     */
    public static boolean matchesRule(ServerWebExchange exchange, BypassRule rule) {
        if (exchange == null || rule == null || !rule.isEnabled()) {
            return false;
        }
        ServerHttpRequest request = exchange.getRequest();
        String host = extractHost(request);
        if (!matchTarget(host, rule.getTarget())) {
            return false;
        }
        return matchConditions(request, host, rule);
    }

    /**
     * 查找当前请求命中的第一条启用放行规则。
     */
    public static Optional<BypassRule> findMatchingRule(ServerWebExchange exchange, List<BypassRule> rules) {
        if (exchange == null || rules == null || rules.isEmpty()) {
            return Optional.empty();
        }
        for (BypassRule rule : rules) {
            if (matchesRule(exchange, rule)) {
                return Optional.of(rule);
            }
        }
        return Optional.empty();
    }

    /**
     * 判断当前请求是否命中任意一条启用放行规则。
     */
    public static boolean shouldBypass(ServerWebExchange exchange, List<BypassRule> rules) {
        return findMatchingRule(exchange, rules).isPresent();
    }

    static boolean matchTarget(String host, String target) {
        if (target == null || target.isBlank() || "*".equals(target.trim())) {
            return true;
        }
        if (host == null || host.isBlank()) {
            return false;
        }
        String normalizedHost = host.toLowerCase(Locale.ROOT);
        for (String raw : target.split(",")) {
            String pat = raw.trim().toLowerCase(Locale.ROOT);
            if (pat.isEmpty() || "*".equals(pat)) {
                return true;
            }
            if (matchWildcardHost(normalizedHost, pat)) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchWildcardHost(String host, String pattern) {
        if (pattern.startsWith("*.")) {
            String suffix = pattern.substring(1); // .example.com
            return host.endsWith(suffix) && host.length() > suffix.length();
        }
        return host.equals(pattern);
    }

    private static boolean matchConditions(ServerHttpRequest request, String host, BypassRule rule) {
        List<BypassRule.BypassCondition> conditions = rule.getConditions();
        if (conditions == null || conditions.isEmpty()) {
            return false;
        }
        boolean isOr = "OR".equalsIgnoreCase(rule.getLogic());
        // 廉价条件优先，SPEL / GROOVY 置后以减少脚本执行次数
        List<BypassRule.BypassCondition> ordered = new ArrayList<>(conditions.size());
        List<BypassRule.BypassCondition> expensive = new ArrayList<>();
        for (BypassRule.BypassCondition c : conditions) {
            if (c == null || c.getType() == null) {
                continue;
            }
            String t = c.getType().trim().toUpperCase(Locale.ROOT);
            if ("SPEL".equals(t) || "GROOVY".equals(t)) {
                expensive.add(c);
            } else {
                ordered.add(c);
            }
        }
        ordered.addAll(expensive);
        if (ordered.isEmpty()) {
            return false;
        }

        for (BypassRule.BypassCondition cond : ordered) {
            boolean hit = evaluateCondition(request, host, cond);
            if (isOr && hit) {
                return true;
            }
            if (!isOr && !hit) {
                return false;
            }
        }
        return !isOr;
    }

    private static boolean evaluateCondition(ServerHttpRequest request, String host, BypassRule.BypassCondition cond) {
        String type = cond.getType() != null ? cond.getType().trim().toUpperCase(Locale.ROOT) : "";
        String op = cond.getOperator() != null ? cond.getOperator().trim().toUpperCase(Locale.ROOT) : "";
        String key = cond.getKey() != null ? cond.getKey().trim() : "";
        String val = cond.getValue() != null ? cond.getValue().trim() : "";

        return switch (type) {
            case "URL", "PATH" -> matchUrl(request.getURI().getRawPath(), op.isEmpty() ? "PREFIX" : op, val);
            case "HOST" -> matchHostCondition(host, op.isEmpty() ? "WILDCARD" : op, val);
            case "METHOD" -> matchMethod(request.getMethod() != null ? request.getMethod().name() : "",
                    op.isEmpty() ? "IN" : op, val);
            case "HEADER" -> matchKeyValue(key.isEmpty() ? null : request.getHeaders().getFirst(key),
                    op.isEmpty() ? "EQ" : op, val);
            case "QUERY" -> matchKeyValue(key.isEmpty() ? null : request.getQueryParams().getFirst(key),
                    op.isEmpty() ? "EQ" : op, val);
            case "COOKIE" -> {
                HttpCookie cookie = key.isEmpty() ? null : request.getCookies().getFirst(key);
                yield matchKeyValue(cookie != null ? cookie.getValue() : null,
                        op.isEmpty() ? "EQ" : op, val);
            }
            case "CLIENT_IP" -> matchClientIp(extractClientIp(request), op.isEmpty() ? "CIDR" : op, val);
            case "SPEL" -> evaluateSpel(request, host, cond.getScript() != null && !cond.getScript().isBlank()
                    ? cond.getScript() : val);
            case "GROOVY" -> evaluateGroovy(request, host, cond.getScript() != null && !cond.getScript().isBlank()
                    ? cond.getScript() : val);
            default -> false;
        };
    }

    private static boolean matchUrl(String path, String op, String expected) {
        if (path == null || expected.isEmpty()) {
            return false;
        }
        return switch (op) {
            case "EXACT", "EQ" -> path.equals(expected);
            case "PREFIX" -> path.startsWith(expected);
            case "CONTAINS" -> path.contains(expected);
            case "ANT" -> ANT_MATCHER.match(expected, path);
            case "REGEX" -> matchesRegex(path, expected);
            case "EXT" -> {
                String lower = path.toLowerCase(Locale.ROOT);
                for (String ext : expected.split(",")) {
                    String e = ext.trim().toLowerCase(Locale.ROOT);
                    if (e.isEmpty()) continue;
                    if (!e.startsWith(".")) e = "." + e;
                    if (lower.endsWith(e)) yield true;
                }
                yield false;
            }
            default -> path.startsWith(expected);
        };
    }

    private static boolean matchHostCondition(String host, String op, String expected) {
        if (host == null || expected.isEmpty()) {
            return false;
        }
        return switch (op) {
            case "EXACT", "EQ" -> host.equalsIgnoreCase(expected);
            case "REGEX" -> matchesRegex(host, expected);
            case "WILDCARD" -> matchTarget(host, expected);
            default -> matchTarget(host, expected);
        };
    }

    private static boolean matchMethod(String method, String op, String expected) {
        if (method == null || method.isEmpty() || expected.isEmpty()) {
            return false;
        }
        boolean inList = Arrays.stream(expected.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .anyMatch(m -> m.equalsIgnoreCase(method));
        return "NOT_IN".equals(op) ? !inList : inList;
    }

    private static boolean matchKeyValue(String actual, String op, String expected) {
        return switch (op) {
            case "EXISTS" -> actual != null && !actual.isEmpty();
            case "NOT_EXISTS" -> actual == null || actual.isEmpty();
            case "EQ" -> actual != null && actual.equals(expected);
            case "NE" -> actual == null || !actual.equals(expected);
            case "CONTAINS" -> actual != null && actual.contains(expected);
            case "PREFIX" -> actual != null && actual.startsWith(expected);
            case "REGEX" -> actual != null && matchesRegex(actual, expected);
            default -> actual != null && actual.equals(expected);
        };
    }

    private static boolean matchClientIp(String ip, String op, String expected) {
        if (ip == null || ip.isBlank() || expected.isEmpty()) {
            return false;
        }
        for (String item : expected.split(",")) {
            String token = item.trim();
            if (token.isEmpty()) continue;
            if ("EQ".equals(op) || !token.contains("/")) {
                if (ip.equals(token)) return true;
            } else if (matchesCidr(ip, token)) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesCidr(String ip, String cidr) {
        try {
            String[] parts = cidr.split("/");
            if (parts.length != 2) return false;
            int prefixLen = Integer.parseInt(parts[1].trim());
            byte[] ipBytes = InetAddress.getByName(ip).getAddress();
            byte[] netBytes = InetAddress.getByName(parts[0].trim()).getAddress();
            if (ipBytes.length != netBytes.length) return false;
            int fullBytes = prefixLen / 8;
            int remBits = prefixLen % 8;
            for (int i = 0; i < fullBytes; i++) {
                if (ipBytes[i] != netBytes[i]) return false;
            }
            if (remBits > 0) {
                int mask = (0xFF << (8 - remBits)) & 0xFF;
                return (ipBytes[fullBytes] & mask) == (netBytes[fullBytes] & mask);
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean matchesRegex(String input, String regex) {
        try {
            if (REGEX_CACHE.size() > MAX_CACHE_SIZE) {
                REGEX_CACHE.clear();
            }
            Pattern p = REGEX_CACHE.computeIfAbsent(regex, Pattern::compile);
            return p.matcher(input).matches() || p.matcher(input).find();
        } catch (Exception e) {
            log.warn("Invalid bypass regex [{}]: {}", regex, e.getMessage());
            return false;
        }
    }

    private static boolean evaluateSpel(ServerHttpRequest request, String host, String exprStr) {
        if (exprStr == null || exprStr.isBlank() || exprStr.length() > MAX_SCRIPT_LENGTH) {
            return false;
        }
        try {
            if (SPEL_CACHE.size() > MAX_CACHE_SIZE) {
                SPEL_CACHE.clear();
            }
            Expression expr = SPEL_CACHE.computeIfAbsent(exprStr, SPEL_PARSER::parseExpression);
            SimpleEvaluationContext ctx = SimpleEvaluationContext.forReadOnlyDataBinding().build();
            ctx.setVariable("path", request.getURI().getRawPath());
            ctx.setVariable("url", request.getURI().toString());
            ctx.setVariable("host", host);
            ctx.setVariable("method", request.getMethod() != null ? request.getMethod().name() : "");
            ctx.setVariable("header", toFlatMap(request.getHeaders().toSingleValueMap()));
            ctx.setVariable("headers", toFlatMap(request.getHeaders().toSingleValueMap()));
            ctx.setVariable("query", toFlatMap(request.getQueryParams().toSingleValueMap()));
            ctx.setVariable("cookies", toCookieMap(request));
            ctx.setVariable("clientIp", extractClientIp(request));
            Boolean result = expr.getValue(ctx, Boolean.class);
            return Boolean.TRUE.equals(result);
        } catch (Exception e) {
            log.warn("Bypass SpEL evaluation failed (fail-closed): {}", e.getMessage());
            return false;
        }
    }

    private static boolean evaluateGroovy(ServerHttpRequest request, String host, String scriptText) {
        if (scriptText == null || scriptText.isBlank() || scriptText.length() > MAX_SCRIPT_LENGTH) {
            return false;
        }
        for (String blocked : BLOCKED_GROOVY_PATTERNS) {
            if (scriptText.contains(blocked)) {
                log.warn("Bypass Groovy script rejected by security filter: contains {}", blocked);
                return false;
            }
        }
        try {
            Class<? extends Script> scriptClass = compileGroovy(scriptText);
            if (scriptClass == null) {
                return false;
            }
            Binding binding = new Binding();
            binding.setVariable("request", request);
            binding.setVariable("path", request.getURI().getRawPath());
            binding.setVariable("url", request.getURI().toString());
            binding.setVariable("host", host);
            binding.setVariable("method", request.getMethod() != null ? request.getMethod().name() : "");
            binding.setVariable("headers", toFlatMap(request.getHeaders().toSingleValueMap()));
            binding.setVariable("query", toFlatMap(request.getQueryParams().toSingleValueMap()));
            binding.setVariable("cookies", toCookieMap(request));
            binding.setVariable("clientIp", extractClientIp(request));
            binding.setVariable("log", log);

            Script script = scriptClass.getDeclaredConstructor().newInstance();
            script.setBinding(binding);
            Object result = script.run();
            return Boolean.TRUE.equals(result);
        } catch (Exception e) {
            log.warn("Bypass Groovy evaluation failed (fail-closed): {}", e.getMessage());
            return false;
        }
    }

    @SuppressWarnings("unchecked")
    private static Class<? extends Script> compileGroovy(String scriptText) {
        String key = sha256(scriptText);
        if (GROOVY_CACHE.size() > MAX_CACHE_SIZE) {
            GROOVY_CACHE.clear();
        }
        return GROOVY_CACHE.computeIfAbsent(key, k -> {
            Class<?> parsed = SANDBOX_LOADER.parseClass(scriptText, "BypassRule_" + k.substring(0, 12) + ".groovy");
            if (!Script.class.isAssignableFrom(parsed)) {
                throw new IllegalArgumentException("Bypass Groovy script must evaluate to a Script");
            }
            return (Class<? extends Script>) parsed;
        });
    }

    private static GroovyClassLoader createSandboxLoader() {
        CompilerConfiguration cc = new CompilerConfiguration();
        SecureASTCustomizer secure = new SecureASTCustomizer();
        secure.setClosuresAllowed(true);
        secure.setMethodDefinitionAllowed(false);
        secure.setImportsBlacklist(List.of(
                "java.lang.System", "java.lang.Runtime", "java.lang.ProcessBuilder",
                "java.io.File", "java.nio.file.Files", "java.net.Socket"
        ));
        secure.setReceiversBlackList(List.of(
                System.class.getName(), Runtime.class.getName(), ProcessBuilder.class.getName()
        ));
        cc.addCompilationCustomizers(secure);
        return new GroovyClassLoader(RequestBypassEvaluator.class.getClassLoader(), cc);
    }

    private static String extractHost(ServerHttpRequest request) {
        String hostHeader = request.getHeaders().getFirst("Host");
        if (hostHeader != null && !hostHeader.isBlank()) {
            int colon = hostHeader.indexOf(':');
            return colon > 0 ? hostHeader.substring(0, colon).trim() : hostHeader.trim();
        }
        return request.getURI().getHost() != null ? request.getURI().getHost() : "";
    }

    private static String extractClientIp(ServerHttpRequest request) {
        String xff = request.getHeaders().getFirst("X-Forwarded-For");
        if (xff != null && !xff.isBlank()) {
            int comma = xff.indexOf(',');
            return (comma > 0 ? xff.substring(0, comma) : xff).trim();
        }
        InetSocketAddress remote = request.getRemoteAddress();
        if (remote != null && remote.getAddress() != null) {
            return remote.getAddress().getHostAddress();
        }
        return "";
    }

    private static Map<String, String> toFlatMap(Map<String, String> src) {
        return src == null ? Collections.emptyMap() : new LinkedHashMap<>(src);
    }

    private static Map<String, String> toCookieMap(ServerHttpRequest request) {
        Map<String, String> out = new LinkedHashMap<>();
        request.getCookies().forEach((k, list) -> {
            if (list != null && !list.isEmpty()) {
                out.put(k, list.get(0).getValue());
            }
        });
        return out;
    }

    private static String sha256(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            return String.valueOf(input.hashCode());
        }
    }
}
