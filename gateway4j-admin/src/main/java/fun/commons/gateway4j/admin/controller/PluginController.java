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

    public PluginController(PluginService pluginService, BuiltinPluginTypeService builtinPluginTypeService,
                            PluginUploadService pluginUploadService) {
        this.pluginService = pluginService;
        this.builtinPluginTypeService = builtinPluginTypeService;
        this.pluginUploadService = pluginUploadService;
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

    /**
     * @deprecated UI 已迁 /v2 插件链全局泳道（取数走 {@code GET /v1/plugins/global-chain}，
     *             B2b 端点）。过渡实现：返回有共享段位置的 ENABLED 定义（按位置序），
     *             端点保留至 B3 把链视图 / 拓扑 / 模拟三个消费者换掉后移除。
     */
    @Deprecated
    @GetMapping("/global")
    public List<Plugin> listGlobalPlugins() {
        return pluginService.listGlobalPlugins();
    }

    @RateLimit(limit = 30, window = "1m", scope = "ip")
    @PutMapping("/global/sort")
    @Auditable(action = "SORT_GLOBAL_PLUGINS", targetType = "PLUGIN")
    public void sortGlobalPlugins(@RequestBody GlobalSortRequest request) {
        // S23-B4a：body 只认 plugin_ids（旧客户端多带的 plugin_phase 由 Jackson 忽略）
        pluginService.sortGlobalPlugins(request.pluginIds());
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

    public record ValidateConfigRequest(
            String pluginId,
            String config
    ) {}

    public record ValidateGroovyRequest(
            String scriptContent
    ) {}
}
