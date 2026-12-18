package fun.commons.gateway4j.admin.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import fun.commons.framework4j.accesstoken.annotation.RequiresToken;
import fun.commons.framework4j.api.ApiCode;
import fun.commons.framework4j.web.ApiException;
import fun.commons.framework4j.audit.annotation.Auditable;
import fun.commons.framework4j.ratelimit.annotation.RateLimit;
import fun.commons.framework4j.web.ApiResponse;
import fun.commons.gateway4j.admin.service.BuiltinPluginTypeService;
import fun.commons.gateway4j.admin.service.PluginService;
import fun.commons.gateway4j.admin.service.PluginUploadService;
import fun.commons.gateway4j.admin.service.SharedChainService;
import fun.commons.gateway4j.common.model.Plugin;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/v1/plugins")
@RequiresToken("BEARER")
@Tag(name = "插件管理", description = "内置/Groovy/JAR 插件定义管理、共享插件链编排、Schema 校验与数据面运行时状态")
public class PluginController {

    private final PluginService pluginService;
    private final BuiltinPluginTypeService builtinPluginTypeService;
    private final PluginUploadService pluginUploadService;
    /** S24-B2b：共享段位置服务（global-chain 五端点 + /global 两别名的实现）。 */
    private final SharedChainService sharedChainService;

    public PluginController(PluginService pluginService, BuiltinPluginTypeService builtinPluginTypeService,
                            PluginUploadService pluginUploadService, SharedChainService sharedChainService) {
        this.pluginService = pluginService;
        this.builtinPluginTypeService = builtinPluginTypeService;
        this.pluginUploadService = pluginUploadService;
        this.sharedChainService = sharedChainService;
    }

    /** 修复 D8：统一 ApiResponse 信封（data.records / data.total）；修复 D6：keyword 过滤生效。
     *  S23-B4a：plugin_phase 过滤参数删除——旧客户端带该 query 参数由 Spring 忽略（兼容）。
     *  S24-B2a：scope 过滤参数删除（作用域概念退场，旧客户端带该参数由 Spring 忽略）；
     *  新增 placement 过滤（SHARED / ROUTE / NONE，其它值 → 10100）。 */
    @Operation(
            summary = "分页查询插件列表",
            description = "按插件类型、挂载位置（SHARED 共享段 / ROUTE 路由段 / NONE 未挂载）、启停状态与关键词分页查询插件定义列表，每条附带 `in_shared_chain` 与 `route_count`。"
    )
    @GetMapping
    public ApiResponse<Page<Plugin>> listPlugins(
            @Parameter(description = "页码（从 1 开始）", example = "1") @RequestParam(defaultValue = "1") int page,
            @Parameter(description = "每页条数（最大 100）", example = "20") @RequestParam(name = "page_size", defaultValue = "20") int pageSize,
            @Parameter(description = "可选，插件类型过滤（BUILTIN / GROOVY / JAR / GROUP）", example = "BUILTIN") @RequestParam(name = "plugin_type", required = false) String pluginType,
            @Parameter(description = "可选，挂载位置过滤（SHARED / ROUTE / NONE）", example = "SHARED") @RequestParam(required = false) String placement,
            @Parameter(description = "可选，状态过滤（ENABLED / DISABLED）", example = "ENABLED") @RequestParam(required = false) String status,
            @Parameter(description = "可选，按名称/标识模糊搜索", example = "watermark") @RequestParam(required = false) String keyword) {
        // S24-B2a：placement 三态白名单（纯入参校验 → PARAM_ERROR 10100，与 PATCH 空更新同门）
        if (placement != null && !"SHARED".equals(placement) && !"ROUTE".equals(placement)
                && !"NONE".equals(placement)) {
            throw new ApiException(ApiCode.PARAM_ERROR,
                    "placement 仅支持 SHARED / ROUTE / NONE，实际: " + placement);
        }
        int safePageSize = Math.min(pageSize, 100); // S20-B3 AvoidReassigningParameters
        return ApiResponse.success(
                pluginService.listPlugins(page, safePageSize, pluginType, placement, status, keyword));
    }

