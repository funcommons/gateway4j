package fun.commons.gateway4j.plugin.api;

import fun.commons.gateway4j.common.constant.GatewayConstants;
import org.junit.jupiter.api.Test;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.http.server.reactive.ServerHttpResponseDecorator;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

/**
 * {@link ResponseDecoration} 组合契约（S23-B2 响应体改写统一走晚绑定桥，可叠加）。
 *
 * <p>推导（纸面推演，实现须与之一致）：写回时 {@code LateBindingResponseDecorator}
 * 以 {@code decorated = factory.apply(this)} 应用工厂（this = 桥装饰器）。外层插件
 * 先注册 F_outer、靠内插件后注册 F_inner → 工厂 = {@code resp -> F_inner(F_outer(resp))}
 * → 写回链 = F_inner 的装饰器最外、先改写 body，再交给 F_outer 的装饰器，最后落到桥
 * 自身（再入护栏）→ 原始 response。即「后注册者先改写」＝洋葱后置段倒序：响应自内
 * 向外穿过各插件，靠内（链上靠后）插件先改写，外层插件看到的是已改写一次的 body。</p>
 */
class ResponseDecorationTest {

    private MockServerWebExchange exchange() {
        return MockServerWebExchange.builder(MockServerHttpRequest.get("/deco/x").build()).build();
    }

    /** 前缀装饰工厂：writeWith 时给 body 加前缀（模拟响应体改写插件）。 */
    private static Function<ServerHttpResponse, ServerHttpResponse> prefixFactory(
            String prefix, AtomicInteger applications) {
        return response -> {
            if (applications != null) {
                applications.incrementAndGet();
            }
            return new ServerHttpResponseDecorator(response) {
                @Override
                public Mono<Void> writeWith(org.reactivestreams.Publisher<? extends org.springframework.core.io.buffer.DataBuffer> body) {
                    return super.writeWith(reactor.core.publisher.Flux.from(body).map(buf -> {
                        String decorated = prefix + buf.toString(StandardCharsets.UTF_8);
                        return response.bufferFactory().wrap(decorated.getBytes(StandardCharsets.UTF_8));
                    }));
                }
            };
        };
    }

    @Test
    void singleDecorateRegistersFactory() {
        MockServerWebExchange exchange = exchange();
        assertNull(exchange.getAttributes().get(GatewayConstants.RESPONSE_DECORATOR_FACTORY_KEY),
                "装饰前置空");

        ResponseDecoration.decorate(exchange, prefixFactory("A:", null));

        assertNotNull(exchange.getAttributes().get(GatewayConstants.RESPONSE_DECORATOR_FACTORY_KEY),
                "decorate 必须把工厂置入 RESPONSE_DECORATOR_FACTORY_KEY（桥写回时解析）");
    }

    @Test
    void twoDecoratesComposeLaterRegisteredRewritesFirst() {
        MockServerWebExchange exchange = exchange();
        AtomicInteger outerApplications = new AtomicInteger();
        AtomicInteger innerApplications = new AtomicInteger();

        // 外层插件先注册 F_outer（前缀 "A:"），靠内插件后注册 F_inner（前缀 "B:"）
        ResponseDecoration.decorate(exchange, prefixFactory("A:", outerApplications));
        ResponseDecoration.decorate(exchange, prefixFactory("B:", innerApplications));

        // 模拟写回：桥装饰器 writeWith → factory.apply(this) → 组合装饰器写回。
        // 这里以裸 response 模拟桥自身（工厂收到的被装饰对象），body 流经组合链。
        ServerHttpResponse raw = exchange.getResponse();
        ServerHttpResponse decorated = ((Function<ServerHttpResponse, ServerHttpResponse>)
                exchange.getAttributes().get(GatewayConstants.RESPONSE_DECORATOR_FACTORY_KEY)).apply(raw);
        decorated.writeWith(Mono.just(raw.bufferFactory().wrap("x".getBytes(StandardCharsets.UTF_8)))).block();

        assertEquals("A:B:x",
                ((org.springframework.mock.http.server.reactive.MockServerHttpResponse) exchange.getResponse())
                        .getBodyAsString().block(),
                "写回链序 = 后注册者（B，靠内插件）先改写、先注册者（A，外层插件）后改写"
                        + "——洋葱后置段倒序");
        assertEquals(1, outerApplications.get());
        assertEquals(1, innerApplications.get());
    }

    @Test
    void decoratingWithoutExistingFactoryKeepsFactoryItself() {
        MockServerWebExchange exchange = exchange();
        Function<ServerHttpResponse, ServerHttpResponse> factory = prefixFactory("A:", null);

        ResponseDecoration.decorate(exchange, factory);

        assertSame(factory,
                exchange.getAttributes().get(GatewayConstants.RESPONSE_DECORATOR_FACTORY_KEY),
                "无既有工厂时组合结果必须就是工厂自身（零包装开销）");
    }

    @Test
    void threeDecoratesComposeInReverseRegistrationOrder() {
        MockServerWebExchange exchange = exchange();
        ResponseDecoration.decorate(exchange, prefixFactory("A:", null));
        ResponseDecoration.decorate(exchange, prefixFactory("B:", null));
        ResponseDecoration.decorate(exchange, prefixFactory("C:", null));

        ServerHttpResponse raw = exchange.getResponse();
        ServerHttpResponse decorated = ((Function<ServerHttpResponse, ServerHttpResponse>)
                exchange.getAttributes().get(GatewayConstants.RESPONSE_DECORATOR_FACTORY_KEY)).apply(raw);
        decorated.writeWith(Mono.just(raw.bufferFactory().wrap("x".getBytes(StandardCharsets.UTF_8)))).block();

        assertEquals("A:B:C:x",
                ((org.springframework.mock.http.server.reactive.MockServerHttpResponse) exchange.getResponse())
                        .getBodyAsString().block(),
                "三个插件叠加：注册序 A→B→C，改写序 C→B→A（后注册先改写）");
    }
}
