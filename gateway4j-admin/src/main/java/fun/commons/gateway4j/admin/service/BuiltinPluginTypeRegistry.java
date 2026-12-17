package fun.commons.gateway4j.admin.service;

import fun.commons.gateway4j.common.model.Plugin;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Static catalog of builtin plugin types: id, name, stages, description and a
 * JSON Schema for the plugin's config, used by the admin console to render a
 * dynamic configuration form. Kept as data (not the plugin classes) so the
 * admin module stays decoupled from gateway4j-plugin-builtins.
 *
 * <p>S23-B4b（ADR-022 单链洋葱）：{@code plugin_phase} 被 {@code stages} 取代——
 * 口径 = <b>插件在哪一段产生效果</b>（链页阶段徽章用）：AROUND → {@code ["PRE","POST"]}、
 * 只在响应段 → {@code ["POST"]}、只在前置段 → {@code ["PRE"]}。与内置类
 * {@code phase()}（描述性元数据）对应；目录不依赖 builtins 模块，两处口径由
 * {@code BuiltinPluginTypeServiceTest} 的期望表钉住。</p>
 *
 * <p>schema 键名与 builtins 各 {@code *PluginConfig} 的真实配置键逐键对齐
 * （S23-B4b 漂移修正）；Java 配置类加键而目录没跟上时，漂移钉测试会红。</p>
 */
@Component
public class BuiltinPluginTypeRegistry {

    public record BuiltinType(String pluginId, String pluginName, List<String> stages,
                              String description, String configSchema) {
        /** 访问器返回不可变副本（SpotBugs EI_EXPOSE_REP：目录是静态数据，调用方改动不得回写）。 */
        @Override
        public List<String> stages() {
            return List.copyOf(stages);
        }
    }

    private final Map<String, BuiltinType> types = new LinkedHashMap<>();

