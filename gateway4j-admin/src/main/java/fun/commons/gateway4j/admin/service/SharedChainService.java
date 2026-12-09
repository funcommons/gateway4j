package fun.commons.gateway4j.admin.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import fun.commons.framework4j.api.ApiCode;
import fun.commons.framework4j.web.ApiException;
import fun.commons.gateway4j.common.mapper.RoutePluginBindingMapper;
import fun.commons.gateway4j.common.exception.BusinessException;
import fun.commons.gateway4j.common.constant.ErrorCode;
import fun.commons.gateway4j.common.model.Plugin;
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
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * 共享段（全局链）位置服务（S24-B2b，契约 §16.7 线上契约表「共享段（新）」行 / ADR-023
 * 位置模型）：{@code gw_route_plugin_binding} 中 {@code route_id IS NULL} 的行即共享段
 * 位置——一个定义在共享段至多一条（部分唯一索引 {@code uk_binding_shared_plugin} 兜底），
 * {@code binding_config} = 位置覆盖配置，{@code sort_order} = 段内顺序（升序即执行序）。
 *
 * <p>与 {@link RouteBindingService} 平级（同一张表、不同段）：本类只看只改共享段位置
 * （ADR-014 段隔离在位置模型下的改述），路由段绑定仍走 RouteBindingService。</p>
 *
 * <p><b>事件</b>：增 / 改 / 删 / 排序各发<b>一条</b>
 * {@code ConfigChangeEvent(GLOBAL_PLUGIN, 定义行 id, 定义 config_version, CREATE/UPDATE/DELETE/UPDATE)}
 * （仿 RouteBindingService#publishRouteChange；{@link ConfigChangeNotifier} 在
 * AFTER_COMMIT 广播 {@code gateway4j:config:changed}，changedType=global-plugin →
 * 网关侧 {@code handleGlobalPluginChange} 全量重载，接收端既有）。</p>
 */
@Slf4j
@Service
public class SharedChainService extends ServiceImpl<RoutePluginBindingMapper, RoutePluginBinding> {

    private final PluginService pluginService;
    /** null = 旧两参直构（测试桩），跳过发布（RouteBindingService 同款口径）。 */
    private final ApplicationEventPublisher eventPublisher;
    /** 链项 stages 的目录来源（内置 → 目录口径，其余 []）。 */
    private final BuiltinPluginTypeRegistry builtinPluginTypeRegistry;

    /** 旧两参构造：保留给既有直构调用方（测试桩），eventPublisher 为 null 时不发布事件。 */
    public SharedChainService(PluginService pluginService, ApplicationEventPublisher eventPublisher) {
        this(pluginService, eventPublisher, new BuiltinPluginTypeRegistry());
    }

    @Autowired
    public SharedChainService(PluginService pluginService,
                              ApplicationEventPublisher eventPublisher,
                              BuiltinPluginTypeRegistry builtinPluginTypeRegistry) {
        this.pluginService = pluginService;
        this.eventPublisher = eventPublisher;
        this.builtinPluginTypeRegistry = builtinPluginTypeRegistry;
    }

    /**
     * 共享段「位置 + 定义」对（S24-B3 取数收口）：链视图（RouteBindingService）与模拟
     * 链路（RouteSimulateService）的共享段来源都走 {@link #listPlacements()}，item /
     * 覆盖折叠各自组装，取数只有这一份。
     *
     * <p><b>包私有</b>：消费方（两个视图服务 + 各自单测）与本服务同包
     * {@code fun.commons.gateway4j.admin.service}；持有的 {@code Plugin} /
     * {@code RoutePluginBinding} 是可变实体，类型不出包即不构成暴露面
     *（SpotBugs EI_EXPOSE_REP 只盯 public 类的访问器），无需豁免条目。</p>
     *
     * @param position 位置行（route_id IS NULL 的绑定行，含 sort_order 与覆盖配置）
     * @param definition 定义行（非 null：悬空位置已剔）
     */
    record SharedPlacement(RoutePluginBinding position, Plugin definition) {
    }

