package fun.commons.gateway4j.admin.controller;

import fun.commons.framework4j.signature.annotation.RequiresSignature;
import fun.commons.framework4j.ratelimit.annotation.RateLimit;
import fun.commons.gateway4j.admin.service.ImportPackageGuard;
import fun.commons.gateway4j.admin.service.RoutePackage;
import fun.commons.gateway4j.admin.service.RouteService;
import fun.commons.gateway4j.admin.service.RouteTransferService;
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

    @GetMapping("/routes/export")
    public RoutePackage exportRoutes(@RequestParam(name = "route_ids", required = false) List<Long> routeIds,
                                     @RequestParam(required = false) String status) {
        return routeTransferService.exportRoutes(routeIds, status);
    }

    @RateLimit(limit = 10, window = "1m", scope = "app")
    @PostMapping("/routes/import")
    public Map<String, Object> importRoutes(
            @RequestBody String rawBody,
            @RequestHeader(name = "X-Package-Signature", required = false) String packageSignature) {
        // S18-B4：与控制台同一道导入安全门（体积上限 → 验签 → 严格解析）
        importPackageGuard.checkSize(rawBody);
        importPackageGuard.verifySignature(rawBody, packageSignature);
        ImportPackageGuard.ParsedImportRequest request = importPackageGuard.parseImportRequest(rawBody);
        return routeTransferService.importRoutes(request.data(), request.strategy());
    }

    @RateLimit(limit = 10, window = "1m", scope = "app")
    @PostMapping("/routes/import/validate")
    public Map<String, Object> validateImport(
            @RequestBody String rawBody,
            @RequestHeader(name = "X-Package-Signature", required = false) String packageSignature) {
        importPackageGuard.checkSize(rawBody);
        importPackageGuard.verifySignature(rawBody, packageSignature);
        return routeTransferService.validateImport(importPackageGuard.parsePackage(rawBody));
    }

    @RateLimit(limit = 10, window = "1m", scope = "app")
    @PostMapping("/routes/{id}/publish")
    public Map<String, Object> publishRoute(@PathVariable Long id) {
        routeService.publishRoute(id);
        return Map.of("route_id", String.valueOf(id), "status", "PUBLISHED");
    }

    @RateLimit(limit = 10, window = "1m", scope = "app")
    @PostMapping("/routes/{id}/offline")
    public Map<String, Object> offlineRoute(@PathVariable Long id) {
        routeService.offlineRoute(id);
        return Map.of("route_id", String.valueOf(id), "status", "OFFLINE");
    }

    public record ImportRequest(RoutePackage data, String strategy) {}
}
