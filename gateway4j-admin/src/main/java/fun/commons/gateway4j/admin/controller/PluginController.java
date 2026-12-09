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
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/v1/plugins")
@RequiresToken("BEARER")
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
    @GetMapping
    public ApiResponse<Page<Plugin>> listPlugins(@RequestParam(defaultValue = "1") int page,
                                                 @RequestParam(name = "page_size", defaultValue = "20") int pageSize,
                                                 @RequestParam(name = "plugin_type", required = false) String pluginType,
                                                 @RequestParam(required = false) String placement,
                                                 @RequestParam(required = false) String status,
                                                 @RequestParam(required = false) String keyword) {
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
    @GetMapping("/{id}")
    public Map<String, Object> getPlugin(@PathVariable Long id) {
        return pluginService.getPluginDetail(id);
    }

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

    @RateLimit(limit = 30, window = "1m", scope = "ip")
    @PatchMapping("/{id}")
    @Auditable(action = "UPDATE_PLUGIN", targetType = "PLUGIN", targetIdSpel = "#id")
    public Plugin updatePlugin(@PathVariable Long id, @RequestBody PluginUpdateRequest request) {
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

    @RateLimit(limit = 30, window = "1m", scope = "ip")
    @DeleteMapping("/{id}")
    @Auditable(action = "DELETE_PLUGIN", targetType = "PLUGIN", targetIdSpel = "#id")
    public void deletePlugin(@PathVariable Long id) {
        pluginService.deletePlugin(id);
    }

    @RateLimit(limit = 30, window = "1m", scope = "ip")
    @PostMapping("/{id}/enable")
    @Auditable(action = "ENABLE_PLUGIN", targetType = "PLUGIN", targetIdSpel = "#id")
    public Plugin enablePlugin(@PathVariable Long id) {
        return pluginService.enablePlugin(id);
    }

    @RateLimit(limit = 30, window = "1m", scope = "ip")
    @PostMapping("/{id}/disable")
    @Auditable(action = "DISABLE_PLUGIN", targetType = "PLUGIN", targetIdSpel = "#id")
    public Plugin disablePlugin(@PathVariable Long id) {
        return pluginService.disablePlugin(id);
    }

    // ------------------------------------------------------------------
    // S24-B2b：共享段（global-chain）五端点（契约 §16.7 线上契约表「共享段（新）」行）。
    // 写端点按 ADR-005 双钉限流：@RateLimit 注解（30/min/IP）+ yml path-patterns
    // （/v1/plugins/** 既有，WriteEndpointRateLimitCoverageTest 钉住）。
    // ------------------------------------------------------------------

    /** 共享段列表（含 DISABLED 定义，sort 升序；data = {chain: [item…]}）。 */
    @GetMapping("/global-chain")
    public ApiResponse<Map<String, Object>> listGlobalChain() {
        return ApiResponse.success(Map.of("chain", sharedChainService.listChain()));
    }

    /** 放置到共享段（段尾追加；已在共享段 → 10402，定义不存在 → 10608，配置非对象 → 10100）。 */
    @RateLimit(limit = 30, window = "1m", scope = "ip")
    @PostMapping("/global-chain")
    @Auditable(action = "PLACE_PLUGIN_SHARED", targetType = "PLUGIN", targetIdSpel = "#request.pluginId()")
    public ApiResponse<Map<String, Object>> placeGlobal(@RequestBody GlobalPlaceRequest request) {
        return ApiResponse.success(sharedChainService.placePlugin(request.pluginId(), request.bindingConfig()));
    }

    /** 更新共享段位置（位置覆盖配置 / 段内顺序；只动位置，不动定义）。 */
    @RateLimit(limit = 30, window = "1m", scope = "ip")
    @PutMapping("/global-chain/{bindingId}")
    @Auditable(action = "UPDATE_PLUGIN_PLACEMENT", targetType = "PLUGIN", targetIdSpel = "#bindingId")
    public ApiResponse<Map<String, Object>> updateGlobalPlacement(@PathVariable Long bindingId,
                                                                  @RequestBody GlobalPlacementUpdateRequest request) {
        return ApiResponse.success(
                sharedChainService.updatePosition(bindingId, request.bindingConfig(), request.sortOrder()));
    }

    /** 移出共享段（只删位置行，不动定义）。 */
    @RateLimit(limit = 30, window = "1m", scope = "ip")
    @DeleteMapping("/global-chain/{bindingId}")
    @Auditable(action = "REMOVE_PLUGIN_PLACEMENT", targetType = "PLUGIN", targetIdSpel = "#bindingId")
    public ApiResponse<Void> removeGlobalPlacement(@PathVariable Long bindingId) {
        sharedChainService.removePosition(bindingId);
        return ApiResponse.success();
    }

    /** 共享段排序（binding_ids 全量提交，升序即执行序；空 → 10100）。 */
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
    @Deprecated
    @GetMapping("/global")
    public List<Map<String, Object>> listGlobalChainAlias() {
        return sharedChainService.listChain();
    }

    /**
     * @deprecated S24-B2b：{@code PUT /v1/plugins/global-chain/sort}（按 binding_ids 排序）
     *             上位。别名兼容：按行主键找到共享段位置后重排（没有位置的 id 跳过）。
     */
    @Deprecated
    @RateLimit(limit = 30, window = "1m", scope = "ip")
    @PutMapping("/global/sort")
    @Auditable(action = "SORT_GLOBAL_PLUGINS", targetType = "PLUGIN")
    public void sortGlobalPlugins(@RequestBody GlobalSortRequest request) {
        // S23-B4a：body 只认 plugin_ids（旧客户端多带的 plugin_phase 由 Jackson 忽略）
        sharedChainService.sortByPluginIds(request.pluginIds());
    }

    @GetMapping("/builtin-types")
    public List<Map<String, Object>> listBuiltinTypes() {
        return builtinPluginTypeService.listTypes();
    }

    @GetMapping("/builtin-types/{pluginId}/schema")
    public Map<String, Object> getBuiltinSchema(@PathVariable String pluginId) {
        return builtinPluginTypeService.getSchema(pluginId);
    }

    @PostMapping("/validate-config")
    public Map<String, Object> validateConfig(@RequestBody ValidateConfigRequest request) {
        return builtinPluginTypeService.validateConfig(request.pluginId(), request.config());
    }

    @PostMapping(value = "/upload-jar", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Auditable(action = "UPLOAD_JAR", targetType = "PLUGIN")
    @RateLimit(limit = 30, window = "1m", scope = "ip")
    public Plugin uploadJar(@RequestPart("file") MultipartFile file,
                            @RequestParam("plugin_name") String pluginName,
                            @RequestParam("plugin_id") String pluginId,
                            @RequestParam(value = "config", required = false) String config,
                            @RequestParam(value = "remark", required = false) String remark) {
        // S23-B4a：plugin_phase 表单参数删除；S24-B2a：scope 表单参数删除——
        // 旧客户端多带的 multipart 字段由 Spring 忽略（兼容）
        return pluginUploadService.uploadJar(file, pluginName, pluginId, config, remark);
    }

    @PostMapping("/validate-groovy")
    @RateLimit(limit = 30, window = "1m", scope = "ip")
    public Map<String, Object> validateGroovy(@RequestBody ValidateGroovyRequest request) {
        return pluginUploadService.validateGroovy(request.scriptContent());
    }

    /** S24-B2a：scope / sort_order 从请求体删除（旧客户端多带的 JSON 属性由 Jackson 忽略）。 */
    public record PluginCreateRequest(
            String pluginName,
            String pluginId,
            String pluginType,
            String config,
            String remark,
            List<Long> groupMemberIds,
            String scriptContent
    ) {}

    /** S24-B2a：sort_order 从请求体删除（顺序只属于位置，走路由绑定 / 共享段排序端点）。 */
    public record PluginUpdateRequest(
            String pluginName,
            String config,
            String remark,
            String scriptContent
    ) {}

    /** S23-B4a：只留 plugin_ids（旧客户端的 plugin_phase 由 Jackson 忽略）。 */
    public record GlobalSortRequest(
            List<Long> pluginIds
    ) {}

    /** S24-B2b：共享段放置 body（binding_config 缺省 = 无覆盖，全用定义配置）。 */
    public record GlobalPlaceRequest(
            Long pluginId,
            String bindingConfig
    ) {}

    /** S24-B2b：共享段位置更新 body（两字段都可选，全缺 → 10100）。 */
    public record GlobalPlacementUpdateRequest(
            String bindingConfig,
            Integer sortOrder
    ) {}

    /** S24-B2b：共享段排序 body（binding_ids 全量提交，升序即执行序）。 */
    public record SharedChainSortRequest(List<Long> bindingIds) {
        /** 访问器返回不可变副本（SpotBugs EI_EXPOSE_REP：请求 DTO，调用方改动不得回写）。 */
        @Override
        public List<Long> bindingIds() {
            return bindingIds == null ? null : List.copyOf(bindingIds);
        }
    }

    public record ValidateConfigRequest(
            String pluginId,
            String config
    ) {}

    public record ValidateGroovyRequest(
            String scriptContent
    ) {}
}
