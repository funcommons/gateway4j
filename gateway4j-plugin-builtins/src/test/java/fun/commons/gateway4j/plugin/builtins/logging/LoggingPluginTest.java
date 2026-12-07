package fun.commons.gateway4j.plugin.builtins.logging;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import fun.commons.gateway4j.common.constant.GatewayConstants;
import fun.commons.gateway4j.plugin.api.PluginChain;
import fun.commons.gateway4j.plugin.api.PluginConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * S23-B3 单链合并：{@link LoggingPlugin} 单实例（AROUND）一段洋葱——前置段记开始
 * 时间 + 请求日志，转发完成（成功/失败）后置段打响应日志。一并钉住两处本票修复：
 * {@code logRequestBody=true} 时委派出去的请求体<b>可读且内容不变</b>（旧实现把体读掉
 * 后仍委派原 exchange，转发出去的 POST 体是空的）；{@code logResponseBody=true} 经
 * 晚绑定桥注册<b>旁路拷贝</b>装饰器（旧实现读的 {@code gw4j:response_body} 属性无人
 * 写入，是死功能）。S23-B2 旧断言（logging-post 双实例语义）已随合并有意作废。
 */
class LoggingPluginTest {

    private LoggingPlugin plugin;
    private ListAppender<ILoggingEvent> logAppender;
    private Logger pluginLogger;

    @BeforeEach
    void setUp() {
        plugin = new LoggingPlugin();
        pluginLogger = (Logger) LoggerFactory.getLogger(LoggingPlugin.class);
        logAppender = new ListAppender<>();
        logAppender.start();
        pluginLogger.addAppender(logAppender);
    }

    @AfterEach
    void tearDown() {
        pluginLogger.detachAppender(logAppender);
        logAppender.stop();
    }

    private static final String DECO_KEY = GatewayConstants.RESPONSE_DECORATOR_FACTORY_KEY;
    private static final PluginChain PASS_THROUGH = exchange -> Mono.empty();

    private java.util.List<String> logLines() {
        return logAppender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
    }

    @Test
    void pluginIdAndMergedPhase() {
        assertEquals("logging", plugin.pluginId());
        assertEquals("AROUND", plugin.phase(), "S23-B3 单链合并：成对类型 phase 元数据 = AROUND");
    }

    /** 请求日志 + 响应日志在同一条链的首尾各打一次（单实例前置/后置段）。 */
    @Test
    void requestAndResponseLoggedOnceEachAroundTheSameChain() {
        plugin.onConfigChange(new PluginConfig("logging", "{}", 1));
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/api/users").build()).build();
        AtomicReference<Integer> executions = new AtomicReference<>(0);

        StepVerifier.create(plugin.execute(exchange, ex -> {
            executions.set(executions.get() + 1);
            assertTrue(logLines().stream().anyMatch(l -> l.startsWith("[PRE]")),
                    "委派前必须已打请求日志（前置段）");
            assertTrue(logLines().stream().noneMatch(l -> l.startsWith("[POST]")),
                    "委派完成前不得打响应日志");
            return Mono.empty();
        })).verifyComplete();

        assertEquals(1, executions.get());
        assertEquals(1, logLines().stream().filter(l -> l.startsWith("[PRE]")).count(), "请求日志恰一次");
        assertEquals(1, logLines().stream().filter(l -> l.startsWith("[POST]")).count(), "响应日志恰一次");
        assertTrue(exchange.getAttributes().containsKey(GatewayConstants.REQUEST_START_TIME_KEY),
                "前置段记开始时间");
    }

