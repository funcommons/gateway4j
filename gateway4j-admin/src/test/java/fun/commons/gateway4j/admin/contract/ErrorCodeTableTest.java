package fun.commons.gateway4j.admin.contract;

import fun.commons.framework4j.api.ApiCode;
import fun.commons.gateway4j.common.constant.ErrorCode;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * S20-B1 错误码表生成 + 防漂移钉（docs/reference/api-contract.md §2.5）：
 *
 * <ul>
 *   <li><b>生成块</b>：§2.5 的 {@code <!-- error-codes:begin --> … <!-- error-codes:end -->}
 *       区间由本测试从代码生成——项目 {@link ErrorCode} 全部常量 + 仓内
 *       {@code src/main/java} 实际引用到的 {@code ApiCode.XXX}（反射取码值与 message），
 *       按码值升序输出「码 | 常量 | message | 来源/段」四列表格。</li>
 *   <li><b>防漂移钉</b>：默认（不带 {@code -Dgateway4j.docgen=true}）比对生成块与文档现块
 *       （归一化空白），不一致即红——包括手改行、文档有而枚举没有的陈旧行、新码漏刷新。
 *       提示 {@code -Dgateway4j.docgen=true} 重写。</li>
 *   <li><b>刷新</b>：{@code mvn -pl gateway4j-admin -am test -Dtest=ErrorCodeTableTest
 *       -Dsurefire.failIfNoSpecifiedTests=false -Dgateway4j.docgen=true} 重写文档区间
 *       （{@code -am} 必带：否则用的是 ~/.m2 里的过期 common 快照）。</li>
 * </ul>
 *
 * <p>数据面 5 位镜像段（404xx/502xx/504xx）行内注明 HTTP 镜像
 * （40400/40401→404、50200/50202/50203→502、50400→504——段位即语义，
 * 镜像状态码 = 前 3 位）。</p>
 */
class ErrorCodeTableTest {

    private static final String BEGIN = "<!-- error-codes:begin -->";
    private static final String END = "<!-- error-codes:end -->";

    /** 仓内 src/main/java 里「实际引用到」的 ApiCode 常量名。 */
    private static final Pattern API_CODE_REF = Pattern.compile("\\bApiCode\\.([A-Z][A-Z0-9_]*)");

    // ==================== 防漂移钉（默认） / 文档刷新（docgen=true） ====================

    @Test
    void docErrorTableMustMatchGenerated() throws IOException {
        Path doc = locateDoc();
        String markdown = Files.readString(doc);
        int begin = markdown.indexOf(BEGIN);
        int end = markdown.indexOf(END);
        assertTrue(begin >= 0 && end > begin,
                "docs/reference/api-contract.md 缺少 " + BEGIN + "…" + END + " 生成块标记——"
                        + "请以 -Dgateway4j.docgen=true 首次生成（跑法见 ErrorCodeTableTest 类注）");

        String generated = String.join("\n", generateTableLines());
        String current = markdown.substring(begin + BEGIN.length(), end);

        if (Boolean.getBoolean("gateway4j.docgen")) {
            String updated = markdown.substring(0, begin + BEGIN.length())
                    + "\n" + generated + "\n" + markdown.substring(end);
            Files.writeString(doc, updated);
            return;
        }

        assertEquals(normalize(generated), normalize(current),
                "docs/reference/api-contract.md §2.5 错误码表与代码漂移（ErrorCode/ApiCode 改动后未刷新文档）。"
                        + "刷新：mvn -pl gateway4j-admin -am test -Dtest=ErrorCodeTableTest "
                        + "-Dsurefire.failIfNoSpecifiedTests=false -Dgateway4j.docgen=true");
    }

    // ==================== 生成 ====================

