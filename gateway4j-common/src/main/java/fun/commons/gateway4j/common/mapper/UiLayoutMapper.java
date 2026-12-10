package fun.commons.gateway4j.common.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import fun.commons.gateway4j.common.model.UiLayout;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface UiLayoutMapper extends BaseMapper<UiLayout> {

    /**
     * 布局补丁合并 upsert（S27-B1「多用户并发各改不同节点互不覆盖」的 DB 侧保证）：
     * <b>整条语句原子</b>——首写建行（version=1，layout_json 由补丁构成）；已存在时在
     * <b>已存值的 positions 上做段内合并</b>（删指定键 → 并上补丁节点），后写不会整行
     * 覆盖前写，version 在 SQL 内自增（读侧永远拿到递增后的值）。
     *
     * <p>参数口径：{@code positionsPatch} = 只含非 null 项的 JSON 对象串
     * （{@code {"<nodeKey>":{"x":…,"y":…}}}，LayoutPositions 产出）；{@code deletedKeys}
     * = PostgreSQL text[] 字面量（{@code {"a","b"}}，空删 = "{}"，键已按
     * {@code ^[A-Za-z0-9_.:-]{1,64}$} 白名单校验，无引号 / 逗号注入面）。
     * updated_at 由 {@code trg_gw_ui_layout_updated_at} 触发器维护，不在本语句显式写。</p>
     */
    @Insert("INSERT INTO gw_ui_layout (layout_key, layout_json, version, updated_by)"
            + " VALUES (#{layoutKey}, jsonb_build_object('v', 1, 'positions', CAST(#{positionsPatch} AS jsonb)),"
            + " 1, #{updatedBy})"
            + " ON CONFLICT (layout_key) DO UPDATE SET"
            + " layout_json = jsonb_set(gw_ui_layout.layout_json, '{positions}',"
            + "   COALESCE(gw_ui_layout.layout_json->'positions', '{}'::jsonb)"
            + "   - CAST(#{deletedKeys} AS text[]) || CAST(#{positionsPatch} AS jsonb)),"
            + " version = gw_ui_layout.version + 1,"
            + " updated_by = EXCLUDED.updated_by")
    int mergePatch(@Param("layoutKey") String layoutKey,
                   @Param("positionsPatch") String positionsPatch,
                   @Param("deletedKeys") String deletedKeys,
                   @Param("updatedBy") String updatedBy);
}
