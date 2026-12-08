package fun.commons.gateway4j.admin.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import fun.commons.framework4j.api.ApiCode;
import fun.commons.framework4j.web.ApiException;
import fun.commons.gateway4j.common.mapper.PluginMapper;
import fun.commons.gateway4j.admin.mapper.PluginGroupItemMapper;
import fun.commons.gateway4j.admin.mapper.PluginGroovyMapper;
import fun.commons.gateway4j.common.mapper.RoutePluginBindingMapper;
import fun.commons.gateway4j.common.exception.BusinessException;
import fun.commons.gateway4j.common.constant.ErrorCode;
import fun.commons.gateway4j.common.model.Plugin;
import fun.commons.gateway4j.common.model.PluginGroupItem;
import fun.commons.gateway4j.common.model.PluginGroovy;
import fun.commons.gateway4j.common.model.RoutePluginBinding;
import fun.commons.gateway4j.engine.config.event.ConfigChangeEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Service
public class PluginService extends ServiceImpl<PluginMapper, Plugin> {

    private final PluginGroupItemMapper groupItemMapper;
    private final PluginGroovyMapper groovyMapper;
    private final RoutePluginBindingMapper bindingMapper;
    private final ApplicationEventPublisher eventPublisher;

    public PluginService(PluginGroupItemMapper groupItemMapper,
                         PluginGroovyMapper groovyMapper,
                         RoutePluginBindingMapper bindingMapper,
                         ApplicationEventPublisher eventPublisher) {
        this.groupItemMapper = groupItemMapper;
        this.groovyMapper = groovyMapper;
        this.bindingMapper = bindingMapper;
        this.eventPublisher = eventPublisher;
    }

    /**
     * S24-B2a：定义写操作的配置事件类型固定 {@code PLUGIN}——行 = 定义后不再有
     * 「GLOBAL 行」分支；位置事件（changedType=global-plugin，共享段写端点广播）
     * 由 B2b 的 global-chain 端点接线。
     */
    private void publishPluginChange(Long pluginId, Long version, String changeType) {
        eventPublisher.publishEvent(new ConfigChangeEvent(this, "PLUGIN", pluginId, version, changeType));
    }

    /**
     * 定义分页列表（S24-B2a，契约 §16.7 线上契约表第一行）：行 = 定义——无 scope /
     * sort_order 概念，新增 placement 过滤（SHARED / ROUTE / NONE，基于绑定表 EXISTS /
     * NOT EXISTS 子查询），默认按 id 升序；查完一页后<b>一条</b>分组查询填充本页的
     * inSharedChain / routeCount（禁 N+1）。placement 的三态白名单校验在 Controller。
     */
    public Page<Plugin> listPlugins(int page, int pageSize, String pluginType,
                                     String placement, String status, String keyword) {
        // P3-j 分页口径统一：尊重请求 pageSize，钳 [1,100]（下限防 0/负数，上限与
        // AuditLogService.MAX_PAGE_SIZE 同源；此前仅 Controller 钳上限，0/负数直达 MP 分页）。
        // S20-B3 AvoidReassigningParameters：钳制走局部变量
        int safePageSize = Math.max(1, Math.min(pageSize, AuditLogService.MAX_PAGE_SIZE));
        LambdaQueryWrapper<Plugin> wrapper = new LambdaQueryWrapper<>();
        if (pluginType != null) {
            wrapper.eq(Plugin::getPluginType, pluginType);
        }
        // S24-B2a：placement 三态 = 绑定表活位置的 EXISTS / NOT EXISTS（静态子查询串，
        // 外层引用 gw_plugin.id 做关联；placement 非空时必为三态之一，无注入面）
        if ("SHARED".equals(placement)) {
            wrapper.exists("SELECT 1 FROM gw_route_plugin_binding bp"
                    + " WHERE bp.plugin_id = gw_plugin.id AND bp.route_id IS NULL AND bp.is_deleted = 0");
        } else if ("ROUTE".equals(placement)) {
            wrapper.exists("SELECT 1 FROM gw_route_plugin_binding bp"
                    + " WHERE bp.plugin_id = gw_plugin.id AND bp.route_id IS NOT NULL AND bp.is_deleted = 0");
        } else if ("NONE".equals(placement)) {
            wrapper.notExists("(SELECT 1 FROM gw_route_plugin_binding bp"
                    + " WHERE bp.plugin_id = gw_plugin.id AND bp.route_id IS NULL AND bp.is_deleted = 0"
                    + " UNION ALL SELECT 1 FROM gw_route_plugin_binding bp2"
                    + " WHERE bp2.plugin_id = gw_plugin.id AND bp2.route_id IS NOT NULL AND bp2.is_deleted = 0)");
        }
        if (status != null) {
            wrapper.eq(Plugin::getStatus, status);
        }
        // 修复 D6：keyword 模糊匹配插件名称 / 插件标识
        if (keyword != null && !keyword.isEmpty()) {
            wrapper.and(w -> w.like(Plugin::getPluginName, keyword)
                    .or().like(Plugin::getPluginId, keyword));
        }
        wrapper.orderByAsc(Plugin::getId);
        Page<Plugin> result = page(new Page<>(page, safePageSize), wrapper);
        if (result != null) {
            fillPlacement(result.getRecords());
        }
        return result;
    }

