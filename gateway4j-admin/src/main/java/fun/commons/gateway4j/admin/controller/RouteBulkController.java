package fun.commons.gateway4j.admin.controller;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import fun.commons.framework4j.api.ApiCode;
import fun.commons.framework4j.accesstoken.annotation.RequiresToken;
import fun.commons.framework4j.accesstoken.context.TokenContext;
import fun.commons.framework4j.audit.annotation.Auditable;
import fun.commons.framework4j.ratelimit.annotation.RateLimit;
import fun.commons.framework4j.web.ApiException;
import fun.commons.framework4j.web.ApiResponse;
import fun.commons.gateway4j.admin.service.RouteBatchService;
import fun.commons.gateway4j.admin.service.RouteService;
import fun.commons.gateway4j.common.exception.BusinessException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * 路由批量域端点（S20-B4 CP3 从 {@link RouteController} 按职责拆出）：
 * 批量建路由（S12-7b，SCG {@code RouteDefinition} 1:1 形态，契约 §19.1）与
 * 批量发布/下线/删除（部分成功语义）。URL 与方法签名一个不变
 * （类共用 {@code @RequestMapping("/v1/routes")），每方法的
 * {@code @Auditable} / {@code @RateLimit} / 参数注解自原类原样搬入；
 * 请求/响应 record（{@code RouteController.Batch*} → {@code RouteBulkController.Batch*}）
 * 随方法同迁，{@link RouteBatchService} 的类型引用同步改本类。
 */
@RestController
@RequestMapping("/v1/routes")
@RequiresToken("BEARER")
@Tag(name = "路由批量操作", description = "SCG RouteDefinition 批量建路由，以及批量发布、下线与删除")
public class RouteBulkController {

    private final RouteService routeService;
    private final RouteBatchService routeBatchService;

    @Autowired
    public RouteBulkController(RouteService routeService, RouteBatchService routeBatchService) {
        this.routeService = routeService;
        this.routeBatchService = routeBatchService;
    }

    // ==================== S12-7b：批量建路由（SCG RouteDefinition 1:1 形态，契约 §19.1） ====================

    /**
     * 批量建路由：一次性落成 N 条 SCG {@code RouteDefinition} 1:1 路由
     * （{@code uri} + {@code predicates[]} + {@code filters[]} + {@code order} +
     * {@code metadata}），取代已删除的 K8s Ingress 形态端点
     * {@code POST /v1/routes/ingress}（S12-3 → S12-7b，避免双真相源）。
     *
     * <p>映射与校验口径见 {@link RouteBatchService}；整个请求一个事务，中途失败
     * 全量回滚；返回 {@code data.created[] = {route_id, route_name, uri, path,
     * predicates_count, filters_count}}。</p>
     */
    @Operation(
            summary = "批量创建 SCG 路由",
            description = "按 Spring Cloud Gateway RouteDefinition 1:1 形态一次性事务性创建多条后端路由（任意一条校验失败整体回滚）。`predicates` 中的 `Path=` 会自动抽取落入路由 `path` 字段。"
    )
    @RateLimit(limit = 30, window = "1m", scope = "ip")
    @PostMapping("/batch")
    @Auditable(action = "CREATE_ROUTES_BATCH", targetType = "ROUTE")
    public ApiResponse<BatchCreateResult> createRoutesBatch(
            @Valid @RequestBody BatchCreateRequest request) {
        return ApiResponse.success(routeBatchService.createBatch(request));
    }

    /** 批量发布（逐个执行单条逻辑：仅 DRAFT/OFFLINE 可发布），返回 {succeeded, failed}；
     * 请求体 change_description 透传至各路由发布快照（缺省 null）。 */
    @Operation(
            summary = "批量发布路由",
            description = "逐条发布指定 ID 列表中的路由（仅 DRAFT / OFFLINE 状态可发布），采用部分成功语义，返回 `succeeded[]` 与 `failed[]`。"
    )
    @PostMapping("/bulk-publish")
    @Auditable(action = "BULK_PUBLISH_ROUTES", targetType = "ROUTE")
    @RateLimit(limit = 30, window = "1m", scope = "ip")
    public Map<String, Object> bulkPublish(@RequestBody BulkIdsRequest request) {
        String actor = resolveActor();
        return bulkExecute(request.ids(),
                id -> routeService.publishRoute(id, request.changeDescription(), actor));
    }

    /** 从现有身份设施取登录名；无登录态时回落 system。 */
    private String resolveActor() {
        try {
            Object username = TokenContext.getClaim("username");
            return username != null && !String.valueOf(username).isBlank()
                    ? String.valueOf(username) : "system";
        } catch (Exception e) {
            return "system";
        }
    }

    /** 批量下线（仅 PUBLISHED 可下线）。 */
    @Operation(
            summary = "批量下线路由",
            description = "逐条下线指定 ID 列表中的路由（仅 PUBLISHED 状态可下线），返回 `succeeded[]` 与 `failed[]`。"
    )
    @PostMapping("/bulk-offline")
    @Auditable(action = "BULK_OFFLINE_ROUTES", targetType = "ROUTE")
    @RateLimit(limit = 30, window = "1m", scope = "ip")
    public Map<String, Object> bulkOffline(@RequestBody BulkIdsRequest request) {
        return bulkExecute(request.ids(), routeService::offlineRoute);
    }

    /** 批量删除（PUBLISHED 不可删、被引用不可删——同单条逻辑，失败记入 failed）。 */
    @Operation(
            summary = "批量删除路由",
            description = "逐条逻辑删除指定 ID 列表中的路由（已发布或仍被子路由/条件引用的路由会记入 `failed[]`）。"
    )
    @PostMapping("/bulk-delete")
    @Auditable(action = "BULK_DELETE_ROUTES", targetType = "ROUTE")
    @RateLimit(limit = 30, window = "1m", scope = "ip")
    public Map<String, Object> bulkDelete(@RequestBody BulkIdsRequest request) {
        return bulkExecute(request.ids(), routeService::deleteRoute);
    }

    /** 逐个执行既有单条逻辑，单条失败不影响其余（部分成功语义）。 */
    private Map<String, Object> bulkExecute(List<Long> ids, Consumer<Long> action) {
        if (ids == null || ids.isEmpty()) {
            // S20-B1 错误码卫生：纯入参校验落 PARAM_ERROR(10100)，不再借 CONFIG_SYNC_FAILED(10605)
            throw new ApiException(ApiCode.PARAM_ERROR, "ids 不能为空");
        }
        List<Map<String, Object>> succeeded = new ArrayList<>();
        List<Map<String, Object>> failed = new ArrayList<>();
        for (Long id : ids) {
            try {
                action.accept(id);
                Map<String, Object> ok = new LinkedHashMap<>();
                ok.put("id", id);
                succeeded.add(ok);
            } catch (BusinessException e) {
                Map<String, Object> bad = new LinkedHashMap<>();
                bad.put("id", id);
                bad.put("reason", e.getMessage() != null ? e.getMessage() : "操作失败");
                failed.add(bad);
            } catch (ApiException e) {
                // S20-B4 错误码卫生联动：服务层状态机/业务规则违反改抛 framework4j
                // ApiException（10402/10106/10100）——与 BusinessException 同为业务
                // 拒绝（信封 HTTP 200 失败体），reason 同样原样带出，不再落「操作失败」
                Map<String, Object> bad = new LinkedHashMap<>();
                bad.put("id", id);
                bad.put("reason", e.getMessage() != null ? e.getMessage() : "操作失败");
                failed.add(bad);
            } catch (Exception e) {
                Map<String, Object> bad = new LinkedHashMap<>();
                bad.put("id", id);
                bad.put("reason", "操作失败");
                failed.add(bad);
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("succeeded", succeeded);
        result.put("failed", failed);
        return result;
    }

    // ==================== S12-7b：批量建路由请求/响应（SCG RouteDefinition 1:1 形态，契约 §19.1） ====================

    /**
     * S12-7b 批量建路由请求体（SCG {@code RouteDefinition} 1:1 形态）。
     *
     * <p>顶层字段 {@code routes[]}（非空），每项 = 一条 SCG 路由定义。全部字段显式
     * {@code @JsonProperty} 钉死 JSON 名（不依赖全局 snake_case 策略开关）；未知字段
     * 忽略（旧 K8s 形态的 {@code rules[]} / {@code pathType} / 冗余 {@code upstream_url}
     * 等一律不认 —— 单一真相源 = {@code uri}）。</p>
     *
     * <p>S12-7b 前身为 S12-3 的 {@code IngressCreateRequest}（K8s Ingress 形态），
     * 已随本票删除。</p>
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    @Schema(description = "批量建路由请求体")
    public record BatchCreateRequest(
            @NotEmpty(message = "routes 不能为空（至少一条路由）")
            @Valid
            @Schema(description = "待创建的路由定义列表（至少 1 条）", requiredMode = Schema.RequiredMode.REQUIRED)
            @JsonProperty("routes") List<BatchRouteRequest> routes
    ) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    @Schema(description = "单条 SCG 路由定义")
    public record BatchRouteRequest(
            @NotBlank(message = "路由名称不能为空")
            @Pattern(regexp = "^[a-zA-Z0-9_]{2,50}$", message = "路由名称须为 2-50 位字母、数字或下划线")
            @Schema(description = "路由名称（2~50 位字母、数字或下划线）", requiredMode = Schema.RequiredMode.REQUIRED, example = "order_service")
            @JsonProperty("name") String name,
            @NotBlank(message = "上游地址不能为空")
            @Pattern(regexp = "^https?://\\S+$",
                    message = "上游地址须为 http:// 或 https:// 开头的完整上游地址（例：http://user-service:8080）")
            @Schema(description = "上游目标服务地址", requiredMode = Schema.RequiredMode.REQUIRED, example = "http://order-service:8080")
            @JsonProperty("uri") String uri,
            @Schema(description = "SCG 谓词定义列表（Path= 会自动抽取为路由路径）", example = "[\"Path=/api/orders/**\",\"Method=GET,POST\"]")
            @JsonProperty("predicates") List<String> predicates,
            @Schema(description = "SCG 过滤器定义列表", example = "[\"StripPrefix=1\"]")
            @JsonProperty("filters") List<String> filters,
            @Schema(description = "排序优先级（缺省 0，越小越优先）", example = "10")
            @JsonProperty("order") Integer order,
            @Schema(description = "扩展元数据 JSON 对象")
            @JsonProperty("metadata") JsonNode metadata,
            @Pattern(regexp = "^[a-z0-9_-]{1,20}$", message = "环境标识须为 1-20 位小写字母、数字、下划线或中划线")
            @Schema(description = "所属环境标识（默认 default）", example = "default")
            @JsonProperty("environment") String environment,
            @Size(max = 200, message = "备注最长 200 字符")
            @Schema(description = "备注说明", example = "订单服务接口")
            @JsonProperty("remark") String remark,
            @Size(max = 200, message = "标签最长 200 字符")
            @Schema(description = "逗号分隔的标签", example = "prod,order")
            @JsonProperty("tags") String tags
    ) {}

    @Schema(description = "批量建路由响应数据")
    public record BatchCreateResult(
            @Schema(description = "创建成功的路由摘要列表")
            @JsonProperty("created") List<BatchCreatedRoute> created
    ) {}

    @Schema(description = "单条批量创建结果")
    public record BatchCreatedRoute(
            @Schema(description = "新路由主键 ID", example = "2133463966228357200")
            @JsonProperty("route_id") Long routeId,
            @Schema(description = "路由名称", example = "order_service")
            @JsonProperty("route_name") String routeName,
            @Schema(description = "上游地址", example = "http://order-service:8080")
            @JsonProperty("uri") String uri,
            @Schema(description = "抽取的路径模式", example = "/api/orders/**")
            @JsonProperty("path") String path,
            @Schema(description = "落库谓词条数", example = "1")
            @JsonProperty("predicates_count") int predicatesCount,
            @Schema(description = "落库过滤器条数", example = "1")
            @JsonProperty("filters_count") int filtersCount
    ) {}

    @Schema(description = "批量操作请求体")
    public record BulkIdsRequest(
            @Schema(description = "待操作的路由 ID 列表", requiredMode = Schema.RequiredMode.REQUIRED, example = "[2133463966228357122]") List<Long> ids,
            @Schema(description = "可选，发布变更说明（仅批量发布时记录至审计日志）", example = "双十一前全量发布") String changeDescription
    ) {
        /** 旧单参构造（存量调用方兼容）。 */
        public BulkIdsRequest(List<Long> ids) {
            this(ids, null);
        }
    }
}
