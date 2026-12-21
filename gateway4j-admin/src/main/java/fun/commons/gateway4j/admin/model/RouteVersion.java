package fun.commons.gateway4j.admin.model;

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
 * 路由版本快照（gw_route_version）：记录每次发布 / 下线 / 回滚时路由的完整配置快照
 * （含 SCG 谓词/过滤器、分发条件与路由级插件绑定及生效配置），供发布前变更对比
 * （publish-diff）、版本时间线与一键回滚使用。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("gw_route_version")
public class RouteVersion {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long routeId;

    private Long configVersion;

    /** PUBLISH / OFFLINE / ROLLBACK */
    private String changeType;

    @Builder.Default
    @TableField(typeHandler = JsonbTypeHandler.class)
    private String snapshotData = "{}";

    private String changeDescription;

    @Builder.Default
    private String actor = "system";

    private OffsetDateTime publishedAt;
}
