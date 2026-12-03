package fun.commons.gateway4j.engine.route.predicate;

import fun.commons.gateway4j.engine.route.ScgDefinitionCheck;
import fun.commons.gateway4j.engine.route.filter.ScgRouteFilterSupport;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.filter.GatewayFilter;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * S20-B4 质量门禁收尾：JaCoCo 引擎模块 LINE 90% 阈值（gateway4j-engine/pom
 * quality profile）在 HEAD 上以 0.8984 惜败（B3 报告口径的 90.0% 为四舍五入值）。
 * 本类补的是<b>既有公共 API 的空白分支</b>（blank 拒收 / recoverName 截断 /
 * isBlankValue 各型 / DenyFilter toString / describe SPEL 分支），不改任何
 * 主代码、不动阈值——按 B3 纪律用测试补足而不是调门槛放过。
 */
class ScgSupportCoverageGapTest {

    private final ScgRoutePredicateSupport predicateSupport = new ScgRoutePredicateSupport();
    private final ScgRouteFilterSupport filterSupport = new ScgRouteFilterSupport();

    /** blank 谓词定义串拒收（防御分支）。 */
    @Test
    void buildPredicateRejectsBlankDefinition() {
        assertThrows(IllegalArgumentException.class, () -> predicateSupport.buildPredicate("   "));
        assertThrows(IllegalArgumentException.class, () -> predicateSupport.buildPredicate(null));
    }

    /** recoverName：取首个 '=' 之前并 trim（'=' 存在且不在行首的分支）。 */
    @Test
    void recoverNameTrimsBeforeEquals() {
        assertEquals("Method", ScgRoutePredicateSupport.recoverName("Method = GET"));
        assertEquals("", ScgRoutePredicateSupport.recoverName("=value"), "'=' 在行首 → 名为空串");
    }

    /** isBlankValue 各型：null / CharSequence / 空集合 / 空数组 / 其它类型。 */
    @Test
    void isBlankValueCoversAllShapes() {
        assertTrue(ScgRoutePredicateSupport.isBlankValue(null));
        assertTrue(ScgRoutePredicateSupport.isBlankValue("   "));
        assertTrue(ScgRoutePredicateSupport.isBlankValue(""));
        assertTrue(ScgRoutePredicateSupport.isBlankValue(List.of()));
        assertTrue(ScgRoutePredicateSupport.isBlankValue(new String[0]));
        assertFalse(ScgRoutePredicateSupport.isBlankValue("x"));
        assertFalse(ScgRoutePredicateSupport.isBlankValue(List.of("a")));
        assertFalse(ScgRoutePredicateSupport.isBlankValue(new String[]{"a"}));
        assertFalse(ScgRoutePredicateSupport.isBlankValue(new Object()), "非字符串/集合/数组 → 视为非空");
    }

    /** blank 过滤器定义串拒收 + DenyFilter 自描述（管理面展示用）。 */
    @Test
    void buildFilterRejectsBlankAndDenyFilterDescribesItself() {
        assertThrows(IllegalArgumentException.class, () -> filterSupport.buildFilter("  ", "1"));
        assertThrows(IllegalArgumentException.class, () -> filterSupport.buildFilter(null, "1"));

        GatewayFilter deny = filterSupport.buildFilter("SetStatus=not-a-status", "1");
        assertTrue(deny.toString().contains("DenyFilter"),
                "拒行 filter 的 toString 应自标识（日志可读）：" + deny);
    }

    /** check()：SPEL 拒绝走 describe 的 SPEL 文案；空白串同回 INVALID（不进 describe）。 */
    @Test
    void filterCheckReportsSpelAndBlank() {
        ScgDefinitionCheck spel = filterSupport.check("AddRequestHeader=X-Foo, #{T(java.lang.Runtime)}", "1");
        assertEquals(ScgDefinitionCheck.Status.INVALID, spel.status(), "SpEL 定义串 = INVALID");
        assertTrue(spel.message().contains("SpEL"), spel.message());

        ScgDefinitionCheck blank = filterSupport.check("   ", "1");
        assertEquals(ScgDefinitionCheck.Status.INVALID, blank.status());
        assertTrue(blank.message().contains("为空"), blank.message());
    }
}
