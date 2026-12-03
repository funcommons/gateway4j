package fun.commons.gateway4j.adminboot;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import fun.commons.framework4j.ratelimit.annotation.RateLimit;
import fun.commons.framework4j.ratelimit.config.RateLimitProperties;
import fun.commons.gateway4j.admin.service.PluginService;
import fun.commons.gateway4j.common.model.Plugin;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * S18-B3 打回（docs/ui-v2/实施契约.md §16.1）：framework4j-rate-limit 的拦截器只注册在
 * {@code framework4j.rate-limit.path-patterns} 命中的路径上——<b>方法上的 {@code @RateLimit}
 * 只有路径先命中拦截器才会被读取</b>，patterns 没覆盖的注解端点整颗限流注解空转
 * （实播：PATCH /v1/plugins/{id} 连打 31 次零 429）。两层钉：
 *
 * <ol>
 *   <li><b>覆盖钉</b>：遍历 {@link RequestMappingHandlerMapping#getHandlerMethods()}，对每个带
 *       {@code @RateLimit} 的方法拼出完整路径（类级 + 方法级），用 {@link AntPathMatcher}
 *       断言至少命中一条 yml pattern；失败时打印未覆盖端点清单。</li>
 *   <li><b>运行时钉</b>：对真实端点连续打 limit+1 次，第 limit+1 次 HTTP 429 + 信封
 *       10500（TOO_MANY_REQUESTS）。端点选自建 {@code e2e_} 插件的 PATCH remark
 *       （30/min/IP，每轮雪花 id 新 key 不互顶），测完删除。</li>
 * </ol>
 */
@SpringBootTest
@AutoConfigureMockMvc
class WriteEndpointRateLimitCoverageTest {

    @DynamicPropertySource
    static void overrideFramework4jConnections(DynamicPropertyRegistry registry) {
        // S15-B2 共享容器：本类专属全新库 + 独立 Redis db index（限流计数互不串味）
        registry.add("framework4j.datasource.datasources.default.url",
                () -> SharedContainers.freshDatabaseUrl(WriteEndpointRateLimitCoverageTest.class));
        registry.add("framework4j.datasource.datasources.default.username", SharedContainers::postgresUsername);
        registry.add("framework4j.datasource.datasources.default.password", SharedContainers::postgresPassword);
        registry.add("framework4j.redis.datasources.default.host", SharedContainers::redisHost);
        registry.add("framework4j.redis.datasources.default.port", SharedContainers::redisPort);
        registry.add("framework4j.redis.datasources.default.database",
                () -> SharedContainers.redisDatabase(WriteEndpointRateLimitCoverageTest.class));
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    @org.springframework.beans.factory.annotation.Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping handlerMapping;

    @Autowired
    private RateLimitProperties rateLimitProperties;

    @Autowired
    private PluginService pluginService;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final AntPathMatcher pathMatcher = new AntPathMatcher();

    // ---------------- 覆盖钉：每个 @RateLimit 端点必须落在某条 yml pattern 内 ----------------

    @Test
    void everyRateLimitAnnotatedEndpointMustBeCoveredByPathPatterns() {
        List<String> ymlPatterns = rateLimitProperties.getPathPatterns();
        assertThat(ymlPatterns).as("path-patterns 不能为空（patterns 为空则全部注解失效）").isNotEmpty();

        Map<String, Set<String>> uncovered = new LinkedHashMap<>();
        int annotated = 0;
        for (Map.Entry<RequestMappingInfo, HandlerMethod> entry
                : handlerMapping.getHandlerMethods().entrySet()) {
            HandlerMethod handler = entry.getValue();
            RateLimit rateLimit = AnnotatedElementUtils.findMergedAnnotation(
                    handler.getMethod(), RateLimit.class);
            if (rateLimit == null) {
                rateLimit = handler.getBeanType().getAnnotation(RateLimit.class);
            }
            if (rateLimit == null) {
                continue;
            }
            annotated++;
            Set<String> endpointPatterns = entry.getKey().getPathPatternsCondition() != null
                    ? entry.getKey().getPathPatternsCondition().getPatternValues()
                    : entry.getKey().getPatternsCondition().getPatterns();
            for (String endpoint : endpointPatterns) {
                boolean covered = ymlPatterns.stream()
                        .anyMatch(pattern -> pathMatcher.match(pattern, endpoint));
                if (!covered) {
                    uncovered.computeIfAbsent(endpoint, k -> endpointPatterns);
                }
            }
        }
        assertThat(annotated)
                .as("控制器里 @RateLimit 注解端点数量（为 0 说明枚举本身坏了）")
                .isGreaterThan(20);
        assertThat(uncovered.keySet())
                .as("以下 @RateLimit 端点未被 framework4j.rate-limit.path-patterns 覆盖，"
                        + "注解整颗空转（拦截器不在该路径注册）——补 yml pattern 或去掉注解。"
                        + "当前 patterns=%s%n未覆盖端点=%s", ymlPatterns, uncovered.keySet())
                .isEmpty();
    }

    // ---------------- 运行时钉：注解端点真打满必 429 + 10500 ----------------

    /** 登录拿 access_token（真链路：登录本身也过 /v1/auth/** 限流拦截器）。 */
    private String login() throws Exception {
        MvcResult result = mockMvc.perform(MockMvcRequestBuilders.post("/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"admin\",\"password\":\"admin123\"}"))
                .andReturn();
        JsonNode json = objectMapper.readTree(result.getResponse().getContentAsString());
        JsonNode data = json.has("code") ? json.path("data") : json;
        String token = data.path("access_token").asText(null);
        assertThat(token).as("登录应签发 access_token: %s", result.getResponse().getContentAsString())
                .isNotBlank();
        return token;
    }

    /** 种一颗自建 e2e_ 插件（服务层直种，绕开 POST 端点自身限流），返回 id。 */
    private long seedE2ePlugin() {
        Plugin plugin = Plugin.builder()
                .pluginName("e2e_rl_pin_" + System.nanoTime())
                .pluginId("e2e_rl_pin_" + System.nanoTime())
                .pluginType("JAR")
                .pluginPhase("PRE")
                .scope("ROUTE")
                .sortOrder(9)
                .config("{}")
                .remark("S18-B3 运行时钉")
                .build();
        return pluginService.createPlugin(plugin, null, null).getId();
    }

    @Test
    void pluginPatchRateLimitReturns429OnLimitPlusOne() throws Exception {
        String token = login();
        long pluginId = seedE2ePlugin();
        try {
            String uri = "/v1/plugins/" + pluginId;
            List<Integer> statuses = new ArrayList<>();
            String limitedBody = null;
            // PATCH /v1/plugins/{id} 契约额度 30/min/IP：第 31 次必须 429 + 10500
            for (int i = 0; i <= 30; i++) {
                MvcResult result = mockMvc.perform(MockMvcRequestBuilders.patch(uri)
                                .header("Authorization", "Bearer " + token)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"remark\":\"S18-B3 运行时钉 " + i + "\"}"))
                        .andReturn();
                statuses.add(result.getResponse().getStatus());
                if (result.getResponse().getStatus() == 429) {
                    limitedBody = result.getResponse().getContentAsString();
                    break;
                }
            }
            assertThat(statuses).as("前 30 次不得 429，实际=%s", statuses)
                    .startsWith(200, 200);
            assertThat(statuses).as("第 31 次必须 429（statuses=%s）", statuses).hasSize(31);
            assertThat(limitedBody)
                    .as("429 响应体必须带信封码 10500: %s", limitedBody).contains("10500");
        } finally {
            pluginService.deletePlugin(pluginId);
        }
    }
}
