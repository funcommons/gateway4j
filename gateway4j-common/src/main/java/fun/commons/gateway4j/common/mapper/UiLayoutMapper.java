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
     * <p>损坏收敛（S27-B1-F）：存量行非手工改库不应损坏；一旦 layout_json 顶层或
     * positions 段不是 JSON 对象，本语句按「空 positions」处理——jsonb_typeof 守卫把
     * 内容<b>收敛回</b> {@code {"v":1,"positions":{…}}} 合法形状（与读侧
     * LayoutPositions.storedKeys / UiLayoutService#recordOf 的「损坏按空集计」同口径），
     * 而不是抛 SQL 错（标量根 jsonb_set 报 cannot set path in scalar）或把补丁对象
     * 追加进数组（jsonb ‖ 对数组是元素追加）。</p>
     *
     * <p>条目上限 SQL 侧守卫（S27-B1-F）：应用层预检（UiLayoutService#enforceEntryLimit）
     * 是「读-算-写」三步，同 key 并发过检有窄竞窗；DO UPDATE 的 WHERE 对<b>合并后</b>
     * positions 复核 ≤ {@code maxEntries}（调用方传 {@code LayoutPositions#MAX_ENTRIES}），
     * 超限整条 UPDATE 跳过——<b>返回 0</b>（调用方据此转 10100，内容与 version 零变更）；
     * WHERE 为假不影响 insert 臂（首写只含补丁节点，上限由调用方预检保证）。</p>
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
            + " layout_json = CASE"
            + "   WHEN jsonb_typeof(gw_ui_layout.layout_json) = 'object'"
            + "   THEN jsonb_set(gw_ui_layout.layout_json, '{positions}',"
            + "     COALESCE(CASE WHEN jsonb_typeof(gw_ui_layout.layout_json->'positions') = 'object'"
            + "                   THEN gw_ui_layout.layout_json->'positions' END, '{}'::jsonb)"
            + "     - CAST(#{deletedKeys} AS text[]) || CAST(#{positionsPatch} AS jsonb))"
            + "   ELSE jsonb_build_object('v', 1, 'positions', CAST(#{positionsPatch} AS jsonb))"
            + " END,"
            + " version = gw_ui_layout.version + 1,"
            + " updated_by = EXCLUDED.updated_by"
            + " WHERE (SELECT count(*) FROM jsonb_object_keys("
            + "   COALESCE(CASE WHEN jsonb_typeof(gw_ui_layout.layout_json->'positions') = 'object'"
            + "                 THEN gw_ui_layout.layout_json->'positions' END, '{}'::jsonb)"
            + "   - CAST(#{deletedKeys} AS text[]) || CAST(#{positionsPatch} AS jsonb)))"
            + "   <= #{maxEntries}")
    int mergePatch(@Param("layoutKey") String layoutKey,
                   @Param("positionsPatch") String positionsPatch,
                   @Param("deletedKeys") String deletedKeys,
                   @Param("updatedBy") String updatedBy,
                   @Param("maxEntries") int maxEntries);
}
