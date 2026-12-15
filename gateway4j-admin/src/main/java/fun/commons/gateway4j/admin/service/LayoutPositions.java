package fun.commons.gateway4j.admin.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import fun.commons.framework4j.api.ApiCode;
import fun.commons.framework4j.web.ApiException;
import fun.commons.gateway4j.common.util.JsonUtils;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * positions 入参校验与补丁产物（S27-B1，BindingConfigs 同款风格——纯入参校验统一
 * 钉在 {@code PARAM_ERROR(10100)}，不新造错误码）。
 *
 * <p>PATCH body 的 {@code positions} 形状：{@code {"<nodeKey>": {"x":…,"y":…} | null}}。
 * 校验规则（票面）：{@code positions} 必须是 JSON 对象（空对象 = 无操作）；每个
 * {@code nodeKey} 匹配 {@code ^[A-Za-z0-9_.:-]{1,64}$}；{@code x}/{@code y} 必须是
 * 有限数字且绝对值 ≤ 1e6。{@code null} 值表示<b>删除该节点位置</b>（落 SQL 的 text[]
 * 删除键，而非 JSON null——jsonb {@code ||} 对 null 值是置 null 不是删键，必须拆开）。
 * 合法集合项规范化为只含 x/y 两键的节点（多余字段丢弃，数值字面量原样保留）。</p>
 *
 * <p>产物 {@link Patch#positionsPatch()}（只含非 null 项的 JSON 对象串）与
 * {@link Patch#deletedKeys()}（PostgreSQL text[] 字面量）直接喂
 * {@code UiLayoutMapper#mergePatch} 的 CAST 参数——白名单保证了键里没有引号 / 逗号 /
 * 反斜杠，字面量拼接无注入面。</p>
 */
public final class LayoutPositions {

    /** 合并后 positions 条目数上限（票面 1000，超出 → 10100）。 */
    public static final int MAX_ENTRIES = 1000;

    /** 坐标绝对值上限（票面：有限数字且绝对值 ≤ 1e6）。 */
    public static final double MAX_COORD = 1_000_000d;

    /** nodeKey 白名单（票面 {@code ^[A-Za-z0-9_.:-]{1,64}$}）。 */
    public static final Pattern NODE_KEY = Pattern.compile("^[A-Za-z0-9_.:-]{1,64}$");

    private LayoutPositions() {
    }

    /**
     * 校验并解析 PATCH 的 positions 节点（可以是 PATCH body 本身，函数只取
     * {@code positions} 字段）：一切坏形状（缺失 / null / 数组 / 标量）→ 10100。
     * 返回的补丁里 sets 与 deletes 按键互斥（同一 nodeKey 在 JSON 对象里只出现一次，
     * Jackson readTree 对重复键取后者）。
     */
    public static Patch parse(JsonNode body) {
        JsonNode positionsNode = body == null ? null : body.path("positions");
        if (positionsNode == null || positionsNode.isNull() || !positionsNode.isObject()) {
            throw new ApiException(ApiCode.PARAM_ERROR,
                    "positions 必须是 JSON 对象（{<nodeKey>: {\"x\":…,\"y\":…} | null}）");
        }
        Map<String, JsonNode> sets = new LinkedHashMap<>();
        Set<String> deletes = new LinkedHashSet<>();
        var fields = positionsNode.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> entry = fields.next();
            String nodeKey = entry.getKey();
            if (nodeKey == null || !NODE_KEY.matcher(nodeKey).matches()) {
                throw new ApiException(ApiCode.PARAM_ERROR,
                        "nodeKey 非法：" + nodeKey + "（须匹配 ^[A-Za-z0-9_.:-]{1,64}$）");
            }
            JsonNode value = entry.getValue();
            if (value.isNull()) {
                deletes.add(nodeKey);
                continue;
            }
            if (!value.isObject()) {
                throw new ApiException(ApiCode.PARAM_ERROR,
                        "节点位置必须是对象（{\"x\":…,\"y\":…}）或 null：" + nodeKey);
            }
            sets.put(nodeKey, canonicalPosition(nodeKey, value));
        }
        return new Patch(sets, deletes, writeSetsJson(sets), toPgTextArray(deletes));
    }

    /**
     * 补丁产物（{@code mergePatch} 的实参集）：{@code sets} = 非空项（键 → 规范化节点），
     * {@code deletes} = 删除键，{@code positionsPatch} = sets 的 JSON 串（空补丁 = "{}"），
     * {@code deletedKeys} = PG text[] 字面量（空删 = "{}"）。
     */
    public record Patch(Map<String, JsonNode> sets, Set<String> deletes,
                        String positionsPatch, String deletedKeys) {

        /** sets / deletes 全空 = 空补丁（无操作，Service 层短路直接回显当前记录）。 */
        public boolean isEmpty() {
            return sets.isEmpty() && deletes.isEmpty();
        }

        /** 访问器返回不可变副本（SpotBugs EI_EXPOSE_REP：调用方改动不得回写）。 */
        @Override
        public Map<String, JsonNode> sets() {
            return sets == null ? null : Map.copyOf(sets);
        }

        /** 访问器返回不可变副本（同上）。 */
        @Override
        public Set<String> deletes() {
            return deletes == null ? null : Set.copyOf(deletes);
        }
    }

    /** x/y 校验 + 规范化：保留 x/y 以及可选的合法尺寸 w/h（其余字段丢弃）。 */
    private static JsonNode canonicalPosition(String nodeKey, JsonNode value) {
        ObjectNode canonical = JsonUtils.mapper().createObjectNode();
        canonical.set("x", requireCoord(nodeKey, "x", value.get("x")));
        canonical.set("y", requireCoord(nodeKey, "y", value.get("y")));
        JsonNode w = value.get("w");
        if (w != null && !w.isNull() && w.isNumber()) {
            double wv = w.doubleValue();
            if (Double.isFinite(wv) && wv >= 80 && wv <= 2000) {
                canonical.set("w", w);
            }
        }
        JsonNode h = value.get("h");
        if (h != null && !h.isNull() && h.isNumber()) {
            double hv = h.doubleValue();
            if (Double.isFinite(hv) && hv >= 36 && hv <= 1200) {
                canonical.set("h", h);
            }
        }
        return canonical;
    }

    /** 单坐标校验：必须存在、是数字、有限、绝对值 ≤ 1e6；返回原节点（字面量保真）。 */
    private static JsonNode requireCoord(String nodeKey, String axis, JsonNode node) {
        if (node == null || !node.isNumber()) {
            throw new ApiException(ApiCode.PARAM_ERROR,
                    "坐标 " + axis + " 缺失或不是数字（nodeKey=" + nodeKey + "）");
        }
        double v = node.asDouble();
        if (!Double.isFinite(v) || Math.abs(v) > MAX_COORD) {
            throw new ApiException(ApiCode.PARAM_ERROR,
                    "坐标 " + axis + " 必须是有限数字且绝对值 ≤ 1e6（nodeKey=" + nodeKey + "）");
        }
        return node;
    }

    /** 补丁 JSON 串（只含非 null 项，键序 = 提交序，紧凑形态；序列化失败属程序错误走 IllegalStateException）。 */
    private static String writeSetsJson(Map<String, JsonNode> sets) {
        try {
            return JsonUtils.toCompactJson(sets);
        } catch (Exception e) {
            throw new IllegalStateException("positions 补丁序列化失败", e);
        }
    }

    /**
     * PG text[] 字面量（{@code mergePatch} 的 CAST 参数）：键序排序（多次删除的字面量
     * 形态确定）；空删 / null → "{}"（SQL 侧 {@code - '{}'} 是无操作）。键已过
     * {@link #NODE_KEY} 白名单——无引号、逗号、反斜杠，逐键加引号拼接无注入面。
     */
    public static String toPgTextArray(Collection<String> keys) {
        if (keys == null || keys.isEmpty()) {
            return "{}";
        }
        List<String> sorted = new ArrayList<>(keys);
        Collections.sort(sorted);
        StringBuilder sb = new StringBuilder("{");
        for (int i = 0; i < sorted.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append('"').append(sorted.get(i)).append('"');
        }
        return sb.append('}').toString();
    }

    /**
     * 已存 layout_json 的 positions 键集（条目上限检查用）。存储串损坏（不应发生）按
     * 空集计——与 SQL 侧 {@code mergePatch} 的 {@code jsonb_typeof} 守卫同口径
     * （positions 非对象按空 positions 合并），写路径会把内容收敛回合法形状。
     */
    public static Set<String> storedKeys(String layoutJson) {
        try {
            JsonNode positions = JsonUtils.mapper().readTree(layoutJson).path("positions");
            Set<String> keys = new LinkedHashSet<>();
            positions.fieldNames().forEachRemaining(keys::add);
            return keys;
        } catch (JsonProcessingException | RuntimeException e) {
            return Set.of();
        }
    }
}
