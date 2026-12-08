package fun.commons.gateway4j.engine.plugin.chain;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import fun.commons.gateway4j.common.util.JsonUtils;

/**
 * 生效配置合并（S24 位置模型 / 契约 §16.7 目标模型 4 / ADR-023）：
 *
 * <pre>生效配置 = 定义配置（gw_plugin.config） ‖ 位置覆盖配置（gw_route_plugin_binding.binding_config）</pre>
 *
 * <p>两个 JSON <b>对象</b>的浅合并：override 同名键整体覆盖（不做深合并）。
 * 边界（fail-open，永不让一条坏配置拖垮链装配）：</p>
 * <ul>
 *   <li>override 为 null / 空白 / 非法 JSON / 非对象 → 原样返回 definition；</li>
 *   <li>definition 非法而 override 合法 → 原样返回 override；</li>
 *   <li>都非法 → {@code "{}"}。</li>
 * </ul>
 *
 * <p>仅当两侧都是合法对象时才重序列化，输出<b>紧凑 JSON</b>（生效配置串会作为
 * PluginConfig.config() 交给插件、B4/B5 起还作资源类插件的解析缓存键，必须规范化）。</p>
 */
public final class EffectiveConfigs {

    private EffectiveConfigs() {
    }

    /**
     * 浅合并定义配置与位置覆盖配置。{@code definitionJson} / {@code overrideJson} 均可
     * 为 null（位置无覆盖、定义无配置都是常态）。
     */
    public static String merge(String definitionJson, String overrideJson) {
        ObjectNode definition = parseObject(definitionJson);
        ObjectNode override = parseObject(overrideJson);
        if (override == null) {
            return definition != null ? definitionJson : "{}";
        }
        if (definition == null) {
            return overrideJson;
        }
        // LinkedHashMap 语义：definition 键序在前，override 同名键原地覆盖、新键追加
        ObjectNode merged = JsonUtils.mapper().createObjectNode();
        merged.setAll(definition);
        merged.setAll(override);
        return JsonUtils.toCompactJson(merged);
    }

    /**
     * 解析 JSON 对象；null / 空白 / 非法 JSON / 非对象（数组、标量）一律返回
     * {@code null}（视同「无配置」，走边界规则）。
     */
    private static ObjectNode parseObject(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            JsonNode node = JsonUtils.mapper().readTree(json);
            return node != null && node.isObject() ? (ObjectNode) node : null;
        } catch (Exception e) {
            return null;
        }
    }
}
