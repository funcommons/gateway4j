package fun.commons.gateway4j.admin.config;

import fun.commons.framework4j.web.cache.CachedBodyRequestWrapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Locale;

/**
 * S18-B9 开放 API 请求体可重复读（docs/archive/ui-v2/实施契约.md §16.1）：仅
 * {@code /v1/open/*}，最高优先级把请求包成 framework4j-web 的
 * {@link CachedBodyRequestWrapper} 并<b>立即 {@code cacheBody()}</b> 全量读入。
 *
 * <p>缺陷机制（framework4j-signature 1.10.1 上游，本仓做缓解）：签名拦截器在
 * preHandle 阶段从请求包装链找 {@code ContentCachingRequestWrapper} 读
 * {@code getContentAsByteArray()} 算 bodyMd5——此时 {@code @RequestBody} 还没读流、
 * admin-boot 又没有 body 缓存过滤器（idempotency 关闭），算出的是<b>空内容的
 * md5</b>，X-Signature 实际完全不绑定 body（改 body 沿用旧签名照样进业务）。
 * 本过滤器先一步把 body 全量读入缓存：</p>
 * <ul>
 *   <li>签名拦截器沿链找到的就是缓存齐全的 wrapper → bodyMd5 = md5(真实 body)，
 *       签名真正绑定 body（契约钉 {@code OpenApiSignatureBodyBindingTest}）；</li>
 *   <li>{@code @RequestBody} 走 {@code getInputStream()} 可重放流（字节来自缓存，
 *       不再消费底层流）——验签 / 幂等 / 参数解析三方读同一份字节。</li>
 * </ul>
 *
 * <p>不复用 {@code ContentCachingRequestWrapper} 裸壳：它只能缓存「已经被读过的字节」
 * 且读完后底层流耗尽、不能重放；必须由这里主动 {@code cacheBody()} 预读一次。
 * multipart 请求跳过（流式上传不缓存，开放 API 当前也没有上传端点，双保险）。</p>
 */
@Configuration
public class OpenApiBodyCacheConfiguration {

    /** 最高优先级注册（先于一切业务过滤器/拦截器读流）。 */
    @Bean
    public FilterRegistrationBean<OpenApiBodyCacheFilter> openApiBodyCacheFilter() {
        FilterRegistrationBean<OpenApiBodyCacheFilter> registration =
                new FilterRegistrationBean<>(new OpenApiBodyCacheFilter());
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
        registration.addUrlPatterns("/v1/open/*");
        registration.setName("openApiBodyCacheFilter");
        return registration;
    }

    /** 仅 /v1/open/* 的请求体预读过滤器（公开静态类：绑定测试以同一实例形态装配）。 */
    public static final class OpenApiBodyCacheFilter extends OncePerRequestFilter {

        @Override
        protected boolean shouldNotFilter(HttpServletRequest request) {
            String contentType = request.getContentType();
            return contentType != null
                    && contentType.toLowerCase(Locale.ROOT).startsWith("multipart/");
        }

        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                        FilterChain chain) throws ServletException, IOException {
            CachedBodyRequestWrapper cached = request instanceof CachedBodyRequestWrapper existing
                    ? existing : new CachedBodyRequestWrapper(request);
            // 主动全量预读：填充 ContentCachingRequestWrapper 的字节缓存，
            // 之后签名拦截器 getContentAsByteArray() 与 @RequestBody 重放读到的都是这份。
            cached.cacheBody();
            chain.doFilter(cached, response);
        }
    }
}
