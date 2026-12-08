package fun.commons.gateway4j.common.model;

import com.baomidou.mybatisplus.annotation.*;
import com.fasterxml.jackson.annotation.JsonInclude;
import fun.commons.gateway4j.common.util.JsonbTypeHandler;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.OffsetDateTime;

/**
 * 插件行 = 定义（S24 位置模型 / ADR-023，契约 §16.7 目标模型 1）：一行只剩
 * 类型键 / 名称 / 类型 / 定义配置 / 总开关 / 备注 / 版本。作用域（scope）与行级
 * sort_order 已删——顺序只属于位置（{@code gw_route_plugin_binding} 一行一个位置，
 * {@code route_id IS NULL} = 共享段位置）。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("gw_plugin")
public class Plugin {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    private String pluginName;

    private String pluginId;

    private String pluginType;

    @Builder.Default
    private String status = "DISABLED";

    @Builder.Default
    @TableField(typeHandler = JsonbTypeHandler.class)
    private String config = "{}";

    private String remark;

    @Builder.Default
    private Long configVersion = 0L;

    private OffsetDateTime createdAt;

    private OffsetDateTime updatedAt;

    @TableLogic
    private Integer isDeleted;

    /**
     * S24 派生位置字段（非表字段，{@code @TableField(exist=false)}）：是否有共享段
     * 位置（route_id IS NULL 的活绑定）。列表 / 详情由 admin 查询绑定表后填充；
     * 引擎侧保持 null 不消费（NON_NULL 序列化不出现在无关响应里）。
     */
    @TableField(exist = false)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private Boolean inSharedChain;

    /** S24 派生位置字段（非表字段）：路由段位置数（route_id IS NOT NULL 的活绑定数）。 */
    @TableField(exist = false)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private Integer routeCount;
}
