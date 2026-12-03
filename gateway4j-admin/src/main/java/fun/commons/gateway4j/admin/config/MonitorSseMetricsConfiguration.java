package fun.commons.gateway4j.admin.config;

import fun.commons.gateway4j.admin.service.MonitorStreamService;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * S19-B5：管理面自观测指标。此前 admin JVM 的 MeterRegistry 只有 JVM/系统序列、
 * 没有任何 {@code gateway4j_} 前缀业务指标——暴露 /actuator/prometheus 后抓到的
 * 是「裸 JVM」，告警面无从区分本服务。这里注册一个真实的业务 gauge：监控
 * SSE（/v1/monitor/stream）当前订阅数（Prometheus 序列
 * {@code gateway4j_admin_monitor_sse_subscribers}），运维可见前端大盘实时推送的
 * 在线面；也保证 prometheus 端点至少含一条 {@code gateway4j_} 前缀序列
 * （admin-boot 冒烟钉 AdminBootApplicationSmokeTest）。
 *
 * <p>装配方式：{@code @ConditionalOnBean} 在组件扫描阶段评估时 MeterRegistry
 * （autoconfig 产物）尚未注册，条件恒 false——改用 ObjectProvider 在 bean 创建期
 * 惰性解析，缺席（如裁掉 actuator 的极端形态）时静默跳过不阻塞启动。</p>
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnClass(MeterRegistry.class)
public class MonitorSseMetricsConfiguration {

    @Bean
    public Object monitorSseSubscribersGauge(ObjectProvider<MeterRegistry> meterRegistry,
                                             ObjectProvider<MonitorStreamService> streamService) {
        MeterRegistry registry = meterRegistry.getIfAvailable();
        MonitorStreamService service = streamService.getIfAvailable();
        if (registry != null && service != null) {
            Gauge.builder("gateway4j.admin.monitor.sse.subscribers", service,
                            s -> (double) s.subscriberCount())
                    .description("Current /v1/monitor/stream SSE subscriber count")
                    .register(registry);
        }
        // 返回值无消费方——gauge 注册进 registry 即生效；bean 仅承载装配时机
        return new Object();
    }
}
