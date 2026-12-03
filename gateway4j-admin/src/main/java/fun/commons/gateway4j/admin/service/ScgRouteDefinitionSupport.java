package fun.commons.gateway4j.admin.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import fun.commons.framework4j.api.ApiCode;
import fun.commons.framework4j.web.ApiException;
import fun.commons.gateway4j.common.util.JsonUtils;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;

/**
 * S13-B1：SCG 谓词/过滤器定义串<b>共享结构校验器</b>。
 *
 * <p>原样抽自 {@code RouteBatchService}（S12-7b 批量建路由），S13-B1 起供两条写路径
 * 复用同一套口径——<b>行为零变化</b>（既有 {@code RouteBatchServiceTest} 25 例原样全绿）：</p>
 * <ul>
 *   <li>{@code POST /v1/routes/batch}（批量建路由，S12-7b）；</li>
 *   <li>{@code PATCH /v1/routes/{id}} 的 {@code predicates}/{@code filters}/{@code metadata}
 *       改写（S13-B1）。</li>
 * </ul>
 *
 * <p>校验口径（§19.1.3/§19.1.4，全部「原样落库」，服务端不合成、不改写）：</p>
 * <ul>
 *   <li><b>只做结构校验</b>（非空、去空白丢空串、长度 ≤500 与 DDL 的 VARCHAR(500)
 *       一致、Path= 值形态），定义串<b>语义合法性（未知 filter/谓词名等）不校验</b>——
 *       由引擎装配期语义兜底（未知名跳过 / 已知名坏参恒不匹配，S12-7a 已做）。</li>
 *   <li><b>Path= 抽取</b>：pattern 落 {@code gw_route.path}，不再保留在谓词列表里
 *       （引擎注册层由 path 生成唯一 Path 谓词，重复落行会双评）。一条路由最多一个
 *       {@code Path=}；{@code Path=/a,/b} 多 pattern 形态不支持；无 {@code Path=}
 *       允许（path 落 null，SCG 原生语义）。</li>
 *   <li>结构校验失败统一 {@code 10100}（{@link ApiCode#PARAM_ERROR}）。</li>
 * </ul>
 *
 * <p>无状态、可直接实例化（{@code new}）——不注册为 Bean，避免给既有构造器
 * （RouteBatchService / RouteController 存量测试构造）添参数。</p>
 */
public class ScgRouteDefinitionSupport {

    /** SCG Path 谓词定义串前缀（名字大小写敏感，= SCG {@code PathRoutePredicateFactory#name()}）。 */
    public static final String PATH_PREDICATE_PREFIX = "Path=";

    /** 定义串最大长度（gw_route_filter / gw_route_predicate 的 definition VARCHAR(500)）。 */
    public static final int MAX_DEFINITION_LENGTH = 500;

    /** Path 谓词值最大长度（gw_route.path VARCHAR(500)）。 */
    public static final int MAX_PATH_LENGTH = 500;

    /** 上游地址格式（对齐 RouteCreateRequest.upstreamUrl 的校验口径）。 */
    static final String UPSTREAM_PATTERN = "^https?://\\S+$";

    /** uri 非法时的统一错误文案（点明格式 + 示例；与 Controller 的 @Pattern 文案同口径）。 */
    static final String URI_FORMAT_HINT =
            "上游地址须为 http:// 或 https:// 开头的完整上游地址（例：http://user-service:8080）";

    /** Path= 抽取结果：抽取出的 pattern（可为 null）+ 剩余谓词定义串。 */
    public record PathExtraction(String path, List<String> remainingPredicates) {}

    /** 结构校验失败统一 10100（ApiCode.PARAM_ERROR，契约 §19.1.5 字段级校验口径）。 */
    public static ApiException paramError(String message) {
        return new ApiException(ApiCode.PARAM_ERROR, message);
    }

    /**
     * {@code Path=} 谓词抽取（契约 §19.1.3/§19.1.4）：pattern 落 {@code gw_route.path}，
     * 不再保留在谓词列表里（引擎注册层由 path 生成唯一 Path 谓词，重复落行会双评）。
     *
     * <ul>
     *   <li>多个 {@code Path=} 条目 → 10100（gw_route.path 单值，数据模型无法承载）；</li>
     *   <li>单条目内逗号多 pattern（{@code Path=/a,/b}）→ 10100（SCG 原生的 GATHER_LIST
     *       形态，本数据模型是单值，明确不支持不做静默降级）；</li>
     *   <li>值非法（空 / 不以 {@code /} 开头 / 含空白 / 超 500）→ 10100（path 列既有口径）；</li>
     *   <li>没有 {@code Path=} → 允许（path = null，SCG 原生语义：路由不限路径）。</li>
     * </ul>
     *
     * <p>注意：与抽取自 RouteBatchService 的原实现一致，本方法<b>就地清空并改写</b>
     * 入参 {@code predicates} 列表（clear + addAll 剩余谓词），返回值与入参同一实例。</p>
     */
    public PathExtraction extractPath(String routeLabel, List<String> predicates) {
        String path = null;
        List<String> remaining = new ArrayList<>();
        for (String definition : predicates) {
            if (!definition.startsWith(PATH_PREDICATE_PREFIX)) {
                remaining.add(definition);
                continue;
            }
            if (path != null) {
                throw paramError("路由 " + routeLabel + " 只允许一个 Path= 谓词"
                        + "（gw_route.path 为单值列）：(" + path + ") 与 (" + definition + ")");
            }
            path = validatePathPattern(routeLabel, definition.substring(PATH_PREDICATE_PREFIX.length()));
        }
        predicates.clear();
        predicates.addAll(remaining);
        return new PathExtraction(path, predicates);
    }