    public BuiltinPluginTypeRegistry() {
        // 目录项顺序保持既有（管理台按此序渲染）；stages 三组口径见类注释
        register(new BuiltinType("security", "安全插件", List.of("PRE"), "IP 黑白名单 + Header 验证",
                obj(props(arr("ipWhitelist", "IP 白名单"),
                        arr("ipBlacklist", "IP 黑名单"),
                        mapOfStr("requiredHeaders", "必需 Header")))));
        register(new BuiltinType("basic-auth", "Basic认证插件", List.of("PRE"), "HTTP Basic 认证",
                obj(props(mapOfStr("accounts", "账号映射(username→password)")))));
        register(new BuiltinType("key-auth", "Key认证插件", List.of("PRE"), "API Key 认证",
                obj(str("keyName", "Key 名称"), str("key", "Key 值"))));
        register(new BuiltinType("jwt", "JWT插件", List.of("PRE"), "JWT Token 验证（HS/RS/ES 系列）",
                obj(str("secretKey", "密钥"), str("publicKey", "公钥"), str("algorithm", "算法"),
                        str("tokenHeader", "Token Header"), arr("converter", "Claim 转换规则"))));
        register(new BuiltinType("oauth2", "OAuth2插件", List.of("PRE"), "OAuth2 令牌校验 + 用户信息注入",
                obj(str("clientId", "客户端 ID"), str("clientSecret", "客户端密钥"),
                        str("authorizationUri", "授权地址"), str("tokenUri", "令牌地址"),
                        str("redirectUri", "回调地址"), str("userInfoUri", "用户信息地址"),
                        str("tokenHeader", "Token Header"), str("tokenQuery", "Token Query 参数"))));
        register(new BuiltinType("sign", "签名验证插件", List.of("PRE"), "HMAC 请求签名校验",
                obj(str("appKey", "AppKey"), str("appSecret", "AppSecret"),
                        num("delayMinutes", "允许延迟分钟"), bool("signRequestBody", "签名请求体"),
                        str("algorithm", "算法"), str("appKeyHeader", "AppKey Header"),
                        str("timestampHeader", "时间戳 Header"), str("signHeader", "签名 Header"))));
        register(new BuiltinType("rate-limiter", "限流插件", List.of("PRE"), "令牌桶限流（本地/Redis 分布式）",
                obj(num("limit", "限流阈值"), str("window", "时间窗口（兼容旧字段，改用 periodMs）"),
                        en("dimension", "限流维度", "IP", "ROUTE", "GLOBAL"),
                        en("mode", "限流模式", "LOCAL", "DISTRIBUTED"), num("periodMs", "时间窗口(毫秒)"))));
        register(new BuiltinType("circuit-breaker", "熔断插件", List.of("PRE", "POST"), "Resilience4j 熔断 + 限流 + 降级",
                obj(bool("circuitEnable", "启用熔断"), numDec("failureRateThreshold", "失败率阈值"),
                        num("waitDurationMs", "开启等待(毫秒)"), num("permittedCallsInHalfOpen", "半开试探调用数"),
                        num("slidingWindowSize", "滑动窗口大小"), num("minimumNumberOfCalls", "熔断最少调用数"),
                        num("timeoutDurationMs", "调用超时(毫秒)"), num("limitForPeriod", "限流窗口请求数"),
                        num("limitRefreshPeriodMs", "限流窗口刷新(毫秒)"), str("fallbackUri", "降级地址"))));
        register(new BuiltinType("sentinel", "Sentinel插件", List.of("PRE"), "Alibaba Sentinel 流控 + 熔断",
                obj(en("resourceMode", "资源模式", "ROUTE", "IP"),
                        arr("flowRules", "流控规则"), arr("degradeRules", "降级规则"))));
        register(new BuiltinType("rewrite", "重写插件", List.of("PRE"), "正则路径重写 + 灰度百分比",
                obj(str("regex", "匹配正则"), str("replace", "替换串"), num("percentage", "灰度百分比"))));
        register(new BuiltinType("redirect", "重定向插件", List.of("PRE"), "内部转发 / 外部重定向",
                obj(str("redirectURI", "重定向地址"), num("httpStatusCode", "HTTP 状态码"))));
        register(new BuiltinType("param-mapping", "参数映射插件", List.of("PRE"), "请求参数增删改",
                obj(props(arr("removeParameterKeys", "删除参数"),
                        arr("replaceParameterKeys", "替换参数"),
                        arr("addParameterKeys", "新增参数")))));
        register(new BuiltinType("context-path", "上下文路径插件", List.of("PRE"), "路径前缀剥离/添加/改写",
                obj(str("addPrefix", "添加前缀"), num("stripPrefix", "剥离前缀数"), str("rewriteContextPath", "改写路径"))));
        register(new BuiltinType("request", "请求改写插件", List.of("PRE"), "Header/Query/Cookie 增删改",
                obj(props(mapOfStr("addHeaders", "添加 Header"), mapOfStr("replaceHeaders", "替换 Header"),
                        arr("removeHeaders", "删除 Header"),
                        mapOfStr("addQueryParams", "添加 Query"), arr("removeQueryParams", "删除 Query"),
                        mapOfStr("addCookies", "添加 Cookie"), arr("removeCookies", "删除 Cookie")))));
        register(new BuiltinType("logging", "日志插件", List.of("PRE", "POST"), "结构化请求/响应日志 + 脱敏",
                obj(bool("logRequestBody", "记录请求体"), bool("logResponseBody", "记录响应体"),
                        num("maxBodySize", "最大 Body 长度"), arr("desensitizeRules", "脱敏规则"))));
        register(new BuiltinType("logging-kafka", "日志-Kafka插件", List.of("PRE", "POST"), "访问日志推送到 Kafka",
                obj(bool("enabled", "启用"), numDec("sampleRate", "采样率(0-1)"), num("maxBodySize", "最大 Body 长度"),
                        str("bootstrapServer", "Kafka 地址"), str("topic", "主题"), str("producerGroup", "生产者组"),
                        str("compressAlg", "压缩算法"))));
        register(new BuiltinType("logging-es", "日志-ES插件", List.of("PRE", "POST"), "访问日志批量写入 Elasticsearch",
                obj(bool("enabled", "启用"), numDec("sampleRate", "采样率(0-1)"), num("maxBodySize", "最大 Body 长度"),
                        str("host", "ES 主机"), num("port", "端口"), str("indexName", "索引名"),
                        str("username", "用户名"), str("password", "密码"),
                        arr("desensitizeRules", "脱敏规则"))));
        register(new BuiltinType("tracing", "链路追踪插件", List.of("PRE"), "W3C Trace Context trace-id 注入",
                obj(bool("enabled", "启用"))));
        register(new BuiltinType("metrics", "指标采集插件", List.of("PRE", "POST"), "Micrometer 请求计数/延迟/错误指标",
                obj(bool("enabled", "启用"), str("metricsPrefix", "指标前缀"),
                        bool("logRequestCount", "采集请求计数"), bool("logLatency", "采集延迟"),
                        bool("logErrorCount", "采集错误计数"))));
        register(new BuiltinType("cache", "缓存插件", List.of("PRE", "POST"), "响应缓存（本地/Redis 分布式）",
                obj(num("ttlSeconds", "缓存 TTL(秒)"), num("maxBodySize", "最大缓存体"),
                        en("mode", "缓存模式", "LOCAL", "DISTRIBUTED"), str("cacheKeyTemplate", "Key 模板"),
                        arr("methods", "可缓存方法（缺省只 GET）"),
                        arr("statusCodes", "可缓存状态码（缺省只 200）"),
                        arr("keyHeaders", "参与 Key 的凭据 Header（缺省 Authorization/Cookie）"),
                        boolDef("respectCacheHeaders", "尊重缓存控制头（no-store/private 不缓存）", true),
                        numDef("maxEntries", "本地缓存最大条目", 10000))));
        register(new BuiltinType("retry", "重试插件", List.of("PRE", "POST"), "固定/退避/故障转移重试（洋葱模型包住转发）",
                obj(num("retryCount", "重试次数"),
                        en("strategy", "重试策略", "FIXED", "EXPONENTIAL", "FAILOVER"),
                        num("waitDurationMs", "等待(毫秒)"), numDec("multiplier", "指数退避倍数"),
                        num("maxWaitDurationMs", "退避上限(毫秒)"), arr("retryStatusCodes", "触发重试的状态码"),
                        str("failoverUpstream", "故障转移地址"))));
        register(new BuiltinType("websocket", "WebSocket插件", List.of("PRE"), "WebSocket 代理",
                obj(str("upstreamUrl", "上游地址"), num("maxFrameSize", "最大帧大小"), bool("proxyHeaders", "转发 Header"))));
        register(new BuiltinType("waf", "WAF插件", List.of("PRE"), "Web 应用防火墙",
                obj(en("model", "模式", "black", "mixed"), en("permission", "权限", "reject", "allow"),
                        num("statusCode", "拒绝状态码"))));
        register(new BuiltinType("modify-response", "响应改写插件", List.of("POST"), "响应 Header/状态码/Body 修改",
                obj(props(mapOfStr("addHeaders", "添加 Header"), mapOfStr("replaceHeaders", "替换 Header"),
                        arr("removeHeaders", "删除 Header"), num("statusCode", "状态码"),
                        mapOfStr("addBodyKeys", "添加 Body 键"), mapOfStr("replaceBodyKeys", "替换 Body 键"),
                        arr("removeBodyKeys", "删除 Body 键")))));
        register(new BuiltinType("cryptor-request", "请求加密插件", List.of("PRE"), "请求体 JSON 字段 AES 解密",
                obj(str("algorithm", "算法"), str("secretKey", "密钥"), arr("decryptFields", "解密字段"))));
        register(new BuiltinType("cryptor-response", "响应加密插件", List.of("POST"), "响应体 JSON 字段 AES 加密",
                obj(str("algorithm", "算法"), str("secretKey", "密钥"), arr("encryptFields", "加密字段"))));
        register(new BuiltinType("sharing", "共享插件", List.of("PRE"), "跨插件数据共享",
                obj(bool("enabled", "启用"))));
        register(new BuiltinType("mock", "Mock插件", List.of("PRE"), "模拟响应（短路返回）",
                obj(num("statusCode", "状态码"), str("responseContent", "响应内容"), str("contentType", "内容类型"),
                        mapOfStr("responseHeaders", "响应 Header"))));
        register(new BuiltinType("dingtalk", "钉钉认证插件", List.of("PRE"), "钉钉 SSO OAuth2 登录，用户信息注入 X-User 头",
                objReq(List.of("appKey", "appSecret", "loginServer"),
                        boolDef("enabled", "启用", true),
                        str("corpId", "企业 CorpId"),
                        str("appKey", "应用 AppKey（Client ID）"),
                        str("appSecret", "应用 AppSecret（Client Secret）"),
                        str("loginServer", "登录中心地址（必填，需与钉钉应用回调对应：{loginServer}/_dingtalk/callback）"),
                        str("cookieName", "Token Cookie 名"),
                        boolDef("stripGatewayCookies", "转发上游前剥离网关 Cookie（防止上游获取 fu-gw-token / fu-gw-nick）", true),
                        arr("excludePaths", "排除路径"), arr("excludeFileExt", "排除文件扩展名"),
                        pwdEnc("stateSecret", "State CSRF 密钥", "缺省从 appSecret 派生（SHA-256）"),
                        numDef("stateTimeout", "State 时效(秒)", 300),
                        pwdEnc("jwtSecret", "会话 JWT 密钥", "缺省回落 appSecret"),
                        numDef("tokenTimeout", "会话 JWT 有效期(秒)", 43200),
                        str("basePath", "logout/SSO 路径前缀（空=默认 /_dingtalk/* 与 /logout）"),
                        str("logoutRedirect", "logout 后跳转地址（空=200 JSON）"),
                        strDef("apiBaseUrl", "出站 API 域名前缀", "https://api.dingtalk.com"))));
        register(new BuiltinType("watermark", "安全水印插件", List.of("POST"), "HTML 响应注入水印 JS（支持 SpEL 变量模板与 gzip 解压）",
                obj(boolDef("enabled", "启用", true),
                        str("org", "组织名称"),
                        str("textTemplate", "主文案模板（SpEL，如 #{#org} · #{#header['X-User-Nick'] ?: '访客'}）"),
                        str("subTextTemplate", "副文案模板（SpEL，如 #{#header['X-User'] ?: #clientIp} #{#date}）"),
                        str("color", "水印颜色"),
                        num("width", "水印宽度"), num("height", "水印高度"),
                        num("fontSize", "字号"), num("rotate", "旋转角度"), num("maxBodyLength", "注入体长度上限"),
                        str("scriptUrl", "自定义水印脚本 URL"),
                        strDef("sessionCookieName", "会话 Cookie 名", "fu-gw-token"),
                        boolDef("stripCsp", "剥离 CSP 头", false),
                        boolDef("blindEnabled", "启用隐藏暗水印（微色差肉眼不可见，机器可还原）", false),
                        strDef("blindTemplate", "暗水印模板（SpEL，默认用户ID+时间）", "#{#header['X-User'] ?: #clientIp} #{#now}"),
                        numDecDef("blindAlpha", "暗水印透明度（0.005~0.15，默认 0.015 约 4 色阶）", 0.015),
                        strDef("blindColor", "暗水印通道基色（默认 #0000ff 蓝通道，深浅背景通用）", "#0000ff"),
                        numDef("blindFontSize", "暗水印小字号(px)", 11),
                        numDef("blindWidth", "暗水印密铺宽(px)", 180),
                        numDef("blindHeight", "暗水印密铺高(px)", 80),
                        numDef("blindRotate", "暗水印旋转角度", -10))));
    }