    /** 插件详情（契约缺口修复：前端 plugins.ts getPlugin(id)，编辑页 Editor.vue 生产调用）。 */
    @Operation(
            summary = "查询插件详情",
            description = "返回插件定义完整信息，Groovy 插件额外附带 `script_content`，组合插件附带 `group_member_ids`，内置插件附带配置 Schema。"
    )
    @GetMapping("/{id}")
    public Map<String, Object> getPlugin(
            @Parameter(description = "插件主键 ID", example = "12") @PathVariable Long id) {
        return pluginService.getPluginDetail(id);
    }

    @Operation(
            summary = "创建插件定义",
            description = "新建一条插件定义记录（默认状态为 DISABLED，需再调用启用接口生效）。支持内置插件实例化、Groovy 脚本插件与插件组。"
    )
    @RateLimit(limit = 30, window = "1m", scope = "ip")
    @PostMapping
    @Auditable(action = "CREATE_PLUGIN", targetType = "PLUGIN")
    public Plugin createPlugin(@RequestBody PluginCreateRequest request) {
        // S23-B4a：plugin_phase 从请求体删除；S24-B2a：scope / sort_order 同删——
        // 旧客户端多带的 JSON 属性由 Jackson 默认忽略（兼容，Deprecated 不再落库）
        Plugin plugin = Plugin.builder()
                .pluginName(request.pluginName())
                .pluginId(request.pluginId())
                .pluginType(request.pluginType())
                .config(request.config() != null ? request.config() : "{}")
                .remark(request.remark())
                .build();
        return pluginService.createPlugin(plugin, request.groupMemberIds(), request.scriptContent());
    }

    @Operation(
            summary = "部分更新插件定义",
            description = "按 PATCH 局部更新语义仅修改请求体中显式传入的字段（`plugin_name`、`config`、`remark`、`script_content`），未传字段保持不变；若全部为空则返回 10100。"
    )
    @RateLimit(limit = 30, window = "1m", scope = "ip")
    @PatchMapping("/{id}")
    @Auditable(action = "UPDATE_PLUGIN", targetType = "PLUGIN", targetIdSpel = "#id")
    public Plugin updatePlugin(
            @Parameter(description = "插件主键 ID", example = "12") @PathVariable Long id,
            @RequestBody PluginUpdateRequest request) {
        Plugin plugin = new Plugin();
        plugin.setId(id);
        // S18-B7 部分更新语义：先抵消 Lombok @Builder.Default 在 new Plugin() 时注入的
        // 默认值（status=DISABLED / config="{}" / config_version=0）——MyBatis-Plus
        // updateById 的 null-skip 挡不住这些非 null 默认值，PATCH 只带 remark 会把
        // ENABLED 插件静默翻成 DISABLED。未携带的字段必须置 null（= 不写库），
        // 与 RouteController PATCH 同款手法。S24-B2a：scope / sort_order 已随列删除
        // （旧客户端只带这两个字段的 PATCH body → record 全 null → 下方 10100 拒收）。
        plugin.setStatus(null);
        plugin.setConfig(null);
        plugin.setConfigVersion(null);
        plugin.setPluginName(null);
        plugin.setRemark(null);
        if (request.pluginName() != null) plugin.setPluginName(request.pluginName());
        if (request.config() != null) plugin.setConfig(request.config());
        if (request.remark() != null) plugin.setRemark(request.remark());
        // S18-B7 打回：一个可更新字段都没带（含 camelCase body 撞全局 snake_case 契约
        // 不绑的场景）→ 10100 可读文案，零写库；不再把全 null 更新打库崩出 500/10001。
        // camelCase 不绑是正确的（全局 snake_case 是契约），不做隐式双绑。
        if (request.pluginName() == null && request.config() == null
                && request.remark() == null && request.scriptContent() == null) {
            throw new ApiException(ApiCode.PARAM_ERROR,
                    "PATCH 插件至少提供一个字段（plugin_name/config/remark/script_content；"
                            + "scope / sort_order 已随作用域模型退场，不再可改）");
        }
        // P2-1：script_content 非 null 时覆盖 gw_plugin_groovy（null = 本次不涉及脚本）
        pluginService.updatePlugin(plugin, request.scriptContent());
        return pluginService.getById(id);
    }

