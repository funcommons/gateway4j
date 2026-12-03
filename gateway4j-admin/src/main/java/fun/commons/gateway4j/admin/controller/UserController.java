package fun.commons.gateway4j.admin.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import fun.commons.framework4j.ratelimit.annotation.RateLimit;
import fun.commons.framework4j.accesstoken.annotation.RequiresToken;
import fun.commons.framework4j.audit.annotation.Auditable;
import fun.commons.framework4j.web.ApiResponse;
import fun.commons.gateway4j.admin.model.UserWithRoles;
import fun.commons.gateway4j.admin.service.UserService;
import fun.commons.gateway4j.common.model.User;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/v1/users")
@RequiresToken("BEARER")
public class UserController {

    private final UserService userService;

    public UserController(UserService userService) {
        this.userService = userService;
    }

    /** 与插件列表（D8）一致：分页响应走统一 ApiResponse 信封（data.records / data.total）。
     * R5-3：列表项为 {@link UserWithRoles}（含契约 §7.1 承诺的 role_codes）。 */
    @GetMapping
    public ApiResponse<Page<UserWithRoles>> listUsers(@RequestParam(defaultValue = "1") int page,
                                                      @RequestParam(name = "page_size", defaultValue = "20") int pageSize,
                                                      @RequestParam(required = false) String status,
                                                      @RequestParam(required = false) String keyword) {
        int safePageSize = Math.min(pageSize, 100); // S20-B3 AvoidReassigningParameters
        return ApiResponse.success(userService.listUsers(page, safePageSize, status, keyword));
    }

    @RateLimit(limit = 20, window = "1m", scope = "ip")
    @PostMapping
    @Auditable(action = "CREATE_USER", targetType = "USER")
    public User createUser(@RequestBody UserCreateRequest request) {
        User user = User.builder()
                .username(request.username())
                .password(request.password())
                .realName(request.realName())
                .phone(request.phone())
                .build();
        return userService.createUser(user, request.roleCodes());
    }

    @RateLimit(limit = 20, window = "1m", scope = "ip")
    @PatchMapping("/{id}")
    @Auditable(action = "UPDATE_USER", targetType = "USER", targetIdSpel = "#id")
    public User updateUser(@PathVariable Long id, @RequestBody UserUpdateRequest request) {
        User user = new User();
        user.setUsername(request.username());
        user.setRealName(request.realName());
        user.setPhone(request.phone());
        user.setStatus(request.status());
        user.setPassword(request.password());
        userService.updateUser(id, user, request.roleCodes());
        return userService.getById(id);
    }

    @RateLimit(limit = 20, window = "1m", scope = "ip")
    @DeleteMapping("/{id}")
    @Auditable(action = "DELETE_USER", targetType = "USER", targetIdSpel = "#id")
    public void deleteUser(@PathVariable Long id) {
        userService.deleteUser(id);
    }

    @RateLimit(limit = 20, window = "1m", scope = "ip")
    @PostMapping("/{id}/reset-password")
    @Auditable(action = "RESET_PASSWORD", targetType = "USER", targetIdSpel = "#id")
    public void resetPassword(@PathVariable Long id, @RequestBody ResetPasswordRequest request) {
        userService.resetPassword(id, request.newPassword());
    }

    public record UserCreateRequest(
            String username, String password, String realName,
            String phone, List<String> roleCodes
    ) {}

    public record UserUpdateRequest(
            String username, String realName, String phone,
            String status, String password, List<String> roleCodes
    ) {}

    public record ResetPasswordRequest(String newPassword) {}
}