    /**
     * 共享段「位置 + 定义」列表（取数收口，S24-B3）：位置行按 sort_order 升序、绑定 id
     * 升序（执行的外→内序）；定义行已删除（物理 / 逻辑）的悬空位置跳过；<b>含 DISABLED
     * 定义</b>——总开关在定义行，是否按 ENABLED 过滤由消费方决定（global-chain 列表
     * 照列，链视图 / 模拟 / 拓扑只取 ENABLED）。
     */
    public List<SharedPlacement> listPlacements() {
        List<RoutePluginBinding> positions = list(new LambdaQueryWrapper<RoutePluginBinding>()
                .isNull(RoutePluginBinding::getRouteId)
                .orderByAsc(RoutePluginBinding::getSortOrder)
                .orderByAsc(RoutePluginBinding::getId));
        if (positions.isEmpty()) {
            return List.of();
        }
        List<Long> pluginRowIds = positions.stream()
                .map(RoutePluginBinding::getPluginId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        Map<Long, Plugin> byRowId = pluginRowIds.isEmpty() ? Map.of()
                : pluginService.listByIds(pluginRowIds).stream()
                .collect(Collectors.toMap(Plugin::getId, p -> p, (a, b) -> a));
        List<SharedPlacement> placements = new ArrayList<>(positions.size());
        for (RoutePluginBinding position : positions) {
            Plugin definition = byRowId.get(position.getPluginId());
            if (definition == null) {
                // 悬空位置：定义行已删（历史遗留 / 外部清理），不进共享段
                continue;
            }
            placements.add(new SharedPlacement(position, definition));
        }
        return placements;
    }

    /**
     * 共享段列表（{@code GET /v1/plugins/global-chain}）：位置行按 sort_order 升序、
     * 绑定 id 升序（执行的外→内序），<b>含 DISABLED 定义</b>（总开关在定义行，位置照列，
     * 引擎装配期跳过）；定义行已删除（物理 / 逻辑）的悬空位置跳过。
     * <p>item 形状（契约）：{@code {binding_id, route_id(null), plugin_id(定义行主键),
     * plugin_name, plugin_type, plugin_status, sort_order, binding_config,
     * effective_config, stages}}；{@code effective_config = EffectiveConfigs.merge(
     * 定义.config, binding_config)}（B1 产物直接复用）。</p>
     */
    public List<Map<String, Object>> listChain() {
        List<Map<String, Object>> chain = new ArrayList<>();
        for (SharedPlacement placement : listPlacements()) {
            chain.add(itemOf(placement.definition(), placement.position()));
        }
        return chain;
    }

    /**
     * 放置到共享段（{@code POST /v1/plugins/global-chain}，body {@code {plugin_id,
     * binding_config?}}）：定义不存在 → PLUGIN_NOT_FOUND(10608)；该定义已有共享段位置 →
     * STATE_CONFLICT(10402)「已在共享段」（唯一索引兜底之外的业务先行校验）；
     * {@code sort_order} = 当前最大 + 1（追加到段尾）。返回新建位置的 item。
     */
    @Transactional
    public Map<String, Object> placePlugin(Long pluginRowId, String bindingConfig) {
        Plugin definition = pluginService.getById(pluginRowId);
        if (definition == null) {
            throw new BusinessException(ErrorCode.PLUGIN_NOT_FOUND);
        }
        RoutePluginBinding existing = getBaseMapper().selectOne(sharedPositionOf(pluginRowId));
        if (existing != null) {
            throw new ApiException(ApiCode.STATE_CONFLICT, "该插件已在共享段");
        }
        String config = BindingConfigs.requireObject(bindingConfig);
        Integer maxOrder = getBaseMapper().selectList(new LambdaQueryWrapper<RoutePluginBinding>()
                        .isNull(RoutePluginBinding::getRouteId)
                        .orderByDesc(RoutePluginBinding::getSortOrder)
                        .last("LIMIT 1"))
                .stream().findFirst().map(RoutePluginBinding::getSortOrder).orElse(-1);
        RoutePluginBinding position = RoutePluginBinding.builder()
                .routeId(null)
                .pluginId(pluginRowId)
                .sortOrder(maxOrder + 1)
                .bindingConfig(config)
                .build();
        try {
            save(position);
        } catch (org.springframework.dao.DuplicateKeyException e) {
            // F 步并发双放钉：两个请求同时 place 同一定义，双方的业务先行校验都可能读空
            //（检查时对方未提交），竞态输家在落库时撞 uk_binding_shared_plugin——翻成
            // STATE_CONFLICT(10402) 与上方业务先行校验同码同文案，不让
            // DuplicateKeyException 落 framework4j 通用 DataAccessExceptionAdvice（码泛化、
            // 文案不知所云）。事务回滚，save 失败不发事件。
            // S20-B3 PreserveStackTrace：ApiException 无 cause 构造器，initCause 保链
            throw (ApiException) new ApiException(ApiCode.STATE_CONFLICT, "该插件已在共享段")
                    .initCause(e);
        }
        // 放置（增）→ 恰好一条 GLOBAL_PLUGIN/CREATE（AFTER_COMMIT 广播由 Notifier 承担）
        publishGlobalPluginChange(pluginRowId, "CREATE");
        return itemOf(definition, position);
    }

    /**
     * 更新共享段位置（{@code PUT /v1/plugins/global-chain/{binding_id}}，body
     * {@code {binding_config?, sort_order?}}）：位置不存在或属于路由段 →
     * BINDING_NOT_FOUND(10614)；两个字段都缺 → PARAM_ERROR(10100)。返回更新后的 item。
     */
    @Transactional
    public Map<String, Object> updatePosition(Long bindingId, String bindingConfig, Integer sortOrder) {
        RoutePluginBinding existing = getById(bindingId);
        if (existing == null || existing.getRouteId() != null) {
            // route_id 非空 = 路由段位置（不属于共享段），同码 10614（S20-B1 口径）
            throw new BusinessException(ErrorCode.BINDING_NOT_FOUND);
        }
        if (bindingConfig == null && sortOrder == null) {
            throw new ApiException(ApiCode.PARAM_ERROR,
                    "至少提供一个字段（binding_config / sort_order）");
        }
        // S20-B1 口径：纯入参校验（10100）——实际顺序：位置校验（BINDING_NOT_FOUND 10614）
        // 在上方先行，其后才是这里的空体 10100 与 binding_config 非对象 10100；
        // 三类校验都在任何写库之前（零写库）
        String config = bindingConfig != null ? BindingConfigs.requireObject(bindingConfig) : null;
        // 定义行先读（悬空定义 → 10608 fail-fast 零写库——item 的生效配置 / stages 都要定义行）
        Plugin definition = pluginService.getById(existing.getPluginId());
        if (definition == null) {
            throw new BusinessException(ErrorCode.PLUGIN_NOT_FOUND);
        }
        if (config != null) {
            existing.setBindingConfig(config);
        }
        if (sortOrder != null) {
            existing.setSortOrder(sortOrder);
        }
        updateById(existing);
        publishGlobalPluginChange(existing.getPluginId(), "UPDATE");
        return itemOf(definition, existing);
    }

    /**
     * 移出共享段（{@code DELETE /v1/plugins/global-chain/{binding_id}}）：只删位置
     * （逻辑删，定义不动）；位置不存在或属于路由段 → BINDING_NOT_FOUND(10614)。
     */
    @Transactional
    public void removePosition(Long bindingId) {
        RoutePluginBinding existing = getById(bindingId);
        if (existing == null || existing.getRouteId() != null) {
            throw new BusinessException(ErrorCode.BINDING_NOT_FOUND);
        }
        removeById(bindingId);
        // 移出（删）→ 恰好一条 GLOBAL_PLUGIN/DELETE
        publishGlobalPluginChange(existing.getPluginId(), "DELETE");
    }

    /**
     * 共享段拖拽排序（{@code PUT /v1/plugins/global-chain/sort}，body
     * {@code {binding_ids:[…]}}）：按给定顺序重排 sort_order 0..n；非共享段位置
     * （路由段位置 / 不存在的 id）跳过且不占序号。排序整体发<b>一条</b>
     * GLOBAL_PLUGIN/UPDATE（不逐行轰炸，sortBindings 同口径）。
     */
    @Transactional
    public void sort(List<Long> bindingIds) {
        if (bindingIds == null || bindingIds.isEmpty()) {
            throw new ApiException(ApiCode.PARAM_ERROR, "binding_ids 不能为空");
        }
        int order = 0;
        Long firstPluginRowId = null;
        for (Long bindingId : bindingIds) {
            if (bindingId == null) {
                continue;
            }
            RoutePluginBinding position = getById(bindingId);
            if (position == null || position.getRouteId() != null) {
                continue; // 非共享段位置：跳过（不占序号）
            }
            position.setSortOrder(order);
            order++;
            updateById(position);
            if (firstPluginRowId == null) {
                firstPluginRowId = position.getPluginId();
            }
        }
        // F 步钉：没有任何位置被重排（全跳过）= 数据零变化 → 不发事件（发了会让全网关
        // 实例白做一次全量重载，推送审计还落一条 configId=0 的噪音行）
        if (firstPluginRowId != null) {
            publishGlobalPluginChange(firstPluginRowId, "UPDATE");
        }
    }

    /**
     * Deprecated 别名 {@code PUT /v1/plugins/global/sort {plugin_ids}} 的实现（自
     * PluginService#sortGlobalPlugins 迁入，并补事件）：按行主键找到该定义的共享段位置
     * 后按给定顺序重排；没有共享段位置的 id 跳过（不占序号）。
     */
    @Transactional
    public void sortByPluginIds(List<Long> pluginRowIds) {
        if (pluginRowIds == null || pluginRowIds.isEmpty()) {
            throw new ApiException(ApiCode.PARAM_ERROR, "plugin_ids 不能为空");
        }
        int order = 0;
        Long firstPluginRowId = null;
        for (Long pluginRowId : pluginRowIds) {
            if (pluginRowId == null) {
                continue;
            }
            RoutePluginBinding position = getBaseMapper().selectOne(sharedPositionOf(pluginRowId));
            if (position == null) {
                continue; // 没有共享段位置的定义：跳过（排序只作用于位置）
            }
            position.setSortOrder(order);
            order++;
            updateById(position);
            if (firstPluginRowId == null) {
                firstPluginRowId = pluginRowId;
            }
        }
        // F 步钉：全跳过 = 零变化 → 不发事件（同 sort 口径）
        if (firstPluginRowId != null) {
            publishGlobalPluginChange(firstPluginRowId, "UPDATE");
        }
    }

    /** 该定义的共享段位置查询（至多一条：部分唯一索引 uk_binding_shared_plugin）。 */
    private LambdaQueryWrapper<RoutePluginBinding> sharedPositionOf(Long pluginRowId) {
        return new LambdaQueryWrapper<RoutePluginBinding>()
                .eq(RoutePluginBinding::getPluginId, pluginRowId)
                .isNull(RoutePluginBinding::getRouteId)
                .last("LIMIT 1");
    }

    /**
     * 契约 item 形状（LinkedHashMap 承 null 值：route_id 恒 null）；键序即契约列序，
     * {@code binding_config} 历史落库为 null 时归一 {@code "{}"}。
     */
    private Map<String, Object> itemOf(Plugin definition, RoutePluginBinding position) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("binding_id", String.valueOf(position.getId()));
        item.put("route_id", null);
        item.put("plugin_id", String.valueOf(definition.getId()));
        item.put("plugin_name", definition.getPluginName());
        item.put("plugin_type", definition.getPluginType());
        item.put("plugin_status", definition.getStatus());
        item.put("sort_order", position.getSortOrder());
        item.put("binding_config", position.getBindingConfig() != null ? position.getBindingConfig() : "{}");
        item.put("effective_config",
                EffectiveConfigs.merge(definition.getConfig(), position.getBindingConfig()));
        item.put("stages", builtinPluginTypeRegistry.stagesOf(definition));
        return item;
    }

    /**
     * 共享段写操作 → 一条 GLOBAL_PLUGIN 事件（configId = 定义行 id、version = 定义
     * config_version）。事件里的 version 仅作展示（广播 payload 取全局 max config_version，
     * 见 ConfigChangeNotifier#resolveGlobalVersion）——读取失败 / 定义已删不得拖垮已成功的
     * 写操作（RouteBindingService#publishRouteChange 同口径）。sort 的定义行 id 取首个被
     * 重排位置的定义（全跳过时 null → 推送审计 configId 记 0）。
     */
    private void publishGlobalPluginChange(Long pluginRowId, String changeType) {
        if (eventPublisher == null) {
            return;
        }
        Long version = null;
        if (pluginRowId != null) {
            try {
                Plugin definition = pluginService.getById(pluginRowId);
                version = definition != null ? definition.getConfigVersion() : null;
            } catch (Exception e) {
                log.warn("[共享段事件] 查询定义 config_version 失败，按 version=null 发布: pluginId={}, {}",
                        pluginRowId, e.getMessage());
            }
        }
        eventPublisher.publishEvent(
                new ConfigChangeEvent(this, "GLOBAL_PLUGIN", pluginRowId, version, changeType));
    }
}