    public List<BuiltinType> listAll() {
        return List.copyOf(types.values());
    }

    public BuiltinType get(String pluginId) {
        return types.get(pluginId);
    }

    /**
     * 插件行 → 链路项的阶段（S23-B6，E1b 实播打回补丁）：视图项（plugin-chain 的
     * {@code chain[]} / 路由树节点 {@code plugins[]} / 模拟链路）的 {@code plugin_id}
     * 是插件<b>行主键</b>（数值串），前端拿它查 {@code builtin-types} 目录（按字符串
     * plugin_id 键入）永远 miss——阶段徽章从不渲染。目录把口径收口在此：行
     * {@code plugin_type=BUILTIN} 且行 {@code plugin_id} 被目录收录 → 目录
     * {@code stages}；JAR / Groovy / GROUP，或目录未收录的历史行 → 空数组（前端
     * 不画徽章）。查表是内存 Map，循环内逐项调用不产生任何额外查询（无 N+1）。
     */
    public List<String> stagesOf(Plugin plugin) {
        if (plugin == null || !"BUILTIN".equals(plugin.getPluginType())) {
            return List.of();
        }
        BuiltinType type = get(plugin.getPluginId());
        return type != null ? type.stages() : List.of();
    }

    private void register(BuiltinType t) {
        types.put(t.pluginId(), t);
    }

