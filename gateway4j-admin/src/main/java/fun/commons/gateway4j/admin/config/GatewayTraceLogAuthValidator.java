package fun.commons.gateway4j.admin.config;

import fun.commons.framework4j.accesstoken.context.TokenContext;
import fun.commons.framework4j.tracelog.config.TraceLogAuthValidator;
import fun.commons.framework4j.tracelog.query.SwitchRequest;
import org.springframework.stereotype.Component;

/**
 * framework4j-tracelog 鉴权 SPI 实现：
 * 复用 gateway4j 管理面 Bearer Token 会话，已登录的管理员允许查询、导出及临时提权。
 */
@Component("traceLogAuthValidator")
public class GatewayTraceLogAuthValidator implements TraceLogAuthValidator {

    private boolean isAuthenticated() {
        try {
            Object username = TokenContext.getClaim("username");
            if (username != null && !String.valueOf(username).isBlank()) {
                return true;
            }
            Object userId = TokenContext.getClaim("userId");
            return userId != null && !String.valueOf(userId).isBlank();
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    public boolean canQuery(String operator, String traceId) {
        return isAuthenticated();
    }

    @Override
    public boolean canOpenSwitch(String operator, String clientIp, SwitchRequest request) {
        return isAuthenticated();
    }

    @Override
    public boolean canExport(String operator, String traceId) {
        return isAuthenticated();
    }
}
