package fun.commons.gateway4j.admin.controller;

import com.sun.net.httpserver.HttpServer;
import fun.commons.framework4j.accesstoken.annotation.RequiresToken;
import fun.commons.framework4j.audit.annotation.Auditable;
import fun.commons.framework4j.web.ApiResponse;
import fun.commons.gateway4j.admin.service.ConfigSyncStatusService;
import fun.commons.gateway4j.admin.service.ImportSnapshotService;
import fun.commons.gateway4j.admin.service.RouteBatchService;
import fun.commons.gateway4j.admin.service.RouteBindingService;
import fun.commons.gateway4j.admin.service.RouteCanvasApplyService;
import fun.commons.gateway4j.admin.service.RouteCanvasService;
import fun.commons.gateway4j.admin.service.RouteEnvironmentDiffService;
import fun.commons.gateway4j.admin.service.RouteService;
import fun.commons.gateway4j.admin.service.RouteTransferService;
import fun.commons.gateway4j.admin.service.RouteVersionService;
import fun.commons.gateway4j.admin.service.ScgDiagnoseService;
import fun.commons.gateway4j.admin.service.ShadowCheckService;
import fun.commons.gateway4j.admin.service.UpstreamHealthProbe;
import fun.commons.gateway4j.admin.web.AdminGlobalExceptionHandler;
import fun.commons.gateway4j.common.model.Route;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;

import java.io.OutputStream;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.stream.Stream;

