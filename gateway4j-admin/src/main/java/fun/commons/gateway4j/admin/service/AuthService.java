package fun.commons.gateway4j.admin.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import fun.commons.framework4j.api.ApiCode;
import fun.commons.framework4j.web.ApiException;
import fun.commons.gateway4j.admin.mapper.UserMapper;
import fun.commons.gateway4j.admin.mapper.UserRoleRelMapper;
import fun.commons.gateway4j.common.model.User;
import fun.commons.gateway4j.common.model.UserRoleRel;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
public class AuthService extends ServiceImpl<UserMapper, User> {

    private final UserRoleRelMapper userRoleRelMapper;
    private final BCryptPasswordEncoder passwordEncoder = new BCryptPasswordEncoder();

    public AuthService(UserRoleRelMapper userRoleRelMapper) {
        this.userRoleRelMapper = userRoleRelMapper;
    }

    public User authenticate(String username, String password) {
        User user = getBaseMapper().selectOne(new LambdaQueryWrapper<User>()
                .eq(User::getUsername, username)
                .eq(User::getStatus, "ENABLED"));
        if (user == null || !passwordEncoder.matches(password, user.getPassword())) {
            // S20-B4 错误码卫生：登录失败 = 凭证错误 → CREDENTIAL_ERROR(10203)，
            // 不再借 CONFIG_SYNC_FAILED(10605)「配置同步失败」；用户不存在与密码
            // 错误同文案同码（防用户名枚举）。信封同为 HTTP 200 + 失败体
            // （framework4j GlobalExceptionHandler#handleApiException）。
            throw new ApiException(ApiCode.CREDENTIAL_ERROR, "用户名或密码错误");
        }
        return user;
    }

    public List<String> getUserRoleCodes(Long userId) {
        List<UserRoleRel> rels = userRoleRelMapper.selectList(
                new LambdaQueryWrapper<UserRoleRel>().eq(UserRoleRel::getUserId, userId));
        return rels.stream().map(UserRoleRel::getRoleCode).toList();
    }
}