    /**
     * 本票核心修复①：logRequestBody=true 时委派出去的 exchange 请求体<b>可读且内容不变</b>
     * （旧实现把体读掉后仍委派原 exchange → 转发出去的 POST 体是空的）。
     */
    @Test
    void loggedRequestBodyIsRestoredForDownstream() {
        plugin.onConfigChange(new PluginConfig("logging", "{\"logRequestBody\":true}", 1));
        String originalBody = "{\"user\":\"u\",\"password\":\"secret\"}";
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.post("/api/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(originalBody)).build();
        AtomicReference<org.springframework.web.server.ServerWebExchange> seen = new AtomicReference<>();

        StepVerifier.create(plugin.execute(exchange, ex -> {
            seen.set(ex);
            return Mono.empty();
        })).verifyComplete();

        assertNotNull(seen.get());
        String downstreamBody = seen.get().getRequest().getBody()
                .map(buffer -> {
                    byte[] bytes = new byte[buffer.readableByteCount()];
                    buffer.read(bytes);
                    return new String(bytes, StandardCharsets.UTF_8);
                })
                .collectList()
                .block()
                .stream()
                .reduce("", String::concat);
        assertEquals(originalBody, downstreamBody,
                "委派出去的请求体必须可读且内容不变（旧实现为空体）");
    }

    /** 日志截断只影响日志文本——转发出去的体必须是完整的。 */
    @Test
    void logTruncationDoesNotTruncateTheForwardedBody() {
        plugin.onConfigChange(new PluginConfig("logging",
                "{\"logRequestBody\":true,\"maxBodySize\":10}", 1));
        String originalBody = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ";
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.post("/api/payload")
                        .contentType(MediaType.TEXT_PLAIN)
                        .body(originalBody)).build();
        AtomicReference<org.springframework.web.server.ServerWebExchange> seen = new AtomicReference<>();

        StepVerifier.create(plugin.execute(exchange, ex -> {
            seen.set(ex);
            return Mono.empty();
        })).verifyComplete();

        String downstreamBody = seen.get().getRequest().getBody()
                .map(buffer -> {
                    byte[] bytes = new byte[buffer.readableByteCount()];
                    buffer.read(bytes);
                    return new String(bytes, StandardCharsets.UTF_8);
                })
                .collectList().block().stream().reduce("", String::concat);
        assertEquals(originalBody, downstreamBody, "转发体完整（截断只在日志侧）");
        assertTrue(logLines().stream().anyMatch(l -> l.contains("...(truncated)")),
                "日志文本按 maxBodySize 截断");
    }

    /**
     * F 步钉：放回的请求体必须可被下游<b>重复订阅</b>完整重读（转发只读一次是主路径，
     * 但 param-mapping / cryptor-request 等内层插件也读体；修复前 {@code Flux.just}
     * 复用同一 buffer，第二次订阅读到空体——体被悄悄清零）。
     */
    @Test
    void restoredBodySurvivesRepeatedSubscriptions() {
        plugin.onConfigChange(new PluginConfig("logging", "{\"logRequestBody\":true}", 1));
        String originalBody = "{\"k\":\"v\"}";
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.post("/api/twice")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(originalBody)).build();
        AtomicReference<org.springframework.web.server.ServerWebExchange> seen = new AtomicReference<>();

        StepVerifier.create(plugin.execute(exchange, ex -> {
            seen.set(ex);
            return Mono.empty();
        })).verifyComplete();