    /**
     * S24 派生位置字段填充：对<b>本页</b>定义做一条绑定表分组查询（@TableLogic 自动
     * 追加 is_deleted=0），内存聚合出 in_shared_chain / route_count——禁 N+1。
     */
    private void fillPlacement(List<Plugin> rows) {
        if (rows == null || rows.isEmpty()) {
            return;
        }
        List<Long> ids = rows.stream().map(Plugin::getId).filter(java.util.Objects::nonNull).toList();
        if (ids.isEmpty()) {
            return;
        }
        List<RoutePluginBinding> positions = bindingMapper.selectList(new LambdaQueryWrapper<RoutePluginBinding>()
                .in(RoutePluginBinding::getPluginId, ids));
        Map<Long, Boolean> sharedByPlugin = new LinkedHashMap<>();
        Map<Long, Integer> routeCountByPlugin = new LinkedHashMap<>();
        for (RoutePluginBinding b : positions) {
            if (b.getPluginId() == null) {
                continue;
            }
            boolean shared = b.getRouteId() == null;
            sharedByPlugin.merge(b.getPluginId(), shared, Boolean::logicalOr);
            if (!shared) {
                routeCountByPlugin.merge(b.getPluginId(), 1, Integer::sum);
            }
        }
        for (Plugin row : rows) {
            row.setInSharedChain(sharedByPlugin.getOrDefault(row.getId(), Boolean.FALSE));
            row.setRouteCount(routeCountByPlugin.getOrDefault(row.getId(), 0));
        }
    }

    /**
     * 共享段位置的 ENABLED 定义（S24-B2a <b>过渡实现</b>，链视图 / 拓扑 / 模拟三个
     * 消费者由 B3 换掉；Deprecated 端点 {@code GET /v1/plugins/global} 与它们的取数
     * 在本票保证编译且语义不劣化）：有共享段位置（route_id IS NULL 活绑定）的定义行，
     * 按位置 sort_order 升序、绑定 id 升序（执行的外→内序）。
     */
    public List<Plugin> listGlobalPlugins() {
        List<RoutePluginBinding> positions = bindingMapper.selectList(new LambdaQueryWrapper<RoutePluginBinding>()
                .isNull(RoutePluginBinding::getRouteId)
                .orderByAsc(RoutePluginBinding::getSortOrder)
                .orderByAsc(RoutePluginBinding::getId));
        if (positions.isEmpty()) {
            return List.of();
        }
        List<Long> ids = positions.stream()
                .map(RoutePluginBinding::getPluginId)
                .filter(java.util.Objects::nonNull)
                .distinct()
                .toList();
        Map<Long, Plugin> byId = ids.isEmpty() ? Map.of()
                : listByIds(ids).stream().collect(Collectors.toMap(Plugin::getId, p -> p, (a, b) -> a));
        List<Plugin> result = new ArrayList<>(positions.size());
        for (RoutePluginBinding position : positions) {
            Plugin row = byId.get(position.getPluginId());
            if (row != null && "ENABLED".equals(row.getStatus())) {
                result.add(row);
            }
        }
        return result;
    }

