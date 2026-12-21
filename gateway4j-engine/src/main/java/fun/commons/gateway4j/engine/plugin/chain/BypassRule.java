package fun.commons.gateway4j.engine.plugin.chain;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;

/**
 * 通用插件动态放行/跳过规则模型（全插件共用，配置键 {@code bypassRules}）。
 *
 * <p>命中任意一条启用的规则时，{@link ConfiguredPlugin#skip} 返回 {@code true}，
 * 跳过当前插件直接进入插件链下一个插件。</p>
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class BypassRule {

    /** 规则/项目名称（便于展示与排障日志）。 */
    private String name;
    /** 单条规则开关，默认 true。 */
    private boolean enabled = true;
    /** 适用目标域名（空或 * 表示不限；支持精确、*.example.com 泛域名与逗号分隔多域名）。 */
    private String target;
    /** 多条件组合逻辑：AND（全部满足，默认）或 OR（任一满足）。 */
    private String logic = "AND";
    /** 条件列表（至少 1 条才生效）。 */
    private List<BypassCondition> conditions;

    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public String getTarget() { return target; }
    public void setTarget(String target) { this.target = target; }
    public String getLogic() { return logic; }
    public void setLogic(String logic) { this.logic = logic; }
    public List<BypassCondition> getConditions() { return conditions; }
    public void setConditions(List<BypassCondition> conditions) { this.conditions = conditions; }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class BypassCondition {
        /**
         * 条件类型：URL / HOST / METHOD / HEADER / QUERY / COOKIE / CLIENT_IP / SPEL / GROOVY。
         */
        private String type;
        /**
         * 操作符：
         * - URL: PREFIX / EXACT / ANT / CONTAINS / REGEX / EXT
         * - HOST: EXACT / WILDCARD / REGEX
         * - METHOD: IN / NOT_IN
         * - HEADER / QUERY / COOKIE: EQ / NE / CONTAINS / PREFIX / REGEX / EXISTS / NOT_EXISTS
         * - CLIENT_IP: EQ / CIDR
         */
        private String operator;
        /** 键名（HEADER / QUERY / COOKIE 使用）。 */
        private String key;
        /** 匹配值（SPEL 可填 expression 或 value）。 */
        private String value;
        /** 脚本/表达式正文（GROOVY 或 SPEL 使用；若为空则回落 value）。 */
        private String script;

        public String getType() { return type; }
        public void setType(String type) { this.type = type; }
        public String getOperator() { return operator; }
        public void setOperator(String operator) { this.operator = operator; }
        public String getKey() { return key; }
        public void setKey(String key) { this.key = key; }
        public String getValue() { return value; }
        public void setValue(String value) { this.value = value; }
        public String getScript() { return script; }
        public void setScript(String script) { this.script = script; }
    }
}
