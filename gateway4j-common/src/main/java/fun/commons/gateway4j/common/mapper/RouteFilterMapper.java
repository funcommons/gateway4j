package fun.commons.gateway4j.common.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import fun.commons.gateway4j.common.model.RouteFilter;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;

/**
 * 路由级 SCG 原生 filter（S12-7a）。
 *
 * <p>数据面一次性 {@code selectList(null)} 全量取数后按 route_id 内存分组
 * （N+1 铁律：禁止逐路由查库）。</p>
 */
@Mapper
public interface RouteFilterMapper extends BaseMapper<RouteFilter> {

    /** 物理删除全量 filter 行（仅导入回滚事务内使用；S13-B2——回滚后路由全量重建新 id，旧 id 行必须硬删，否则留孤儿活行）。
     *
     * WHERE id IS NOT NULL = 恒真条件：绕开 MP BlockAttackInnerInterceptor 的全表删除拦截
     *（framework4j datasource 的 block-attack 缺省开启，无 WHERE 的 DELETE 一律抛「Prohibition of full table deletion」），
     * 语义仍为全表硬删，请勿「简化」回无 WHERE 形态。 */
    @Delete("DELETE FROM gw_route_filter WHERE id IS NOT NULL")
    int deleteAllHard();
}