    /**
     * 插件详情（修复契约缺口：前端 getPlugin(id) 插件编辑页生产调用）。
     * 除 gw_plugin 字段外，附加编辑页需要的扩展数据：
     * GROOVY → script_content（gw_plugin_groovy）；GROUP → group_member_ids（gw_plugin_group_item）。
     * S24-B2a：无 scope / sort_order，新增派生位置字段 in_shared_chain / route_count
     * （一条绑定表查询填充）。键为 snake_case，与全局 Jackson 序列化形态一致。
     */
    public Map<String, Object> getPluginDetail(Long pluginId) {
        Plugin plugin = getById(pluginId);
        if (plugin == null) {
            throw new BusinessException(ErrorCode.PLUGIN_NOT_FOUND);
        }
        fillPlacement(List.of(plugin));
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("id", String.valueOf(plugin.getId()));
        detail.put("plugin_name", plugin.getPluginName());
        detail.put("plugin_id", plugin.getPluginId());
        detail.put("plugin_type", plugin.getPluginType());
        detail.put("status", plugin.getStatus());
        detail.put("config", plugin.getConfig());
        detail.put("remark", plugin.getRemark());
        detail.put("config_version", plugin.getConfigVersion() != null
                ? String.valueOf(plugin.getConfigVersion()) : "0");
        detail.put("in_shared_chain", Boolean.TRUE.equals(plugin.getInSharedChain()));
        detail.put("route_count", plugin.getRouteCount() != null ? plugin.getRouteCount() : 0);
        if ("GROOVY".equals(plugin.getPluginType())) {
            PluginGroovy groovy = groovyMapper.selectOne(new LambdaQueryWrapper<PluginGroovy>()
                    .eq(PluginGroovy::getPluginId, pluginId));
            detail.put("script_content", groovy != null ? groovy.getScriptContent() : "");
        }
        if ("GROUP".equals(plugin.getPluginType())) {
            List<Long> memberIds = new ArrayList<>();
            for (PluginGroupItem item : groupItemMapper.selectList(new LambdaQueryWrapper<PluginGroupItem>()
                    .eq(PluginGroupItem::getGroupPluginId, pluginId)
                    .orderByAsc(PluginGroupItem::getSortOrder))) {
                memberIds.add(item.getMemberPluginId());
            }
            detail.put("group_member_ids", memberIds);
        }
        return detail;
    }

    /**
     * 创建插件（P2-1 落库修复：GROOVY 类型的 script_content 落 gw_plugin_groovy）。
     * 此前签名收了 scriptContent 但函数体只处理 GROUP 成员，Groovy 脚本从未持久化，
     * 重启/重新打开编辑页即丢脚本（数据丢失级缺陷）。
     */
    @Transactional
    public Plugin createPlugin(Plugin plugin, List<Long> groupMemberIds, String scriptContent) {
        validateCreateFields(plugin, groupMemberIds, scriptContent);
        validatePluginIdUnique(plugin.getPluginId(), null);
        save(plugin);
        if ("GROOVY".equals(plugin.getPluginType())) {
            upsertGroovyScript(plugin.getId(), scriptContent);
        }
        if ("GROUP".equals(plugin.getPluginType()) && groupMemberIds != null) {
            int order = 0;
            for (Long memberId : groupMemberIds) {
                PluginGroupItem item = PluginGroupItem.builder()
                        .groupPluginId(plugin.getId())
                        .memberPluginId(memberId)
                        .sortOrder(order)
                        .build();
                order++;
                groupItemMapper.insert(item);
            }
        }
        publishPluginChange(plugin.getId(), plugin.getConfigVersion(), "CREATE");
        return plugin;
    }

    /** 兼容旧签名（不更新脚本内容，仅更新 gw_plugin 主行）。 */
    @Transactional
    public void updatePlugin(Plugin plugin) {
        updatePlugin(plugin, null);
    }

    /**
     * 更新插件（P2-1：scriptContent 非 null 时覆盖 gw_plugin_groovy.script_content；
     * null 表示本次不涉及脚本（PATCH 语义），保留原脚本不清空）。
     */
    @Transactional
    public void updatePlugin(Plugin plugin, String scriptContent) {
        Plugin existing = getById(plugin.getId());
        if (existing == null) {
            throw new BusinessException(ErrorCode.PLUGIN_NOT_FOUND);
        }
        if (plugin.getPluginId() != null && !plugin.getPluginId().equals(existing.getPluginId())) {
            validatePluginIdUnique(plugin.getPluginId(), plugin.getId());
        }
        updateById(plugin);
        boolean targetsGroovy = "GROOVY".equals(existing.getPluginType())
                || "GROOVY".equals(plugin.getPluginType());
        if (targetsGroovy && scriptContent != null) {
            upsertGroovyScript(plugin.getId(), scriptContent);
        }
        publishPluginChange(plugin.getId(), existing.getConfigVersion(), "UPDATE");
    }

