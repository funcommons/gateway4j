package fun.commons.gateway4j.plugin.builtins.dingtalk;

import fun.commons.gateway4j.common.util.JsonUtils;
import fun.commons.gateway4j.plugin.api.AbstractGatewayPlugin;
import fun.commons.gateway4j.plugin.api.DefaultPluginContext;
import fun.commons.gateway4j.plugin.api.PluginChain;
import fun.commons.gateway4j.plugin.api.PluginConfig;
import fun.commons.gateway4j.plugin.api.PluginContext;
import fun.commons.gateway4j.plugin.builtins.BuiltinPluginConstants;
import fun.commons.gateway4j.plugin.builtins.common.BoundedResourcePool;
import fun.commons.gateway4j.plugin.builtins.common.PluginConfigs;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpCookie;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseCookie;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 钉钉 SSO 认证插件（S11-1 补强后口径）：
 *
 * <pre>
 * §1 state CSRF（self-contained，网关多实例无共享存储）：
 *    state = random(≥16) + "." + timestamp(秒) + "." + b64url(完整原 URL) + "." + b64url(HMAC-SHA256)
 *    MAC 密钥 = config.stateSecret，缺省从 appSecret 派生（SHA-256(appSecret) 全 32 字节，两端自洽）；
 *    MAC 输入 = random + "." + timestamp + "." + redirect 原文；时效 config.stateTimeout 秒（缺省 300）。
 * §2 回调 ?authCode= 先做 state 验签（MessageDigest.isEqual 常量时间）+ 时效，再 WebClient 换
 *    token/用户信息（出站前缀=apiBaseUrl，缺省 api.dingtalk.com，尾 '/' 剥除防双斜杠）→
 *    corpId 校验 → 自签 HS256 会话 JWT → HttpOnly cookie →
 *    302 回 state 内完整原 URL（不代理，不进插件链）。
 * §3 鉴权闸门：Bearer/cookie 双源 token，验签+时效；过→注入 X-User/X-User-Nick（先移除既有同名头，
 *    防客户端伪造）放行；败→浏览器（Accept 含 text/html）302 重登，API 401 JSON+清 cookie。
 * §5 logout：{basePath}/logout 精确匹配 → 清 cookie；logoutRedirect 非空→302 该址，否则 200 JSON。
 * §6 既有保留：OPTIONS/excludePaths/excludeFileExt/enabled=false 直通；未登录浏览器 302 跳钉钉。
 * §7 fu-gw-nick 展示 cookie（S11-6）：登录成功（§2 下发 token cookie 处）追加第二个 Set-Cookie——
 *    名 fu-gw-nick、<b>非 HttpOnly</b>（水印脚本需 JS 可读，水印个性化文案由此驱动）、其余属性
 *    镜像 token cookie（Path=/）；值=服务端<b>预脱敏</b>的「maskedNick + "|" + maskedMobile」
 *    先拼接后整体 URLEncoder.encode(UTF_8)（'|'→%7C，WatermarkPlugin 脚本 decode 后再 split，
 *    两端契约互为镜像）；原始 nick/手机号不得进浏览器。读取契约见 WatermarkPlugin 类头。
 * </pre>
 */
public class DingTalkPlugin extends AbstractGatewayPlugin {

    private static final Logger log = LoggerFactory.getLogger(DingTalkPlugin.class);
    /** 出站 API 域名缺省锚：config.apiBaseUrl 未配置时出站 URL 逐字不变。 */
    private static final String DEFAULT_API_BASE_URL = "https://api.dingtalk.com";
    /** 出站路径不变，仅前缀（apiBaseUrl）可配。 */
    private static final String TOKEN_PATH = "/v1.0/oauth2/userAccessToken";
    private static final String USER_PATH = "/v1.0/contact/users/me";
    private static final String OAUTH_AUTHORIZE_URL = "https://login.dingtalk.com/oauth2/auth";

    private static final long DEFAULT_STATE_TIMEOUT_SECONDS = 300;
    private static final long DEFAULT_TOKEN_TIMEOUT_SECONDS = 43200;
    private static final String HEADER_USER = "X-User";
    private static final String HEADER_USER_NICK = "X-User-Nick";
    private static final String HEADER_USER_MOBILE = "X-User-Mobile";
    /** §7 展示专用 cookie 名（非 HttpOnly，值=预脱敏 nick|mobile 的整体 URLEncode，见类头 §7）。 */
    private static final String NICK_COOKIE = "fu-gw-nick";
    /** 跨域名统一 SSO 控制端点后缀（前缀为 {basePath}，缺省空）。 */
    public static final String PATH_SSO_LOGIN = "/_dingtalk/login";
    public static final String PATH_SSO_CALLBACK = "/_dingtalk/callback";
    public static final String PATH_SSO_LOCAL_LOGIN = "/_dingtalk/local-login";
    public static final String PATH_SSO_LOGOUT = "/_dingtalk/logout";
    private static final SecureRandom RANDOM = new SecureRandom();

