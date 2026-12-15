package fun.commons.gateway4j.common.model;

import com.baomidou.mybatisplus.annotation.*;
import com.fasterxml.jackson.annotation.JsonInclude;
import fun.commons.gateway4j.common.util.JsonbTypeHandler;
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
    private Long id;

    private String routeName;

    private String routeType;

    /** 一等公民域名匹配（如 api.example.com 或 *.example.com；多域名逗号分隔；空则不限域名） */
    private String host;

    private String path;

    private String upstreamUrl;

    @Builder.Default
    private String status = "DRAFT";

    private Long parentRouteId;

    @Builder.Default
    private Integer sortOrder = 0;

    private String remark;

    @Builder.Default
    private String tags = "";

    /**
     * S12-7a：SCG {@code RouteDefinition.metadata}（{@code Map<String,Object>}）的
     * gateway4j 落点 —— JSONB 列（V1.7.1 起），实体持 JSON 字符串（写经
     * {@link JsonbTypeHandler}，读 PG JDBC getString 直出），引擎注册路由时解析成
     * {@code Map} 透传给 SCG {@code Route.metadata}（可被 SCG
     * {@code RouteLocator.matchMetadata} 消费）。
     */
    @Builder.Default
    @TableField(typeHandler = JsonbTypeHandler.class)
    private String metadata = "{}";

    /**
     * P2-2 多环境：环境标识（V1.4.1 起落库，缺省 {@link #DEFAULT_ENVIRONMENT}；
     * 唯一索引 (environment, route_name) WHERE is_deleted = 0 —— 同环境内同名即拒绝）。
     */
    @Builder.Default
    private String environment = Route.DEFAULT_ENVIRONMENT;

    @Builder.Default
    private Long configVersion = 0L;

    private OffsetDateTime createdAt;

    private OffsetDateTime updatedAt;

    @TableLogic
    private Integer isDeleted;

    /**
     * S13-B1：SCG 原生谓词定义串（{@code gw_route_predicate.definition}，按
     * sort_order→id 有序）——管理面读模型瞬态字段：路由详情 GET /v1/routes/{id}、
     * PATCH 响应由 admin 侧装载服务（RouteScgService）填充；列表树节点随
     * {@code Map} 另行携带。非落库列，其它返回 Route 的端点不填充（保持 null，
     * NON_NULL 序列化不出现在响应里——既有端点零变化）。
     */
    @TableField(exist = false)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private List<String> predicates;

    /** S13-B1：SCG 原生 filter 定义串（{@code gw_route_filter.definition}，口径同 {@link #predicates}）。 */
    @TableField(exist = false)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private List<String> filters;

    /**
     * S13-B3：遮蔽诊断告警（每条 {route_id, route_name, path, route_type, level,
     * message}）——路由详情 GET /v1/routes/{id} 由 admin 侧 ShadowCheckService 填充，
     * <b>仅已发布 BACKEND 路由非空</b>（DISPATCH 与草稿为空数组，键恒存在）；列表树
     * 节点随 {@code Map} 另行携带。非落库列，其它返回 Route 的端点不填充（保持 null，
     * NON_NULL 序列化不出现在响应里——既有端点零变化）。
     */
    @TableField(exist = false)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private List<Map<String, Object>> shadowWarnings;
}
