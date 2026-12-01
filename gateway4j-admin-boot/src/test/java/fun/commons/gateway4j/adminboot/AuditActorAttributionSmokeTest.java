package fun.commons.gateway4j.adminboot;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import fun.commons.framework4j.datasource.manager.MultiDataSourceManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * S13-B5 审计操作人归因真链路冒烟（V 实播验收标准）：管理端全真链路——
 * MockMvc（真实 FilterRegistrationBean 过滤器 + DispatcherServlet + TokenInterceptor +
 * audit 切面 + 真 postgres/Redis）——
 * <ol>
 *   <li>POST /v1/auth/login（admin/admin123）拿 access_token；</li>
 *   <li>带 token PATCH /v1/routes/{id}（改 remark）→ audit_log 最新一行 UPDATE_ROUTE
 *       的 <b>actor = 'admin'</b>（不再是 anonymous）；</li>
 *   <li>带 token + 伪造头 X-User-Id: evil → actor 仍 'admin'（鉴权身份覆盖自报头）；</li>
 *   <li>无 token 的请求 → 401（10200），且不产生新的 UPDATE_ROUTE 行（匿名语义不被破坏）。</li>
 * </ol>
 *
 * <p>S15-B2 起：容器改进程级共享单例 {@link SharedContainers}（本类独享全新库
 * {@code t_auditactorattributionsmoketest} + 独立 Redis db index），不再每类起
 * 一对容器/绑宿主端口段；真链路隔离语义不变。运行方式（需要本机 Docker）：</p>
 * <pre>mvn -o test -pl gateway4j-admin-boot -am -Dtest=AuditActorAttributionSmokeTest -Dsurefire.failIfNoSpecifiedTests=false</pre>
 */
@SpringBootTest
@AutoConfigureMockMvc
class AuditActorAttributionSmokeTest {