    private volatile DingTalkPluginConfig config;
    /**
     * 旧签名路径（定义配置兜底）的 WebClient：{@code onConfigChange} 时 appKey 在场即建；
     * 既有测试经反射注入替身也落在此字段（字段名/类型是测试契约，勿改）。
     */
    private volatile WebClient webClient;
    /** 位置路径的 WebClient 池：键 = 生效配置串哈希，上限 64（定义变更 / onDestroy 清空）。 */
    private final BoundedResourcePool<WebClient> webClients =
            new BoundedResourcePool<>(64, client -> {
                // WebClient 无需关闭资源；no-op
            });

    public DingTalkPlugin() {
        super(BuiltinPluginConstants.DINGTALK, "钉钉认证插件", "PRE", 2);
    }

    /**
     * S24 位置模型（ADR-023）：执行期取<b>生效配置</b>——排除路径 / 出站域名 / state 与
     * JWT 密钥 / corpId / cookie 名全部按本链位置行事；WebClient 按配置串缓存（有界池）；
     * jwtSecret 缺省回落 appSecret 的告警按配置串去重（{@link PluginConfigs#warnOnce}）。
     * 旧签名退回定义配置（WebClient 用 {@link #webClient} 字段，反射注入替身兼容）。
     */
    @Override
    public Mono<Void> execute(PluginContext ctx, PluginChain chain) {
        DingTalkPluginConfig cfg = PluginConfigs.get(ctx, DingTalkPluginConfig.class, () -> config);
        ServerWebExchange exchange = ctx.exchange();
        if (cfg == null || !cfg.isEnabled()) {
            return chain.execute(exchange);
        }
        String configJson = PluginConfigs.json(ctx);
        String resourceKey = configJson != null ? BoundedResourcePool.configHash(configJson) : "def";

        if (isExcluded(exchange, cfg)) {
            return chain.execute(exchange);
        }
        if (isLogoutPath(exchange, cfg)) {
            return handleLogout(exchange, cfg);
        }
        // 跨域名统一 SSO 控制端点（loginServer 中转模式）：
        //   /_dingtalk/login       → 中心检查会话，已登免扫码直发 local-login，未登跳钉钉
        //   /_dingtalk/local-login → 业务域验签 token 并种本地 Cookie，302 回原页
        //   /_dingtalk/callback    → 钉钉固定回调落点（下方 ?authCode= 统一接管）
        if (isSsoPath(exchange, cfg, PATH_SSO_LOGIN)) {
            return handleSsoLogin(exchange, cfg, resourceKey);
        }
        if (isSsoPath(exchange, cfg, PATH_SSO_LOCAL_LOGIN)) {
            return handleSsoLocalLogin(exchange, cfg, resourceKey);
        }

        String authCode = exchange.getRequest().getQueryParams().getFirst("authCode");
        if (authCode != null && !authCode.isEmpty()) {
            return handleCallback(exchange, authCode,
                    exchange.getRequest().getQueryParams().getFirst("state"), cfg, resourceKey);
        }

        String token = resolveToken(exchange, cfg);
        if (token == null || token.isEmpty()) {
            return redirectToLogin(exchange, cfg);
        }

        Map<String, Object> claims = verifyJwt(token, cfg, resourceKey);
        if (claims == null) {
            log.warn("DingTalk session token invalid or expired");
            return authFailure(exchange, "session token invalid or expired", cfg);
        }

        ServerHttpRequest mutatedRequest = injectUserHeaders(exchange, claims, cfg);
        return chain.execute(exchange.mutate().request(mutatedRequest).build());
    }

    /** 旧签名：无配置 ctx → 兜底定义配置（既有单测 / 第三方调用方语义不变）。 */
    @Override
    public Mono<Void> execute(ServerWebExchange exchange, PluginChain chain) {
        return execute(new DefaultPluginContext(exchange), chain);
    }

    /** WebClient 工厂缝：测试经覆写注入替身（生产 = 默认 builder）。 */
    protected WebClient createWebClient() {
        return WebClient.builder().build();
    }

    /** 位置路径的出站客户端：键 = 生效配置串哈希；旧签名路径直接用 {@link #webClient} 字段。 */
    private WebClient clientFor(String resourceKey) {
        if ("def".equals(resourceKey)) {
            return webClient;
        }
        return webClients.getOrCreate(resourceKey, key -> createWebClient());
    }

    @Override
    public void onConfigChange(PluginConfig pluginConfig) {
        this.config = JsonUtils.parseObject(pluginConfig.config(), DingTalkPluginConfig.class);
        if (this.config != null && this.config.getAppKey() != null) {
            this.webClient = createWebClient();
        }
        // 定义变更 → 位置 WebClient 池清空（懒重建；no-op 回收）
        this.webClients.closeAll();
    }

    @Override
    public void onDestroy() {
        this.webClients.closeAll();
    }

    // ---------------------------------------------------------------- 排除/端点判定

    private boolean isExcluded(ServerWebExchange exchange, DingTalkPluginConfig cfg) {
        String method = exchange.getRequest().getMethod().name();
        if ("OPTIONS".equals(method)) {
            return true;
        }
        String path = exchange.getRequest().getPath().value();
        if (cfg.getExcludePaths() != null) {
            for (String p : cfg.getExcludePaths()) {
                if (path.startsWith(p)) return true;
            }
        }
        if (cfg.getExcludeFileExt() != null) {
            for (String ext : cfg.getExcludeFileExt()) {
                if (path.endsWith(ext)) return true;
            }
        }
        return false;
    }