    @Transactional
    public void deletePlugin(Long pluginId) {
        Plugin existing = getById(pluginId);
        if (existing == null) {
            throw new BusinessException(ErrorCode.PLUGIN_NOT_FOUND);
        }
        if ("BUILTIN".equals(existing.getPluginType())) {
            // S20-B4 错误码卫生：内置插件不可删除 = 业务规则 → BUSINESS_RULE_ERROR(10106)
            // （RbacService「内置角色不可删除」同款口径），不再借 CONFIG_SYNC_FAILED(10605)
            throw new ApiException(ApiCode.BUSINESS_RULE_ERROR, "内置插件不可删除");
        }
        if ("ENABLED".equals(existing.getStatus())) {
            // S20-B4：状态机违反 → STATE_CONFLICT(10402)，不再借 CONFIG_SYNC_FAILED(10605)
            throw new ApiException(ApiCode.STATE_CONFLICT, "启用中的插件不可删除，请先禁用");
        }
        getBaseMapper().deleteById(pluginId);
        groupItemMapper.delete(new LambdaQueryWrapper<PluginGroupItem>()
                .eq(PluginGroupItem::getGroupPluginId, pluginId));
        // P2-1：脚本行同步清理（gw_plugin_groovy 逻辑删除，避免孤儿脚本残留）
        groovyMapper.delete(new LambdaQueryWrapper<PluginGroovy>()
                .eq(PluginGroovy::getPluginId, pluginId));
        bindingMapper.delete(new LambdaQueryWrapper<RoutePluginBinding>()
                .eq(RoutePluginBinding::getPluginId, pluginId));
        publishPluginChange(pluginId, existing.getConfigVersion(), "DELETE");
    }

    @Transactional
    public Plugin enablePlugin(Long pluginId) {
        Plugin plugin = getById(pluginId);
        if (plugin == null) {
            throw new BusinessException(ErrorCode.PLUGIN_NOT_FOUND);
        }
        if ("ENABLED".equals(plugin.getStatus())) {
            // S20-B4：已处目标状态 = 状态冲突 → STATE_CONFLICT(10402)
            throw new ApiException(ApiCode.STATE_CONFLICT, "插件已处于启用状态");
        }
        plugin.setStatus("ENABLED");
        updateById(plugin);
        publishPluginChange(pluginId, plugin.getConfigVersion(), "ENABLE");
        return plugin;
    }

    @Transactional
    public Plugin disablePlugin(Long pluginId) {
        Plugin plugin = getById(pluginId);
        if (plugin == null) {
            throw new BusinessException(ErrorCode.PLUGIN_NOT_FOUND);
        }
        if ("DISABLED".equals(plugin.getStatus())) {
            // S20-B4：已处目标状态 = 状态冲突 → STATE_CONFLICT(10402)
            throw new ApiException(ApiCode.STATE_CONFLICT, "插件已处于禁用状态");
        }
        plugin.setStatus("DISABLED");
        updateById(plugin);
        publishPluginChange(pluginId, plugin.getConfigVersion(), "DISABLE");
        return plugin;
    }

    /**
     * 共享段排序（S24-B2a <b>过渡实现</b>，Deprecated 端点 {@code PUT /v1/plugins/global/sort}，
     * B2b 换 {@code PUT /v1/plugins/global-chain/sort} 后退役）：按行主键找到该定义的
     * 共享段位置（route_id IS NULL 活绑定），按给定顺序重排位置 sort_order；
     * 没有共享段位置的 id 跳过。
     */
    @Transactional
    public void sortGlobalPlugins(List<Long> pluginIds) {
        if (pluginIds == null || pluginIds.isEmpty()) {
            // S20-B1 错误码卫生：纯入参校验落 PARAM_ERROR(10100)，与 sortBindings 同口径
            //（去 plugin_phase 必填校验后，缺 plugin_ids 的旧形态 body 不再 NPE 成 500）
            throw new ApiException(ApiCode.PARAM_ERROR, "plugin_ids 不能为空");
        }
        int order = 0;
        for (Long id : pluginIds) {
            if (id == null) {
                continue;
            }
            RoutePluginBinding position = bindingMapper.selectOne(new LambdaQueryWrapper<RoutePluginBinding>()
                    .eq(RoutePluginBinding::getPluginId, id)
                    .isNull(RoutePluginBinding::getRouteId)
                    .last("LIMIT 1"));
            if (position == null) {
                continue; // 没有共享段位置的定义：跳过（排序只作用于位置）
            }
            position.setSortOrder(order);
            order++;
            bindingMapper.updateById(position);
        }
    }

