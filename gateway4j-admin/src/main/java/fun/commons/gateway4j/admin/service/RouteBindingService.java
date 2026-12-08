package fun.commons.gateway4j.admin.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import fun.commons.framework4j.api.ApiCode;
import fun.commons.framework4j.web.ApiException;
import fun.commons.gateway4j.common.mapper.RoutePluginBindingMapper;
import fun.commons.gateway4j.common.exception.BusinessException;
import fun.commons.gateway4j.common.constant.ErrorCode;
import fun.commons.gateway4j.common.model.Plugin;
import fun.commons.gateway4j.common.model.Route;
import fun.commons.gateway4j.common.model.RoutePluginBinding;
import fun.commons.gateway4j.engine.config.event.ConfigChangeEvent;
import fun.commons.gateway4j.engine.plugin.chain.EffectiveConfigs;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Slf4j
@Service
public class RouteBindingService extends ServiceImpl<RoutePluginBindingMapper, RoutePluginBinding> {

    private final RouteService routeService;
    private final PluginService pluginService;
    /** S23-B1：null = 旧两参直构（测试桩），跳过发布。 */
    private final ApplicationEventPublisher eventPublisher;
    /** S23-B6：链项 stages 的目录来源（内置 → 目录口径，其余 []）。 */
    private final BuiltinPluginTypeRegistry builtinPluginTypeRegistry;
    /** S24-B3：共享段「位置 + 定义」来源（取数收口在 B2b 的共享段服务）。 */
    private final SharedChainService sharedChainService;

    /** 旧两参构造：保留给既有直构调用方，eventPublisher 为 null 时不发布事件。 */
    public RouteBindingService(RouteService routeService, PluginService pluginService) {
        this(routeService, pluginService, null);
    }

    /** 旧三参构造：保留给既有直构调用方（测试桩），目录自供（静态数据，直构无害）。 */
    public RouteBindingService(RouteService routeService, PluginService pluginService,
                               ApplicationEventPublisher eventPublisher) {
        this(routeService, pluginService, eventPublisher, new BuiltinPluginTypeRegistry());
    }

    /** 旧四参构造：保留给既有直构调用方（测试桩），共享段服务直构（同一 pluginService）。 */
    public RouteBindingService(RouteService routeService, PluginService pluginService,
                               ApplicationEventPublisher eventPublisher,
                               BuiltinPluginTypeRegistry builtinPluginTypeRegistry) {
        this(routeService, pluginService, eventPublisher, builtinPluginTypeRegistry,
                new SharedChainService(pluginService, eventPublisher, builtinPluginTypeRegistry));
    }

    @Autowired
    public RouteBindingService(RouteService routeService, PluginService pluginService,
                               ApplicationEventPublisher eventPublisher,
                               BuiltinPluginTypeRegistry builtinPluginTypeRegistry,
                               SharedChainService sharedChainService) {
        this.routeService = routeService;
        this.pluginService = pluginService;
        this.eventPublisher = eventPublisher;
        this.builtinPluginTypeRegistry = builtinPluginTypeRegistry;
        this.sharedChainService = sharedChainService;
    }

    /**
     * S23-B1（缺陷 F1）：绑定写操作发布 ROUTE 配置变更事件（仿
     * {@link RouteService} 的 publishRouteChange）。此前 bind / update / unbind / sort
     * 都不发事件，而网关指纹也只折叠 gw_route / gw_plugin——单独一次绑定变更
     * 既不推送、指纹也不变，推送被网关 ConfigPushHandler#checkVersion 丢弃，
     * 绑定 / 解绑 / 拖拽排序在网关侧从不生效，直到下一次无关变更触发全量 reload。
     * <p>事件由 {@code ConfigChangeNotifier} 在 AFTER_COMMIT 广播
     * {@code gateway4j:config:changed}（无事务时 fallbackExecution 立即执行），
     * 网关侧指纹现已覆盖绑定 / 条件 / SCG 行（见 gateway-boot ConfigFingerprint），
     * 推送不再被丢。解绑时路由行可能已读不到（getById 为 null）→ 用入参 routeId
     * 发事件、version 置空即可（广播 version 取全局 max，与该行无关）。</p>
     */
    private void publishRouteChange(Long routeId, String changeType) {
        if (eventPublisher == null) {
            return;
        }
        // 事件里的 version 仅作展示（广播 payload 取全局 max config_version，见
        // ConfigChangeNotifier#resolveGlobalVersion）——读取失败不得拖垮已成功的写操作。
        Long version = null;
        try {
            Route route = routeService.getById(routeId);
            version = route != null ? route.getConfigVersion() : null;
        } catch (Exception e) {
            log.warn("[绑定事件] 查询路由 config_version 失败，按 version=null 发布: routeId={}, {}",
                    routeId, e.getMessage());
        }
        eventPublisher.publishEvent(new ConfigChangeEvent(this, "ROUTE", routeId, version, changeType));
    }