    private String normalizedBasePath(DingTalkPluginConfig cfg) {
        String basePath = cfg.getBasePath() == null ? "" : cfg.getBasePath().trim();
        while (basePath.endsWith("/")) {
            basePath = basePath.substring(0, basePath.length() - 1);
        }
        return basePath;
    }

    private String normalizedLoginServer(DingTalkPluginConfig cfg) {
        String ls = cfg.getLoginServer() == null ? "" : cfg.getLoginServer().trim();
        while (ls.endsWith("/")) {
            ls = ls.substring(0, ls.length() - 1);
        }
        return (ls.startsWith("http://") || ls.startsWith("https://")) ? ls : "";
    }

    private boolean isSsoPath(ServerWebExchange exchange, DingTalkPluginConfig cfg, String suffix) {
        String path = exchange.getRequest().getPath().value();
        return (normalizedBasePath(cfg) + suffix).equals(path);
    }

    private boolean isLogoutPath(ServerWebExchange exchange, DingTalkPluginConfig cfg) {
        String basePath = normalizedBasePath(cfg);
        String path = exchange.getRequest().getPath().value();
        return (basePath + "/logout").equals(path) || (basePath + PATH_SSO_LOGOUT).equals(path);
    }

    /** 出站 API 域名前缀：cfg.apiBaseUrl 优先（剥尾 '/' 防拼接双斜杠），空缺省回落 api.dingtalk.com。 */
    private String apiBaseUrl(DingTalkPluginConfig cfg) {
        String base = cfg.getApiBaseUrl() == null ? "" : cfg.getApiBaseUrl().trim();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base.isEmpty() ? DEFAULT_API_BASE_URL : base;
    }

    // ---------------------------------------------------------------- token 双源

    private String resolveToken(ServerWebExchange exchange, DingTalkPluginConfig cfg) {
        String header = exchange.getRequest().getHeaders().getFirst("Authorization");
        if (header != null && header.startsWith("Bearer ")) {
            return header.substring(7);
        }
        HttpCookie cookie = exchange.getRequest().getCookies().getFirst(cfg.getCookieName());
        return cookie != null ? cookie.getValue() : null;
    }

    private ServerHttpRequest injectUserHeaders(ServerWebExchange exchange,
                                                Map<String, Object> claims,
                                                DingTalkPluginConfig cfg) {
        ServerHttpRequest.Builder builder = exchange.getRequest().mutate();
        // 先移除客户端自带的同名头，防伪造透传，再以下发会话 claims 为准
        builder.headers(headers -> {
            headers.remove(HEADER_USER);
            headers.remove(HEADER_USER_NICK);
            headers.remove(HEADER_USER_MOBILE);
            if (cfg.isStripGatewayCookies()) {
                stripGatewayCookiesFromHeader(headers, cfg.getCookieName());
            }
        });
        String unionId = nullable(claims.get("unionId"));
        String nick = nullable(claims.get("nick"));
        String maskedMobile = maskMobileForDisplay(nullable(claims.get("mobile")));
        if (unionId != null) builder.header(HEADER_USER, unionId);
        if (nick != null) builder.header(HEADER_USER_NICK, nick);
        if (!maskedMobile.isEmpty()) builder.header(HEADER_USER_MOBILE, maskedMobile);
        return builder.build();
    }

    /**
     * 剥离 Cookie 头中的网关自有 Cookie（token cookie 与展示用 fu-gw-nick），保留业务上游 Cookie。
     */
    private static void stripGatewayCookiesFromHeader(HttpHeaders headers, String tokenCookieName) {
        java.util.List<String> rawCookies = headers.get(HttpHeaders.COOKIE);
        if (rawCookies == null || rawCookies.isEmpty()) {
            return;
        }
        String tokenName = (tokenCookieName == null || tokenCookieName.isBlank()) ? "fu-gw-token" : tokenCookieName;
        java.util.List<String> kept = new java.util.ArrayList<>();
        for (String headerVal : rawCookies) {
            if (headerVal == null || headerVal.isBlank()) continue;
            for (String part : headerVal.split(";")) {
                String trimmed = part.trim();
                if (trimmed.isEmpty()) continue;
                int eq = trimmed.indexOf('=');
                String name = (eq > 0 ? trimmed.substring(0, eq) : trimmed).trim();
                if (tokenName.equals(name) || NICK_COOKIE.equals(name)) {
                    continue;
                }
                kept.add(trimmed);
            }
        }
        headers.remove(HttpHeaders.COOKIE);
        if (!kept.isEmpty()) {
            headers.set(HttpHeaders.COOKIE, String.join("; ", kept));
        }
    }

    // ---------------------------------------------------------------- 302 跳登录（§1/§2/§7）

    /**
     * 解析浏览器实际请求的原始 URL：
     * 当路由配了 StripPrefix / RewritePath 等 SCG 过滤器时，exchange.getRequest().getURI() 已被改写
     * （例如 /baidu 被 StripPrefix=1 改为 /），必须优先读取 SCG 保存的 gatewayOriginalRequestUrl，
     * 否则钉钉回调 redirect_uri 与登录成功后的回跳地址都会丢失原始路径。
     */
    private static String resolveOriginalUrl(ServerWebExchange exchange) {
        Object attr = exchange.getAttribute(
                "org.springframework.cloud.gateway.support.ServerWebExchangeUtils.gatewayOriginalRequestUrl");
        if (attr instanceof java.util.Collection<?> uris) {
            for (Object item : uris) {
                if (item instanceof URI uri) {
                    return uri.toString();
                }
            }
        }
        return exchange.getRequest().getURI().toString();
    }

