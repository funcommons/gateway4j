package fun.commons.gateway4j.admin.controller;

import fun.commons.framework4j.api.ApiCode;
import fun.commons.framework4j.accesstoken.annotation.RequiresToken;
import fun.commons.framework4j.ratelimit.annotation.RateLimit;
import fun.commons.framework4j.web.ApiException;
import fun.commons.framework4j.web.ApiResponse;
import fun.commons.gateway4j.admin.service.RouteService;
import fun.commons.gateway4j.admin.service.ScgDiagnoseService;
import fun.commons.gateway4j.admin.service.ScgRouteDefinitionSupport;
import fun.commons.gateway4j.admin.service.ShadowCheckService;
import fun.commons.gateway4j.admin.service.UpstreamHealthProbe;
import fun.commons.gateway4j.common.constant.ErrorCode;
import fun.commons.gateway4j.common.exception.BusinessException;
import fun.commons.gateway4j.common.model.Route;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 路由诊断域端点（S20-B4 CP3 从 {@link RouteController} 按职责拆出）：
 * SCG 能力清单 / 定义串校验 / 遮蔽检查（S13-B3）与发布前检查按需探测上游
 * （S15-B3）——四者同属发布前检查卡消费的「只读诊断」面。URL 与方法签名
 * 一个不变（类共用 {@code @RequestMapping("/v1/routes")），每方法的
 * {@code @RateLimit} / 参数注解自原类原样搬入。
 */
@RestController
@RequestMapping("/v1/routes")
@RequiresToken("BEARER")
public class RouteDiagnosisController {

    private final RouteService routeService;
    /** S13-B3：SCG 能力清单/定义串校验（引擎支持类缺席时降级 degraded，不假装空数据）。 */
    private final ScgDiagnoseService scgDiagnoseService;
    /** S13-B3：遮蔽诊断（scg-shadow-check 与列表/详情 shadow_warnings 逻辑单源）。 */
    private final ShadowCheckService shadowCheckService;
    /** S15-B3：按需探测上游（upstream-probe 端点委托；与定时探测同源 probe 逻辑）。 */
    private final UpstreamHealthProbe upstreamHealthProbe;

    @Autowired
    public RouteDiagnosisController(RouteService routeService,
                                    ScgDiagnoseService scgDiagnoseService,
                                    ShadowCheckService shadowCheckService,
                                    UpstreamHealthProbe upstreamHealthProbe) {
        this.routeService = routeService;
        this.scgDiagnoseService = scgDiagnoseService;
        this.shadowCheckService = shadowCheckService;
        this.upstreamHealthProbe = upstreamHealthProbe;
    }

    // ==================== S13-B3：SCG 诊断能力（能力清单 / 定义串校验 / 遮蔽检查） ====================

    /**
     * SCG 能力清单：supported=true 名单取自引擎支持类，并上「SCG 自带但本仓不收」的
     * 工厂（supported=false + reason + alternative 指向本仓等价插件）。本 JVM 无 SCG
     * classpath 时 degraded=true（不假装空数据是事实）。
     */
    @GetMapping("/scg-capabilities")
    public ApiResponse<Map<String, Object>> scgCapabilities() {
        return ApiResponse.success(scgDiagnoseService.capabilities());
    }

    /** 批量校验 SCG 定义串（逐条 OK/UNKNOWN/INVALID/UNSUPPORTED，顺序与入参一致）。 */
    @PostMapping("/scg-validate")
    public ApiResponse<Map<String, Object>> scgValidate(
            @RequestBody ScgValidateRequest request) {
        return ApiResponse.success(scgDiagnoseService.validate(
                new ScgDiagnoseService.ValidateRequest(request.predicates(), request.filters())));
    }

    /**
     * 遮蔽检查：route_id（已存路由）与草稿字段（path/route_type/order/environment/
     * parent_route_id）可同时给，以库存路由为底、草稿字段覆盖对应值。
     * parent_route_id（可选）：未保存草稿若打算挂在某分发路由下，前端会带上——
     * 该分发路由及其祖先不参与遮蔽判定（子路由经父接住是设计，不是遮蔽）。
     * 只读诊断，不改仲裁行为。
     */
    @PostMapping("/scg-shadow-check")
    public ApiResponse<Map<String, Object>> scgShadowCheck(
            @RequestBody ScgShadowCheckRequest request) {
        List<Map<String, Object>> warnings = shadowCheckService.check(request.routeId(),
                request.path(), request.routeType(), request.order(), request.environment(),
                request.parentRouteId());
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("warnings", warnings);
        return ApiResponse.success(data);
    }

    /** scg-validate 入参。 */
    public record ScgValidateRequest(List<String> predicates, List<String> filters) {}

    /** scg-shadow-check 入参（route_id 与草稿字段二选一或组合；parent_route_id 见上）。 */
    public record ScgShadowCheckRequest(Long routeId, String path, String routeType,
                                        Integer order, String environment, Long parentRouteId) {}

    // ==================== S15-B3：发布前检查按需探测上游 ====================

    /**
     * 按需探测某路由的 {@code upstream_url}（发布前检查卡「上游可达性」行）：
     * 复用定时探测的 HEAD→GET 兜底与 5s 超时口径（{@link UpstreamHealthProbe#probe}），
     * 同步返回单次结果。<b>只探测不落任何状态</b>——不写 Redis 健康 HASH、不影响
     * /v1/monitor/routes/status 的定时探测快照（快照仍由定时探测独占）。
     *
     * <p><b>读语义 POST</b>（同 route-simulate / scg-shadow-check）：无状态变更 →
     * 不挂 {@code @Auditable}、无 Idempotency-Key 要求；鉴权走类级 {@code @RequiresToken}。
     * 错误：路由不存在 → 10601（ROUTE_NOT_FOUND）；无上游地址（分发根路由等 uri 空）→
     * 10100（{@code ApiCode.PARAM_ERROR}，配置不完整类错误，「该路由没有上游地址」）。
     * 探测本身不可达不是错误——信封层照常成功，reachable=false + error 带原因。
     * 契约见 docs/API_CONTRACT.md §21.1。</p>
     */
    @RateLimit(limit = 30, window = "1m", scope = "ip")
    @PostMapping("/{id}/upstream-probe")
    public ApiResponse<Map<String, Object>> upstreamProbe(@PathVariable Long id) {
        Route route = routeService.getById(id);
        if (route == null) {
            throw new BusinessException(ErrorCode.ROUTE_NOT_FOUND);
        }
        String url = route.getUpstreamUrl();
        if (url == null || url.isBlank()) {
            throw new ApiException(ApiCode.PARAM_ERROR, "该路由没有上游地址");
        }
        UpstreamHealthProbe.ProbeResult result = upstreamHealthProbe.probe(url);
        // LinkedHashMap：error/status_code 允许 null（Map.of 拒 null value）；键 snake_case 直给
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("url", url);
        data.put("reachable", result.reachable());
        data.put("status_code", result.statusCode());
        data.put("latency_ms", result.latencyMs());
        data.put("method", result.method());
        data.put("checked_at", result.checkedAt());
        data.put("error", result.error());
        return ApiResponse.success(data);
    }
}