        java.util.function.Function<org.springframework.http.server.reactive.ServerHttpRequest, String>
                readDownstreamBody = request -> request.getBody()
                .map(buffer -> {
                    byte[] bytes = new byte[buffer.readableByteCount()];
                    buffer.read(bytes);
                    return new String(bytes, StandardCharsets.UTF_8);
                })
                .collectList().block().stream().reduce("", String::concat);
        assertEquals(originalBody, readDownstreamBody.apply(seen.get().getRequest()), "第一次读完整");
        assertEquals(originalBody, readDownstreamBody.apply(seen.get().getRequest()), "第二次订阅同样完整");
    }

    /**
     * F 步 P1 修复钉：带体请求必须<b>恰好委派一次</b>。修复前 {@code flatMap} 的
     * mapper（{@code chain.execute} 的 {@code Mono<Void>} 空值完成）触发下游
     * {@code switchIfEmpty} 把无体分支再执行一次——同一请求被委派两次（第二次是
     * 体已耗尽的原 exchange，上游被打两次）。既有用例的 chain 返回
     * {@code Mono.empty()} 且断言只看内容，两次委派都是「读满一次」，故未揭示。
     */
    @Test
    void bodyDelegationHappensExactlyOncePerRequest() {
        plugin.onConfigChange(new PluginConfig("logging", "{\"logRequestBody\":true}", 1));
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.post("/api/once")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("{\"k\":\"v\"}")).build();
        java.util.concurrent.atomic.AtomicInteger delegations = new java.util.concurrent.atomic.AtomicInteger();

        StepVerifier.create(plugin.execute(exchange, ex -> {
            delegations.incrementAndGet();
            return Mono.empty();
        })).verifyComplete();

        assertEquals(1, delegations.get(), "带体请求必须恰好委派一次（修复前双委派）");
    }

    /**
     * F 步钉（真实 Netty buffer）：响应体旁路拷贝不移动读指针、不改写响应体——
     * 写回体按原样交给客户端，上游 buffer 的 readerIndex 保持不变。
     */
    @Test
    void responseBodyCopyLeavesNettyBufferReadIndexUntouched() {
        plugin.onConfigChange(new PluginConfig("logging", "{\"logResponseBody\":true}", 1));
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/netty-buf").build()).build();
        exchange.getResponse().getHeaders().setContentType(MediaType.APPLICATION_JSON);

        io.netty.buffer.UnpooledByteBufAllocator allocator = io.netty.buffer.UnpooledByteBufAllocator.DEFAULT;
        org.springframework.core.io.buffer.NettyDataBufferFactory nettyFactory =
                new org.springframework.core.io.buffer.NettyDataBufferFactory(allocator);

        StepVerifier.create(plugin.execute(exchange, ex -> {
            @SuppressWarnings("unchecked")
            java.util.function.Function<ServerHttpResponse, ServerHttpResponse> factory =
                    (java.util.function.Function<ServerHttpResponse, ServerHttpResponse>)
                            ex.getAttributes().get(DECO_KEY);
            assertNotNull(factory);
            ServerHttpResponse decorated = factory.apply(ex.getResponse());
            org.springframework.core.io.buffer.DataBuffer upstream =
                    nettyFactory.wrap(io.netty.buffer.Unpooled.wrappedBuffer(
                            "{\"n\":1}".getBytes(StandardCharsets.UTF_8)));
            int readerIndexBefore = upstream.readPosition();
            return decorated.writeWith(Flux.just(upstream)).doOnSuccess(v ->
                    assertEquals(readerIndexBefore, upstream.readPosition(),
                            "旁路拷贝不得移动上游 buffer 的读指针"));
        })).verifyComplete();

        String written = exchange.getResponse().getBodyAsString().block();
        assertEquals("{\"n\":1}", written, "写回体必须原样（旁路拷贝不改写）");
        assertEquals("{\"n\":1}",
                exchange.getAttribute(GatewayConstants.PLUGIN_CONTEXT_PREFIX + "response_body"),
                "拷贝内容与写回体一致");
    }

    /** 响应体日志按 maxBodySize 截断（只影响日志/属性，写回体完整）。 */
    @Test
    void oversizedResponseBodyIsTruncatedInLogOnly() {
        plugin.onConfigChange(new PluginConfig("logging",
                "{\"logResponseBody\":true,\"maxBodySize\":5}", 1));
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/big-resp").build()).build();
        exchange.getResponse().getHeaders().setContentType(MediaType.APPLICATION_JSON);

        StepVerifier.create(plugin.execute(exchange, ex -> {
            @SuppressWarnings("unchecked")
            java.util.function.Function<ServerHttpResponse, ServerHttpResponse> factory =
                    (java.util.function.Function<ServerHttpResponse, ServerHttpResponse>)
                            ex.getAttributes().get(DECO_KEY);
            assertNotNull(factory);
            ServerHttpResponse decorated = factory.apply(ex.getResponse());
            return decorated.writeWith(Flux.just(decorated.bufferFactory().wrap(
                    "{\"long\":\"aaaaaaaaaaaaaaaa\"}".getBytes(StandardCharsets.UTF_8))));
        })).verifyComplete();

        String written = exchange.getResponse().getBodyAsString().block();
        assertEquals("{\"long\":\"aaaaaaaaaaaaaaaa\"}", written, "写回体完整（截断只在日志侧）");
        assertTrue(logLines().stream().anyMatch(l -> l.startsWith("[POST]") && l.contains("...(truncated)")),
                "响应体日志按 maxBodySize 截断");
    }

    /** [POST] 的 status / duration 取自委派完成之后（链里先 setStatus 再延时，不得出现 duration=0 的提前打点）。 */
    @Test
    void responseLogStatusAndDurationAreReadAfterDelegation() {
        plugin.onConfigChange(new PluginConfig("logging", "{}", 1));
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/late-status").build()).build();

        StepVerifier.create(plugin.execute(exchange, ex -> {
            ex.getResponse().setStatusCode(org.springframework.http.HttpStatus.ACCEPTED);
            return Mono.delay(java.time.Duration.ofMillis(30)).then();
        })).verifyComplete();

        assertEquals(1, logLines().stream().filter(l -> l.startsWith("[POST]")).count(), "[POST] 恰一次");
        assertTrue(logLines().stream().anyMatch(l -> l.startsWith("[POST]") && l.contains("status=202")),
                "status 必须取自委派完成后的响应状态（不再是请求刚进来的默认值）");
        assertTrue(logLines().stream().anyMatch(
                        l -> l.startsWith("[POST]") && java.util.regex.Pattern
                                .compile("duration=[1-9][0-9]*ms").matcher(l).find()),
                "duration 必须反映真实耗时（30ms 委派延时）");
    }

    /** 空体（GET / 无体请求）：不包装体、委派原 exchange。 */
    @Test
    void emptyBodyDelegatesOriginalExchangeWithoutBodyWrapping() {
        plugin.onConfigChange(new PluginConfig("logging", "{\"logRequestBody\":true}", 1));
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/no-body").build()).build();
        AtomicReference<org.springframework.web.server.ServerWebExchange> seen = new AtomicReference<>();

        StepVerifier.create(plugin.execute(exchange, ex -> {
            seen.set(ex);
            return Mono.empty();
        })).verifyComplete();

        assertSame(exchange, seen.get(), "空体必须委派原 exchange（不无谓 mutate）");
        assertTrue(logLines().stream().anyMatch(l -> l.startsWith("[PRE]") && !l.contains("body=")),
                "空体日志行退化为无 body 形态");
    }

    /** 二进制内容类型不读体（委派原 exchange，体原样向下）。 */
    @Test
    void binaryRequestBodySkipsCapture() {
        plugin.onConfigChange(new PluginConfig("logging", "{\"logRequestBody\":true}", 1));
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.post("/upload")
                        .contentType(MediaType.APPLICATION_OCTET_STREAM)
                        .body("raw-bytes")).build();
        AtomicReference<org.springframework.web.server.ServerWebExchange> seen = new AtomicReference<>();

        StepVerifier.create(plugin.execute(exchange, ex -> {
            seen.set(ex);
            return Mono.empty();
        })).verifyComplete();

        assertSame(exchange, seen.get(), "非文本体不捕获（委派原 exchange）");
    }

    /**
     * 本票核心修复②：logResponseBody=true 注册旁路拷贝工厂，且<b>不改写</b>响应体；
     * 拷贝内容进 {@code gw4j:response_body} 属性并在后置段日志带出（脱敏沿用
     * LogDesensitizer）。
     */
    @Test
    void responseBodyCopierIsRegisteredAndDoesNotRewriteTheBody() {
        plugin.onConfigChange(new PluginConfig("logging",
                "{\"logResponseBody\":true,\"desensitizeRules\":[{\"field\":\"token\",\"strategy\":\"MASK\"}]}", 1));
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/api/data").build()).build();
        exchange.getResponse().getHeaders().setContentType(MediaType.APPLICATION_JSON);

        StepVerifier.create(plugin.execute(exchange, ex -> {
            @SuppressWarnings("unchecked")
            java.util.function.Function<ServerHttpResponse, ServerHttpResponse> factory =
                    (java.util.function.Function<ServerHttpResponse, ServerHttpResponse>)
                            ex.getAttributes().get(DECO_KEY);
            assertNotNull(factory, "logResponseBody=true 必须注册旁路拷贝工厂");
            ServerHttpResponse decorated = factory.apply(ex.getResponse());
            byte[] upstream = "{\"token\":\"abcdef-g\"}".getBytes(StandardCharsets.UTF_8);
            return decorated.writeWith(Flux.just(decorated.bufferFactory().wrap(upstream)));
        })).verifyComplete();

        String written = exchange.getResponse().getBodyAsString().block();
        assertEquals("{\"token\":\"abcdef-g\"}", written, "旁路拷贝不得改写响应体（原样写回）");
        assertEquals("{\"token\":\"abcdef-g\"}",
                exchange.getAttribute(GatewayConstants.PLUGIN_CONTEXT_PREFIX + "response_body"),
                "旁路拷贝进属性的是原文（脱敏在日志侧做）");
        assertTrue(logLines().stream().anyMatch(l -> l.startsWith("[POST]") && l.contains("body=")),
                "响应体日志起活（旧实现是死功能）");
        assertTrue(logLines().stream().anyMatch(l -> l.startsWith("[POST]") && l.contains("a***g")),
                "日志侧按脱敏规则打（原文不进日志）");
    }

    /** SSE / 二进制响应不旁路拷贝。 */
    @Test
    void nonTextResponseIsNotCopied() {
        plugin.onConfigChange(new PluginConfig("logging", "{\"logResponseBody\":true}", 1));
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/stream").build()).build();
        exchange.getResponse().getHeaders().setContentType(MediaType.TEXT_EVENT_STREAM);

        StepVerifier.create(plugin.execute(exchange, ex -> {
            @SuppressWarnings("unchecked")
            java.util.function.Function<ServerHttpResponse, ServerHttpResponse> factory =
                    (java.util.function.Function<ServerHttpResponse, ServerHttpResponse>)
                            ex.getAttributes().get(DECO_KEY);
            assertNotNull(factory);
            ServerHttpResponse decorated = factory.apply(ex.getResponse());
            return decorated.writeWith(Flux.just(
                    decorated.bufferFactory().wrap("data: 1".getBytes(StandardCharsets.UTF_8))));
        })).verifyComplete();

        assertNull(exchange.getAttribute(GatewayConstants.PLUGIN_CONTEXT_PREFIX + "response_body"),
                "SSE（text/event-stream）不旁路拷贝");
    }

    /** 转发失败：响应日志照打（带 error 简名），错误继续向上传播（不吞）。 */
    @Test
    void forwardFailureStillLogsResponseAndPropagatesTheError() {
        plugin.onConfigChange(new PluginConfig("logging", "{}", 1));
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/api/dead").build()).build();

        RuntimeException forwardError = new RuntimeException("connect refused");
        StepVerifier.create(plugin.execute(exchange, ex -> Mono.error(forwardError)))
                .expectError(RuntimeException.class)
                .verify();

        assertTrue(logLines().stream().anyMatch(l -> l.startsWith("[POST]") && l.contains("error=RuntimeException")),
                "失败请求也必须打响应日志（洋葱后置段 doOnError）");
    }

    /** 重试重订阅：旁路拷贝工厂不叠加第二层（引用不变）。 */
    @Test
    void retryResubscriptionDoesNotStackBodyCopierFactory() {
        plugin.onConfigChange(new PluginConfig("logging", "{\"logResponseBody\":true}", 1));
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/api/retry").build()).build();
        java.util.concurrent.atomic.AtomicInteger executions = new java.util.concurrent.atomic.AtomicInteger();

        PluginChain counting = ex -> {
            executions.incrementAndGet();
            return plugin.execute(ex, e -> Mono.empty());
        };
        StepVerifier.create(counting.execute(exchange)).verifyComplete();
        Object factoryAfterFirst = exchange.getAttributes().get(DECO_KEY);
        assertNotNull(factoryAfterFirst);
        StepVerifier.create(counting.execute(exchange)).verifyComplete();

        assertSame(factoryAfterFirst, exchange.getAttributes().get(DECO_KEY),
                "重订阅不得再组合第二层旁路拷贝工厂");
    }

    /** 脱敏规则配置/清空沿用既有口径（desensitizer 随配置重建/清空）。 */
    @Test
    void configResetClearsDesensitizer() {
        plugin.onConfigChange(new PluginConfig("logging",
                "{\"logRequestBody\":true,\"desensitizeRules\":[{\"field\":\"password\",\"strategy\":\"MASK\"}]}", 1));
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.post("/api/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("{\"password\":\"secret\"}")).build();
        plugin.onConfigChange(new PluginConfig("logging", "{\"logRequestBody\":true}", 1));
        StepVerifier.create(plugin.execute(exchange, PASS_THROUGH)).verifyComplete();
        assertTrue(logLines().stream().anyMatch(l -> l.contains("secret")),
                "规则清空后不再脱敏");
    }

    /** 便利锚：请求体脱敏在日志侧生效（转发体不受影响）。 */
    @Test
    void requestBodyDesensitizedInLogOnly() {
        plugin.onConfigChange(new PluginConfig("logging",
                "{\"logRequestBody\":true,\"desensitizeRules\":[{\"field\":\"password\",\"strategy\":\"MASK\"}]}", 1));
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.post("/api/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("{\"password\":\"secret\"}")).build();
        AtomicReference<org.springframework.web.server.ServerWebExchange> seen = new AtomicReference<>();

        StepVerifier.create(plugin.execute(exchange, ex -> {
            seen.set(ex);
            return Mono.empty();
        })).verifyComplete();

        assertTrue(logLines().stream().anyMatch(l -> l.contains("s***t")),
                "日志中的密码被脱敏");
        String downstreamBody = seen.get().getRequest().getBody()
                .map(buffer -> {
                    byte[] bytes = new byte[buffer.readableByteCount()];
                    buffer.read(bytes);
                    return new String(bytes, StandardCharsets.UTF_8);
                })
                .collectList().block().stream().reduce("", String::concat);
        assertEquals("{\"password\":\"secret\"}", downstreamBody, "脱敏只在日志侧，转发体原样");
    }
}
