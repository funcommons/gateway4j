package fun.commons.gateway4j.engine.route;

import java.util.Collection;

/**
 * S13-B3：一条 SCG 定义串的<b>无副作用诊断结果</b>。
 *
 * <p>由 {@code ScgRoutePredicateSupport#check} / {@code ScgRouteFilterSupport#check}
 * 产出——与 {@code build*} 共用同一段判定逻辑，但<b>不打 WARN、不构建谓词/过滤器
 * 之外做任何缓存或注册</b>，供管理面（scg-validate / scg-capabilities）回答
 * 「这条定义串合法吗」。三种状态：</p>
 * <ul>
 *   <li><b>OK</b>：名字在支持名单且参数齐备、可绑定；</li>
 *   <li><b>UNKNOWN</b>：名字不在支持名单（{@link #suggestion} 给编辑距离最近的支持名，
 *       没有距离 ≤2 的候选时为 null）；</li>
 *   <li><b>INVALID</b>：名字支持但参数坏（解析/归一化/绑定/校验/应用失败，或空白串），
 *       {@link #message} 用中文一句话给原因。</li>
 * </ul>
 *
 * <p>「SCG 自带但本仓不收」的名字（CircuitBreaker / RequestRateLimiter 等）在本类
 * 也是 UNKNOWN——是否升级为 UNSUPPORTED（带 alternative）由管理面按能力名单判定，
 * 引擎不持有「不收名单」（单一事实源在 {@code ScgRouteFilterSupport} 类 javadoc）。</p>
 */
public record ScgDefinitionCheck(String definition, String name, Status status,
                                 String message, String suggestion) {

    public enum Status { OK, UNKNOWN, INVALID }

    public static ScgDefinitionCheck ok(String definition, String name) {
        return new ScgDefinitionCheck(definition, name, Status.OK, null, null);
    }

    public static ScgDefinitionCheck invalid(String definition, String name, String message) {
        return new ScgDefinitionCheck(definition, name, Status.INVALID, message, null);
    }

    /** UNKNOWN：{@code suggestion} 取编辑距离最近（≤2）的支持名，没有则 null。 */
    public static ScgDefinitionCheck unknown(String definition, String name, String message,
                                             Collection<String> supportedNames) {
        return new ScgDefinitionCheck(definition, name, Status.UNKNOWN, message,
                nearestSupportedName(name, supportedNames));
    }

    /**
     * 编辑距离（Levenshtein，经典 DP，逐字符代价 1）最近的候选名；最小距离 &gt; 2 时
     * 返回 null（「没有像的就不瞎建议」）。并列时取字典序最小者（决定论）。
     */
    public static String nearestSupportedName(String name, Collection<String> candidates) {
        if (name == null || name.isBlank() || candidates == null || candidates.isEmpty()) {
            return null;
        }
        String best = null;
        int bestDistance = Integer.MAX_VALUE;
        for (String candidate : candidates) {
            int distance = levenshtein(name, candidate);
            if (distance < bestDistance || (distance == bestDistance && best != null
                    && candidate.compareTo(best) < 0)) {
                best = candidate;
                bestDistance = distance;
            }
        }
        return bestDistance <= 2 ? best : null;
    }

    /** Levenshtein 编辑距离（插入/删除/替换各 1，最小实现）。 */
    static int levenshtein(String left, String right) {
        int[] previous = new int[right.length() + 1];
        int[] current = new int[right.length() + 1];
        for (int j = 0; j <= right.length(); j++) {
            previous[j] = j;
        }
        for (int i = 1; i <= left.length(); i++) {
            current[0] = i;
            for (int j = 1; j <= right.length(); j++) {
                int substitution = previous[j - 1] + (left.charAt(i - 1) == right.charAt(j - 1) ? 0 : 1);
                current[j] = Math.min(Math.min(previous[j] + 1, current[j - 1] + 1), substitution);
            }
            int[] swap = previous;
            previous = current;
            current = swap;
        }
        return previous[right.length()];
    }
}
