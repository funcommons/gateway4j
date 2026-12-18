package fun.commons.gateway4j.admin.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import fun.commons.framework4j.signature.config.SignatureProperties;
import fun.commons.framework4j.signature.interceptor.SignatureInterceptor;
import fun.commons.framework4j.signature.service.InMemorySecretProvider;
import fun.commons.framework4j.signature.service.SignatureService;
import fun.commons.framework4j.web.config.WebConfig;
import fun.commons.gateway4j.admin.config.OpenApiBodyCacheConfiguration;
import fun.commons.gateway4j.admin.service.ImportPackageGuard;
import fun.commons.gateway4j.admin.service.RouteService;
import fun.commons.gateway4j.admin.service.RouteTransferService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * S18-B9 打回（docs/archive/ui-v2/实施契约.md §16.1）：{@code /v1/open/**} 的 HMAC 签名必须
 * <b>绑定 body</b>。实播证据：改掉 body 沿用旧签名（甚至按空 body md5 计算的签名）
 * 照样通过预检——framework4j-signature 1.10.1 的 {@code SignatureService.computeBodyMd5}
 * 从请求包装链上找 {@code ContentCachingRequestWrapper} 读 {@code getContentAsByteArray()}，
 * admin-boot 未装配任何 body 缓存过滤器（idempotency 关闭），拦截器（preHandle）又先于
 * {@code @RequestBody} 读流 → 服务端算出的是 <b>空内容的 md5</b>，body 实际上完全不参与验签。
 *
 * <p>本测试装配<b>真实</b> framework4j-signature（真 SignatureInterceptor / SignatureService /
 * 字符串拼接 / HMAC 比较，仅 Redis nonce 计数打桩——那与 body 无关），复现三件事：</p>
 * <ol>
 *   <li>正确签名（md5 over 真实 body）+ 原 body → 200 进预检（合法客户端口径必须放行）；</li>
 *   <li>正确签名 + <b>篡改 body</b> → 401/10302（签名值不匹配）；</li>
 *   <li>签名按<b>空 body</b> md5 计算 + 任意 body → 401/10302（body 必须参与验签）。</li>
 * </ol>
 *
 * <p>修复：admin 侧高优先级 {@code OncePerRequestFilter}（仅 {@code /v1/open/*}）把请求
 * 包成 framework4j-web 的 {@code CachedBodyRequestWrapper} 并立即 {@code cacheBody()}
 * 全量读入——拦截器沿包装链找到的就是缓存齐全的 ContentCachingRequestWrapper，
 * {@code @RequestBody} 读取的是可重放流，三方（验签/幂等/参数解析）读同一份字节。</p>
 */
@ExtendWith(MockitoExtension.class)
class OpenApiSignatureBodyBindingTest {

    private static final String PATH = "/v1/open/routes/import/validate";
    private static final String APP_KEY = "gateway4j-open";
    private static final String APP_SECRET = "unit-test-open-secret";

    /** Spring 全局 mapper（SNAKE_CASE 导出契约）——与 admin-boot 注入守卫的同一颗 bean 同构。 */
    private static final ObjectMapper SPRING = springGlobalMapper();

    private static ObjectMapper springGlobalMapper() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext(
                JacksonAutoConfiguration.class, WebConfig.class)) {
            return context.getBean(ObjectMapper.class);
        }
    }

    @Mock
    private RouteTransferService routeTransferService;
    @Mock
    private RouteService routeService;
    @Mock
    private StringRedisTemplate redisTemplate;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        // 真实签名拦截器装配：nonce 计数（Redis Lua）打桩为「新 nonce」，与 body 无关；
        // 头校验/时间戳/秘钥解析/bodyMd5/字符串拼接/HMAC 比较全部走 framework4j 真实现。
        // lenient：装配钉用例不发起请求，也复用同一 @BeforeEach。
        org.mockito.Mockito.lenient().when(
                redisTemplate.execute(any(RedisScript.class), anyList(), any())).thenReturn(1L);
        SignatureService signatureService = new SignatureService(redisTemplate,
                new SignatureProperties(), new InMemorySecretProvider(Map.of(APP_KEY, APP_SECRET)));
        SignatureInterceptor interceptor = new SignatureInterceptor(signatureService,
                new SignatureProperties());
        // 真实守卫（Spring 全局 mapper 口径）+ 真实控制器：签名通过后的预检链路也全真
        OpenApiController controller = new OpenApiController(routeTransferService, routeService,
                new ImportPackageGuard("", SPRING));
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .addInterceptors(interceptor)
                // S18-B9 修复件：与 OpenApiBodyCacheConfiguration 注册的同一颗过滤器，
                // 先于拦截器把 body 预读进可重复读缓存
                .addFilter(new OpenApiBodyCacheConfiguration.OpenApiBodyCacheFilter(), "/*")
                .build();
    }

    private static String md5Hex(String body) {
        try {
            byte[] digest = MessageDigest.getInstance("MD5")
                    .digest((body == null ? "" : body).getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16))
                        .append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String hmacSha256Base64(String secret, String stringToSign) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return Base64.getEncoder().encodeToString(
                    mac.doFinal(stringToSign.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** 与 docs/reference/api-contract.md / b7_open.py 同一口径：Base64(HMAC(secret, "METHOD\nURI\nts\nnonce\nmd5(body)"))。 */
    private static String signedHeadersBody(String body, String md5Override) {
        String ts = String.valueOf(System.currentTimeMillis());
        String nonce = UUID.randomUUID().toString().replace("-", "");
        String stringToSign = String.join("\n", "POST", PATH, ts, nonce,
                md5Override != null ? md5Override : md5Hex(body));
        return "X-Access-Key: " + APP_KEY + "\n"
                + "X-Timestamp: " + ts + "\n"
                + "X-Nonce: " + nonce + "\n"
                + "X-Signature: " + hmacSha256Base64(APP_SECRET, stringToSign);
    }

    private static String packageJson() {
        try {
            return SPRING.writeValueAsString(new fun.commons.gateway4j.admin.service.RoutePackage(
                    "1.0", 1700000000L, List.of(
                    new fun.commons.gateway4j.admin.service.RoutePackage.RouteNode(
                            "e2e_bind_route", "BACKEND", "/e2e_bind/**",
                            "http://127.0.0.1:9300", 1, null, null, null, null, null, null, null)),
                    null));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private org.springframework.test.web.servlet.MvcResult performWith(String body, String headers)
            throws Exception {
        org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request =
                post(PATH).contentType(MediaType.APPLICATION_JSON).content(body);
        for (String line : headers.split("\n")) {
            int sep = line.indexOf(": ");
            request.header(line.substring(0, sep), line.substring(sep + 2));
        }
        return mockMvc.perform(request).andReturn();
    }

    @Test
    void correctSignatureOverRealBodyPassesIntoPrecheck() throws Exception {
        String body = packageJson();
        when(routeTransferService.validateImport(any(
                fun.commons.gateway4j.admin.service.RoutePackage.class)))
                .thenReturn(Map.of("is_valid", true));
        var result = performWith(body, signedHeadersBody(body, null));
        assertEquals(200, result.getResponse().getStatus(),
                "正确签名（md5 over 真实 body）必须放行进预检，实际: "
                        + result.getResponse().getContentAsString());
        assertTrue(result.getResponse().getContentAsString().contains("\"is_valid\":true"),
                result.getResponse().getContentAsString());
    }

    @Test
    void tamperedBodyWithOriginalSignatureIsRejected401() throws Exception {
        String body = packageJson();
        String tampered = body.substring(0, body.length() - 1)
                + ",\"injected_field\":1}";
        var result = performWith(tampered, signedHeadersBody(body, null));
        assertEquals(401, result.getResponse().getStatus(),
                "篡改 body 沿用原签名必须 401（签名必须绑定 body），实际: "
                        + result.getResponse().getContentAsString());
        assertTrue(result.getResponse().getContentAsString().contains("10302"),
                result.getResponse().getContentAsString());
    }

    @Test
    void signatureOverEmptyBodyMd5IsRejectedEvenForAnyBody() throws Exception {
        String body = packageJson();
        // 攻击口径：签名按空 body md5 计算（修复前服务端恰好算的就是空 body md5，
        // 该口径曾对任意 body 全数放行）
        String emptyMd5 = md5Hex("");
        var result = performWith(body, signedHeadersBody(body, emptyMd5));
        assertEquals(401, result.getResponse().getStatus(),
                "按空 body md5 计算的签名必须被拒（body 必须参与验签），实际: "
                        + result.getResponse().getContentAsString());
        assertTrue(result.getResponse().getContentAsString().contains("10302"),
                result.getResponse().getContentAsString());
    }

    /**
     * 装配钉：过滤器必须以 {@code Ordered.HIGHEST_PRECEDENCE} 只挂 {@code /v1/open/*}
     * ——先于一切业务过滤器/拦截器读流，且不波及控制台其余端点。
     */
    @Test
    void bodyCacheFilterRegisteredHighestPrecedenceOnOpenApiOnly() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext(
                OpenApiBodyCacheConfiguration.class)) {
            @SuppressWarnings("unchecked")
            org.springframework.boot.web.servlet.FilterRegistrationBean<
                    OpenApiBodyCacheConfiguration.OpenApiBodyCacheFilter> registration =
                    context.getBean(org.springframework.boot.web.servlet.FilterRegistrationBean.class);
            assertEquals(org.springframework.core.Ordered.HIGHEST_PRECEDENCE, registration.getOrder());
            assertEquals(java.util.Set.of("/v1/open/*"),
                    java.util.Set.copyOf(registration.getUrlPatterns()));
        }
    }
}