    @Operation(
            summary = "删除插件定义",
            description = "逻辑删除已停用且未被路由/共享段引用的插件定义。"
    )
    @RateLimit(limit = 30, window = "1m", scope = "ip")
    @DeleteMapping("/{id}")
    @Auditable(action = "DELETE_PLUGIN", targetType = "PLUGIN", targetIdSpel = "#id")
    public void deletePlugin(@Parameter(description = "插件主键 ID", example = "12") @PathVariable Long id) {
        pluginService.deletePlugin(id);
    }

    @Operation(
            summary = "启用插件",
            description = "将插件总开关置为 ENABLED，并通知网关数据面热加载使其在所有已绑定位置生效。"
    )
    @RateLimit(limit = 30, window = "1m", scope = "ip")
    @PostMapping("/{id}/enable")
    @Auditable(action = "ENABLE_PLUGIN", targetType = "PLUGIN", targetIdSpel = "#id")
    public Plugin enablePlugin(@Parameter(description = "插件主键 ID", example = "12") @PathVariable Long id) {
        return pluginService.enablePlugin(id);
    }

    @Operation(
            summary = "停用插件",
            description = "将插件总开关置为 DISABLED，数据面热更新后跳过该插件执行（保留其路由/共享段绑定关系）。"
    )
    @RateLimit(limit = 30, window = "1m", scope = "ip")
    @PostMapping("/{id}/disable")
    @Auditable(action = "DISABLE_PLUGIN", targetType = "PLUGIN", targetIdSpel = "#id")
    public Plugin disablePlugin(@Parameter(description = "插件主键 ID", example = "12") @PathVariable Long id) {
        return pluginService.disablePlugin(id);
    }

    // ------------------------------------------------------------------
    // S24-B2b：共享段（global-chain）五端点（契约 §16.7 线上契约表「共享段（新）」行）。
    // 写端点按 ADR-005 双钉限流：@RateLimit 注解（30/min/IP）+ yml path-patterns
    // （/v1/plugins/** 既有，WriteEndpointRateLimitCoverageTest 钉住）。
    // ------------------------------------------------------------------

    /** 共享段列表（含 DISABLED 定义，sort 升序；data = {chain: [item…]}）。 */
    @Operation(
            summary = "查询全局共享插件链",
            description = "返回挂载到全局共享段的全部插件位置列表（按 `sort_order` 升序排列，含处于 DISABLED 状态的插件定义）。"
    )
    @GetMapping("/global-chain")
    public ApiResponse<Map<String, Object>> listGlobalChain() {
        return ApiResponse.success(Map.of("chain", sharedChainService.listChain()));
    }

    /** 放置到共享段（段尾追加；已在共享段 → 10402，定义不存在 → 10608，配置非对象 → 10100）。 */
    @Operation(
            summary = "将插件添加到全局共享链",
            description = "将指定插件追加至全局共享段末尾，可传入 `binding_config` 覆盖默认配置；若已在共享段则返回 10402。"
    )
    @RateLimit(limit = 30, window = "1m", scope = "ip")
    @PostMapping("/global-chain")
    @Auditable(action = "PLACE_PLUGIN_SHARED", targetType = "PLUGIN", targetIdSpel = "#request.pluginId()")
    public ApiResponse<Map<String, Object>> placeGlobal(@RequestBody GlobalPlaceRequest request) {
        return ApiResponse.success(sharedChainService.placePlugin(request.pluginId(), request.bindingConfig()));
    }

