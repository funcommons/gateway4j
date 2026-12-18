package fun.commons.gateway4j.common.model;

import com.baomidou.mybatisplus.annotation.*;
import com.fasterxml.jackson.annotation.JsonInclude;
import fun.commons.gateway4j.common.util.JsonbTypeHandler;
import io.swagger.v3.oas.annotations.media.Schema;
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
@Schema(description = "插件定义实体（支持内置插件 BUILTIN、Groovy 脚本 GROOVY、JAR 包插件 JAR 与组合插件 GROUP）")
public class Plugin {

    @TableId(type = IdType.ASSIGN_ID)
    @Schema(description = "插件主键 ID", example = "12")
    private Long id;

    @Schema(description = "插件展示名称", example = "安全水印插件")
    private String pluginName;

    @Schema(description = "插件唯一标识（内置插件对应注册键，如 watermark / dingtalk / jwt）", example = "watermark")
    private String pluginId;

    @Schema(description = "插件类型：BUILTIN / GROOVY / JAR / GROUP", allowableValues = {"BUILTIN", "GROOVY", "JAR", "GROUP"}, example = "BUILTIN")
    private String pluginType;

    @Builder.Default
    @Schema(description = "总开关状态：ENABLED（已启用）/ DISABLED（已停用）", allowableValues = {"ENABLED", "DISABLED"}, example = "ENABLED")
    private String status = "DISABLED";

    @Builder.Default
    @TableField(typeHandler = JsonbTypeHandler.class)
    @Schema(description = "插件默认配置 JSON 字符串（可被路由/共享段绑定时的 binding_config 覆盖）", example = "{\"enabled\":true,\"org\":\"Gateway4j\"}")
    private String config = "{}";

    @Schema(description = "备注说明", example = "全站 HTML 页面注入明暗双层水印")
    private String remark;

    @Builder.Default
    @Schema(description = "配置版本号", example = "2")
    private Long configVersion = 0L;

    @Schema(description = "创建时间", example = "2026-12-18T10:00:00+08:00")
    private OffsetDateTime createdAt;

    @Schema(description = "最后更新时间", example = "2026-12-18T10:30:00+08:00")
    private OffsetDateTime updatedAt;

    @TableLogic
    @Schema(description = "逻辑删除标记（0 未删 / 1 已删）", example = "0")
    private Integer isDeleted;

    @TableField(exist = false)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(description = "派生字段：是否已挂载到全局共享插件链", example = "true")
    private Boolean inSharedChain;

    @TableField(exist = false)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(description = "派生字段：已绑定的路由数量", example = "3")
    private Integer routeCount;
}