    private String validatePathPattern(String routeLabel, String rawPattern) {
        String problem = pathPatternProblem(rawPattern);
        if (problem != null) {
            throw paramError("路由 " + routeLabel + " " + problem);
        }
        return rawPattern.trim();
    }

    /**
     * S13-B3：Path= 值的规则校验（诊断用，无路由上下文）——与 {@link #extractPath}
     * 内的 {@code validatePathPattern} <b>同一份规则</b>（单一事实源，不另写正则）。
     * 非法抛 10100 {@link #paramError}，文案为「路由 X 」之后的那段（如
     * 「的 Path= 谓词值不能为空」）。合法时静默返回。
     */
    public void requirePathPattern(String rawPattern) {
        String problem = pathPatternProblem(rawPattern);
        if (problem != null) {
            throw paramError(problem);
        }
    }

    /** Path= 值规则（裸文案，以「的 Path= 谓词…」开头）：null = 合法。 */
    static String pathPatternProblem(String rawPattern) {
        String pattern = rawPattern.trim();
        if (pattern.isEmpty()) {
            return "的 Path= 谓词值不能为空";
        }
        if (pattern.contains(",")) {
            return "的 Path= 谓词不支持多 pattern"
                    + "（Path=/a,/b 形态，gw_route.path 为单值列）：" + pattern;
        }
        if (pattern.matches(".*\\s.*")) {
            return "的 Path= 谓词值不能含空白字符：" + pattern;
        }
        if (!pattern.startsWith("/")) {
            return "的 Path= 谓词值须以 / 开头：" + pattern;
        }
        if (pattern.length() > MAX_PATH_LENGTH) {
            return "的 Path= 谓词值超长（≤" + MAX_PATH_LENGTH + " 与 DDL 一致）";
        }
        return null;
    }

    /**
     * uri 归一 + 校验（SCG {@code RouteDefinition.uri} 同名同义 = 完整上游地址
     * {@code scheme://host[:port]}），trim 后原样落 {@code gw_route.upstream_url}
     * —— 服务端不合成 scheme/端口（单一真相源）。
     */
    static String normalizeUri(String rawUri) {
        String uri = rawUri == null ? "" : rawUri.trim();
        if (uri.isEmpty()) {
            throw paramError("上游地址不能为空。" + URI_FORMAT_HINT);
        }
        if (!uri.matches(UPSTREAM_PATTERN)) {
            throw paramError(URI_FORMAT_HINT + "：" + uri);
        }
        try {
            URI.create(uri);
        } catch (IllegalArgumentException e) {
            // S20-B3 PreserveStackTrace：initCause 保链（paramError 返回 ApiException）
            throw (ApiException) paramError(URI_FORMAT_HINT + "：" + uri).initCause(e);
        }
        return uri;
    }

    /** 定义串清洗：去空白、丢弃空串（其余原样落库，不做语义校验）。 */
    public List<String> sanitizeDefinitions(List<String> definitions) {
        if (definitions == null || definitions.isEmpty()) {
            return new ArrayList<>();
        }
        List<String> result = new ArrayList<>();
        for (String definition : definitions) {
            if (definition == null) {
                continue;
            }
            String trimmed = definition.trim();
            if (!trimmed.isEmpty()) {
                result.add(trimmed);
            }
        }
        return result;
    }

    /** 定义串长度结构校验（≤500 与 DDL 的 VARCHAR(500) 一致，超长入库必炸 → 前置拒收）。 */
    public void requireDefinitionLength(String routeLabel, String definition, String kind) {
        if (definition.length() > MAX_DEFINITION_LENGTH) {
            throw paramError("路由 " + routeLabel + " 的" + kind + "定义串超长（≤"
                    + MAX_DEFINITION_LENGTH + "，与 DDL VARCHAR(500) 一致）");
        }
    }

    // ==================== S13-B2：收集式结构校验（预检全量报出，与抛错式同一份规则） ====================

