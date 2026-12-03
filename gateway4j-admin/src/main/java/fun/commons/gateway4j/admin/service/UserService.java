package fun.commons.gateway4j.admin.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import fun.commons.gateway4j.admin.mapper.UserMapper;
import fun.commons.gateway4j.admin.mapper.UserRoleRelMapper;
import fun.commons.gateway4j.admin.model.UserWithRoles;
import fun.commons.gateway4j.common.exception.BusinessException;
import fun.commons.gateway4j.common.constant.ErrorCode;
import fun.commons.gateway4j.common.model.User;
import fun.commons.gateway4j.common.model.UserRoleRel;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@Service
public class UserService extends ServiceImpl<UserMapper, User> {

    private final UserRoleRelMapper userRoleRelMapper;
    private final BCryptPasswordEncoder passwordEncoder = new BCryptPasswordEncoder();

    public UserService(UserRoleRelMapper userRoleRelMapper) {
        this.userRoleRelMapper = userRoleRelMapper;
    }

    /**
     * 用户列表（R5-3 契约补齐）：分页查 {@code gw_user} 后，对<b>本页</b>用户 id
     * 集合做一次 {@code IN} 联查 {@code gw_user_role_rel} 取角色码（整页恒 2 条
     * SQL，禁 N+1），组装 {@link UserWithRoles}（含 {@code role_codes}，契约 §7.1；
     * 无角色的用户给空数组——键恒存在，前端角色列不再恒空）。
     */
    public Page<UserWithRoles> listUsers(int page, int pageSize, String status, String keyword) {
        LambdaQueryWrapper<User> wrapper = new LambdaQueryWrapper<>();
        if (status != null) {
            wrapper.eq(User::getStatus, status);
        }
        if (keyword != null && !keyword.isEmpty()) {
            wrapper.and(w -> w.like(User::getUsername, keyword).or().like(User::getRealName, keyword));
        }
        wrapper.orderByDesc(User::getCreatedAt);
        Page<User> users = page(new Page<>(page, pageSize), wrapper);
        Map<Long, List<String>> rolesByUser = loadRoleCodesByUser(users.getRecords());
        Page<UserWithRoles> result = new Page<>(users.getCurrent(), users.getSize(), users.getTotal());
        result.setRecords(users.getRecords().stream()
                .map(user -> new UserWithRoles(
                        user.getId(), user.getUsername(), user.getRealName(), user.getPhone(),
                        user.getStatus(),
                        rolesByUser.getOrDefault(user.getId(), List.of()),
                        user.getLastLoginAt(), user.getCreatedAt(), user.getUpdatedAt()))
                .toList());
        return result;
    }

    /** 本页用户 → 角色码列表（一次 IN 查询后按 userId 分组；保底 Map.of 空页）。 */
    private Map<Long, List<String>> loadRoleCodesByUser(List<User> users) {
        if (users == null || users.isEmpty()) {
            return Map.of();
        }
        List<Long> userIds = users.stream().map(User::getId).filter(Objects::nonNull).toList();
        if (userIds.isEmpty()) {
            return Map.of();
        }
        List<UserRoleRel> rels = userRoleRelMapper.selectList(new LambdaQueryWrapper<UserRoleRel>()
                .in(UserRoleRel::getUserId, userIds));
        Map<Long, List<String>> byUser = new LinkedHashMap<>();
        for (UserRoleRel rel : rels) {
            byUser.computeIfAbsent(rel.getUserId(), k -> new ArrayList<>()).add(rel.getRoleCode());
        }
        return byUser;
    }

    @Transactional
    public User createUser(User user, List<String> roleCodes) {
        validateUsernameUnique(user.getUsername(), null);
        user.setPassword(passwordEncoder.encode(user.getPassword()));
        save(user);
        if (roleCodes != null) {
            for (String roleCode : roleCodes) {
                userRoleRelMapper.insert(UserRoleRel.builder()
                        .userId(user.getId())
                        .roleCode(roleCode)
                        .build());
            }
        }
        return user;
    }

    @Transactional
    public void updateUser(Long userId, User user, List<String> roleCodes) {
        User existing = getById(userId);
        if (existing == null) {
            throw new BusinessException(ErrorCode.USER_NOT_FOUND);
        }
        if (user.getUsername() != null && !user.getUsername().equals(existing.getUsername())) {
            validateUsernameUnique(user.getUsername(), userId);
        }
        if (user.getPassword() != null && !user.getPassword().isEmpty()) {
            user.setPassword(passwordEncoder.encode(user.getPassword()));
        } else {
            user.setPassword(null);
        }
        user.setId(userId);
        updateById(user);
        if (roleCodes != null) {
            userRoleRelMapper.delete(new LambdaQueryWrapper<UserRoleRel>()
                    .eq(UserRoleRel::getUserId, userId));
            for (String roleCode : roleCodes) {
                userRoleRelMapper.insert(UserRoleRel.builder()
                        .userId(userId)
                        .roleCode(roleCode)
                        .build());
            }
        }
    }

    @Transactional
    public void deleteUser(Long userId) {
        User existing = getById(userId);
        if (existing == null) {
            throw new BusinessException(ErrorCode.USER_NOT_FOUND);
        }
        getBaseMapper().deleteById(userId);
        userRoleRelMapper.delete(new LambdaQueryWrapper<UserRoleRel>()
                .eq(UserRoleRel::getUserId, userId));
    }

    @Transactional
    public void resetPassword(Long userId, String newPassword) {
        User user = getById(userId);
        if (user == null) {
            throw new BusinessException(ErrorCode.USER_NOT_FOUND);
        }
        user.setPassword(passwordEncoder.encode(newPassword));
        updateById(user);
    }

    private void validateUsernameUnique(String username, Long excludeId) {
        LambdaQueryWrapper<User> wrapper = new LambdaQueryWrapper<User>()
                .eq(User::getUsername, username);
        if (excludeId != null) {
            wrapper.ne(User::getId, excludeId);
        }
        if (count(wrapper) > 0) {
            // S20-B1 错误码卫生：USERNAME_CONFLICT(10613)，不再借 CONFIG_SYNC_FAILED(10605)
            throw new BusinessException(ErrorCode.USERNAME_CONFLICT, username);
        }
    }
}
