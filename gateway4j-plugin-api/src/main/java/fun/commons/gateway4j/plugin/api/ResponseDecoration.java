package fun.commons.gateway4j.plugin.api;

import fun.commons.gateway4j.common.constant.GatewayConstants;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.web.server.ServerWebExchange;

import java.util.function.Function;

/**
 * 响应装饰工厂注册工具（S23-B2 响应体改写统一入口）。
 *
 * <p>SCG 写回闭包在插件链运行前已绑定装配时的 response，{@code mutate().response()}
 * 在本引擎任何相位都不可达——响应<b>体</b>改写必须走 order=-2 晚绑定桥
 * （engine 的 {@code PluginResponseDecorationBridgeFilter}）：
 * {@link GatewayConstants#RESPONSE_DECORATOR_FACTORY_KEY} 里的工厂在写回时才被解析
 * 应用。本类把「注册工厂」收敛为可叠加的组合操作，替代各插件直接覆盖 attribute 的
 * 旧用法（覆盖会让先注册的插件装饰丢失）。</p>
 *
 * <p><b>组合与写回链序推导</b>（与 engine 的 {@code LateBindingResponseDecorator}
 * 写回语义一致，{@code decorated = factory.apply(桥装饰器自身)}）：</p>
 * <ol>
 *   <li>外层插件先注册 {@code F_outer} → attribute = F_outer；</li>
 *   <li>靠内插件再 {@code decorate(F_inner)} → 组合
 *       {@code resp -> F_inner.apply(F_outer.apply(resp))}；</li>
 *   <li>写回时桥以自身 {@code B} 调工厂 → {@code F_inner(F_outer(B))}：
 *       F_inner 的装饰器在写回链<b>最外</b>、先改写 body，交给 F_outer 的装饰器
 *       （第二次改写），最后落到桥自身（再入护栏打断）→ 原始 response。</li>
 * </ol>
 * 即「后注册者先改写」＝洋葱后置段倒序：响应自内向外回程，链上靠内（后注册）的
 * 插件先改写，外层插件看到的是已改写一次的 body。</p>
 */
public final class ResponseDecoration {

    private ResponseDecoration() {
    }

    /**
     * 注册响应装饰工厂；多次调用按「后注册者 = 写回链最外层」叠加（组合而非覆盖，
     * 见类 javadoc 的链序推导）。工厂收到的被装饰对象是桥的晚绑定装饰器自身
     * （装饰裸原始 response 会丢桥层、破坏后续叠加）。
     *
     * @param exchange         当前请求 exchange（attribute map 原始/mutated 视图共享）
     * @param decoratorFactory 响应装饰工厂，通常为 {@code Decorator::new}
     *                         （{@code ServerHttpResponseDecorator(delegate)} 构造）
     */
    @SuppressWarnings("unchecked")
    public static void decorate(ServerWebExchange exchange,
                                Function<ServerHttpResponse, ServerHttpResponse> decoratorFactory) {
        Function<ServerHttpResponse, ServerHttpResponse> existing =
                (Function<ServerHttpResponse, ServerHttpResponse>)
                        exchange.getAttributes().get(GatewayConstants.RESPONSE_DECORATOR_FACTORY_KEY);
        // 组合规则：existing 在内层（先应用），新工厂在外层（后应用其返回值）——
        // 写回时新工厂的装饰器因此位于链最外、先改写（后注册者先改写）
        Function<ServerHttpResponse, ServerHttpResponse> composed = existing == null
                ? decoratorFactory
                : resp -> decoratorFactory.apply(existing.apply(resp));
        exchange.getAttributes().put(GatewayConstants.RESPONSE_DECORATOR_FACTORY_KEY, composed);
    }
}
