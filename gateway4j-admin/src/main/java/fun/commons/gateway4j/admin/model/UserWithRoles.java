package fun.commons.gateway4j.admin.model;

import java.time.OffsetDateTime;
import java.util.List;

/**
 * 用户列表 VO（R5-3 契约补齐，docs/API_CONTRACT.md §7.1 用户对象）：
 * 在 {@code gw_user} 行之上带出 {@code role_codes}（gw_user_role_rel 批量联查，
 * UserService 保证整页恰好一次 IN 查询，禁 N+1）。
 *
 * <p>wire 形态：framework4j 全局 SNAKE_CASE + Long→String，Java 字段驼峰即 wire
 * snake_case（id → "id" 字符串、roleCodes → "role_codes"）。<b>刻意不含
 * {@code password}</b>：旧裸 {@code Page<User>} 把 BCrypt 哈希随列表透出
 * （实体字段无 @JsonIgnore），契约 §7.1 用户对象字段表本就不含 password——
 * VO 按契约字段集收口，哈希不再出网。其余字段与旧 wire 一一对应
 * （含 last_login_at，契约未列但实体既有，前端可能消费，不裁）。</p>
 *
 * @param id           用户 ID（wire: 字符串）
 * @param username     用户名
 * @param realName     真实姓名（wire: real_name，可空）
 * @param phone        手机号（可空）
 * @param status       ENABLED / DISABLED
 * @param roleCodes    角色编码列表（wire: role_codes；无角色 = 空数组，键恒存在）
 * @param lastLoginAt  最近登录时间（wire: last_login_at，可空）
 * @param createdAt    创建时间（wire: created_at）
 * @param updatedAt    更新时间（wire: updated_at）
 */
public record UserWithRoles(
        Long id,
        String username,
        String realName,
        String phone,
        String status,
        List<String> roleCodes,
        OffsetDateTime lastLoginAt,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt
) {}
