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
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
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
@Tag(name = "路由诊断与探测", description = "SCG 谓词/过滤器能力清单、定义串校验、遮蔽冲突检查与上游可达性探测")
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
    @Operation(
            summary = "查询 SCG 准入条件与过滤器能力清单",
            description = "返回网关引擎当前支持的全部 Spring Cloud Gateway 原生谓词（准入条件）与过滤器工厂清单，包含参数说明及不支持工厂的等价内置插件建议。"
    )
    @GetMapping("/scg-capabilities")
    public ApiResponse<Map<String, Object>> scgCapabilities() {
        return ApiResponse.success(scgDiagnoseService.capabilities());
    }

    /** 批量校验 SCG 定义串（逐条 OK/UNKNOWN/INVALID/UNSUPPORTED，顺序与入参一致）。 */
    @Operation(
            summary = "批量校验 SCG 谓词与过滤器定义串",
            description = "按顺序逐条校验传入的谓词与过滤器定义串语法及参数合法性，每条返回状态 `OK` / `UNKNOWN` / `INVALID` / `UNSUPPORTED` 及具体错误原因。",
            responses = {
                    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "返回逐条校验结果",
                            content = @Content(mediaType = "application/json", examples = @ExampleObject(value = """
                                    {
                                      "code": 0,
                                      "message": "success",
                                      "data": {
                                        "valid": true,
                                        "predicates": [{"definition": "Method=GET,POST", "status": "OK"}],
                                        "filters": [{"definition": "StripPrefix=1", "status": "OK"}]
                                      },
                                      "success": true
                                    }
                                    """)))
            }
    )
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
    @Operation(
            summary = "检查路由遮蔽冲突",
            description = "只读诊断指定路由（或未保存草稿参数）是否会被同环境中优先级更高、路径更宽泛的已发布路由遮蔽导致无法命中。返回 `warnings[]` 告警列表。"
    )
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

    @Schema(description = "SCG 定义串批量校验请求体")
    public record ScgValidateRequest(
            @Schema(description = "待校验的 SCG 谓词（准入条件）定义串列表", example = "[\"Method=GET,POST\",\"Header=X-Tenant,.*\"]") List<String> predicates,
            @Schema(description = "待校验的 SCG 过滤器定义串列表", example = "[\"StripPrefix=1\",\"AddRequestHeader=X-From,gw\"]") List<String> filters
    ) {}

    @Schema(description = "路由遮蔽冲突诊断请求体（route_id 与草稿字段可单独或组合传入）")
    public record ScgShadowCheckRequest(
            @Schema(description = "可选，已存在路由的 ID", example = "2133463966228357122") Long routeId,
            @Schema(description = "待检路径模式", example = "/api/users/**") String path,
            @Schema(description = "路由类型：DISPATCH 或 BACKEND", example = "BACKEND") String routeType,
            @Schema(description = "排序优先级（越小越优先）", example = "10") Integer order,
            @Schema(description = "环境标识（默认 default）", example = "default") String environment,
            @Schema(description = "可选，父级分发路由 ID（父级及其祖先不参与遮蔽判定）", example = "2133463966228357120") Long parentRouteId
    ) {}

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
     * 契约见 docs/reference/api-contract.md §21.1。</p>
     */
    @Operation(
            summary = "按需探测上游服务可达性",
            description = "对指定路由的 `upstream_url` 执行一次同步可达性探测（HEAD 优先、失败自动回退 GET，超时 5 秒）。只探测不写入 Redis 健康快照；上游不可达时仍返回 code=0，通过 `reachable=false` 与 `error` 说明原因。",
            responses = {
                    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "返回单次探测结果",
                            content = @Content(mediaType = "application/json", examples = @ExampleObject(value = """
                                    {
                                      "code": 0,
                                      "message": "success",
                                      "data": {
                                        "url": "http://user-service:8080",
                                        "reachable": true,
                                        "status_code": 200,
                                        "latency_ms": 14,
                                        "method": "HEAD",
                                        "checked_at": "2026-12-18T10:30:00+08:00",
                                        "error": null
                                      },
                                      "success": true
                                    }
                                    """)))
            }
    )
    @RateLimit(limit = 30, window = "1m", scope = "ip")
    @PostMapping("/{id}/upstream-probe")
    public ApiResponse<Map<String, Object>> upstreamProbe(
            @Parameter(description = "路由主键 ID", example = "2133463966228357122") @PathVariable Long id) {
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
