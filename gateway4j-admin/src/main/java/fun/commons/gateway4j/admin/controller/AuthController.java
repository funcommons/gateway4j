package fun.commons.gateway4j.admin.controller;

import fun.commons.framework4j.accesstoken.core.AccessTokenGenerator.TokenPair;
import fun.commons.framework4j.accesstoken.core.RefreshTokenService;
import fun.commons.framework4j.ratelimit.annotation.RateLimit;
import fun.commons.gateway4j.admin.service.AuthService;
import fun.commons.gateway4j.admin.service.AuthService.AdminPrincipal;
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

    public record LoginRequest(String username, String password) {}

    public record RefreshRequest(String refreshToken) {}
}
