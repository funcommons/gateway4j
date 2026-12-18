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
import java.util.List;
import java.util.Map;

@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@TableName("gw_route")
@Schema(description = "网关路由实体（支持域名/路径分发节点 DISPATCH 与上游服务节点 BACKEND）")
public class Route {

    /** P2-2 多环境：缺省环境标识（单环境部署全部路由均为该值，行为与多环境前一致）。 */
    public static final String DEFAULT_ENVIRONMENT = "default";

    /** P2-2 多环境：environment 白名单（与创建/更新请求的 @Pattern 口径一致）。 */
    public static final String ENVIRONMENT_PATTERN = "^[a-z0-9_-]{1,20}$";

    /**
     * P2-2 多环境：null/blank 归一为 default（存量行/旧包兼容口径）。
     * 注意：本 helper 必须放在 common——admin 树节点与 engine 装载共用，
     * admin 侧（无 spring-cloud-gateway classpath）不得引用 engine 的 ConfigService。
     */
    public static String environmentOr(String environment) {
        return environment == null || environment.isBlank() ? DEFAULT_ENVIRONMENT : environment;
    }

    @TableId(type = IdType.ASSIGN_ID)
    @Schema(description = "路由主键 ID（雪花 ID，JSON 序列化为字符串）", example = "2133463966228357122")
    private Long id;

    @Schema(description = "路由名称（同环境唯一）", example = "user_service_route")
    private String routeName;

    @Schema(description = "路由类型：DISPATCH（分发/域名/路径节点）或 BACKEND（后端上游服务节点）", allowableValues = {"DISPATCH", "BACKEND"}, example = "BACKEND")
    private String routeType;

    /** 一等公民域名匹配（如 api.example.com 或 *.example.com；多域名逗号分隔；空则不限域名） */
    @Schema(description = "匹配域名（支持 *、*.example.com 或具体域名，空表示不限域名）", example = "api.example.com")
    private String host;

    @Schema(description = "匹配路径模式（Ant 风格，须以 / 开头）", example = "/api/users/**")
    private String path;

    @Schema(description = "上游目标服务地址（BACKEND 路由必填，支持 http:// 或 https://）", example = "http://user-service:8080")
    private String upstreamUrl;

    @Builder.Default
    @Schema(description = "路由生命周期状态：DRAFT（草稿）/ PUBLISHED（已发布）/ OFFLINE（已下线）", allowableValues = {"DRAFT", "PUBLISHED", "OFFLINE"}, example = "PUBLISHED")
    private String status = "DRAFT";

    @Schema(description = "父级分发路由 ID（挂在某域名或路径分发节点下时填写）", example = "2133463966228357120")
    private Long parentRouteId;

    @Builder.Default
    @Schema(description = "匹配优先级排序值（数值越小优先级越高，0~9999）", example = "10")
    private Integer sortOrder = 0;

    @Schema(description = "备注说明（最长 200 字符，非空时在拓扑节点显示）", example = "用户中心核心接口")
    private String remark;

    @Builder.Default
    @Schema(description = "逗号分隔的业务标签", example = "prod,user")
    private String tags = "";

    @Builder.Default
    @TableField(typeHandler = JsonbTypeHandler.class)
    @Schema(description = "扩展元数据 JSON 字符串（透传至 SCG Route.metadata，含 node_role 等拓扑元信息）", example = "{\"node_role\":\"SERVICE\"}")
    private String metadata = "{}";

    @Builder.Default
    @Schema(description = "所属环境标识（默认 default）", example = "default")
    private String environment = Route.DEFAULT_ENVIRONMENT;

    @Builder.Default
    @Schema(description = "配置版本号（乐观锁版本，每次变更/发布递增）", example = "3")
    private Long configVersion = 0L;

    @Schema(description = "创建时间（ISO-8601）", example = "2026-12-18T10:00:00+08:00")
    private OffsetDateTime createdAt;

    @Schema(description = "最后更新时间（ISO-8601）", example = "2026-12-18T10:30:00+08:00")
    private OffsetDateTime updatedAt;

    @TableLogic
    @Schema(description = "逻辑删除标记（0 未删 / 1 已删）", example = "0")
    private Integer isDeleted;

    @TableField(exist = false)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(description = "SCG 原生准入谓词定义列表（详情/更新响应携带）", example = "[\"Method=GET,POST\",\"Header=X-Tenant,.*\"]")
    private List<String> predicates;

    @TableField(exist = false)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(description = "SCG 原生过滤器定义列表（详情/更新响应携带）", example = "[\"StripPrefix=1\",\"AddRequestHeader=X-From,gw\"]")
    private List<String> filters;

    @TableField(exist = false)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(description = "路由遮蔽诊断告警列表（仅已发布 BACKEND 路由可能非空）")
    private List<Map<String, Object>> shadowWarnings;
}
