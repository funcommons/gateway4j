package fun.commons.gateway4j.common.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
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
@TableName("gw_route_condition")
@Schema(description = "路由分发条件（连接父级 DISPATCH 路由与目标子路由的匹配规则）")
public class RouteCondition {

    @TableId(type = IdType.AUTO)
    @Schema(description = "条件主键 ID", example = "101")
    private Long id;

    @Schema(description = "所属源（父级）分发路由 ID", example = "2133463966228357120")
    private Long routeId;

    @Schema(description = "命中后转发的目标子路由 ID", example = "2133463966228357122")
    private Long targetRouteId;

    @Schema(description = "条件类型：PATH / HEADER / QUERY / METHOD / COOKIE / REMOTE_ADDR / WEIGHT", allowableValues = {"PATH", "HEADER", "QUERY", "METHOD", "COOKIE", "REMOTE_ADDR", "WEIGHT"}, example = "HEADER")
    private String conditionType;

    @Schema(description = "比较操作符：EQ / NE / PREFIX / REGEX / IN / EXISTS", allowableValues = {"EQ", "NE", "PREFIX", "REGEX", "IN", "EXISTS"}, example = "EQ")
    private String operator;

    @Schema(description = "匹配键名（如 Header 名 X-Env 或 Query 参数名；PATH/WEIGHT 类型可为空）", example = "X-Canary")
    private String conditionKey;

    @Schema(description = "期望匹配值（如路径模式、Header 值或权重数字）", example = "true")
    private String conditionValue;

    @Builder.Default
    @Schema(description = "同源路由下多条条件的求值优先级（数值越小越先匹配）", example = "1")
    private Integer priority = 0;

    @Schema(description = "创建时间", example = "2026-12-18T10:00:00+08:00")
    private OffsetDateTime createdAt;
}
