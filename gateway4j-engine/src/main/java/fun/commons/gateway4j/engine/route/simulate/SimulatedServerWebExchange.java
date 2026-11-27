package fun.commons.gateway4j.engine.route.simulate;

import org.springframework.context.ApplicationContext;
import org.springframework.context.i18n.LocaleContext;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.context.i18n.SimpleLocaleContext;
import org.springframework.util.MultiValueMap;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebSession;
import reactor.core.publisher.Mono;

import java.security.Principal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

/**
 * S13-B4 模拟 exchange：路由模拟把「一次假想请求」喂给引擎 SCG 工厂构造的
 * 谓词/过滤器时用的最小 {@link ServerWebExchange}（不依赖 spring-test）。
 *
 * <p>面（只覆盖谓词/过滤器工厂真正消费的成员）：</p>
 * <ul>
 *   <li>attributes：可变 Map（{@code GATEWAY_*} 属性、StripPrefix 的
 *       originalRequestUrl、Retry 的重试标记等都落在这里）；</li>
 *   <li>session / principal：{@code Mono.empty()}（引擎支持的谓词/过滤器没有
 *       真正消费 WebSession 的——SaveSession 在空 session Mono 上是 no-op）；</li>
 *   <li>form / multipart：{@code Mono.error(UnsupportedOperationException)}
 *       （模拟请求不承载请求体，显式失败优于静默空）；</li>
 *   <li>{@code mutate()} <b>不覆写</b>——接口 default（{@code DefaultServerWebExchangeBuilder}）
 *       产出以本实例为 delegate 的装饰器，「过滤器 A 改了 request，后续过滤器与
 *       链尾看到改后 request」由 SCG 自带的装饰器保证。</li>
 * </ul>
 *
 * <p>求值方（admin 模拟器，Servlet 线程）用 {@code Mono.block(Duration)} 收敛；
 * 不在 reactor 线程上执行。</p>
 */
public final class SimulatedServerWebExchange implements ServerWebExchange {

    private final SimulatedServerHttpRequest request;
    private final SimulatedServerHttpResponse response;
    private final Map<String, Object> attributes = new LinkedHashMap<>();
    private final List<Function<String, String>> urlTransforms = new ArrayList<>();

    public SimulatedServerWebExchange(SimulatedServerHttpRequest request,
                                      SimulatedServerHttpResponse response) {
        this.request = request;
        this.response = response;
    }

    /**
     * 工厂：path / method / headers / query / remote_address → 模拟 exchange
     * （admin {@code POST /v1/monitor/route-simulate} 的五个入参原样传入）。
     */
    public static SimulatedServerWebExchange create(String path, String method,
                                                    Map<String, String> headers,
                                                    Map<String, String> query,
                                                    String remoteAddress) {
        return new SimulatedServerWebExchange(
                SimulatedServerHttpRequest.of(path, method, headers, query, remoteAddress),
                new SimulatedServerHttpResponse());
    }

    @Override
    public SimulatedServerHttpRequest getRequest() {
        return request;
    }

    @Override
    public SimulatedServerHttpResponse getResponse() {
        return response;
    }

    @Override
    public Map<String, Object> getAttributes() {
        return attributes;
    }

    @Override
    public Mono<WebSession> getSession() {
        return Mono.empty();
    }

    @Override
    public <T extends Principal> Mono<T> getPrincipal() {
        return Mono.empty();
    }

    @Override
    public Mono<MultiValueMap<String, String>> getFormData() {
        return Mono.error(new UnsupportedOperationException("simulated exchange carries no form data"));
    }

    @Override
    public Mono<MultiValueMap<String, org.springframework.http.codec.multipart.Part>> getMultipartData() {
        return Mono.error(new UnsupportedOperationException("simulated exchange carries no multipart data"));
    }

    @Override
    public LocaleContext getLocaleContext() {
        LocaleContext context = LocaleContextHolder.getLocaleContext();
        return context != null ? context : new SimpleLocaleContext(Locale.getDefault());
    }

    @Override
    public ApplicationContext getApplicationContext() {
        return null;
    }

    @Override
    public boolean isNotModified() {
        return false;
    }

    @Override
    public boolean checkNotModified(Instant lastModified) {
        return false;
    }

    @Override
    public boolean checkNotModified(String etag) {
        return false;
    }

    @Override
    public boolean checkNotModified(String etag, Instant lastModified) {
        return false;
    }

    @Override
    public String transformUrl(String url) {
        String transformed = url;
        for (Function<String, String> transformer : urlTransforms) {
            transformed = transformer.apply(transformed);
        }
        return transformed;
    }

    @Override
    public void addUrlTransformer(Function<String, String> transformer) {
        if (transformer != null) {
            urlTransforms.add(transformer);
        }
    }

    @Override
    public String getLogPrefix() {
        return "[" + request.getId() + "] ";
    }

    /** 模拟响应（类型化出口：completed / status / headers 读取免强转）。 */
    public SimulatedServerHttpResponse simulatedResponse() {
        return response;
    }

    /** 模拟请求（类型化出口：mutate 改写后的 path / query 读取免强转）。 */
    public SimulatedServerHttpRequest simulatedRequest() {
        return request;
    }
}
