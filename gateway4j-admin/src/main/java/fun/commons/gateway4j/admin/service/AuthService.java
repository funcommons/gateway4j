package fun.commons.gateway4j.admin.service;

import fun.commons.framework4j.api.ApiCode;
import fun.commons.framework4j.web.ApiException;
import fun.commons.gateway4j.admin.config.AdminAuthProperties;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * 基于 application.yml 配置的极简管理员认证服务（无数据库用户/角色表）。
 */
@Service
public class AuthService {

    public static final long ADMIN_USER_ID = 1L;
    public static final String ADMIN_ROLE = "ROLE_ADMIN";

    private final AdminAuthProperties properties;
    private final BCryptPasswordEncoder passwordEncoder = new BCryptPasswordEncoder();

    public AuthService(AdminAuthProperties properties) {
        this.properties = properties;
    }

    public AdminPrincipal authenticate(String username, String password) {
        String configuredUser = properties.getUsername();
        String configuredPwd = properties.getPassword();
        if (username == null || password == null
                || configuredUser == null || configuredUser.isBlank()
                || configuredPwd == null || configuredPwd.isBlank()) {
            throw new ApiException(ApiCode.CREDENTIAL_ERROR, "用户名或密码错误");
        }
        boolean userMatch = constantTimeEquals(configuredUser, username);
        boolean pwdMatch = matchesPassword(password, configuredPwd);
        if (!userMatch || !pwdMatch) {
            throw new ApiException(ApiCode.CREDENTIAL_ERROR, "用户名或密码错误");
        }
        return new AdminPrincipal(ADMIN_USER_ID, configuredUser);
    }

    private boolean matchesPassword(String rawPassword, String configured) {
        String candidate = configured.startsWith("{bcrypt}")
                ? configured.substring("{bcrypt}".length())
                : configured;
        if (candidate.startsWith("$2a$") || candidate.startsWith("$2b$") || candidate.startsWith("$2y$")) {
            return passwordEncoder.matches(rawPassword, candidate);
        }
        return constantTimeEquals(configured, rawPassword);
    }

    private static boolean constantTimeEquals(String expected, String actual) {
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                actual.getBytes(StandardCharsets.UTF_8));
    }

    public record AdminPrincipal(Long id, String username) {}
}