import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * S15-B3 T 步（RED）：发布前检查按需探测上游 {@code POST /v1/routes/{id}/upstream-probe}。
 *
 * <p><b>测试即契约</b>（端点委托 {@link UpstreamHealthProbe#probe(String)}，定时探测共用
 * 同一段 HEAD→GET 兜底逻辑；<b>不写 Redis、不影响定时探测快照</b>）：
 * <pre>
 * &#64;PostMapping("/{id}/upstream-probe")
 * public ApiResponse&lt;Map&lt;String, Object&gt;&gt; upstreamProbe(&#64;PathVariable Long id) {
 *     Route route = routeService.getById(id);
 *     if (route == null) throw new BusinessException(ErrorCode.ROUTE_NOT_FOUND);   // 10601
 *     if (url 空)        throw new ApiException(ApiCode.PARAM_ERROR, "该路由没有上游地址"); // 10100
 *     return ApiResponse.success(map(probe.probe(url)));  // reachable/status_code/latency_ms/
 * }                                                        // method/checked_at/error/url
 * </pre>
 * 探测是<b>读语义 POST</b>（同 route-simulate / scg-shadow-check）：无状态变更 →
 * 不挂 &#64;Auditable、无 Idempotency-Key 要求；鉴权走类级 &#64;RequiresToken("BEARER")。</p>
 *
 * <p><b>模式引用</b>：standalone MockMvc + AdminGlobalExceptionHandler 转失败信封
 * （RouteControllerSyncStatusTest 同款，HTTP 200 全异常口径）；本地 JDK HttpServer stub
 * （UpstreamHealthProbeTest 同款）。Controller 注入<b>真实</b> UpstreamHealthProbe（Redis
 * 依赖 mock 掉）——顺带证明端点路径不触 Redis。参数绑定例（非数字 id → 10102 类型不匹配
 * 信封）跟随 RouteControllerSyncStatusTest / PluginControllerParamBindingTest 写法。</p>
 */
class RouteControllerUpstreamProbeTest {

    private RouteService routeService;
    private UpstreamHealthProbe probeService;
    private MockMvc mockMvc;
    private HttpServer server;
    private volatile int headStatus = 200;
    private volatile int getStatus = 200;
    private volatile int headCount = 0;
    private volatile int getCount = 0;

    @BeforeEach
    void setUp() throws Exception {
        routeService = mock(RouteService.class);
        // 真实探测服务（与定时探测同源逻辑），仅 Redis 依赖 mock——端点不应触 Redis
        probeService = new UpstreamHealthProbe(mock(RouteService.class),
                mock(ObjectProvider.class));

        server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/", exchange -> {
            if ("HEAD".equals(exchange.getRequestMethod())) {
                headCount++;
                exchange.sendResponseHeaders(headStatus, -1);
                exchange.close();
                return;
            }
            getCount++;
            byte[] body = String.valueOf(getStatus).getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(getStatus, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });
        server.start();

        RouteController controller = new RouteController(routeService,
                mock(RouteCanvasService.class), mock(RouteCanvasApplyService.class),
                mock(RouteBindingService.class), mock(RouteTransferService.class),
                mock(ImportSnapshotService.class), mock(RouteEnvironmentDiffService.class),
                mock(RouteVersionService.class), mock(ConfigSyncStatusService.class),
                mock(RouteBatchService.class), mock(ScgDiagnoseService.class),
                mock(ShadowCheckService.class), probeService, null);
        // AdminGlobalExceptionHandler：BusinessException/ApiException → HTTP 200 失败信封
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new AdminGlobalExceptionHandler())
                .build();
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    private String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/health";
    }

    private void stubRoute(long id, String upstreamUrl) {
        org.mockito.Mockito.when(routeService.getById(id)).thenReturn(
                Route.builder().id(id).routeName("r" + id).routeType("BACKEND")
                        .path("/p" + id).upstreamUrl(upstreamUrl).build());
    }

    // ==================== 1. 正常可达：HEAD 200 ====================

    @Test
    void probeReachableHead200ReturnsFullDataEnvelope() throws Exception {
        stubRoute(1L, url());

        mockMvc.perform(post("/v1/routes/1/upstream-probe"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.reachable").value(true))
                .andExpect(jsonPath("$.data.status_code").value(200))
                .andExpect(jsonPath("$.data.method").value("HEAD"))
                .andExpect(jsonPath("$.data.url").value(url()))
                // jsonPath 数值：小值落 Integer、大值落 Long——匹配器基准值须同型，否则 ClassCastException
                .andExpect(jsonPath("$.data.latency_ms").value(greaterThan(0)))
                .andExpect(jsonPath("$.data.checked_at").value(greaterThan(0L)))
                .andExpect(jsonPath("$.data.error").value(nullValue()));
    }

    // ==================== 2. HEAD 405 → GET 兜底 200 ====================

    @Test
    void probeHead405FallsBackToGetAndReportsGetMethod() throws Exception {
        stubRoute(2L, url());
        headStatus = 405;
        getStatus = 200;

        mockMvc.perform(post("/v1/routes/2/upstream-probe"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.reachable").value(true))
                .andExpect(jsonPath("$.data.status_code").value(200))
                .andExpect(jsonPath("$.data.method").value("GET"));
        assertEquals(1, getCount, "HEAD 405 应恰好兜底一次 GET");
    }

    // ==================== 3. 连接拒绝：可达=false 但信封仍成功 ====================

    @Test
    void probeConnectionRefusedReturnsUnreachableDataNotErrorEnvelope() throws Exception {
        server.stop(0);
        stubRoute(3L, url());

        mockMvc.perform(post("/v1/routes/3/upstream-probe"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.reachable").value(false))
                .andExpect(jsonPath("$.data.status_code").value(nullValue()))
                .andExpect(jsonPath("$.data.error").value(
                        org.hamcrest.Matchers.containsString("Connection refused")));
    }

    // ==================== 4. 路由不存在 → 10601 失败信封 ====================

    @Test
    void probeRouteNotFoundReturns10601Envelope() throws Exception {
        org.mockito.Mockito.when(routeService.getById(999L)).thenReturn(null);

        mockMvc.perform(post("/v1/routes/999/upstream-probe"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value(10601))
                .andExpect(jsonPath("$.message").value("路由未找到"));
        assertEquals(0, headCount, "路由不存在不得发起探测");
    }

    // ==================== 5. 无上游地址（分发根路由）→ 10100 配置类错误 ====================

    @Test
    void probeRouteWithoutUpstreamReturns10100ConfigError() throws Exception {
        // 分发根路由：upstream_url 天然为 null
        stubRoute(7L, null);

        mockMvc.perform(post("/v1/routes/7/upstream-probe"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value(10100))
                .andExpect(jsonPath("$.message").value("该路由没有上游地址"));
        assertEquals(0, headCount, "无上游地址不得发起探测");
    }

    // ==================== 6. 参数绑定：非数字 id → 10102 类型不匹配信封 ====================

    @Test
    void probeNonNumericIdFailsPathBinding() throws Exception {
        mockMvc.perform(post("/v1/routes/abc/upstream-probe"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value(10102))
                .andExpect(jsonPath("$.message").value("参数 [id] 类型不匹配，需要类型: Long"));
    }

    // ==================== 7. 端点注解契约钉（RouteControllerSyncStatusTest 同款反射断言） ====================

    /** 存在 POST /{id}/upstream-probe 方法、返回 ApiResponse 信封、读语义 POST
     * （无 @Auditable——同 route-simulate / scg-shadow-check），挂在类级
     * /v1/routes + @RequiresToken("BEARER") 下。 */
    @Test
    void upstreamProbeEndpointAnnotationsMatchContract() {
        Method endpoint = Arrays.stream(RouteController.class.getDeclaredMethods())
                .filter(m -> m.isAnnotationPresent(PostMapping.class))
                .filter(m -> Stream.of(m.getAnnotation(PostMapping.class).value(),
                                m.getAnnotation(PostMapping.class).path())
                        .flatMap(Stream::of)
                        .anyMatch(p -> p.contains("{id}/upstream-probe")))
                .findFirst()
                .orElse(null);

        assertNotNull(endpoint, "RED：RouteController 尚未声明 POST {id}/upstream-probe 端点");
        assertEquals(ApiResponse.class, endpoint.getReturnType(),
                "返回类型必须是 ApiResponse 信封（data 内字段 snake_case）");
        assertNull(endpoint.getAnnotation(Auditable.class),
                "探测是读语义 POST，不得挂 @Auditable（同 route-simulate 口径）");

        RequestMapping classMapping = RouteController.class.getAnnotation(RequestMapping.class);
        assertNotNull(classMapping, "类上必须有 @RequestMapping");
        assertTrue(Stream.of(classMapping.value(), classMapping.path())
                        .flatMap(Stream::of)
                        .anyMatch("/v1/routes"::equals),
                "新端点挂在既有类级 /v1/routes 下");

        RequiresToken token = RouteController.class.getAnnotation(RequiresToken.class);
        assertNotNull(token, "类上必须有 @RequiresToken（framework4j-accesstoken）");
        assertEquals("BEARER", token.value(), "鉴权口径与既有路由端点一致");
    }
}
