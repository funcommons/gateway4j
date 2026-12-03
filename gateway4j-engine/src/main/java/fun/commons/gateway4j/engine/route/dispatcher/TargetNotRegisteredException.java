package fun.commons.gateway4j.engine.route.dispatcher;

/**
 * S17-B2 分发解析期配置缺陷：条件已命中但其目标路由不可解析（草稿/未发布/不存在
 * ——不在数据面已发布路由表）。由 {@link RouteDispatcher#dispatch} 以错误信号发出，
 * {@code DispatchRoutingFilter} 捕获后渲染 502 + code=50202「分支目标未注册：{目标名}」
 * 信封（目标名由 filter 侧经 ConfigService 全量路由表解析，本异常只携带 id——
 * 草稿路由不在已发布 routeMap 里，dispatcher 无从得知名字）。
 *
 * <p>语义边界：只用于确定性（非 WEIGHT）条件路径——条件命中即操作者规则生效，
 * 目标缺失是配置缺陷，必须显式失败（不再静默 {@code continue} 到低优先级分支：
 * 流量落到操作者没有配置的分支会掩盖配置缺陷）。WEIGHT 加权通道按既有设计剔除
 * 不可解析候选（canary 指向草稿不应拖垮其余权重分支），不走本异常。</p>
 */
public class TargetNotRegisteredException extends RuntimeException {
    @java.io.Serial
    private static final long serialVersionUID = 1L;


    private final Long targetRouteId;

    public TargetNotRegisteredException(Long targetRouteId) {
        super("dispatch target route not registered: " + targetRouteId);
        this.targetRouteId = targetRouteId;
    }

    /** 不可解析的目标路由 id（可能不存在于任何路由表——行已被删）。 */
    public Long targetRouteId() {
        return targetRouteId;
    }
}
