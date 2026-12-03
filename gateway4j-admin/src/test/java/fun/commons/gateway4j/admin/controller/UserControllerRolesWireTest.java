package fun.commons.gateway4j.admin.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import fun.commons.gateway4j.admin.model.UserWithRoles;
import fun.commons.gateway4j.admin.service.UserService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * R5-3 契约钉（第五轮 v2 巡检 P2）：GET /v1/users 响应的用户对象必须含
 * {@code role_codes} 数组（docs/API_CONTRACT.md §7.1 用户对象字段表承诺，
 * 前端 usr-cell-roles 读 {@code row.role_codes}——此前服务返回裸 {@code Page<User>}，
 * 实体无该字段 → 用户页「角色」列恒空）。
 *
 * <p>standalone MockMvc + snake_case converter（{@link RouteControllerSortOrderValidationTest}
 * 同款写法），mock 服务返回带 role_codes 的 VO → 断言 wire 上该字段存在且值与库一致。</p>
 */
class UserControllerRolesWireTest {

    private UserService userService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        userService = mock(UserService.class);
        UserController controller = new UserController(userService);
        com.fasterxml.jackson.databind.ObjectMapper snakeCase = new com.fasterxml.jackson.databind.ObjectMapper()
                .setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE);
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setMessageConverters(new MappingJackson2HttpMessageConverter(snakeCase))
                .build();
    }

    /** 列表项 wire 必须含 role_codes 且值正确（R5-3：角色列不再恒空）。 */
    @Test
    void listUsersWireCarriesRoleCodes() throws Exception {
        UserWithRoles row = new UserWithRoles(
                1L, "admin", "管理员", "13800000000", "ENABLED",
                List.of("ROLE_SUPER_ADMIN", "ROLE_OPS"), null, null, null);
        Page<UserWithRoles> page = new Page<>(1, 20, 1);
        page.setRecords(List.of(row));
        when(userService.listUsers(1, 20, null, null)).thenReturn(page);

        mockMvc.perform(get("/v1/users"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.records[0].role_codes").isArray())
                .andExpect(jsonPath("$.data.records[0].role_codes.length()").value(2))
                .andExpect(jsonPath("$.data.records[0].role_codes[0]").value("ROLE_SUPER_ADMIN"))
                .andExpect(jsonPath("$.data.records[0].role_codes[1]").value("ROLE_OPS"))
                // 契约 §7.1 其余字段保持 snake_case wire（Long→String 由 framework4j
                // 全局模块负责，standalone converter 不复刻——只钉字段名形态）
                .andExpect(jsonPath("$.data.records[0].username").value("admin"))
                .andExpect(jsonPath("$.data.records[0].real_name").value("管理员"))
                .andExpect(jsonPath("$.data.records[0].user_id").doesNotExist())
                .andExpect(jsonPath("$.data.records[0].id").exists());
    }

    /** 无角色的用户 role_codes = 空数组（键恒存在，前端渲染空标签而非 undefined）。 */
    @Test
    void listUsersWireCarriesEmptyRoleCodesWhenNoRoles() throws Exception {
        UserWithRoles row = new UserWithRoles(
                2L, "guest", "访客", null, "ENABLED", List.of(), null, null, null);
        Page<UserWithRoles> page = new Page<>(1, 20, 1);
        page.setRecords(List.of(row));
        when(userService.listUsers(1, 20, null, null)).thenReturn(page);

        mockMvc.perform(get("/v1/users"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.records[0].role_codes").isArray())
                .andExpect(jsonPath("$.data.records[0].role_codes.length()").value(0));
    }
}