    /**
     * 未登录入口：
     * <ul>
     *   <li>配置了 {@code loginServer}：302 到统一登录中心 {@code {loginServer}{basePath}/_dingtalk/login?redirect=原URL}，
     *       实现不同域名登录一次后全站免登；</li>
     *   <li>未配置 {@code loginServer}：单域直连钉钉 OAuth2（向后兼容）。</li>
     * </ul>
     */
    private Mono<Void> redirectToLogin(ServerWebExchange exchange, DingTalkPluginConfig cfg) {
        String currentUrl = resolveOriginalUrl(exchange);
        String loginServer = normalizedLoginServer(cfg);
        String currentOrigin = originOf(exchange.getRequest().getURI());
        String loginOrigin = loginServer.isEmpty() ? "" : originOf(URI.create(loginServer));
        // 真正的跨域名请求（业务域 ≠ loginServer）：先跳统一登录中心，已登录则免扫码直接回签本地 Cookie；
        // 同源请求（已在 loginServer 上，或相对路径单测）直接跳钉钉，省一次多余 302。
        if (!loginServer.isEmpty() && !currentOrigin.isEmpty() && !currentOrigin.equalsIgnoreCase(loginOrigin)) {
            String centerLogin = loginServer + normalizedBasePath(cfg) + PATH_SSO_LOGIN
                    + "?redirect=" + URLEncoder.encode(currentUrl, StandardCharsets.UTF_8);
            exchange.getResponse().setStatusCode(HttpStatus.FOUND);
            exchange.getResponse().getHeaders().setLocation(URI.create(centerLogin));
            return exchange.getResponse().setComplete();
        }
        String callbackUrl = (!loginServer.isEmpty() && !currentOrigin.isEmpty())
                ? loginServer + normalizedBasePath(cfg) + PATH_SSO_CALLBACK
                : currentUrl;
        return redirectToDingTalkOAuth(exchange, callbackUrl, currentUrl, cfg);
    }

    /**
     * 统一登录中心（{@code {loginServer}/_dingtalk/login?redirect=...}）：
     * 若中心域已有有效会话 Cookie，直接免扫码下发到目标域 {@code /_dingtalk/local-login}；
     * 否则跳转钉钉 OAuth2（固定回调 {@code {loginServer}/_dingtalk/callback}）。
     */
    private Mono<Void> handleSsoLogin(ServerWebExchange exchange, DingTalkPluginConfig cfg, String resourceKey) {
        String redirect = decodeQueryParam(exchange.getRequest().getQueryParams().getFirst("redirect"));
        if (!isHttpUrl(redirect)) {
            return writeJson(exchange, 400, "invalid redirect");
        }
        String existingToken = resolveToken(exchange, cfg);
        if (existingToken != null && !existingToken.isEmpty()) {
            Map<String, Object> claims = verifyJwt(existingToken, cfg, resourceKey);
            if (claims != null) {
                return redirectAfterAuth(exchange, redirect, existingToken, cfg);
            }
        }
        String loginServer = normalizedLoginServer(cfg);
        String callbackUrl = (loginServer.isEmpty() ? originOf(exchange.getRequest().getURI()) : loginServer)
                + normalizedBasePath(cfg) + PATH_SSO_CALLBACK;
        return redirectToDingTalkOAuth(exchange, callbackUrl, redirect, cfg);
    }

    /**
     * 业务域名本地落点（{@code {bizOrigin}/_dingtalk/local-login?token=...&redirect=...}）：
     * 验签来自登录中心的会话 JWT，在当前业务域写入 Cookie 后 302 回原页面（剥离 URL 中的 token）。
     */
    private Mono<Void> handleSsoLocalLogin(ServerWebExchange exchange, DingTalkPluginConfig cfg, String resourceKey) {
        String token = decodeQueryParam(exchange.getRequest().getQueryParams().getFirst("token"));
        String redirect = decodeQueryParam(exchange.getRequest().getQueryParams().getFirst("redirect"));
        if (token == null || token.isEmpty() || !isHttpUrl(redirect)) {
            return writeJson(exchange, 400, "missing token or redirect");
        }
        Map<String, Object> claims = verifyJwt(token, cfg, resourceKey);
        if (claims == null) {
            return writeJson(exchange, 401, "invalid sso token");
        }
        addSessionCookies(exchange, token, claims, cfg);
        exchange.getResponse().setStatusCode(HttpStatus.FOUND);
        exchange.getResponse().getHeaders().setLocation(URI.create(redirect));
        return exchange.getResponse().setComplete();
    }

    private static String decodeQueryParam(String raw) {
        if (raw == null || raw.isEmpty()) {
            return raw;
        }
        if (raw.contains("%")) {
            try {
                return java.net.URLDecoder.decode(raw, StandardCharsets.UTF_8);
            } catch (Exception ignored) {
                return raw;
            }
        }
        return raw;
    }

