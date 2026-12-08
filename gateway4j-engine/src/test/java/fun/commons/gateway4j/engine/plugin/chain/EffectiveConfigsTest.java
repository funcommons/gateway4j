package fun.commons.gateway4j.engine.plugin.chain;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 生效配置合并契约（S24 位置模型 / 契约 §16.7 目标模型 4）：
 *
 * <pre>生效配置 = 定义配置 ‖ 位置覆盖配置（JSON 对象<b>浅</b>合并，位置同名键覆盖）</pre>
 *
 * 边界：override 为 null / 空 / 非法 JSON → 返回 definition；definition 非法而
 * override 合法 → 返回 override；都非法 → {@code "{}"}。非对象 JSON（数组 / 标量）
 * 视同非法（对象之间才有浅合并）。
 */
class EffectiveConfigsTest {

    @Test
    void overrideWinsOnSameKeyDefinitionKeysKept() {
        String merged = EffectiveConfigs.merge("{\"a\":1,\"b\":2}", "{\"b\":3,\"c\":4}");
        assertEquals(mapOf("a", 1, "b", 3, "c", 4), parse(merged),
                "浅合并：override 同名键覆盖，definition 独有键保留");
    }

    @Test
    void shallowMergeReplacesNestedObjectWholesale() {
        String merged = EffectiveConfigs.merge("{\"x\":{\"p\":1}}", "{\"x\":{\"q\":2}}");
        assertEquals(mapOf("x", mapOf("q", 2)), parse(merged),
                "浅合并不做深合并：嵌套对象整体被 override 同名键替换");
    }

    @Test
    void nullOverrideReturnsDefinitionAsIs() {
        String definition = "{\"a\":1}";
        assertEquals(definition, EffectiveConfigs.merge(definition, null),
                "override 为 null → 原样返回 definition");
    }

    @Test
    void blankOverrideReturnsDefinitionAsIs() {
        String definition = "{\"a\":1}";
        assertEquals(definition, EffectiveConfigs.merge(definition, "   "),
                "override 为空白 → 原样返回 definition");
    }

    @Test
    void invalidOverrideReturnsDefinitionAsIs() {
        String definition = "{\"a\":1}";
        assertEquals(definition, EffectiveConfigs.merge(definition, "not-json"),
                "override 非法 JSON → 原样返回 definition");
    }

    @Test
    void emptyObjectOverrideIsNoOp() {
        String definition = "{\"a\":1}";
        assertEquals(parse(definition), parse(EffectiveConfigs.merge(definition, "{}")),
                "override 为 {} → 生效配置就是 definition（键值一致）");
    }

    @Test
    void invalidDefinitionWithValidOverrideReturnsOverride() {
        String override = "{\"a\":1}";
        assertEquals(override, EffectiveConfigs.merge("not-json", override),
                "definition 非法而 override 合法 → 返回 override");
    }

    @Test
    void bothInvalidYieldsEmptyObject() {
        assertEquals("{}", EffectiveConfigs.merge("not-json", "also-bad"),
                "都非法 → {}");
        assertEquals("{}", EffectiveConfigs.merge(null, null),
                "都缺 → {}");
        assertEquals("{}", EffectiveConfigs.merge(null, "   "),
                "definition 缺、override 空白 → {}");
    }

    @Test
    void nullDefinitionWithValidOverrideReturnsOverride() {
        String override = "{\"a\":1}";
        assertEquals(override, EffectiveConfigs.merge(null, override),
                "definition 为 null → 生效配置就是位置覆盖");
    }

    @Test
    void nonObjectJsonIsTreatedAsInvalid() {
        assertEquals("{}", EffectiveConfigs.merge("[1,2]", null),
                "数组不是对象 → 视同非法 → {}");
        assertEquals("{}", EffectiveConfigs.merge(null, "5"),
                "标量不是对象 → 视同非法 → {}");
    }

    @Test
    void mergedOutputIsCompactJson() {
        String merged = EffectiveConfigs.merge("{\n  \"a\" : 1\n}", "{\"b\":2}");
        assertFalse(merged.contains("\n"), "合并输出为紧凑 JSON（配置串作缓存键，必须规范化）");
        assertEquals(mapOf("a", 1, "b", 2), parse(merged));
    }

    private static Map<String, Object> parse(String json) {
        try {
            return fun.commons.gateway4j.common.util.JsonUtils.mapper()
                    .readValue(json, new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() {});
        } catch (Exception e) {
            throw new IllegalStateException("test json invalid: " + json, e);
        }
    }

    private static Map<String, Object> mapOf(Object... kv) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            map.put((String) kv[i], kv[i + 1]);
        }
        return map;
    }
}
