package fun.commons.gateway4j.admin.controller;

import fun.commons.framework4j.accesstoken.annotation.RequiresToken;
import fun.commons.framework4j.audit.annotation.Auditable;
import fun.commons.framework4j.ratelimit.annotation.RateLimit;
import fun.commons.gateway4j.admin.service.ImportPackageGuard;
import fun.commons.gateway4j.admin.service.ImportSnapshotService;
import fun.commons.gateway4j.admin.service.RoutePackage;
import fun.commons.gateway4j.admin.service.RouteTransferService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * 路由传输域端点（S20-B4 CP3 从 {@link RouteController} 按职责拆出）：
 * 导出 / 导入 / 导入预检 / 导入快照 / 回滚。URL 与方法签名一个不变
 * （类共用 {@code @RequestMapping("/v1/routes")），每方法的
 * {@code @Auditable} / {@code @RateLimit} / 参数注解自原类原样搬入。
 *
 * <p>裸返回形态（导出包本体 / 导入结果 Map / 快照 Map）沿用既有 wire——
 * 信封例外见 {@code ApiResponseEnvelopeArchTest} ALLOWLIST（已按新类名重登记）。</p>
 */
@RestController
@RequestMapping("/v1/routes")
@RequiresToken("BEARER")
public class RouteTransferController {

    private final RouteTransferService routeTransferService;
    private final ImportSnapshotService importSnapshotService;
    /** S18-B4：导入包安全门（体积/严格解析/可选 HMAC 签名），@InjectMocks 桩容忍 null。 */
    private final ImportPackageGuard importPackageGuard;

    @Autowired
    public RouteTransferController(RouteTransferService routeTransferService,
                                   ImportSnapshotService importSnapshotService,
                                   ImportPackageGuard importPackageGuard) {
        this.routeTransferService = routeTransferService;
        this.importSnapshotService = importSnapshotService;
        this.importPackageGuard = importPackageGuard == null
                ? new ImportPackageGuard("") : importPackageGuard;
    }

    /** 旧 2 参构造（存量调用方兼容，安全门用缺省密钥实例）。 */
    public RouteTransferController(RouteTransferService routeTransferService,
                                   ImportSnapshotService importSnapshotService) {
        this(routeTransferService, importSnapshotService, null);
    }

    @GetMapping("/export")
    public RoutePackage exportRoutes(@RequestParam(name = "route_ids", required = false) java.util.List<Long> routeIds,
                                     @RequestParam(required = false) String status,
                                     @RequestParam(required = false) String environment) {
        return routeTransferService.exportRoutes(routeIds, status, environment);
    }

    @PostMapping("/import")
    @Auditable(action = "IMPORT_ROUTES", targetType = "ROUTE")
    @RateLimit(limit = 30, window = "1m", scope = "ip")
    public Map<String, Object> importRoutes(
            @RequestBody String rawBody,
            @RequestHeader(name = "X-Package-Signature", required = false) String packageSignature) {
        // S18-B4：体积上限 → 可选验签（配置了就强制）→ 严格解析（未知字段拒收）
        importPackageGuard.checkSize(rawBody);
        importPackageGuard.verifySignature(rawBody, packageSignature);
        ImportPackageGuard.ParsedImportRequest request = importPackageGuard.parseImportRequest(rawBody);
        return routeTransferService.importRoutes(request.data(), request.strategy(),
                request.targetEnvironment());
    }

    @PostMapping("/import/validate")
    @RateLimit(limit = 30, window = "1m", scope = "ip")
    public Map<String, Object> validateImport(
            @RequestBody String rawBody,
            @RequestParam(required = false) String environment,
            @RequestHeader(name = "X-Package-Signature", required = false) String packageSignature) {
        // S18-B4：与正式导入同一道安全门（体积/验签/严格解析）
        importPackageGuard.checkSize(rawBody);
        importPackageGuard.verifySignature(rawBody, packageSignature);
        return routeTransferService.validateImport(importPackageGuard.parsePackage(rawBody), environment);
    }

    // ==================== 阶段二 T2：导入快照与回滚 ====================

    /** 把当前全量路由（含 conditions/bindings/tags）序列化存档，返回 {snapshot_id, route_count}。 */
    @PostMapping("/import/snapshot")
    @Auditable(action = "CREATE_IMPORT_SNAPSHOT", targetType = "ROUTE")
    @RateLimit(limit = 30, window = "1m", scope = "ip")
    public Map<String, Object> createImportSnapshot() {
        return importSnapshotService.createSnapshot();
    }

    /**
     * 事务内清空当前路由数据并按快照恢复（S18-B5：dry_run=true 只读预览不写；
     * 真回滚必须 confirm_snapshot_id 等于快照 id）。2/min/IP——破坏性操作最低额度。
     */
    @PostMapping("/import/rollback")
    @Auditable(action = "ROLLBACK_IMPORT_SNAPSHOT", targetType = "ROUTE",
            targetIdSpel = "#request.snapshotId()")
    @RateLimit(limit = 2, window = "1m", scope = "ip")
    public Map<String, Object> rollbackImport(@RequestBody RollbackRequest request) {
        // S18-B5：dry_run 只读预览；真回滚由服务层强制 confirm_snapshot_id 等于快照 id
        if (Boolean.TRUE.equals(request.dryRun())) {
            return importSnapshotService.previewRollback(request.snapshotId());
        }
        return importSnapshotService.rollback(request.snapshotId(), request.confirmSnapshotId());
    }

    /** P2-2 多环境：target_environment 可选（缺省 default）；旧包（无 environment 字段）同样落 default。 */
    public record ImportRequest(RoutePackage data, String strategy, String targetEnvironment) {
        /** 旧两参构造（存量调用方兼容）。 */
        public ImportRequest(RoutePackage data, String strategy) {
            this(data, strategy, null);
        }
    }

    /** 阶段二 T2：回滚请求。 */
    /**
     * S18-B5 回滚安全：dry_run=true 只读预览（快照信息/当前计数/将删/将恢复/差异摘要，
     * 不写任何表、不发事件）；真回滚必须 confirm_snapshot_id 等于 snapshot_id，
     * 否则 10100「需确认快照 id」。端点限流 2/min/IP。
     */
    public record RollbackRequest(Long snapshotId, Boolean dryRun, String confirmSnapshotId) {
        /** 旧单参构造（存量调用方兼容：真回滚口径，confirm 未带 → 服务层拒收）。 */
        public RollbackRequest(Long snapshotId) {
            this(snapshotId, null, null);
        }
    }
}