    // ---- JSON Schema builders ----

    private String obj(String... fields) {
        return "{\"type\":\"object\",\"properties\":{" + String.join(",", fields) + "}}";
    }

    private String objReq(List<String> required, String... fields) {
        String reqJson = required.stream()
                .map(r -> "\"" + r + "\"")
                .collect(java.util.stream.Collectors.joining(",", "[", "]"));
        return "{\"type\":\"object\",\"required\":" + reqJson + ",\"properties\":{" + String.join(",", fields) + "}}";
    }

    private String props(String... entries) {
        return String.join(",", entries);
    }

    private String field(String name, String title, String schema) {
        return "\"" + name + "\":" + schema.replace("\"@t\"", "\"" + title + "\"");
    }

    private String str(String name, String title) {
        return field(name, title, "{\"type\":\"string\",\"title\":\"@t\"}");
    }

    private String num(String name, String title) {
        return field(name, title, "{\"type\":\"integer\",\"title\":\"@t\"}");
    }

    /**
     * 小数字段（S23-B4b F 步类型对齐）：Java 侧 {@code Double / Float} 的键用
     * {@code number}（前端表单步进 0.01），整数键仍用 {@code integer}——采样率 0.1 /
     * 退避倍数 1.5 这类值落 integer 会被表单按整数口径渲染。
     */
    private String numDec(String name, String title) {
        return field(name, title, "{\"type\":\"number\",\"title\":\"@t\"}");
    }