    /**
     * 创建字段校验。S20-B4 错误码卫生：纯入参校验不再借 CONFIG_SYNC_FAILED(10605)——
     * 必填缺失 → PARAM_MISSING(10101)；结构性规则（分组须有成员、GROOVY 须带脚本）
     * → PARAM_ERROR(10100)。
     */
    private void validateCreateFields(Plugin plugin, List<Long> groupMemberIds, String scriptContent) {
        if (plugin.getPluginName() == null || plugin.getPluginName().isEmpty()) {
            throw new ApiException(ApiCode.PARAM_MISSING, "插件名称不能为空");
        }
        if (plugin.getPluginId() == null || plugin.getPluginId().isEmpty()) {
            throw new ApiException(ApiCode.PARAM_MISSING, "插件标识不能为空");
        }
        if (plugin.getPluginType() == null) {
            throw new ApiException(ApiCode.PARAM_MISSING, "插件类型不能为空");
        }
        // S23-B4a：阶段不再要求（行模型去相位，gw_plugin 无 plugin_phase 列）
        if ("GROUP".equals(plugin.getPluginType()) && (groupMemberIds == null || groupMemberIds.isEmpty())) {
            throw new ApiException(ApiCode.PARAM_ERROR, "分组插件必须包含至少一个成员");
        }
        // P2-1：契约 5.2 script_content 条件必填——GROOVY 建插件必须带脚本，
        // 否则落库后编辑页永远拿到空脚本（正是本次修复的数据丢失形态）。
        if ("GROOVY".equals(plugin.getPluginType())
                && (scriptContent == null || scriptContent.isBlank())) {
            throw new ApiException(ApiCode.PARAM_ERROR,
                    "GROOVY 插件必须携带脚本内容（script_content）");
        }
    }

    /**
     * P2-1 落库核心：按 pluginId upsert gw_plugin_groovy（存在则覆盖脚本与 md5，
     * 不存在则插入；compile_status 复位 PENDING 由数据面/校验流程推进）。
     */
    private void upsertGroovyScript(Long pluginId, String scriptContent) {
        String md5 = md5Hex(scriptContent);
        PluginGroovy existing = groovyMapper.selectOne(new LambdaQueryWrapper<PluginGroovy>()
                .eq(PluginGroovy::getPluginId, pluginId));
        if (existing != null) {
            existing.setScriptContent(scriptContent);
            existing.setScriptMd5(md5);
            existing.setCompileStatus("PENDING");
            existing.setCompileError(null);
            groovyMapper.updateById(existing);
        } else {
            groovyMapper.insert(PluginGroovy.builder()
                    .pluginId(pluginId)
                    .scriptContent(scriptContent)
                    .scriptMd5(md5)
                    .compileStatus("PENDING")
                    .build());
        }
    }

    /** 脚本 MD5 指纹（gw_plugin_groovy.script_md5，热更新对比用）。 */
    private String md5Hex(String content) {
        try {
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("MD5");
            byte[] bytes = digest.digest(content.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            // JDK 必带 MD5，理论上不可达；失败退空串，不阻断落库
            return "";
        }
    }

    private void validatePluginIdUnique(String pluginId, Long excludeId) {
        LambdaQueryWrapper<Plugin> wrapper = new LambdaQueryWrapper<Plugin>()
                .eq(Plugin::getPluginId, pluginId);
        if (excludeId != null) {
            wrapper.ne(Plugin::getId, excludeId);
        }
        if (count(wrapper) > 0) {
            // S20-B1 错误码卫生：PLUGIN_IDENTITY_CONFLICT(10617)，不再借 CONFIG_SYNC_FAILED(10605)
            throw new BusinessException(ErrorCode.PLUGIN_IDENTITY_CONFLICT, pluginId);
        }
    }
}