    /** 更新共享段位置（位置覆盖配置 / 段内顺序；只动位置，不动定义）。 */
    @Operation(
            summary = "更新共享链中某插件的位置配置",
            description = "修改指定共享段绑定记录的覆盖配置 `binding_config` 或顺序 `sort_order`，不影响插件本体定义。"
    )
    @RateLimit(limit = 30, window = "1m", scope = "ip")
    @PutMapping("/global-chain/{bindingId}")
    @Auditable(action = "UPDATE_PLUGIN_PLACEMENT", targetType = "PLUGIN", targetIdSpel = "#bindingId")
    public ApiResponse<Map<String, Object>> updateGlobalPlacement(
            @Parameter(description = "共享段绑定记录 ID", example = "5") @PathVariable Long bindingId,
            @RequestBody GlobalPlacementUpdateRequest request) {
        return ApiResponse.success(
                sharedChainService.updatePosition(bindingId, request.bindingConfig(), request.sortOrder()));
    }

    /** 移出共享段（只删位置行，不动定义）。 */
    @Operation(
            summary = "从全局共享链移除插件",
            description = "删除指定共享段绑定位置（不删除插件本体定义）。"
    )
    @RateLimit(limit = 30, window = "1m", scope = "ip")
    @DeleteMapping("/global-chain/{bindingId}")
    @Auditable(action = "REMOVE_PLUGIN_PLACEMENT", targetType = "PLUGIN", targetIdSpel = "#bindingId")
    public ApiResponse<Void> removeGlobalPlacement(
            @Parameter(description = "共享段绑定记录 ID", example = "5") @PathVariable Long bindingId) {
        sharedChainService.removePosition(bindingId);
        return ApiResponse.success();
    }

    /** 共享段排序（binding_ids 全量提交，升序即执行序；空 → 10100）。 */
    @Operation(
            summary = "调整全局共享插件链执行顺序",
            description = "按提交的 `binding_ids` 数组顺序重排共享段插件执行优先级（靠前先执行）。"
    )
    @RateLimit(limit = 30, window = "1m", scope = "ip")
    @PutMapping("/global-chain/sort")
    @Auditable(action = "SORT_SHARED_CHAIN", targetType = "PLUGIN")
    public ApiResponse<Void> sortGlobalChain(@RequestBody SharedChainSortRequest request) {
        sharedChainService.sort(request.bindingIds());
        return ApiResponse.success();
    }

    /**
     * @deprecated S24-B2b：UI 已迁 /v2 插件链全局泳道（取数走
     *             {@code GET /v1/plugins/global-chain}）。别名兼容：返回
     *             {@code global-chain} 的 {@code chain} 数组——<b>裸列表，非信封</b>
     *             （HTTP body 即 JSON 数组，不经 ApiResponse 包装），项形状与
     *             {@code GET /v1/plugins/global-chain} 的 chain 项一致，含 DISABLED
     *             定义（旧口径的 {@code List<Plugin>} 已不再返回）。
     *             S24-B3：过渡取数 {@code PluginService} 的「共享段取 ENABLED 定义」
     *             读方法已删（本端点自 B2b 起就透传 SharedChainService#listChain，
     *             方法名随之改为 {@code listGlobalChainAlias} 以清掉旧名），端点路径
     *             {@code /global} 与 wire 不变，待前端 / 旧脚本迁移后移除。
     */
    @Operation(summary = "查询全局共享插件链（已废弃兼容别名）", description = "已废弃，请改用 `GET /v1/plugins/global-chain`。返回裸 JSON 数组。", deprecated = true)
    @Deprecated
    @GetMapping("/global")
    public List<Map<String, Object>> listGlobalChainAlias() {
        return sharedChainService.listChain();
    }