    private Mono<Void> redirectToDingTalkOAuth(ServerWebExchange exchange, String callbackUrl,
                                               String targetRedirectUrl, DingTalkPluginConfig cfg) {
        String state = buildState(targetRedirectUrl, cfg);
        String redirectUri = URLEncoder.encode(callbackUrl, StandardCharsets.UTF_8);
        String stateParam = URLEncoder.encode(state, StandardCharsets.UTF_8);
        String configuredCorpId = cfg.getCorpId();
        boolean hasCorpId = configuredCorpId != null && !configuredCorpId.isEmpty();
        String scope = hasCorpId ? "openid%20corpid" : "openid";
        String loginUrl = OAUTH_AUTHORIZE_URL
                + "?redirect_uri=" + redirectUri
                + "&response_type=code"
                + "&client_id=" + cfg.getAppKey()
                + "&scope=" + scope
                + "&state=" + stateParam
                + "&prompt=consent"
                + (hasCorpId ? "&corpId=" + URLEncoder.encode(configuredCorpId, StandardCharsets.UTF_8) : "");

        exchange.getResponse().setStatusCode(HttpStatus.FOUND);
        exchange.getResponse().getHeaders().setLocation(URI.create(loginUrl));
        return exchange.getResponse().setComplete();
    }

    /** 认证成功后跳转：同源直跳目标页，跨域名跳目标域 /_dingtalk/local-login 种本地 Cookie。 */
    private Mono<Void> redirectAfterAuth(ServerWebExchange exchange, String redirect,
                                         String jwt, DingTalkPluginConfig cfg) {
        String currentOrigin = originOf(exchange.getRequest().getURI());
        String targetOrigin = originOf(URI.create(redirect));
        String location;
        if (!currentOrigin.isEmpty() && !targetOrigin.isEmpty() && !targetOrigin.equalsIgnoreCase(currentOrigin)) {
            location = targetOrigin + normalizedBasePath(cfg) + PATH_SSO_LOCAL_LOGIN
                    + "?token=" + URLEncoder.encode(jwt, StandardCharsets.UTF_8)
                    + "&redirect=" + URLEncoder.encode(redirect, StandardCharsets.UTF_8);
        } else {
            location = redirect;
        }
        exchange.getResponse().setStatusCode(HttpStatus.FOUND);
        exchange.getResponse().getHeaders().setLocation(URI.create(location));
        return exchange.getResponse().setComplete();
    }