    public List<Map<String, Object>> listBindings(Long routeId) {
        Route route = routeService.getById(routeId);
        if (route == null) {
            throw new BusinessException(ErrorCode.ROUTE_NOT_FOUND);
        }
        List<RoutePluginBinding> bindings = list(new LambdaQueryWrapper<RoutePluginBinding>()
                .eq(RoutePluginBinding::getRouteId, routeId)
                .orderByAsc(RoutePluginBinding::getSortOrder));
        List<Long> pluginIds = bindings.stream().map(RoutePluginBinding::getPluginId).toList();
        Map<Long, Plugin> pluginMap = pluginIds.isEmpty() ? Map.of()
                : pluginService.listByIds(pluginIds).stream()
                .collect(Collectors.toMap(Plugin::getId, p -> p));
        List<Map<String, Object>> result = new ArrayList<>();
        for (RoutePluginBinding b : bindings) {
            Plugin p = pluginMap.get(b.getPluginId());
            // S23-B4a：行模型去相位，行内不再有 plugin_phase（绑定序即执行序）
            // S24-B2b：行新增 effective_config（契约 §16.7 线上契约表「GET /v1/routes/{id}/plugins」行）
            //  = 定义 config ‖ binding_config 浅合并（B1 的 EffectiveConfigs；定义悬空时
            //  merge(null, override) 退化为位置覆盖配置）
            result.add(Map.of(
                    "binding_id", String.valueOf(b.getId()),
                    "route_id", String.valueOf(b.getRouteId()),
                    "plugin_id", String.valueOf(b.getPluginId()),
                    "plugin_name", p != null ? p.getPluginName() : "",
                    "sort_order", b.getSortOrder(),
                    "binding_config", b.getBindingConfig() != null ? b.getBindingConfig() : "{}",
                    "effective_config", EffectiveConfigs.merge(p != null ? p.getConfig() : null,
                            b.getBindingConfig())
            ));
        }
        return result;
    }

    @Transactional
    public RoutePluginBinding bindPlugin(Long routeId, Long pluginId, String bindingConfig) {
        Route route = routeService.getById(routeId);
        if (route == null) {
            throw new BusinessException(ErrorCode.ROUTE_NOT_FOUND);
        }
        Plugin plugin = pluginService.getById(pluginId);
        if (plugin == null) {
            throw new BusinessException(ErrorCode.PLUGIN_NOT_FOUND);
        }
        // S24-B2a（C 方案既定行为，本票落地）：S14-B4 的「全局插件无需绑定」拒绝删除——
        // 行 = 定义后任何定义都可绑到路由，binding_config 即位置覆盖配置；定义同时有
        // 共享段位置与本路由位置时，引擎 composeChain 的覆盖规则保证只执行路由段那份
        // （S14-B4 双跑病根在位置模型下不复存在）。
        // S24-B2b：binding_config 必须是 JSON 对象（共享段端点同口径，BindingConfigs 收口）
        String config = BindingConfigs.requireObject(bindingConfig);
        Integer maxOrder = getBaseMapper().selectList(new LambdaQueryWrapper<RoutePluginBinding>()
                        .eq(RoutePluginBinding::getRouteId, routeId)
                        .orderByDesc(RoutePluginBinding::getSortOrder)
                        .last("LIMIT 1"))
                .stream().findFirst().map(RoutePluginBinding::getSortOrder).orElse(-1);
        RoutePluginBinding binding = RoutePluginBinding.builder()
                .routeId(routeId)
                .pluginId(pluginId)
                .sortOrder(maxOrder + 1)
                .bindingConfig(config)
                .build();
        try {
            save(binding);
        } catch (org.springframework.dao.DuplicateKeyException e) {
            // S24-B3 A2 并发双绑钉（SharedChainService#placePlugin 同款修法）：两个请求
            // 同时把同一定义绑到同一路由，双方的「段内最大序」读数都可能在对方提交前完成
            // ——竞态输家落库撞 uk_binding_route_plugin。翻成 STATE_CONFLICT(10402) 与
            // 业务语义同码，不让 DuplicateKeyException 落 framework4j 通用
            // DataAccessExceptionAdvice（码泛化、文案不知所云）。事务回滚，save 失败不发事件。
            // S20-B3 PreserveStackTrace：ApiException 无 cause 构造器，initCause 保链
            throw (ApiException) new ApiException(ApiCode.STATE_CONFLICT, "该插件已绑定该路由")
                    .initCause(e);
        }
        // S23-B1：绑定变更触达网关（bind → CREATE）
        publishRouteChange(routeId, "CREATE");
        return binding;
    }