    private String bool(String name, String title) {
        return field(name, title, "{\"type\":\"boolean\",\"title\":\"@t\"}");
    }

    private String arr(String name, String title) {
        return field(name, title, "{\"type\":\"array\",\"items\":{\"type\":\"string\"},\"title\":\"@t\"}");
    }

    private String mapOfStr(String name, String title) {
        return field(name, title, "{\"type\":\"object\",\"additionalProperties\":{\"type\":\"string\"},\"title\":\"@t\"}");
    }

    // ---- 带缺省值 / 敏感键形态（S11 补强键）----

    private String strDef(String name, String title, String def) {
        return field(name, title, "{\"type\":\"string\",\"title\":\"@t\",\"default\":\"" + def + "\"}");
    }

    private String numDef(String name, String title, long def) {
        return field(name, title, "{\"type\":\"integer\",\"title\":\"@t\",\"default\":" + def + "}");
    }

    private String numDecDef(String name, String title, double def) {
        return field(name, title, "{\"type\":\"number\",\"title\":\"@t\",\"default\":" + def + "}");
    }

    private String boolDef(String name, String title, boolean def) {
        return field(name, title, "{\"type\":\"boolean\",\"title\":\"@t\",\"default\":" + def + "}");
    }

    /** 敏感键：password 形态 + 注明加密存储（gw_plugin.config 列 [ENCRYPT: AES-256-GCM]）。 */
    private String pwdEnc(String name, String title, String desc) {
        return field(name, title, "{\"type\":\"string\",\"format\":\"password\",\"title\":\"@t\","
                + "\"description\":\"" + desc + "；加密存储（AES-256-GCM）\"}");
    }

    private String en(String name, String title, String... values) {
        String enumJson = java.util.Arrays.stream(values)
                .map(v -> "\"" + v + "\"")
                .collect(java.util.stream.Collectors.joining(",", "[", "]"));
        return field(name, title, "{\"type\":\"string\",\"enum\":" + enumJson + ",\"title\":\"@t\"}");
    }
}
