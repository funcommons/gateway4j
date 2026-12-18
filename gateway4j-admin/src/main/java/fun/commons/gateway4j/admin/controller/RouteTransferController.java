package fun.commons.gateway4j.admin.controller;

import fun.commons.framework4j.accesstoken.annotation.RequiresToken;
import fun.commons.framework4j.audit.annotation.Auditable;
import fun.commons.framework4j.ratelimit.annotation.RateLimit;
import fun.commons.gateway4j.admin.service.ImportPackageGuard;
import fun.commons.gateway4j.admin.service.ImportSnapshotService;
import fun.commons.gateway4j.admin.service.RoutePackage;
import fun.commons.gateway4j.admin.service.RouteTransferService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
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
@Tag(name = "路由导入导出与快照", description = "路由配置包导出、校验导入、快照存档与安全回滚")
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

    @Operation(
            summary = "导出路由配置包",
            description = "将路由及其分发条件、插件绑定、SCG 谓词/过滤器序列化为标准 JSON 配置包（RoutePackage），支持按 ID 列表、状态或环境筛选。"
    )
    @GetMapping("/export")
    public RoutePackage exportRoutes(
            @Parameter(description = "可选，仅导出指定的路由 ID 列表", example = "2133463966228357122") @RequestParam(name = "route_ids", required = false) java.util.List<Long> routeIds,
            @Parameter(description = "可选，按状态筛选（DRAFT / PUBLISHED / OFFLINE）", example = "PUBLISHED") @RequestParam(required = false) String status,
            @Parameter(description = "可选，按环境筛选", example = "default") @RequestParam(required = false) String environment) {
        return routeTransferService.exportRoutes(routeIds, status, environment);
    }

    @Operation(
            summary = "导入路由配置包",
            description = "解析并导入路由配置包（大小上限 2MB，严格拒绝未知字段）。请求体包含 `data`（导出包对象）、`strategy`（SKIP / OVERWRITE）与可选 `target_environment`。"
    )
    @PostMapping("/import")
    @Auditable(action = "IMPORT_ROUTES", targetType = "ROUTE")
    @RateLimit(limit = 30, window = "1m", scope = "ip")
    public Map<String, Object> importRoutes(
            @RequestBody String rawBody,
            @Parameter(description = "可选，配置包内容的 HMAC-SHA256 签名") @RequestHeader(name = "X-Package-Signature", required = false) String packageSignature) {
        // S18-B4：体积上限 → 可选验签（配置了就强制）→ 严格解析（未知字段拒收）
        importPackageGuard.checkSize(rawBody);
        importPackageGuard.verifySignature(rawBody, packageSignature);
        ImportPackageGuard.ParsedImportRequest request = importPackageGuard.parseImportRequest(rawBody);
        return routeTransferService.importRoutes(request.data(), request.strategy(),
                request.targetEnvironment());
    }

    @Operation(
            summary = "预检路由配置包",
            description = "在正式导入前执行只读预检，返回新增/冲突/告警清单，不写入数据库。"
    )
    @PostMapping("/import/validate")
    @RateLimit(limit = 30, window = "1m", scope = "ip")
    public Map<String, Object> validateImport(
            @RequestBody String rawBody,
            @Parameter(description = "可选，目标环境标识", example = "default") @RequestParam(required = false) String environment,
            @Parameter(description = "可选，配置包签名") @RequestHeader(name = "X-Package-Signature", required = false) String packageSignature) {
        // S18-B4：与正式导入同一道安全门（体积/验签/严格解析）
        importPackageGuard.checkSize(rawBody);
        importPackageGuard.verifySignature(rawBody, packageSignature);
        return routeTransferService.validateImport(importPackageGuard.parsePackage(rawBody), environment);
    }

    // ==================== 阶段二 T2：导入快照与回滚 ====================

    /** 把当前全量路由（含 conditions/bindings/tags）序列化存档，返回 {snapshot_id, route_count}。 */
    @Operation(
            summary = "创建当前路由全量快照",
            description = "在批量导入或重大变更前，将当前全部路由（含条件、绑定、标签）持久化为可回滚快照，返回 `snapshot_id` 与 `route_count`。"
    )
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
    @Operation(
            summary = "按快照预览或回滚路由配置",
            description = "当 `dry_run=true` 时仅执行只读差异预览；当执行真实回滚时，必须携带与 `snapshot_id` 一致的 `confirm_snapshot_id` 二次确认，在事务内恢复全部路由配置。"
    )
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
    @Schema(description = "快照回滚请求体")
    public record RollbackRequest(
            @Schema(description = "目标快照 ID", requiredMode = Schema.RequiredMode.REQUIRED, example = "1001") Long snapshotId,
            @Schema(description = "是否只读演练预览（true 仅返回差异，false 执行真实回滚）", example = "true") Boolean dryRun,
            @Schema(description = "二次确认快照 ID（真实回滚时必填，须等于 snapshot_id 的字符串形式）", example = "1001") String confirmSnapshotId
    ) {
        /** 旧单参构造（存量调用方兼容：真回滚口径，confirm 未带 → 服务层拒收）。 */
        public RollbackRequest(Long snapshotId) {
            this(snapshotId, null, null);
        }
    }
}