    @Transactional
    public RoutePluginBinding updateBinding(Long routeId, Long bindingId, String bindingConfig, Integer sortOrder) {
        RoutePluginBinding existing = getById(bindingId);
        // S24-B2b：routeId.equals(...) 而不是 existing.getRouteId().equals(routeId)——
        // 共享段位置（route_id IS NULL）打到路由段端点必须落 BINDING_NOT_FOUND 而不是 NPE
        if (existing == null || !routeId.equals(existing.getRouteId())) {
            // S20-B1 错误码卫生：BINDING_NOT_FOUND(10614)，不再借 ROUTE_NOT_FOUND(10601)
            throw new BusinessException(ErrorCode.BINDING_NOT_FOUND);
        }
        // S24-B2b：binding_config 必须是 JSON 对象（共享段端点同口径，BindingConfigs 收口）
        if (bindingConfig != null) existing.setBindingConfig(BindingConfigs.requireObject(bindingConfig));
        if (sortOrder != null) existing.setSortOrder(sortOrder);
        updateById(existing);
        // S23-B1：绑定变更触达网关（update → UPDATE）
        publishRouteChange(routeId, "UPDATE");
        return existing;
    }

    @Transactional
    public void unbindPlugin(Long routeId, Long bindingId) {
        RoutePluginBinding existing = getById(bindingId);
        // S24-B2b：null 安全反查（共享段位置打到路由段端点 → 10614 而不是 NPE）
        if (existing == null || !routeId.equals(existing.getRouteId())) {
            // S20-B1 错误码卫生：BINDING_NOT_FOUND(10614)，不再借 ROUTE_NOT_FOUND(10601)
            throw new BusinessException(ErrorCode.BINDING_NOT_FOUND);
        }
        removeById(bindingId);
        // S23-B1：绑定变更触达网关（unbind → DELETE）
        publishRouteChange(routeId, "DELETE");
    }

    /**
     * 绑定拖拽排序（S23-B4a：单链一个 sort_order，plugin_phase 入参删除——旧客户端带的
     * plugin_phase 由 Jackson 忽略；排序即执行序）。S24-B2b：共享段位置 id（route_id
     * null）跳过且不占序号（null 安全，不再 NPE）。
     */
    @Transactional
    public void sortBindings(Long routeId, List<Long> bindingIds) {
        if (bindingIds == null || bindingIds.isEmpty()) {
            // S20-B1 错误码卫生：纯入参校验落 PARAM_ERROR(10100)，不再借 CONFIG_SYNC_FAILED(10605)
            throw new ApiException(ApiCode.PARAM_ERROR, "binding_ids 不能为空");
        }
        int order = 0;
        for (Long bindingId : bindingIds) {
            RoutePluginBinding binding = getById(bindingId);
            if (binding != null && routeId.equals(binding.getRouteId())) {
                binding.setSortOrder(order);
                order++;
                updateById(binding);
            }
        }
        // S23-B1：绑定变更触达网关（sort → 循环结束后只发一条 UPDATE，不逐行轰炸）
        publishRouteChange(routeId, "UPDATE");
    }

