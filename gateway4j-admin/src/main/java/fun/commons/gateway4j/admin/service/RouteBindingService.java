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
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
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

    /** 旧两参构造：保留给既有直构调用方，eventPublisher 为 null 时不发布事件。 */
    public RouteBindingService(RouteService routeService, PluginService pluginService) {
        this(routeService, pluginService, null);
    }

    @Autowired
    public RouteBindingService(RouteService routeService, PluginService pluginService,
                               ApplicationEventPublisher eventPublisher) {
        this.routeService = routeService;
        this.pluginService = pluginService;
        this.eventPublisher = eventPublisher;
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
            result.add(Map.of(
                    "binding_id", String.valueOf(b.getId()),
                    "route_id", String.valueOf(b.getRouteId()),
                    "plugin_id", String.valueOf(b.getPluginId()),
                    "plugin_name", p != null ? p.getPluginName() : "",
                    "plugin_phase", p != null ? p.getPluginPhase() : "",
                    "sort_order", b.getSortOrder(),
                    "binding_config", b.getBindingConfig() != null ? b.getBindingConfig() : "{}"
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
        // S14-B4 绑定到 GLOBAL 行双跑修复：全局插件对所有路由生效（引擎全局位已执行），
        // 再绑定到路由会对命中路由执行两次——绑定入口直接拒绝（既有绑定/解绑/排序零改动）。
        // S20-B1 错误码卫生：业务规则拒绝落 BUSINESS_RULE_ERROR(10106)，不再借 10605。
        if ("GLOBAL".equals(plugin.getScope())) {
            throw new ApiException(ApiCode.BUSINESS_RULE_ERROR, "全局插件对所有路由生效，无需绑定");
        }
        Integer maxOrder = getBaseMapper().selectList(new LambdaQueryWrapper<RoutePluginBinding>()
                        .eq(RoutePluginBinding::getRouteId, routeId)
                        .orderByDesc(RoutePluginBinding::getSortOrder)
                        .last("LIMIT 1"))
                .stream().findFirst().map(RoutePluginBinding::getSortOrder).orElse(-1);
        RoutePluginBinding binding = RoutePluginBinding.builder()
                .routeId(routeId)
                .pluginId(pluginId)
                .sortOrder(maxOrder + 1)
                .bindingConfig(bindingConfig != null ? bindingConfig : "{}")
                .build();
        save(binding);
        // S23-B1：绑定变更触达网关（bind → CREATE）
        publishRouteChange(routeId, "CREATE");
        return binding;
    }

    @Transactional
    public RoutePluginBinding updateBinding(Long routeId, Long bindingId, String bindingConfig, Integer sortOrder) {
        RoutePluginBinding existing = getById(bindingId);
        if (existing == null || !existing.getRouteId().equals(routeId)) {
            // S20-B1 错误码卫生：BINDING_NOT_FOUND(10614)，不再借 ROUTE_NOT_FOUND(10601)
            throw new BusinessException(ErrorCode.BINDING_NOT_FOUND);
        }
        if (bindingConfig != null) existing.setBindingConfig(bindingConfig);
        if (sortOrder != null) existing.setSortOrder(sortOrder);
        updateById(existing);
        // S23-B1：绑定变更触达网关（update → UPDATE）
        publishRouteChange(routeId, "UPDATE");
        return existing;
    }

    @Transactional
    public void unbindPlugin(Long routeId, Long bindingId) {
        RoutePluginBinding existing = getById(bindingId);
        if (existing == null || !existing.getRouteId().equals(routeId)) {
            // S20-B1 错误码卫生：BINDING_NOT_FOUND(10614)，不再借 ROUTE_NOT_FOUND(10601)
            throw new BusinessException(ErrorCode.BINDING_NOT_FOUND);
        }
        removeById(bindingId);
        // S23-B1：绑定变更触达网关（unbind → DELETE）
        publishRouteChange(routeId, "DELETE");
    }

    @Transactional
    public void sortBindings(Long routeId, String pluginPhase, List<Long> bindingIds) {
        if (bindingIds == null || bindingIds.isEmpty()) {
            // S20-B1 错误码卫生：纯入参校验落 PARAM_ERROR(10100)，不再借 CONFIG_SYNC_FAILED(10605)
            throw new ApiException(ApiCode.PARAM_ERROR, "binding_ids 不能为空");
        }
        int order = 0;
        for (Long bindingId : bindingIds) {
            RoutePluginBinding binding = getById(bindingId);
            if (binding != null && binding.getRouteId().equals(routeId)) {
                binding.setSortOrder(order);
                order++;
                updateById(binding);
            }
        }
        // S23-B1：绑定变更触达网关（sort → 循环结束后只发一条 UPDATE，不逐行轰炸）
        publishRouteChange(routeId, "UPDATE");
    }

    public Map<String, Object> getPluginChain(Long routeId) {
        Route route = routeService.getById(routeId);
        if (route == null) {
            throw new BusinessException(ErrorCode.ROUTE_NOT_FOUND);
        }
        List<RoutePluginBinding> routeBindings = list(new LambdaQueryWrapper<RoutePluginBinding>()
                .eq(RoutePluginBinding::getRouteId, routeId)
                .orderByAsc(RoutePluginBinding::getSortOrder));
        List<Long> pluginIds = routeBindings.stream().map(RoutePluginBinding::getPluginId).toList();
        Map<Long, Plugin> routePluginMap = pluginIds.isEmpty() ? Map.of()
                : pluginService.listByIds(pluginIds).stream()
                .collect(Collectors.toMap(Plugin::getId, p -> p));

        List<Plugin> globalPre = pluginService.listGlobalPlugins("PRE");
        List<Plugin> globalPost = pluginService.listGlobalPlugins("POST");

        List<Map<String, Object>> preChain = new ArrayList<>();
        List<Map<String, Object>> postChain = new ArrayList<>();

        for (Plugin p : globalPre) {
            preChain.add(chainItem(p, null));
        }
        for (RoutePluginBinding b : routeBindings) {
            Plugin p = routePluginMap.get(b.getPluginId());
            // S15-B4-1：路由段排除 scope=GLOBAL 的插件行（对齐 S14-B4 引擎口径
            // ConfigService#getRouteBoundPluginRows 的 !"GLOBAL".equals(scope)）——
            // 历史 GLOBAL 绑定行只经下方全局位出现一次，不再算进路由段
            if (p != null && !"GLOBAL".equals(p.getScope())
                    && "PRE".equals(p.getPluginPhase()) && "ENABLED".equals(p.getStatus())) {
                preChain.add(chainItem(p, b));
            }
        }

        List<RoutePluginBinding> postBindings = routeBindings.stream()
                .filter(b -> {
                    Plugin p = routePluginMap.get(b.getPluginId());
                    // S15-B4-1：同上，GLOBAL 行不进 post 路由段
                    return p != null && !"GLOBAL".equals(p.getScope())
                            && "POST".equals(p.getPluginPhase()) && "ENABLED".equals(p.getStatus());
                })
                .sorted((a, b2) -> Integer.compare(b2.getSortOrder(), a.getSortOrder()))
                .toList();
        for (RoutePluginBinding b : postBindings) {
            Plugin p = routePluginMap.get(b.getPluginId());
            postChain.add(chainItem(p, b));
        }
        for (Plugin p : globalPost) {
            postChain.add(chainItem(p, null));
        }

        return Map.of(
                "route_id", String.valueOf(routeId),
                "route_name", route.getRouteName(),
                "pre_chain", preChain,
                "post_chain", postChain
        );
    }

    private Map<String, Object> chainItem(Plugin p, RoutePluginBinding b) {
        return Map.of(
                "plugin_id", String.valueOf(p.getId()),
                "plugin_name", p.getPluginName(),
                "scope", p.getScope(),
                "sort_order", b != null ? b.getSortOrder() : p.getSortOrder(),
                "binding_config", b != null ? (b.getBindingConfig() != null ? b.getBindingConfig() : "{}") : "{}"
        );
    }
}
