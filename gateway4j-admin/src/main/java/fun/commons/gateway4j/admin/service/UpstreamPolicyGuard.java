package fun.commons.gateway4j.admin.service;

import fun.commons.framework4j.api.ApiCode;
import fun.commons.framework4j.web.ApiException;
import fun.commons.gateway4j.common.security.OutboundAddressGuard;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * S18-B2 管理面写路径守卫：路由的 {@code upstream_url} 在<b>入库前</b>过
 * {@link OutboundAddressGuard} CIDR 黑名单（缺省 link-local + 云元数据段，私网/
 * 回环不拦）——命中 → 10100「目标地址被安全策略禁止（link-local/元数据地址）」。
 * 覆盖六条写路径：创建（{@code RouteService#createRouteWithBindings}）、批量
 * （{@code RouteBatchService}）、PATCH（{@code RouteService#updateRouteWithBindings}）、
 * 导入（{@code RouteTransferService#checkPackageStructure}）、发布
 * （{@code RouteService#publishRoute}——存量被污染路由发布即拒，写路径 + 发布闸双保险）、
 * 调试回放（{@code DebugReplayService} 对目标路由 upstream 再查一道）。下线路径
 * <b>刻意不拦</b>——把被污染路由下线是处置动作，不能被守卫挡住。
 */
@Service
public class UpstreamPolicyGuard {

    private final OutboundAddressGuard guard;

    @Autowired
    public UpstreamPolicyGuard(OutboundAddressGuard guard) {
        this.guard = guard == null ? new OutboundAddressGuard() : guard;
    }

    /** 测试/手工装配口径：缺省黑名单。 */
    public UpstreamPolicyGuard() {
        this(new OutboundAddressGuard());
    }

    /** 非空 upstream 命中黑名单 → 10100；null/blank 不拦（DISPATCH 无上游合法）。 */
    public void check(String upstreamUrl) {
        if (blocked(upstreamUrl)) {
            throw new ApiException(ApiCode.PARAM_ERROR,
                    "目标地址被安全策略禁止（link-local/元数据地址）: " + upstreamUrl.trim());
        }
    }

    /** 判定形态（发布预检/探测侧需要布尔结果时用）。 */
    public boolean blocked(String upstreamUrl) {
        return upstreamUrl != null && !upstreamUrl.isBlank() && guard.blocked(upstreamUrl.trim());
    }
}