    /**
     * @deprecated S24-B2b：{@code PUT /v1/plugins/global-chain/sort}（按 binding_ids 排序）
     *             上位。别名兼容：按行主键找到共享段位置后重排（没有位置的 id 跳过）。
     */
    @Operation(summary = "调整全局插件顺序（已废弃兼容别名）", description = "已废弃，请改用 `PUT /v1/plugins/global-chain/sort`。", deprecated = true)
    @Deprecated
    @RateLimit(limit = 30, window = "1m", scope = "ip")
    @PutMapping("/global/sort")
    @Auditable(action = "SORT_GLOBAL_PLUGINS", targetType = "PLUGIN")
    public void sortGlobalPlugins(@RequestBody GlobalSortRequest request) {
        // S23-B4a：body 只认 plugin_ids（旧客户端多带的 plugin_phase 由 Jackson 忽略）
        sharedChainService.sortByPluginIds(request.pluginIds());
    }

    @Operation(
            summary = "查询内置插件类型清单",
            description = "返回网关内置支持的全部插件类型（如 dingtalk、watermark、jwt、rate-limit 等）及其执行阶段、图标与摘要信息。"
    )
    @GetMapping("/builtin-types")
    public List<Map<String, Object>> listBuiltinTypes() {
        return builtinPluginTypeService.listTypes();
    }

    @Operation(
            summary = "查询内置插件配置 Schema",
            description = "返回指定内置插件的 JSON Schema 定义（含字段类型、默认值、必填项与中文标题），用于前端动态表单渲染与校验。"
    )
    @GetMapping("/builtin-types/{pluginId}/schema")
    public Map<String, Object> getBuiltinSchema(
            @Parameter(description = "内置插件标识键（如 dingtalk / watermark / jwt）", example = "watermark") @PathVariable String pluginId) {
        return builtinPluginTypeService.getSchema(pluginId);
    }

    @Operation(
            summary = "校验内置插件配置 JSON",
            description = "按内置插件的 Schema 校验给定配置字符串是否合法，返回 `{valid: true/false, errors: [...]}`。"
    )
    @PostMapping("/validate-config")
    public Map<String, Object> validateConfig(@RequestBody ValidateConfigRequest request) {
        return builtinPluginTypeService.validateConfig(request.pluginId(), request.config());
    }

