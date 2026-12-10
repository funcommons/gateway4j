package fun.commons.gateway4j.common.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import fun.commons.gateway4j.common.util.JsonbTypeHandler;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.OffsetDateTime;

/**
 * UI 布局服务端存储（S27-B1）：{@code gw_ui_layout} 单行 = 一张布局画面的节点位置表
 * （现仅「路由拓扑」{@code layout_key = 'route-topology'}），<b>多用户共用同一份</b>
 * （用户裁决：视图状态全局一份，不是每人一份）。
 *
 * <p><b>它是视图状态，不是网关配置</b>：不参与配置同步（不发 {@code ConfigChangeEvent}、
 * 不进配置指纹、不进快照 / 导入导出 / 回滚），网关引擎不读这张表；也不审计
 * （记录 {@code updated_by} 即归因）。</p>
 *
 * <p>{@code layout_json} 形状：{@code {"v":1,"positions":{"<nodeKey>":{"x":…,"y":…}}}}；
 * {@code version} 每次 PATCH 原子 +1（DELETE 物理删行，读侧缺行即 version 0）。
 * 无 is_deleted（DELETE 即物理删，无软删态）、无 created_at（视图状态不记生命周期）。</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("gw_ui_layout")
public class UiLayout {

    /** 布局键（业务主键，如 route-topology；^[a-z0-9][a-z0-9_-]{0,39}$）。 */
    @TableId(type = IdType.INPUT)
    private String layoutKey;

    /** 布局 JSON：{"v":1,"positions":{…}}（JSONB；写路径走 mergePatch 自定义 SQL，读路径 getString 即可）。 */
    @Builder.Default
    @TableField(typeHandler = JsonbTypeHandler.class)
    private String layoutJson = "{\"v\":1,\"positions\":{}}";

    /** 乐观版本号：每次 PATCH +1（合并 upsert 在 SQL 内自增）；缺行 = 0。 */
    @Builder.Default
    private Long version = 1L;

    /** 最近操作人（OperatorResolver 归因口径；不是审计）。 */
    private String updatedBy;

    /** 更新时刻（set_updated_at 触发器维护）。 */
    private OffsetDateTime updatedAt;
}
