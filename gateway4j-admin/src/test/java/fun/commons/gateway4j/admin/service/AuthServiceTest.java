package fun.commons.gateway4j.admin.service;

import fun.commons.framework4j.web.ApiException;
import fun.commons.gateway4j.admin.config.AdminAuthProperties;
import fun.commons.gateway4j.admin.service.AuthService.AdminPrincipal;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import static org.junit.jupiter.api.Assertions.*;

class AuthServiceTest {

    @Test
    void authenticatePlaintextSuccess() {
        AdminAuthProperties props = new AdminAuthProperties();
        props.setUsername("admin");
        props.setPassword("secret123");
        AuthService authService = new AuthService(props);

        AdminPrincipal result = authService.authenticate("admin", "secret123");
        assertEquals(1L, result.id());
        assertEquals("admin", result.username());
    }

    @Test
    void authenticateBcryptSuccess() {
        AdminAuthProperties props = new AdminAuthProperties();
        props.setUsername("ops");
        props.setPassword("{bcrypt}" + new BCryptPasswordEncoder().encode("myStrongPass!"));
        AuthService authService = new AuthService(props);

        AdminPrincipal result = authService.authenticate("ops", "myStrongPass!");
        assertEquals("ops", result.username());
    }

    @Test
    void authenticateWrongPasswordThrows10203() {
        AdminAuthProperties props = new AdminAuthProperties();
        props.setUsername("admin");
        props.setPassword("correct");
        AuthService authService = new AuthService(props);

        ApiException e = assertThrows(ApiException.class,
                () -> authService.authenticate("admin", "wrong"));
        assertEquals(10203, e.getCode());
        assertEquals("用户名或密码错误", e.getMessage());
    }

    @Test
    void authenticateWrongUsernameThrows10203() {
        AdminAuthProperties props = new AdminAuthProperties();
        props.setUsername("admin");
        props.setPassword("correct");
        AuthService authService = new AuthService(props);

        ApiException e = assertThrows(ApiException.class,
                () -> authService.authenticate("nobody", "correct"));
        assertEquals(10203, e.getCode());
    }
}
