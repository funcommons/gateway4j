package fun.commons.gateway4j.admin.config;

import fun.commons.framework4j.audit.config.AuditProperties;
import fun.commons.gateway4j.admin.service.OperatorResolver;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

import java.io.IOException;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashSet;

/**
 * 审计操作人归因（S13-B5，V 实播打回后重构）：framework4j-audit 的
 * {@code AuditService.resolveActor} 从 HTTP 头 {@code X-User-Id}（actorHeader 缺省）
 * 读操作人、读不到即记 anonymous——管理台前端从不带这个头，于是所有审计行恒为
 * anonymous（总览「实时事件」读 /v1/audit/logs，故出现 {@code UPDATE_ROUTE anonymous}）。
 *
 * <p><b>为什么必须惰性求值（V 实播根因，已核字节码）</b>：①登录态在
 * {@code TokenContext}（ThreadLocal）里，由 framework4j-accesstoken 的
 * <b>TokenInterceptor（HandlerInterceptor）</b>在 DispatcherServlet <b>之内</b>装配
 * ——晚于一切 servlet filter，所以 filter 执行时读不到；②真实 access token 的 JWT
 * payload 不带业务 claims（未开 embed-claims，框架口径「服务端只信 Redis 会话
 * claims」）→ 签发态也拿不到用户名。因此本过滤器<b>无条件包装请求</b>，而 actor 头
 * 的取值<b>在被读取的那一刻</b>（审计切面在 handler 内执行、TokenContext 已就位）才经
 * {@link OperatorResolver#resolve()} 求值。</p>
 *
 * <p><b>防伪造</b>：读出登录用户名 → 返回它（覆盖客户端自报的 X-User-Id）；读不到
 * → 返回 {@code null}，<b>不透传</b>客户端自报头（全仓无任何合法内部调用方带这个头，
 * 不存在误伤面）。归因口径与 {@code ConfigChangeNotifier} 一致，都出自
 * {@code OperatorResolver}；开放 API HMAC 签名调用等确无登录态的场景仍是 anonymous。</p>
 */
@Configuration
public class OperatorAttributionConfiguration {

    private static final Logger log = LoggerFactory.getLogger(OperatorAttributionConfiguration.class);

    @Bean
    public FilterRegistrationBean<Filter> operatorAttributionFilter(
            OperatorResolver operatorResolver,
            ObjectProvider<AuditProperties> auditProperties) {
        String actorHeader = auditProperties.stream()
                .findFirst()
                .map(AuditProperties::getActorHeader)
                .filter(name -> name != null && !name.isBlank())
                .orElse("X-User-Id");
        FilterRegistrationBean<Filter> registration = new FilterRegistrationBean<>(
                new OperatorAttributionFilter(operatorResolver, actorHeader));
        registration.addUrlPatterns("/*");
        // 惰性求值后不再依赖顺序：任意早序都成立（切面在 DispatcherServlet 内、晚于一切 filter）
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 10);
        registration.setName("operatorAttributionFilter");
        log.info("[审计归因] actor 头 {} 惰性注值（handler 内读取时按 TokenContext 解析；"
                + "无登录态返回 null、不透传客户端自报头）", actorHeader);
        return registration;
    }

    /** 无条件包装；actor 头惰性求值，其余头全部透传。 */
    static final class OperatorAttributionFilter implements Filter {

        private final OperatorResolver operatorResolver;
        private final String actorHeader;

        OperatorAttributionFilter(OperatorResolver operatorResolver, String actorHeader) {
            this.operatorResolver = operatorResolver;
            this.actorHeader = actorHeader;
        }

        @Override
        public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
                throws IOException, ServletException {
            if (!(request instanceof HttpServletRequest httpRequest)) {
                chain.doFilter(request, response);
                return;
            }
            // 无条件包装：filter 阶段登录态尚未装配（TokenContext 由 DispatcherServlet 内的
            // TokenInterceptor 装配），此刻解析必为 anonymous——真正的求值推迟到读头那一刻
            chain.doFilter(new ActorHeaderRequest(httpRequest, operatorResolver, actorHeader), response);
        }
    }

    /**
     * 覆写 audit actor 头：{@code getHeader(actorHeader)} 被调用的那一刻（审计切面在
     * handler 内执行时）才解析登录态；其余头（含客户端自报的 actor 头原文）一律不走
     * super 的 actor 头值——防伪造。getHeaders/getHeaderNames 与之口径一致。
     */
    static final class ActorHeaderRequest extends HttpServletRequestWrapper {

        private final OperatorResolver operatorResolver;
        private final String actorHeader;

        ActorHeaderRequest(HttpServletRequest request, OperatorResolver operatorResolver,
                           String actorHeader) {
            super(request);
            this.operatorResolver = operatorResolver;
            this.actorHeader = actorHeader;
        }

        /** 读头时刻的登录用户名；无登录态（含匿名）返回 null——不透传客户端自报头。 */
        private String actorOrNull() {
            String operator = operatorResolver.resolve();
            return OperatorResolver.ANONYMOUS.equals(operator) ? null : operator;
        }

        @Override
        public String getHeader(String name) {
            if (actorHeader.equalsIgnoreCase(name)) {
                return actorOrNull();
            }
            return super.getHeader(name);
        }

        @Override
        public Enumeration<String> getHeaders(String name) {
            if (actorHeader.equalsIgnoreCase(name)) {
                String actor = actorOrNull();
                return actor != null
                        ? Collections.enumeration(Collections.singletonList(actor))
                        : Collections.emptyEnumeration();
            }
            return super.getHeaders(name);
        }

        @Override
        public Enumeration<String> getHeaderNames() {
            LinkedHashSet<String> names = new LinkedHashSet<>(Collections.list(super.getHeaderNames()));
            if (actorOrNull() != null) {
                names.add(actorHeader);
            } else {
                // 无登录态：与 getHeader(null)/getHeaders(空) 口径一致——不列 actor 头
                // （客户端自报名也不给，防伪造）
                names.removeIf(actorHeader::equalsIgnoreCase);
            }
            return Collections.enumeration(names);
        }
    }
}