    /** 生成块行（含表头；首行注释注明生成来源与刷新方式）。 */
    static List<String> generateTableLines() {
        Map<Integer, String[]> rows = new TreeMap<>();

        // 来源 1：项目 ErrorCode 全部常量
        for (ErrorCode e : ErrorCode.values()) {
            String source = e.code() >= 40000 && e.code() <= 59999
                    ? "项目 `ErrorCode`（数据面，镜像 HTTP " + (e.code() / 100) + "）"
                    : "项目 `ErrorCode`";
            rows.put(e.code(), new String[]{e.name(), e.message(), source});
        }

        // 来源 2：仓内 src/main/java 实际引用到的 framework4j ApiCode
        for (String name : scanReferencedApiCodeNames()) {
            ApiCode code = ApiCode.valueOf(name);
            rows.putIfAbsent(code.getCode(), new String[]{code.name(), code.getMessage(),
                    "framework4j `ApiCode`"});
        }

        List<String> lines = new ArrayList<>();
        lines.add("<!-- 错误码表由 ErrorCodeTableTest 生成（项目 ErrorCode 枚举 + src/main/java 实际引用的 framework4j ApiCode），勿手改；");
        lines.add("     刷新：mvn -pl gateway4j-admin -am test -Dtest=ErrorCodeTableTest -Dgateway4j.docgen=true -->");
        lines.add("| 码 | 常量 | message | 来源/段 |");
        lines.add("|---|---|---|---|");
        for (Map.Entry<Integer, String[]> row : rows.entrySet()) {
            String[] v = row.getValue();
            lines.add("| " + row.getKey() + " | `" + v[0] + "` | " + escape(v[1]) + " | " + v[2] + " |");
        }
        return lines;
    }

    /** 仓内所有模块 src/main/java 扫一遍 ApiCode.XXX 引用（排序去重）。 */
    static List<String> scanReferencedApiCodeNames() {
        Path repoRoot = locateRepoRoot();
        List<String> names = new ArrayList<>();
        try (Stream<Path> files = Files.walk(repoRoot)) {
            files.filter(p -> p.toString().endsWith(".java"))
                    .filter(p -> p.toString().contains("src/main/java"))
                    // 构建产物 / 前端 / 文档一律不在 src/main/java 下，天然排除
                    .forEach(p -> {
                        try {
                            Matcher m = API_CODE_REF.matcher(Files.readString(p));
                            while (m.find()) {
                                names.add(m.group(1));
                            }
                        } catch (IOException ignored) {
                            // 读不了的文件跳过（权限/符号链接等），不影响其余扫描
                        }
                    });
        } catch (IOException e) {
            throw new IllegalStateException("扫描 src/main/java 失败（repoRoot=" + repoRoot + "）", e);
        }
        return names.stream().distinct().sorted().toList();
    }

    private static String escape(String message) {
        return message.replace("|", "\\|");
    }

    /** 归一化空白：逐行 trim + 连续空白折叠为单个空格，丢空行。 */
    static String normalize(String block) {
        StringBuilder sb = new StringBuilder();
        for (String line : block.split("\n", -1)) {
            String collapsed = line.replaceAll("\\s+", " ").trim();
            if (!collapsed.isEmpty()) {
                sb.append(collapsed).append('\n');
            }
        }
        return sb.toString();
    }

    // ==================== 定位 ====================

    /** 仓库根：测试工作目录及其父目录中含 docs/reference/api-contract.md 者（LogbackContractPinTest 同款相对定位）。 */
    static Path locateRepoRoot() {
        Path cwd = Path.of("").toAbsolutePath();
        for (Path candidate : List.of(cwd, cwd.getParent())) {
            if (candidate != null && Files.exists(
                    candidate.resolve("docs").resolve("reference").resolve("api-contract.md"))) {
                return candidate;
            }
        }
        throw new IllegalStateException(
                "找不到仓库根（docs/reference/api-contract.md 不在 " + cwd + " 及其父目录下）");
    }

    private static Path locateDoc() {
        return locateRepoRoot().resolve("docs").resolve("reference").resolve("api-contract.md");
    }
}