    @Operation(
            summary = "上传 JAR 扩展插件",
            description = "通过 multipart/form-data 上传自定义 SPI JAR 包并创建 JAR 类型插件定义。"
    )
    @PostMapping(value = "/upload-jar", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Auditable(action = "UPLOAD_JAR", targetType = "PLUGIN")
    @RateLimit(limit = 30, window = "1m", scope = "ip")
    public Plugin uploadJar(
            @Parameter(description = "插件 JAR 文件") @RequestPart("file") MultipartFile file,
            @Parameter(description = "插件展示名称", example = "自定义签名插件") @RequestParam("plugin_name") String pluginName,
            @Parameter(description = "插件唯一标识", example = "custom-sign") @RequestParam("plugin_id") String pluginId,
            @Parameter(description = "可选，默认配置 JSON 字符串", example = "{}") @RequestParam(value = "config", required = false) String config,
            @Parameter(description = "可选，备注说明") @RequestParam(value = "remark", required = false) String remark) {
        // S23-B4a：plugin_phase 表单参数删除；S24-B2a：scope 表单参数删除——
        // 旧客户端多带的 multipart 字段由 Spring 忽略（兼容）
        return pluginUploadService.uploadJar(file, pluginName, pluginId, config, remark);
    }

    @Operation(
            summary = "校验 Groovy 插件脚本语法",
            description = "在沙箱中编译检查 Groovy 脚本语法与安全白名单，返回校验结果与行号错误提示。"
    )
    @PostMapping("/validate-groovy")
    @RateLimit(limit = 30, window = "1m", scope = "ip")
    public Map<String, Object> validateGroovy(@RequestBody ValidateGroovyRequest request) {
        return pluginUploadService.validateGroovy(request.scriptContent());
    }

    @Schema(description = "创建插件请求体")
    public record PluginCreateRequest(
            @Schema(description = "插件展示名称", requiredMode = Schema.RequiredMode.REQUIRED, example = "安全水印插件") String pluginName,
            @Schema(description = "插件唯一标识键", requiredMode = Schema.RequiredMode.REQUIRED, example = "watermark") String pluginId,
            @Schema(description = "插件类型：BUILTIN / GROOVY / JAR / GROUP", requiredMode = Schema.RequiredMode.REQUIRED, example = "BUILTIN") String pluginType,
            @Schema(description = "默认配置 JSON 字符串", example = "{\"enabled\":true}") String config,
            @Schema(description = "备注说明", example = "用于内部管理系统防泄密") String remark,
            @Schema(description = "组合插件成员 ID 列表（仅 GROUP 类型）") List<Long> groupMemberIds,
            @Schema(description = "Groovy 脚本源码（仅 GROOVY 类型）") String scriptContent
    ) {}

    @Schema(description = "更新插件请求体（所有字段可选，至少传一项）")
    public record PluginUpdateRequest(
            @Schema(description = "插件展示名称", example = "安全水印插件") String pluginName,
            @Schema(description = "默认配置 JSON 字符串", example = "{\"enabled\":true,\"org\":\"Gateway4j\"}") String config,
            @Schema(description = "备注说明") String remark,
            @Schema(description = "Groovy 脚本源码（仅 GROOVY 类型）") String scriptContent
    ) {}

    @Schema(description = "全局插件排序请求体（已废弃）")
    public record GlobalSortRequest(
            @Schema(description = "按执行顺序排列的插件 ID 列表", example = "[1, 2, 3]") List<Long> pluginIds
    ) {}

    @Schema(description = "添加到全局共享链请求体")
    public record GlobalPlaceRequest(
            @Schema(description = "插件定义主键 ID", requiredMode = Schema.RequiredMode.REQUIRED, example = "12") Long pluginId,
            @Schema(description = "可选，共享段位置覆盖配置 JSON 字符串", example = "{}") String bindingConfig
    ) {}

    @Schema(description = "更新共享链位置请求体")
    public record GlobalPlacementUpdateRequest(
            @Schema(description = "可选，覆盖配置 JSON 字符串", example = "{\"enabled\":true}") String bindingConfig,
            @Schema(description = "可选，新执行顺序（越小越先执行）", example = "1") Integer sortOrder
    ) {}

    @Schema(description = "共享链排序请求体")
    public record SharedChainSortRequest(
            @Schema(description = "按目标执行顺序排列的 binding_id 列表", requiredMode = Schema.RequiredMode.REQUIRED, example = "[5, 8, 12]") List<Long> bindingIds
    ) {
        /** 访问器返回不可变副本（SpotBugs EI_EXPOSE_REP：请求 DTO，调用方改动不得回写）。 */
        @Override
        public List<Long> bindingIds() {
            return bindingIds == null ? null : List.copyOf(bindingIds);
        }
    }

    @Schema(description = "内置插件配置校验请求体")
    public record ValidateConfigRequest(
            @Schema(description = "内置插件标识键", requiredMode = Schema.RequiredMode.REQUIRED, example = "watermark") String pluginId,
            @Schema(description = "待校验的配置 JSON 字符串", requiredMode = Schema.RequiredMode.REQUIRED, example = "{\"enabled\":true}") String config
    ) {}

    @Schema(description = "Groovy 脚本语法校验请求体")
    public record ValidateGroovyRequest(
            @Schema(description = "Groovy 脚本源码", requiredMode = Schema.RequiredMode.REQUIRED) String scriptContent
    ) {}
}
