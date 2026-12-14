package fun.commons.gateway4j.admin.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 管理后台单管理员账密配置（{@code gateway4j.admin.username} / {@code gateway4j.admin.password}）。
 * 密码支持明文或 BCrypt 哈希（{@code $2a$}/{@code $2b$}/{@code $2y$}/{@code {bcrypt}} 前缀）。
 */
@Component
@ConfigurationProperties(prefix = "gateway4j.admin")
public class AdminAuthProperties {

    private String username = "admin";
    private String password = "admin123";

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    public String getPassword() {
        return password;
    }

    public void setPassword(String password) {
        this.password = password;
    }
}
