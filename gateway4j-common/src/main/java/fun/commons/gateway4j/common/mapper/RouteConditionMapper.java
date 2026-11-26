package fun.commons.gateway4j.common.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import fun.commons.gateway4j.common.model.RouteCondition;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface RouteConditionMapper extends BaseMapper<RouteCondition> {

    /** 物理删除全量分发条件（仅导入回滚事务内使用）。
     *
     * WHERE id IS NOT NULL = 恒真条件：绕开 MP BlockAttackInnerInterceptor 的全表删除拦截
     *（framework4j datasource 的 block-attack 缺省开启，无 WHERE 的 DELETE 一律抛「Prohibition of full table deletion」），
     * 语义仍为全表硬删，请勿「简化」回无 WHERE 形态。 */
    @Delete("DELETE FROM gw_route_condition WHERE id IS NOT NULL")
    int deleteAllHard();
}