    /**
     * 路由插件链视图（S24-B3 位置模型装配，契约 §16.7「GET /v1/routes/{id}/plugin-chain」
     * 行）：{@code chain} = 有效链——共享段位置（route_id IS NULL、定义 ENABLED，位置
     * sort 升序 / 绑定 id 升序）<b>去掉被本路由覆盖的</b>（定义在本路由的路由段里有位置）
     * 在前，路由段位置（本路由、定义 ENABLED，sort 升序 / id 升序）在后，终点是转发。
     * 顶层 {@code overridden} = 被本路由同名路由段位置覆盖掉的共享段位置（按共享段序，
     * 带 sort_order 便于前端在共享段原位渲染）；{@code route_id} / {@code route_name} /
     * {@code chain} 三键形状不变。
     * <p>覆盖规则（ADR-023 目标模型 3，与引擎 composeChain 同口径）：一条链里一个定义
     * 只出一个生效位置——路由段有该定义的位置就用它（配置与位置都以路由段为准），没有
     * 才用共享段的。悬空位置（定义行已删）两段都跳过；DISABLED 定义不进链。</p>
     * <p>项 = {@code {plugin_id(定义行主键串), plugin_name, scope, sort_order(位置的),
     * binding_config, effective_config, stages}}——scope 只表示位置所在段（共享段
     * GLOBAL / 路由段 ROUTE）；effective_config = 定义 config ‖ 位置覆盖配置
     * （{@link EffectiveConfigs#merge}）。S23-B6 的 stages 内联口径不变。</p>
     */
    public Map<String, Object> getPluginChain(Long routeId) {
        Route route = routeService.getById(routeId);
        if (route == null) {
            throw new BusinessException(ErrorCode.ROUTE_NOT_FOUND);
        }
        List<RoutePluginBinding> routeBindings = list(new LambdaQueryWrapper<RoutePluginBinding>()
                .eq(RoutePluginBinding::getRouteId, routeId)
                .orderByAsc(RoutePluginBinding::getSortOrder)
                .orderByAsc(RoutePluginBinding::getId));
        List<Long> pluginIds = routeBindings.stream().map(RoutePluginBinding::getPluginId).toList();
        Map<Long, Plugin> routePluginMap = pluginIds.isEmpty() ? Map.of()
                : pluginService.listByIds(pluginIds).stream()
                .collect(Collectors.toMap(Plugin::getId, p -> p));

        // 路由段已有的定义行 id（覆盖判定键：与本路由路由段位置同名定义的共享段位置被覆盖）
        java.util.Set<Long> routeSegmentDefinitionIds = routeBindings.stream()
                .map(RoutePluginBinding::getPluginId)
                .filter(java.util.Objects::nonNull)
                .collect(java.util.stream.Collectors.toSet());

        List<Map<String, Object>> chain = new ArrayList<>();
        List<Map<String, Object>> overridden = new ArrayList<>();
        // ① 共享段：外→内（listPlacements 已按位置 sort 升序、绑定 id 升序，悬空已剔）
        for (SharedChainService.SharedPlacement placement : sharedChainService.listPlacements()) {
            Plugin p = placement.definition();
            if (!"ENABLED".equals(p.getStatus())) {
                continue; // DISABLED 定义不进链（总开关在定义行）
            }
            if (routeSegmentDefinitionIds.contains(p.getId())) {
                // 被本路由覆盖：共享段位置不进 chain，改列 overridden（按共享段序）
                RoutePluginBinding position = placement.position();
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("plugin_id", String.valueOf(p.getId()));
                item.put("plugin_name", p.getPluginName());
                item.put("binding_id", String.valueOf(position.getId()));
                item.put("sort_order", position.getSortOrder());
                overridden.add(item);
                continue;
            }
            chain.add(chainItem(p, placement.position()));
        }
        // ② 路由段：外→内（绑定序）；任何绑定都是合法路由段位置，悬空（定义行已删）
        // 与 DISABLED 不进链
        for (RoutePluginBinding b : routeBindings) {
            Plugin p = routePluginMap.get(b.getPluginId());
            if (p != null && "ENABLED".equals(p.getStatus())) {
                chain.add(chainItem(p, b));
            }
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("route_id", String.valueOf(routeId));
        result.put("route_name", route.getRouteName());
        result.put("chain", chain);
        result.put("overridden", overridden);
        return result;
    }

    /**
     * 链条目（S24-B3 位置模型）：scope 只表示位置所在段——共享段（route_id IS NULL）
     * = GLOBAL / 路由段 = ROUTE；sort_order = 位置的 sort_order（两段都有）；新增
     * effective_config = 定义 config ‖ 位置覆盖配置浅合并。LinkedHashMap 承 null 值。
     */
    private Map<String, Object> chainItem(Plugin p, RoutePluginBinding position) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("plugin_id", String.valueOf(p.getId()));
        item.put("plugin_name", p.getPluginName());
        item.put("scope", position.getRouteId() == null ? "GLOBAL" : "ROUTE");
        item.put("sort_order", position.getSortOrder());
        String bindingConfig = position.getBindingConfig() != null ? position.getBindingConfig() : "{}";
        item.put("binding_config", bindingConfig);
        // S24-B3：生效配置 = 定义配置 ‖ 位置覆盖配置（B1 的 EffectiveConfigs；定义悬空时
        // merge(null, override) 退化为位置覆盖配置）
        item.put("effective_config", EffectiveConfigs.merge(p.getConfig(), position.getBindingConfig()));
        // S23-B6：stages 内联（目录内存查表，与模拟链路同口径）——前端不再拿
        // 行主键串查 builtin-types 目录（永远 miss，阶段徽章从不渲染）
        item.put("stages", builtinPluginTypeRegistry.stagesOf(p));
        return item;
    }
}
