package fun.commons.gateway4j.common.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import fun.commons.gateway4j.common.util.JsonbTypeHandler;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.OffsetDateTime;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("gw_route_plugin_binding")
@Schema(description = "插件绑定位置实体（route_id 为空表示共享链位置，非空表示绑定到具体路由）")
public class RoutePluginBinding {

    @TableId(type = IdType.AUTO)
    @Schema(description = "绑定记录主键 ID", example = "36")
    private Long id;

    @Schema(description = "目标路由 ID（null 表示全局共享插件链）", example = "2133463966228357122")
    private Long routeId;

    @Schema(description = "绑定的插件定义主键 ID", example = "12")
    private Long pluginId;

    @Builder.Default
    @Schema(description = "执行顺序（升序执行，数值越小越先执行）", example = "1")
    private Integer sortOrder = 0;

    @Builder.Default
    @TableField(typeHandler = JsonbTypeHandler.class)
    @Schema(description = "位置级覆盖配置 JSON 字符串（与插件默认配置浅合并，留空 {} 表示沿用默认配置）", example = "{\"org\":\"研发中心\"}")
    private String bindingConfig = "{}";

    @Schema(description = "创建时间", example = "2026-12-18T10:00:00+08:00")
    private OffsetDateTime createdAt;

    @Schema(description = "最后更新时间", example = "2026-12-18T10:30:00+08:00")
    private OffsetDateTime updatedAt;

    @TableLogic
    @Schema(description = "逻辑删除标记（0 未删 / 1 已删）", example = "0")
    private Integer isDeleted;
}