    /**
     * 一个节点 SCG 定义的<b>收集式</b>校验结果。
     *
     * <ul>
     *   <li>{@code problems}：全部结构问题（按发现顺序，可读文案含路由名）——合法时为空；</li>
     *   <li>{@code predicates}/{@code filters}：清洗后的定义串（Path= 已抽取不落行）；</li>
     *   <li>{@code path}：Path= 抽取结果（无 Path= 且包内无 path = null）。</li>
     * </ul>
     * 仅当 {@code problems} 为空时后三者可用于落库；非空时调用方不得采用。
     */
    public record NodeDefinitionReport(List<String> problems,
                                       List<String> predicates,
                                       List<String> filters,
                                       String path) {}

    /**
     * 收集式结构校验（S13-B2 预检专用，正式导入的 {@code resolveNodeScg} 亦经本方法
     * 取首条问题拒收 → <b>两条路径共用同一份判定规则，不复制逻辑防漂移</b>）。
     *
     * <p>判定规则与抛错式入口（{@link #sanitizeDefinitions}/{@link #requireDefinitionLength}/
     * {@link #extractPath}）逐字一致——逐条定义串单独过同一套校验器并 catch
     * {@code ApiException} 记为一条问题，因此<b>一次列出该节点全部问题、互不遮蔽</b>：
     * 每条坏定义串（超长 / 多 pattern / 空值 / 含空白 / 不以 / 开头 / 多个 Path=）各一条、
     * {@code packagePath} 与 Path= 抽取结果不一致一条。清洗口径同抛错式：空白串丢弃，
     * 不是问题。</p>
     */
    public NodeDefinitionReport checkDefinitions(String routeLabel, List<String> rawPredicates,
                                                 List<String> rawFilters, String packagePath) {
        List<String> problems = new ArrayList<>();
        List<String> predicates = sanitizeDefinitions(rawPredicates);
        List<String> validPredicates = new ArrayList<>();
        String path = null;
        for (String definition : predicates) {
            List<String> single = new ArrayList<>(List.of(definition));
            try {
                requireDefinitionLength(routeLabel, definition, "谓词");
                PathExtraction extraction = extractPath(routeLabel, single);
                if (extraction.path() != null) {
                    if (path != null) {
                        // 单条形态下逐条校验不会触发 extractPath 的「多 Path=」分支，这里等义补上
                        problems.add("路由 " + routeLabel + " 只允许一个 Path= 谓词"
                                + "（gw_route.path 为单值列）：(" + PATH_PREDICATE_PREFIX + path
                                + ") 与 (" + definition + ")");
                    } else {
                        path = extraction.path();
                    }
                } else {
                    validPredicates.addAll(single);
                }
            } catch (ApiException e) {
                problems.add(e.getMessage() != null ? e.getMessage() : String.valueOf(e));
            }
        }
        if (packagePath != null && path != null && !packagePath.equals(path)) {
            problems.add("路由 " + routeLabel + " 的 path 与 Path= 谓词同时携带且不一致："
                    + packagePath + " ≠ " + path + "（Path= 是 path 的唯一真相源，请修正后重新导入）");
        }
        List<String> filters = sanitizeDefinitions(rawFilters);
        List<String> validFilters = new ArrayList<>();
        for (String definition : filters) {
            try {
                requireDefinitionLength(routeLabel, definition, "filter");
                validFilters.add(definition);
            } catch (ApiException e) {
                problems.add(e.getMessage() != null ? e.getMessage() : String.valueOf(e));
            }
        }
        return new NodeDefinitionReport(problems, validPredicates, validFilters, path);
    }

    /**
     * PATCH metadata 解析（S13-B1）：须为 JSON object——接受 JSON 对象，或「内容为
     * JSON object 的 JSON 字符串」（前端文本框回填场景）；其余（数组/数字/非 JSON
     * 文本）→ 10100。返回紧凑 JSON 字符串（JSONB 落点 {@code gw_route.metadata}）。
     */
    public String parseMetadataObject(JsonNode metadata) {
        JsonNode node = metadata;
        if (node != null && node.isTextual()) {
            try {
                node = JsonUtils.mapper().readTree(node.asText());
            } catch (JsonProcessingException e) {
                // S20-B3 PreserveStackTrace：initCause 保链
                throw (ApiException) paramError(METADATA_OBJECT_HINT + "（解析失败：" + e.getOriginalMessage() + "）").initCause(e);
            }
        }
        if (node == null || !node.isObject()) {
            throw paramError(METADATA_OBJECT_HINT);
        }
        return JsonUtils.toCompactJson(node);
    }

    private static final String METADATA_OBJECT_HINT =
            "metadata 须为 JSON 对象（或内容为 JSON 对象的 JSON 字符串）";
}
