package fun.commons.gateway4j.admin.controller;

import fun.commons.framework4j.signature.annotation.RequiresSignature;
import fun.commons.framework4j.ratelimit.annotation.RateLimit;
import fun.commons.gateway4j.admin.service.ImportPackageGuard;
import fun.commons.gateway4j.admin.service.RoutePackage;
import fun.commons.gateway4j.admin.service.RouteService;
import fun.commons.gateway4j.admin.service.RouteTransferService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * 开放 API（三方系统直连）。使用 HMAC 签名认证（appKey/appSecret），
 * 供三方平台以编程方式管理路由，无需登录控制台。
 *
 * <p>S18-B3：写端点 {@code @RateLimit(scope="app")} 10/min——按框架现有 app 口径
 * （X-Access-Key 头分桶；三方调用方未带该头时落共享桶，仍是有效的滥用刹车）。
 * S18-B4：导入/预检与控制台共用 {@link ImportPackageGuard}（2MB 体积上限 /
 * FAIL_ON_UNKNOWN_PROPERTIES 严格解析 / 可选 X-Package-Signature 验签）。</p>
 */
@RestController
@RequestMapping("/v1/open")
@RequiresSignature
@Tag(name = "开放 API（HMAC 签名）", description = "面向三方系统的无登录态开放接口，采用 HMAC 签名鉴权")
public class OpenApiController {

    private final RouteTransferService routeTransferService;
    private final RouteService routeService;
    private final ImportPackageGuard importPackageGuard;

    public OpenApiController(RouteTransferService routeTransferService, RouteService routeService,
                             ImportPackageGuard importPackageGuard) {
        this.routeTransferService = routeTransferService;
        this.routeService = routeService;
        this.importPackageGuard = importPackageGuard == null
                ? new ImportPackageGuard("") : importPackageGuard;
    }

    @Operation(
            summary = "导出路由配置包（开放接口）",
            description = "导出指定或全部路由及其条件、插件绑定为 JSON 配置包，供三方 CI/CD 流水线备份或跨环境同步。"
    )
    @GetMapping("/routes/export")
    public RoutePackage exportRoutes(
            @Parameter(description = "可选，仅导出指定的路由 ID 列表", example = "2133463966228357122") @RequestParam(name = "route_ids", required = false) List<Long> routeIds,
            @Parameter(description = "可选，按路由状态筛选（DRAFT / PUBLISHED / OFFLINE）", example = "PUBLISHED") @RequestParam(required = false) String status) {
        return routeTransferService.exportRoutes(routeIds, status);
    }

    @Operation(
            summary = "导入路由配置包（开放接口）",
            description = "接收不超过 2MB 的严格 JSON 配置包并按策略（SKIP / OVERWRITE）导入。若服务端配置了包签名密钥，则必须携带 `X-Package-Signature` 请求头。"
    )
    @RateLimit(limit = 10, window = "1m", scope = "app")
    @PostMapping("/routes/import")
    public Map<String, Object> importRoutes(
            @RequestBody String rawBody,
            @Parameter(description = "可选，配置包内容的 HMAC-SHA256 签名") @RequestHeader(name = "X-Package-Signature", required = false) String packageSignature) {
        // S18-B4：与控制台同一道导入安全门（体积上限 → 验签 → 严格解析）
        importPackageGuard.checkSize(rawBody);
        importPackageGuard.verifySignature(rawBody, packageSignature);
        ImportPackageGuard.ParsedImportRequest request = importPackageGuard.parseImportRequest(rawBody);
        return routeTransferService.importRoutes(request.data(), request.strategy());
    }

    @Operation(
            summary = "预检路由导入包（开放接口）",
            description = "只做格式、名称冲突、循环引用与安全门校验，不落库、不触发网关配置重载。"
    )
    @RateLimit(limit = 10, window = "1m", scope = "app")
    @PostMapping("/routes/import/validate")
    public Map<String, Object> validateImport(
            @RequestBody String rawBody,
            @Parameter(description = "可选，配置包内容的 HMAC-SHA256 签名") @RequestHeader(name = "X-Package-Signature", required = false) String packageSignature) {
        importPackageGuard.checkSize(rawBody);
        importPackageGuard.verifySignature(rawBody, packageSignature);
        return routeTransferService.validateImport(importPackageGuard.parsePackage(rawBody));
    }

    @Operation(
            summary = "发布指定路由（开放接口）",
            description = "将 DRAFT 或 OFFLINE 状态的路由置为 PUBLISHED，并广播配置变更通知数据面热更新。"
    )
    @RateLimit(limit = 10, window = "1m", scope = "app")
    @PostMapping("/routes/{id}/publish")
    public Map<String, Object> publishRoute(
            @Parameter(description = "路由主键 ID", example = "2133463966228357122") @PathVariable Long id) {
        routeService.publishRoute(id);
        return Map.of("route_id", String.valueOf(id), "status", "PUBLISHED");
    }

    @Operation(
            summary = "下线指定路由（开放接口）",
            description = "将 PUBLISHED 状态的路由置为 OFFLINE，数据面热更新后不再匹配该路由。"
    )
    @RateLimit(limit = 10, window = "1m", scope = "app")
    @PostMapping("/routes/{id}/offline")
    public Map<String, Object> offlineRoute(
            @Parameter(description = "路由主键 ID", example = "2133463966228357122") @PathVariable Long id) {
        routeService.offlineRoute(id);
        return Map.of("route_id", String.valueOf(id), "status", "OFFLINE");
    }

    public record ImportRequest(RoutePackage data, String strategy) {}
}
