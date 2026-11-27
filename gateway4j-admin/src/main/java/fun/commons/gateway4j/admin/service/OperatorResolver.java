package fun.commons.gateway4j.admin.service;

import fun.commons.framework4j.accesstoken.config.AccessTokenProperties;
import fun.commons.framework4j.accesstoken.context.TokenContext;
import fun.commons.framework4j.accesstoken.util.TokenUtils;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.Map;

/**
 * 操作人解析器（S13-B5）：配置变更事件（{@code ConfigChangeNotifier} 的 payload.operator）
 * 与审计日志（framework4j-audit 的 actor）共用同一归因口径——
 * <b>登录用户名优先，确无登录态（开放 API HMAC 签名调用/系统内部调用）才归 anonymous</b>。
 *
 * <p>解析顺序：</p>
 * <ol>
 *   <li>{@code TokenContext.getClaim("username")}——framework4j-accesstoken 校验器在
 *       {@code @RequiresToken} 端点上装配（请求线程内有效），管理台登录签发的 JWT claims
 *       就带 {@code username}（AuthController.login）；</li>
 *   <li>当前请求的 {@code Authorization: Bearer} JWT 自解析（claims.username）——兜住
 *       TokenContext 未装配/已被清的线程（如 servlet filter 阶段、AFTER_COMMIT 早于
 *       afterCompletion 之外的场景）；</li>
 *   <li>{@link #ANONYMOUS}——开放 API（{@code OpenApiController}，{@code @RequiresSignature}
 *       HMAC 鉴权，确无登录态）等。</li>
 * </ol>
 *
 * <p>所有失败（无请求上下文/坏 token/密钥未装配）一律静默归 anonymous，绝不抛出——
 * 归因是旁路信息，不能影响主流程。</p>
 */
@Service
public class OperatorResolver {

    /** 无登录态时的统一操作人标识（与既有 payload/audit 口径逐字一致）。 */
    public static final String ANONYMOUS = "anonymous";

    /** Authorization 头前缀（framework4j TokenInterceptor 同款解析口径）。 */
    static final String BEARER_PREFIX = "Bearer ";

    private final ObjectProvider<AccessTokenProperties> tokenProperties;

    public OperatorResolver(ObjectProvider<AccessTokenProperties> tokenProperties) {
        this.tokenProperties = tokenProperties;
    }

    /** 当前操作人：TokenContext claims → 当前请求 Bearer JWT 自解析 → anonymous。 */
    public String resolve() {
        try {
            Object username = TokenContext.getClaim("username");
            if (username != null && !String.valueOf(username).isBlank()) {
                return String.valueOf(username);
            }
        } catch (Exception ignored) {
            // TokenContext 清空/未装配 → 落到请求自解析
        }
        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        if (attributes instanceof ServletRequestAttributes servletAttributes) {
            return resolve(servletAttributes.getRequest());
        }
        return ANONYMOUS;
    }

    /** 从给定请求的 Bearer JWT 解析登录用户名（filter 早期阶段用；失败归 anonymous）。 */
    public String resolve(HttpServletRequest request) {
        try {
            String authorization = request.getHeader("Authorization");
            if (authorization == null || !authorization.startsWith(BEARER_PREFIX)) {
                return ANONYMOUS;
            }
            return usernameFromToken(authorization.substring(BEARER_PREFIX.length()).trim());
        } catch (Exception e) {
            return ANONYMOUS;
        }
    }

    /** JWT 信封自解析：HMAC 验签 + claims.username 提取；任何失败归 anonymous。 */
    private String usernameFromToken(String token) {
        AccessTokenProperties properties = tokenProperties.getIfAvailable();
        if (properties == null || properties.getSecretKey() == null || token.isBlank()) {
            return ANONYMOUS;
        }
        Map<?, ?> envelope = TokenUtils.parseToken(token, properties.getSecretKey());
        Object claims = envelope == null ? null : envelope.get("claims");
        if (!(claims instanceof Map<?, ?> claimMap)) {
            return ANONYMOUS;
        }
        Object username = claimMap.get("username");
        return username != null && !String.valueOf(username).isBlank()
                ? String.valueOf(username) : ANONYMOUS;
    }
}
