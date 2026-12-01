package fun.commons.gateway4j.admin.web;

import fun.commons.framework4j.accesstoken.exception.AuthException;
import fun.commons.gateway4j.common.exception.BusinessException;
import fun.commons.gateway4j.common.constant.ErrorCode;
import io.lettuce.core.RedisCommandTimeoutException;
import org.apache.ibatis.exceptions.PersistenceException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 异常 → HTTP 状态码映射（D22 / S14-B3）：
 * AuthException（token 缺失/无效/过期）必须 401 + 友好信封，而非兜底 500「系统繁忙」；
 * 真正的服务器异常必须保持 500，不得被 401 误伤；
 * 瞬时基础设施异常（Redis/PG 经 localhost 抖动：QueryTimeout、连接失败、Redis 命令超时）
 * 必须翻成 HTTP 200 + 10001「系统繁忙」稳定信封（前端 U1 withRefreshRetry 按 code=10001 退避重试），
 * 且必须穿透 cause 链（MyBatis PersistenceException 包裹后仍命中）；未知系统异常不接管、仍走兜底 500。
 */
class AdminGlobalExceptionHandlerTest {

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new ThrowingController())
                .setControllerAdvice(new AdminGlobalExceptionHandler())
                .build();
    }

    @RestController
    static class ThrowingController {
        @GetMapping("/no-token")
        public String noToken() {
            throw new AuthException(10200, "未提供认证令牌");
        }

        @GetMapping("/expired")
        public String expired() {
            throw new AuthException(10201, "令牌已过期");
        }

        @GetMapping("/biz-error")
        public String bizError() {
            throw new BusinessException(ErrorCode.ROUTE_NOT_FOUND);
        }

        @GetMapping("/biz-config-sync")
        public String bizConfigSync() {
            throw new BusinessException(ErrorCode.CONFIG_SYNC_FAILED);
        }

        @GetMapping("/infra/query-timeout")
        public String queryTimeout() {
            throw new QueryTimeoutException("PG statement timeout");
        }

        @GetMapping("/infra/mybatis-wrapped-timeout")
        public String mybatisWrappedTimeout() {
            // 模拟 MyBatis/MP 未被翻译器翻译时的包装形态：cause 链上才是 QueryTimeoutException
            throw new PersistenceException("Statement execution failed", new QueryTimeoutException("PG statement timeout"));
        }

        @GetMapping("/infra/redis-timeout")
        public String redisTimeout() {
            throw new RedisCommandTimeoutException("Redis command timed out");
        }

        @GetMapping("/infra/client-gone")
        public String clientGone() throws AsyncRequestNotUsableException {
            throw new AsyncRequestNotUsableException("Client disconnected");
        }

        @GetMapping("/infra/runtime")
        public String runtime() {
            throw new RuntimeException("x");
        }

        @GetMapping("/server-error")
        public String serverError() {
            throw new IllegalStateException("db connection lost");
        }
    }

    @Test
    void authExceptionReturns401WithFriendlyEnvelope() throws Exception {
        mockMvc.perform(get("/no-token"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(10200))
                .andExpect(jsonPath("$.message").value("未提供认证令牌"));
    }

    @Test
    void expiredTokenAlsoReturns401() throws Exception {
        mockMvc.perform(get("/expired"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(10201))
                .andExpect(jsonPath("$.message").value("令牌已过期"));
    }

    @Test
    void businessExceptionKeepsHttp200Envelope() throws Exception {
        mockMvc.perform(get("/biz-error"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ErrorCode.ROUTE_NOT_FOUND.code()));
    }

    @Test
    void configSyncBusinessErrorKeepsSpecificCode10605() throws Exception {
        mockMvc.perform(get("/biz-config-sync"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(10605))
                .andExpect(jsonPath("$.message").value("配置同步失败"));
    }

    @Test
    void queryTimeoutMapsToHttp200SystemBusy() throws Exception {
        mockMvc.perform(get("/infra/query-timeout"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(10001))
                .andExpect(jsonPath("$.message").value(containsString("稍后重试")))
                .andExpect(jsonPath("$.data").value(org.hamcrest.Matchers.nullValue()));
    }

    @Test
    void myBatisWrappedQueryTimeoutAlsoMapsToHttp200SystemBusy() throws Exception {
        // 穿透 cause 链：外层是 PersistenceException，内层才是 QueryTimeoutException
        mockMvc.perform(get("/infra/mybatis-wrapped-timeout"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(10001))
                .andExpect(jsonPath("$.message").value(containsString("稍后重试")));
    }

    @Test
    void redisCommandTimeoutMapsToHttp200SystemBusy() throws Exception {
        mockMvc.perform(get("/infra/redis-timeout"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(10001))
                .andExpect(jsonPath("$.message").value(containsString("稍后重试")));
    }

    @Test
    void clientGoneDoesNotThrowAndWritesNoBody() throws Exception {
        // AsyncRequestNotUsableException：响应已不可用 → 不写 body、不抛、不落 ERROR
        mockMvc.perform(get("/infra/client-gone"))
                .andExpect(status().isOk())
                .andExpect(content().string(""));
    }

    @Test
    void plainRuntimeExceptionStillGoesToFrameworkFallback500() throws Exception {
        // 非瞬时异常必须不接管：仍交给 framework4j 兜底（ERROR + HTTP 500 + 10001）
        mockMvc.perform(get("/infra/runtime"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value(10001))
                .andExpect(jsonPath("$.message").value("系统繁忙，请稍后重试"));
    }

    @Test
    void serverErrorStays500SystemBusy() throws Exception {
        // 真正的服务器异常不受 401 映射影响，仍走兜底 500
        mockMvc.perform(get("/server-error"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value(10001))
                .andExpect(jsonPath("$.message").value("系统繁忙，请稍后重试"));
    }
}