    @DynamicPropertySource
    static void overrideFramework4jConnections(DynamicPropertyRegistry registry) {
        // S15-B2 共享容器：本类专属全新库 + 独立 Redis db index（值每类不同 → 上下文互不复用）
        registry.add("framework4j.datasource.datasources.default.url",
                () -> SharedContainers.freshDatabaseUrl(AuditActorAttributionSmokeTest.class));
        registry.add("framework4j.datasource.datasources.default.username", SharedContainers::postgresUsername);
        registry.add("framework4j.datasource.datasources.default.password", SharedContainers::postgresPassword);
        registry.add("framework4j.redis.datasources.default.host", SharedContainers::redisHost);
        registry.add("framework4j.redis.datasources.default.port", SharedContainers::redisPort);
        registry.add("framework4j.redis.datasources.default.database",
                () -> SharedContainers.redisDatabase(AuditActorAttributionSmokeTest.class));
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private MultiDataSourceManager dataSourceManager;

    @Autowired
    private fun.commons.gateway4j.admin.service.RouteService routeService;

    private final ObjectMapper objectMapper = new ObjectMapper();

    /** 真链路登录拿 access_token（响应可能裸 Map 或 ApiResponse 信封，两者都解）。 */
    private String login() throws Exception {
        MvcResult result = mockMvc.perform(MockMvcRequestBuilders.post("/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"admin\",\"password\":\"admin123\"}"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode json = objectMapper.readTree(result.getResponse().getContentAsString());
        JsonNode data = json.has("code") ? json.path("data") : json;
        String token = data.path("access_token").asText(null);
        assertThat(token).as("登录应签发 access_token: %s", result.getResponse().getContentAsString()).isNotBlank();
        return token;
    }

    /** 真库种一条 DRAFT 路由（返回 id），用后即删；名字带唯一后缀（同类两测试共享真库）。 */
    private long seedRoute() {
        fun.commons.gateway4j.common.model.Route seeded =
                fun.commons.gateway4j.common.model.Route.builder()
                        .routeName("b5_audit_actor_smoke_" + System.nanoTime())
                        .routeType("BACKEND")
                        .path("/b5-audit/**")
                        .upstreamUrl("http://b5:8080")
                        .build();
        routeService.createRouteWithBindings(seeded, null, null);
        return seeded.getId();
    }

    /** audit_log 最新一行 UPDATE_ROUTE 的 actor（读不到返回 null）。 */
    private String latestUpdateRouteActor(long routeId) {
        JdbcTemplate jdbc = new JdbcTemplate(dataSourceManager.getDefaultDataSource());
        List<String> actors = jdbc.queryForList(
                "SELECT actor FROM audit_log WHERE action='UPDATE_ROUTE' AND target_id=? "
                        + "ORDER BY id DESC LIMIT 1", String.class, String.valueOf(routeId));
        return actors.isEmpty() ? null : actors.get(0);
    }

    private long countUpdateRouteRows(long routeId) {
        JdbcTemplate jdbc = new JdbcTemplate(dataSourceManager.getDefaultDataSource());
        Long count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM audit_log WHERE action='UPDATE_ROUTE' AND target_id=?",
                Long.class, String.valueOf(routeId));
        return count == null ? 0L : count;
    }

    private void patchRoute(long routeId, String token, String forgedActorHeader) throws Exception {
        org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request =
                MockMvcRequestBuilders.patch("/v1/routes/" + routeId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"remark\":\"b5-audit-smoke\"}");
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        if (forgedActorHeader != null) {
            request.header("X-User-Id", forgedActorHeader);
        }
        mockMvc.perform(request).andExpect(status().isOk());
    }

    /** 验收主链：带 token PATCH → audit_log.actor = 'admin'；伪造头被鉴权身份覆盖。 */
    @Test
    void patchWithTokenWritesActorAdminAndBeatsSpoofedHeader() throws Exception {
        String token = login();
        long routeId = seedRoute();

        // 1) 正常带 token PATCH → actor = 登录用户名 admin
        patchRoute(routeId, token, null);
        assertThat(latestUpdateRouteActor(routeId))
                .as("UPDATE_ROUTE 审计 actor 必须是登录用户名 admin（不再是 anonymous）")
                .isEqualTo("admin");

        // 2) 带 token + 伪造 X-User-Id: evil → 鉴权身份优先，仍 admin
        patchRoute(routeId, token, "evil");
        assertThat(latestUpdateRouteActor(routeId))
                .as("伪造 X-User-Id 不得覆盖鉴权身份")
                .isEqualTo("admin");

        // 清理（DELETE_ROUTE 也走归因链路，顺带核对）
        mockMvc.perform(MockMvcRequestBuilders.delete("/v1/routes/" + routeId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
        JdbcTemplate jdbc = new JdbcTemplate(dataSourceManager.getDefaultDataSource());
        List<Map<String, Object>> deleteRows = jdbc.queryForList(
                "SELECT actor FROM audit_log WHERE action='DELETE_ROUTE' AND target_id=? "
                        + "ORDER BY id DESC LIMIT 1", String.valueOf(routeId));
        assertThat(deleteRows).hasSize(1);
        assertThat(deleteRows.get(0).get("actor")).isEqualTo("admin");
    }

    /** 匿名语义不被破坏：无 token 请求 → 401（10200），且不产生新的 UPDATE_ROUTE 审计行。 */
    @Test
    void anonymousRequestIsRejectedAndWritesNoAuditRow() throws Exception {
        long routeId = seedRoute();
        long before = countUpdateRouteRows(routeId);

        mockMvc.perform(MockMvcRequestBuilders.patch("/v1/routes/" + routeId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"remark\":\"no-token\"}")
                        .header("X-User-Id", "evil"))
                .andExpect(status().is4xxClientError());

        assertThat(countUpdateRouteRows(routeId))
                .as("未鉴权请求不会进入 handler（无审计行），且不得透传自报 actor 头")
                .isEqualTo(before);
    }
}
