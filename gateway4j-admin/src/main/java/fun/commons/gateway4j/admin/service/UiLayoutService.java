package fun.commons.gateway4j.admin.service;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import fun.commons.framework4j.api.ApiCode;
import fun.commons.framework4j.web.ApiException;
import fun.commons.gateway4j.common.mapper.UiLayoutMapper;
import fun.commons.gateway4j.common.model.UiLayout;
import fun.commons.gateway4j.common.util.JsonUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * UI 布局服务（S27-B1）：{@code gw_ui_layout} 的读 / 合并写 / 重置三操作——
 * 路由拓扑页（/v2/routes/topology）节点位置的服务端存储，<b>多用户共用同一份</b>
 * （用户裁决：视图状态全局一份）。它是视图状态，不是网关配置：<b>不发
 * {@code ConfigChangeEvent}、不进配置指纹、不进快照 / 导入导出 / 回滚、不审计</b>
 * （归因只落 {@code updated_by}，取 {@link OperatorResolver} 既有口径），网关引擎
 * 不读这张表。
 *
 * <p><b>合并语义与并发</b>：PATCH 的合并与 {@code version} 自增都在
 * {@code UiLayoutMapper#mergePatch} 的单条 upsert（ON CONFLICT … DO UPDATE）里完成——
 * 已存在行在已存 positions 上做段内合并，多用户并发各改不同节点互不覆盖（SQL 层
 * 原子性由 admin-boot 的 UiLayoutMigrationTest 在真库上钉住）。响应一律回读
 * （合并后的完整记录 / 缺行 = 空记录 version 0）。</p>
 */
@Slf4j
@Service
public class UiLayoutService extends ServiceImpl<UiLayoutMapper, UiLayout> {

    private final OperatorResolver operatorResolver;

    public UiLayoutService(OperatorResolver operatorResolver) {
        this.operatorResolver = operatorResolver;
    }

    /**
     * 读布局记录（{@code GET /v1/ui/layouts/{key}}）：缺记录 = 空记录
     * （{@code {v:1, positions:{}}}、version "0"、updated_by/updated_at null），不报错。
     */
    public Map<String, Object> get(String layoutKey) {
        return recordOf(layoutKey, getById(layoutKey));
    }

    /**
     * 合并写（{@code PATCH /v1/ui/layouts/{key}}，body 整体入参，函数只取 positions）：
     * 补丁校验（10100 纯入参）→ 条目上限（合并后 > 1000 → 10100，零写库）→
     * 原子 upsert（{@code version} 在 SQL 内 +1、{@code updated_by} 归因当前操作人）→
     * 回读响应。空 positions（空对象）= 无操作，直接返回当前记录（version 不动）。
     *
     * <p>upsert 返回 0 = SQL 侧条目上限守卫跳过了整条 UPDATE（应用层预检是「读-算-写」
     * 三步，同 key 并发过检的窄竞窗由真库复核咬住）→ 同样转 10100。</p>
     */
    @Transactional
    public Map<String, Object> patch(String layoutKey, JsonNode body) {
        LayoutPositions.Patch patch = LayoutPositions.parse(body);
        if (patch.isEmpty()) {
            return get(layoutKey);
        }
        enforceEntryLimit(layoutKey, patch);
        int updated = getBaseMapper().mergePatch(layoutKey, patch.positionsPatch(), patch.deletedKeys(),
                operatorResolver.resolve(), LayoutPositions.MAX_ENTRIES);
        if (updated == 0) {
            throw new ApiException(ApiCode.PARAM_ERROR,
                    "positions 合并后条目数超上限 " + LayoutPositions.MAX_ENTRIES
                            + "（并发写入竞窗被 SQL 侧守卫拦下，请重试）");
        }
        return get(layoutKey);
    }

    /**
     * 重置布局（{@code DELETE /v1/ui/layouts/{key}}）：物理删行（version 归 0、位置
     * 清空）；记录不存在也返回成功（删 0 行 = 幂等）。前端「重置布局」用。
     */
    @Transactional
    public Map<String, Object> reset(String layoutKey) {
        getBaseMapper().deleteById(layoutKey);
        return get(layoutKey);
    }

    /**
     * 合并后条目数上限（票面 1000）：在补丁与已存键集上做差集算账——删当前已有键的
     * 才减、补不在当前键集里的才加——超限 10100（校验先于写库，零写库拒绝）。
     */
    private void enforceEntryLimit(String layoutKey, LayoutPositions.Patch patch) {
        UiLayout current = getById(layoutKey);
        Set<String> currentKeys = current == null
                ? Set.of() : LayoutPositions.storedKeys(current.getLayoutJson());
        long removed = patch.deletes().stream().filter(currentKeys::contains).count();
        long added = patch.sets().keySet().stream().filter(k -> !currentKeys.contains(k)).count();
        long merged = currentKeys.size() - removed + added;
        if (merged > LayoutPositions.MAX_ENTRIES) {
            throw new ApiException(ApiCode.PARAM_ERROR,
                    "positions 合并后条目数上限 " + LayoutPositions.MAX_ENTRIES
                            + "，本次合并后 " + merged + " 条");
        }
    }

    /**
     * wire 形状（LinkedHashMap 键序即契约列序）：{@code {layout_key, layout:{v,positions},
     * version, updated_by, updated_at}}；{@code version} 为 BIGINT，线上序列化跟全局
     * 规则字符串化（Long → String，防 JS 精度丢失）；{@code updated_at} 原样
     * OffsetDateTime（序列化交全局 Jackson，ISO-8601）。
     */
    private Map<String, Object> recordOf(String layoutKey, UiLayout row) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("layout_key", layoutKey);
        data.put("layout", layoutNodeOf(row));
        data.put("version", String.valueOf(row == null || row.getVersion() == null
                ? 0L : row.getVersion()));
        data.put("updated_by", row == null ? null : row.getUpdatedBy());
        data.put("updated_at", row == null ? null : row.getUpdatedAt());
        return data;
    }

    /** layout 节点 {@code {v, positions}}：解析已存 JSON；损坏（不应发生）回退缺省形状。 */
    private JsonNode layoutNodeOf(UiLayout row) {
        ObjectNode layout = JsonUtils.mapper().createObjectNode();
        try {
            if (row != null && row.getLayoutJson() != null) {
                JsonNode root = JsonUtils.mapper().readTree(row.getLayoutJson());
                layout.put("v", root.path("v").asInt(1));
                layout.set("positions", root.path("positions"));
                return layout;
            }
        } catch (JsonProcessingException | RuntimeException e) {
            // 存储串损坏：按缺省布局回显（写路径会把内容收敛回合法形状）
            log.warn("[UI 布局] layout_json 解析失败，按缺省布局回显: key={}", layoutKey(row), e);
        }
        layout.put("v", 1);
        layout.set("positions", JsonUtils.mapper().createObjectNode());
        return layout;
    }

    private String layoutKey(UiLayout row) {
        return row == null ? null : row.getLayoutKey();
    }
}