    private static boolean isHttpUrl(String url) {
        if (url == null || url.isBlank()) {
            return false;
        }
        try {
            URI u = URI.create(url.trim());
            String scheme = u.getScheme();
            return ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme)) && u.getHost() != null;
        } catch (Exception e) {
            return false;
        }
    }

    private static String originOf(URI uri) {
        if (uri == null || uri.getScheme() == null || uri.getHost() == null) {
            return "";
        }
        String scheme = uri.getScheme().toLowerCase(java.util.Locale.ROOT);
        int port = uri.getPort();
        boolean defaultPort = (port < 0)
                || ("http".equals(scheme) && port == 80)
                || ("https".equals(scheme) && port == 443);
        return scheme + "://" + uri.getHost().toLowerCase(java.util.Locale.ROOT) + (defaultPort ? "" : ":" + port);
    }

    private String buildState(String currentUrl, DingTalkPluginConfig cfg) {
        String random = newRandomSegment();
        long timestamp = Instant.now().getEpochSecond();
        String redirectB64 = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(currentUrl.getBytes(StandardCharsets.UTF_8));
        String sig = hmacB64(stateSecretBytes(cfg), random + "." + timestamp + "." + currentUrl);
        return random + "." + timestamp + "." + redirectB64 + "." + sig;
    }

    /** 验签+时效，通过返回 redirect 原文（完整原 URL），否则 null。 */
    private String verifyState(String state, DingTalkPluginConfig cfg) {
        if (state == null || state.isEmpty()) {
            return null;
        }
        String[] seg = state.split("\\.", -1);
        if (seg.length != 4) {
            return null;
        }
        String random = seg[0];
        long timestamp;
        try {
            timestamp = Long.parseLong(seg[1]);
        } catch (NumberFormatException e) {
            return null;
        }
        if (Math.abs(Instant.now().getEpochSecond() - timestamp) > stateTimeoutSeconds(cfg)) {
            return null;
        }
        byte[] redirectBytes;
        try {
            redirectBytes = Base64.getUrlDecoder().decode(seg[2]);
        } catch (IllegalArgumentException e) {
            return null;
        }
        String redirect = new String(redirectBytes, StandardCharsets.UTF_8);
        String expectedSig = hmacB64(stateSecretBytes(cfg), random + "." + timestamp + "." + redirect);
        if (!MessageDigest.isEqual(expectedSig.getBytes(StandardCharsets.UTF_8),
                seg[3].getBytes(StandardCharsets.UTF_8))) {
            return null;
        }
        return redirect;
    }

    private String newRandomSegment() {
        byte[] bytes = new byte[16];
        RANDOM.nextBytes(bytes);
        // 16 字节 → 22 个 Base64URL 字符（无 padding，不含 "."），满足 ≥16 且不打乱四段点分
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /** state HMAC 密钥：cfg.stateSecret 优先，缺省派生 SHA-256(appSecret)（32 字节）。 */
    private byte[] stateSecretBytes(DingTalkPluginConfig cfg) {
        String secret = cfg.getStateSecret();
        if (secret == null || secret.isEmpty()) {
            try {
                return MessageDigest.getInstance("SHA-256")
                        .digest(str(cfg.getAppSecret()).getBytes(StandardCharsets.UTF_8));
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException("SHA-256 unavailable", e);
            }
        }
        return secret.getBytes(StandardCharsets.UTF_8);
    }

    private long stateTimeoutSeconds(DingTalkPluginConfig cfg) {
        long t = cfg.getStateTimeout();
        return t > 0 ? t : DEFAULT_STATE_TIMEOUT_SECONDS;
    }

    // ---------------------------------------------------------------- 回调（§2/§3）

    private Mono<Void> handleCallback(ServerWebExchange exchange, String authCode, String state,
                                      DingTalkPluginConfig cfg, String resourceKey) {
        // 先 state 四段验签/时效，通过前不得出站、不得下发凭据
        String redirect = verifyState(state, cfg);
        if (redirect == null) {
            log.warn("DingTalk callback state validation failed");
            return writeJson(exchange, 401, "state validation failed");
        }
        WebClient client = clientFor(resourceKey);
        if (client == null) {
            log.warn("DingTalk webClient not initialized");
            return authFailure(exchange, "dingtalk auth not initialized", cfg);
        }
        Map<String, String> tokenRequest = Map.of(
                "clientId", cfg.getAppKey(),
                "clientSecret", cfg.getAppSecret(),
                "code", authCode,
                "grantType", "authorization_code"
        );

        // 出站链抽成具名落点（tokenMono/userSession），规避 javac 对 lambda 套 lambda 的裸型归因
        // （内层 lambda 参数被三参方法消费时，外层 onErrorResume 的 e 会被推成 Object）
        Mono<Map> tokenMono = client.post()
                .uri(apiBaseUrl(cfg) + TOKEN_PATH)
                .bodyValue(tokenRequest)
                .retrieve()
                .bodyToMono(Map.class);
        return tokenMono.flatMap(tokenResp -> {
            String accessToken = (String) tokenResp.get("accessToken");
            if (accessToken == null || accessToken.isEmpty()) {
                log.warn("DingTalk token exchange failed: {}", tokenResp);
                return authFailure(exchange, "dingtalk token exchange failed", cfg);
            }
            String tokenCorpId = str(tokenResp.get("corpId"));
            Mono<Map> userMono = client.get()
                    .uri(apiBaseUrl(cfg) + USER_PATH)
                    .header("x-acs-dingtalk-access-token", accessToken)
                    .retrieve()
                    .bodyToMono(Map.class);
            return userSession(exchange, userMono, tokenCorpId, redirect, cfg, resourceKey)
                    .onErrorResume(e -> {
                        log.warn("DingTalk user info error: {}", e.getMessage());
                        return authFailure(exchange, "dingtalk user info fetch failed: " + e.getMessage(), cfg);
                    });
        })
        .onErrorResume(e -> {
            log.warn("DingTalk auth error: {}", e.getMessage());
            return authFailure(exchange, "dingtalk token exchange error: " + e.getMessage(), cfg);
        });
    }

    /** 用户信息消费落点：corpId 校验 → 签发 JWT → cookie → 302 回原 URL。 */
    private Mono<Void> userSession(ServerWebExchange exchange, Mono<Map> userMono, String tokenCorpId,
                                   String redirect, DingTalkPluginConfig cfg, String resourceKey) {
        return userMono.flatMap(userInfo -> onUserInfo(exchange, userInfo, tokenCorpId, redirect, cfg, resourceKey));
    }

    /**
     * corpId 校验（授权失败，无论浏览器/API 一律 401 JSON）→ 签发 JWT → cookie → 302 回原 URL。
     * 钉钉新版 OAuth2 在 /v1.0/oauth2/userAccessToken 返回 corpId（而非 /v1.0/contact/users/me），
     * 这里同时兼容 userInfo.corpId 与 tokenResp.corpId。
     */
    private Mono<Void> onUserInfo(ServerWebExchange exchange, Map<String, Object> userInfo, String tokenCorpId,
                                  String redirect, DingTalkPluginConfig cfg, String resourceKey) {
        String configuredCorpId = cfg.getCorpId();
        if (configuredCorpId != null && !configuredCorpId.isEmpty()) {
            String userCorpId = str(userInfo.get("corpId"));
            if (userCorpId.isEmpty()) {
                userCorpId = tokenCorpId != null ? tokenCorpId : "";
            }
            if (!configuredCorpId.equalsIgnoreCase(userCorpId)) {
                log.warn("DingTalk corpId mismatch: expected={}, actual={}", configuredCorpId, userCorpId);
                return writeJson(exchange, 401,
                        "corpId mismatch: expected " + configuredCorpId + ", got " + userCorpId);
            }
        }
        String jwt = issueJwt(userInfo, cfg, resourceKey);
        addSessionCookies(exchange, jwt, userInfo, cfg);
        return redirectAfterAuth(exchange, redirect, jwt, cfg);
    }

    private void addSessionCookies(ServerWebExchange exchange, String jwt,
                                   Map<String, Object> userInfo, DingTalkPluginConfig cfg) {
        String cookieDomain = resolveCookieDomain(exchange);
        ResponseCookie.ResponseCookieBuilder tokenCookie = ResponseCookie.from(sessionCookieName(cfg), jwt)
                .path("/")
                .httpOnly(true);
        // §7（S11-6）：追加展示 cookie——非 HttpOnly（水印脚本 JS 可读），属性镜像 token cookie（Path=/），
        // 值为服务端预脱敏结果，原始 PII 不进浏览器（契约见类头 §7 与 WatermarkPlugin）
        ResponseCookie.ResponseCookieBuilder nickCookie = ResponseCookie.from(NICK_COOKIE, displayCookieValue(userInfo))
                .path("/");
        if (cookieDomain != null) {
            tokenCookie.domain(cookieDomain);
            nickCookie.domain(cookieDomain);
        }
        exchange.getResponse().addCookie(tokenCookie.build());
        exchange.getResponse().addCookie(nickCookie.build());
    }

    /**
     * 同根域 Cookie 共享（参考原项目 getRootDomain）：
     * 多段域名（如 a.lhs11.com → .lhs11.com）自动共享根域 Cookie；localhost / IP / 单段主机名返回 null。
     */
    static String resolveCookieDomain(ServerWebExchange exchange) {
        String host = exchange.getRequest().getURI().getHost();
        if (host == null || host.isBlank()) {
            return null;
        }
        String h = host.trim().toLowerCase(java.util.Locale.ROOT);
        if ("localhost".equals(h) || h.contains(":") || h.matches("^\\d+(\\.\\d+){3}$")) {
            return null;
        }
        String[] parts = h.split("\\.");
        if (parts.length < 2) {
            return null;
        }
        return "." + parts[parts.length - 2] + "." + parts[parts.length - 1];
    }

    /**
     * §7（S11-6）fu-gw-nick 展示 cookie 值：脱敏 nick + "|" + 脱敏 mobile <b>先拼接后整体</b>
     * URLEncoder.encode(UTF_8)（'|'→%7C；水印脚本 decodeURIComponent 后再 split('|')——两端约定，
     * 与 WatermarkPlugin 脚本互为镜像）。任一段为 null/空串则该段留空（"|138****8000" / "张*|" / "|"），
     * 脚本侧容忍空段（nick 段空 → 回落既有 JWT/静态文案路径）。
     */
    private String displayCookieValue(Map<String, Object> userInfo) {
        String maskedNick = maskNickForDisplay(nullable(userInfo.get("nick")));
        String maskedMobile = maskMobileForDisplay(nullable(userInfo.get("mobile")));
        return URLEncoder.encode(maskedNick + "|" + maskedMobile, StandardCharsets.UTF_8);
    }

    /** 展示脱敏 nick（与水印脚本 JWT 回退路径 maskName 同规则）：length≥2 → 首 + "*" + 余字，否则原值；空段留空。 */
    private static String maskNickForDisplay(String nick) {
        if (nick == null || nick.isEmpty()) {
            return "";
        }
        return nick.length() >= 2 ? nick.charAt(0) + "*" + nick.substring(2) : nick;
    }

    /** 展示脱敏手机（与水印脚本 JWT 回退路径 maskMobile 同规则）：length≥11 → 前 3 + "****" + 后 4，否则原值；空段留空。 */
    private static String maskMobileForDisplay(String mobile) {
        if (mobile == null || mobile.isEmpty()) {
            return "";
        }
        return mobile.length() >= 11
                ? mobile.substring(0, 3) + "****" + mobile.substring(mobile.length() - 4)
                : mobile;
    }

    // ---------------------------------------------------------------- 会话 JWT（§4）

    private String issueJwt(Map<String, Object> userInfo, DingTalkPluginConfig cfg, String resourceKey) {
        long expiresAt = Instant.now().getEpochSecond() + tokenTimeoutSeconds(cfg);
        Map<String, Object> claims = new LinkedHashMap<>();
        String unionId = nullable(userInfo.get("unionId"));
        String nick = nullable(userInfo.get("nick"));
        String corpId = nullable(userInfo.get("corpId"));
        String mobile = nullable(userInfo.get("mobile"));
        if (unionId != null) claims.put("unionId", unionId);
        if (nick != null) claims.put("nick", nick);
        if (corpId != null) claims.put("corpId", corpId);
        if (mobile != null) claims.put("mobile", mobile);
        claims.put("iss", pluginId());
        claims.put("exp", expiresAt);

        String head = Base64.getUrlEncoder().withoutPadding()
                .encodeToString("{\"alg\":\"HS256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));
        String body = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(JsonUtils.toCompactJson(claims).getBytes(StandardCharsets.UTF_8));
        return head + "." + body + "." + hmacB64(jwtSecretBytes(cfg, resourceKey), head + "." + body);
    }

    /** 验签+时效，通过返回 claims，否则 null。 */
    @SuppressWarnings("unchecked")
    private Map<String, Object> verifyJwt(String token, DingTalkPluginConfig cfg, String resourceKey) {
        String[] parts = token.split("\\.");
        if (parts.length != 3) {
            return null;
        }
        String expectedSig = hmacB64(jwtSecretBytes(cfg, resourceKey), parts[0] + "." + parts[1]);
        if (!MessageDigest.isEqual(expectedSig.getBytes(StandardCharsets.UTF_8),
                parts[2].getBytes(StandardCharsets.UTF_8))) {
            return null;
        }
        Map<String, Object> claims;
        try {
            claims = JsonUtils.parseObject(
                    new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8), Map.class);
        } catch (RuntimeException e) {
            return null;
        }
        if (claims == null) {
            return null;
        }
        Object exp = claims.get("exp");
        if (!(exp instanceof Number number) || number.longValue() <= Instant.now().getEpochSecond()) {
            return null;
        }
        return claims;
    }

    /**
     * 会话 JWT 密钥：cfg.jwtSecret 优先；缺省回落 appSecret 且<b>按配置串去重</b>告警一次
     * （S24-B5：原 AtomicBoolean 实例级一次 → 位置模型下不同生效配置各告警一次，
     * {@link PluginConfigs#warnOnce} 有界去重）。
     */
    private byte[] jwtSecretBytes(DingTalkPluginConfig cfg, String resourceKey) {
        String secret = cfg.getJwtSecret();
        if (secret == null || secret.isEmpty()) {
            PluginConfigs.warnOnce("dingtalk:jwt-fallback:" + resourceKey,
                    "DingTalk jwtSecret not configured, falling back to appSecret for HS256 session JWT"
                            + " - configure jwtSecret explicitly in production");
            secret = cfg.getAppSecret();
        }
        return str(secret).getBytes(StandardCharsets.UTF_8);
    }

    private long tokenTimeoutSeconds(DingTalkPluginConfig cfg) {
        long t = cfg.getTokenTimeout();
        return t > 0 ? t : DEFAULT_TOKEN_TIMEOUT_SECONDS;
    }

    // ---------------------------------------------------------------- 401 分流 + logout（§5/§6）

    /** 浏览器（Accept 含 text/html）→ 302 重登；API → 清 cookie + 401 JSON。 */
    private Mono<Void> authFailure(ServerWebExchange exchange, String message, DingTalkPluginConfig cfg) {
        if (isBrowser(exchange)) {
            return redirectToLogin(exchange, cfg);
        }
        clearSessionCookie(exchange, cfg);
        return writeJson(exchange, 401, message);
    }

    private Mono<Void> handleLogout(ServerWebExchange exchange, DingTalkPluginConfig cfg) {
        clearSessionCookie(exchange, cfg);
        String redirect = cfg.getLogoutRedirect();
        if (redirect != null && !redirect.isEmpty()) {
            exchange.getResponse().setStatusCode(HttpStatus.FOUND);
            exchange.getResponse().getHeaders().setLocation(URI.create(redirect));
            return exchange.getResponse().setComplete();
        }
        return writeJson(exchange, 200, "logged out");
    }

    private void clearSessionCookie(ServerWebExchange exchange, DingTalkPluginConfig cfg) {
        String cookieDomain = resolveCookieDomain(exchange);
        ResponseCookie.ResponseCookieBuilder tokenCookie = ResponseCookie.from(sessionCookieName(cfg), "")
                .path("/").httpOnly(true).maxAge(Duration.ZERO);
        // §7（S11-6）：展示 cookie 同步过期清除（非 HttpOnly，同一 maxAge=0 手法）
        ResponseCookie.ResponseCookieBuilder nickCookie = ResponseCookie.from(NICK_COOKIE, "")
                .path("/").maxAge(Duration.ZERO);
        if (cookieDomain != null) {
            tokenCookie.domain(cookieDomain);
            nickCookie.domain(cookieDomain);
        }
        exchange.getResponse().addCookie(tokenCookie.build());
        exchange.getResponse().addCookie(nickCookie.build());
    }

    private String sessionCookieName(DingTalkPluginConfig cfg) {
        return cfg.getCookieName() != null ? cfg.getCookieName() : "fu-gw-token";
    }

    private boolean isBrowser(ServerWebExchange exchange) {
        String accept = exchange.getRequest().getHeaders().getFirst("Accept");
        return accept != null && accept.contains("text/html");
    }

    private Mono<Void> writeJson(ServerWebExchange exchange, int code, String message) {
        exchange.getResponse().setStatusCode(HttpStatus.valueOf(code));
        exchange.getResponse().getHeaders().setContentType(MediaType.APPLICATION_JSON);
        String body = "{\"code\":" + code + ",\"message\":\"" + jsonEscape(message) + "\"}";
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        return exchange.getResponse().writeWith(
                Mono.just(exchange.getResponse().bufferFactory().wrap(bytes)));
    }

    // ---------------------------------------------------------------- 工具（JDK only）

    private static String str(Object value) {
        return value != null ? value.toString() : "";
    }

    /** claims/用户信息取值：null 透传（缺省即不下发，与 str() 的空串口径区分）。 */
    private static String nullable(Object value) {
        return value != null ? value.toString() : null;
    }

    private static String hmacB64(byte[] secret, String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 unavailable", e);
        }
    }

    private static String jsonEscape(String value) {
        StringBuilder sb = new StringBuilder(value.length() + 8);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
                    else sb.append(c);
                }
            }
        }
        return sb.toString();
    }
}
