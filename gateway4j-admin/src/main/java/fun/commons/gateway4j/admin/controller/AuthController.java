package fun.commons.gateway4j.admin.controller;

import fun.commons.framework4j.accesstoken.core.AccessTokenGenerator.TokenPair;
import fun.commons.framework4j.accesstoken.core.RefreshTokenService;
import fun.commons.framework4j.ratelimit.annotation.RateLimit;
import fun.commons.gateway4j.admin.service.AuthService;
import fun.commons.gateway4j.admin.service.AuthService.AdminPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@RestController
@RequestMapping("/v1/auth")
@Tag(name = "认证鉴权", description = "管理员登录与 AccessToken / RefreshToken 刷新")
public class AuthController {

    private static final Logger log = LoggerFactory.getLogger(AuthController.class);
    private static final String ACTIVE_FAMILY_KEY_PREFIX = "gw4j:auth:active_family:";

    private final AuthService authService;
    private final RefreshTokenService refreshTokenService;
    private final StringRedisTemplate redisTemplate;
    /** Redis 不可用（单测或离线场景）时的进程内活跃 family 兜底映射。 */
    private final ConcurrentHashMap<Long, String> activeFamilies = new ConcurrentHashMap<>();

    public AuthController(AuthService authService,
                          RefreshTokenService refreshTokenService) {
        this(authService, refreshTokenService, null);
    }

    @Autowired
    public AuthController(AuthService authService,
                          @Autowired(required = false) RefreshTokenService refreshTokenService,
                          @Autowired(required = false) StringRedisTemplate redisTemplate) {
        this.authService = authService;
        this.refreshTokenService = refreshTokenService;
        this.redisTemplate = redisTemplate;
    }

    @Operation(
            summary = "管理员登录",
            description = "校验管理员账号密码，签发 Bearer AccessToken 与 RefreshToken。采用单会话互顶机制：新登录会自动撤销同一账号先前的 RefreshToken Family。",
            responses = {
                    @ApiResponse(responseCode = "200", description = "登录成功，返回用户信息与令牌对",
                            content = @Content(mediaType = "application/json", examples = @ExampleObject(value = """
                                    {
                                      "code": 0,
                                      "message": "success",
                                      "data": {
                                        "user_id": "1",
                                        "username": "admin",
                                        "real_name": "admin",
                                        "roles": ["ADMIN"],
                                        "access_token": "eyJhbGciOiJIUzI1NiJ9...",
                                        "refresh_token": "rt_9f8a7b6c5d4e...",
                                        "expires_in": 3600
                                      },
                                      "success": true,
                                      "trace_id": "c7a1f3e2-8b9a-4c1d-9a0b-1234567890ab"
                                    }
                                    """)))
            }
    )
    @PostMapping("/login")
    @RateLimit(limit = 10, window = "1m", scope = "ip")
    public Map<String, Object> login(@RequestBody LoginRequest request) {
        AdminPrincipal admin = authService.authenticate(request.username(), request.password());
        List<String> roles = List.of(AuthService.ADMIN_ROLE);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("user_id", String.valueOf(admin.id()));
        result.put("username", admin.username());
        result.put("real_name", admin.username());
        result.put("roles", roles);

        if (refreshTokenService != null) {
            revokePreviousFamily(admin.id());
            TokenPair pair = refreshTokenService.generateTokenPair(Map.of(
                    "type", "BEARER",
                    "user_id", admin.id(),
                    "username", admin.username(),
                    "roles", roles
            ));
            recordActiveFamily(admin.id(), pair.familyId(), pair.refreshExpiresInSeconds());
            result.put("access_token", pair.accessToken());
            result.put("refresh_token", pair.refreshToken());
            result.put("expires_in", pair.accessExpiresInSeconds());
        }
        return result;
    }

    private void revokePreviousFamily(Long userId) {
        if (userId == null) {
            return;
        }
        String prev = null;
        if (redisTemplate != null) {
            try {
                prev = redisTemplate.opsForValue().get(ACTIVE_FAMILY_KEY_PREFIX + userId);
            } catch (Exception e) {
                log.warn("Failed to read previous refresh family for user {}: {}", userId, e.getMessage());
            }
        }
        if (prev == null || prev.isBlank()) {
            prev = activeFamilies.get(userId);
        }
        if (prev != null && !prev.isBlank()) {
            try {
                refreshTokenService.revokeFamily(prev);
            } catch (Exception e) {
                log.warn("Failed to revoke previous refresh family {} for user {}: {}", prev, userId, e.getMessage());
            }
        }
    }

    private void recordActiveFamily(Long userId, String familyId, long ttlSeconds) {
        if (userId == null || familyId == null || familyId.isBlank()) {
            return;
        }
        activeFamilies.put(userId, familyId);
        if (redisTemplate != null) {
            try {
                long ttl = ttlSeconds > 0 ? ttlSeconds : 7 * 24 * 3600L;
                redisTemplate.opsForValue().set(ACTIVE_FAMILY_KEY_PREFIX + userId, familyId, Duration.ofSeconds(ttl));
            } catch (Exception e) {
                log.warn("Failed to persist active refresh family for user {}: {}", userId, e.getMessage());
            }
        }
    }

    @Operation(
            summary = "刷新访问令牌",
            description = "使用有效的 refresh_token 换取新的 access_token 与 refresh_token（滚动刷新，旧 refresh_token 自动失效）。",
            responses = {
                    @ApiResponse(responseCode = "200", description = "刷新成功，返回新的令牌对",
                            content = @Content(mediaType = "application/json", examples = @ExampleObject(value = """
                                    {
                                      "code": 0,
                                      "message": "success",
                                      "data": {
                                        "access_token": "eyJhbGciOiJIUzI1NiJ9...",
                                        "refresh_token": "rt_new_1a2b3c4d...",
                                        "expires_in": 3600
                                      },
                                      "success": true,
                                      "trace_id": "d2e4f6a8-1234-4567-890a-bcdef1234567"
                                    }
                                    """)))
            }
    )
    @PostMapping("/refresh")
    public Map<String, Object> refresh(@RequestBody RefreshRequest request) {
        if (refreshTokenService == null) {
            throw new IllegalStateException("Token service unavailable");
        }
        TokenPair pair = refreshTokenService.refreshAccessToken(request.refreshToken());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("access_token", pair.accessToken());
        result.put("refresh_token", pair.refreshToken());
        result.put("expires_in", pair.accessExpiresInSeconds());
        return result;
    }

    @Schema(description = "管理员登录请求体")
    public record LoginRequest(
            @Schema(description = "管理员用户名", requiredMode = Schema.RequiredMode.REQUIRED, example = "admin") String username,
            @Schema(description = "管理员密码", requiredMode = Schema.RequiredMode.REQUIRED, example = "admin123") String password
    ) {}

    @Schema(description = "刷新令牌请求体")
    public record RefreshRequest(
            @Schema(description = "登录接口返回的 refresh_token", requiredMode = Schema.RequiredMode.REQUIRED, example = "rt_9f8a7b6c5d4e") String refreshToken
    ) {}
}
