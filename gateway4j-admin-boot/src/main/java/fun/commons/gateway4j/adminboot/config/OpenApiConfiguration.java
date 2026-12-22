package fun.commons.gateway4j.adminboot.config;

import fun.commons.framework4j.accesstoken.annotation.RequiresToken;
import fun.commons.framework4j.ratelimit.annotation.RateLimit;
import fun.commons.framework4j.signature.annotation.RequiresSignature;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.examples.Example;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.tags.Tag;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springdoc.core.customizers.OperationCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.AnnotatedElementUtils;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Gateway4j 管理面 OpenAPI 3.1 全局配置。
 *
 * <p>集中维护接口文档元信息、分组顺序、安全方案（Bearer JWT / HMAC 签名），并通过
 * {@link OperationCustomizer} 与 {@link OpenApiCustomizer} 自动补齐第三方依赖模型
 * （framework4j {@code ApiResponse}/{@code ApiError}/{@code LogDto}、MyBatis-Plus
 * {@code Page}/{@code OrderItem}、{@code RoutePackage} 等）的字段中文说明、示例值与错误响应样例。</p>
 */
@Configuration
public class OpenApiConfiguration {

    public static final String SCHEME_BEARER = "bearerAuth";
    public static final String SCHEME_HMAC = "hmacAuth";
    private static final long JS_MAX_SAFE_INTEGER = 9007199254740991L;
    private static final BigInteger JS_MAX_SAFE_BIG = BigInteger.valueOf(JS_MAX_SAFE_INTEGER);

    @Bean
    public OpenAPI gateway4jOpenApi() {
        String overview = """
                Gateway4j 网关管理面 REST API，覆盖路由全生命周期管理、插件配置与共享链编排、监控指标与拓扑查询、SCG 诊断模拟及三方开放接口。

                ### 鉴权说明
                - **管理端接口（`/v1/**`）**：需携带 `Authorization: Bearer <access_token>` 请求头（通过 `POST /v1/auth/login` 获取，令牌过期后可调用 `POST /v1/auth/refresh` 刷新）。
                - **开放接口（`/v1/open/**`）**：无需登录，使用 HMAC 签名头（`X-Access-Key`、`X-Timestamp`、`X-Nonce`、`X-Signature`）。
                - **实时监控流（`GET /v1/monitor/stream`）**：SSE 连接通过查询参数 `?token=<access_token>` 鉴权。

                ### 响应格式与常用错误码
                - 标准接口返回统一信封 `{"code":0,"message":"success","data":...,"success":true,"trace_id":"..."}`（全异常 HTTP 200，以 `code` 区分成功与失败）；部分历史只读/导出端点直接返回裸 JSON 对象或数组。
                - `0`：成功；`10100`：参数校验失败；`10200`：未登录或令牌失效；`10300`：权限不足；`10402`：状态或乐观锁版本冲突；`10601`：路由不存在；`10608`：插件不存在。
                """;

        return new OpenAPI()
                .info(new Info()
                        .title("Gateway4j 管理面 API")
                        .version("1.0.0")
                        .description(overview))
                .components(new Components()
                        .addSecuritySchemes(SCHEME_BEARER, new SecurityScheme()
                                .type(SecurityScheme.Type.HTTP)
                                .scheme("bearer")
                                .bearerFormat("JWT")
                                .description("管理端 Bearer AccessToken（由 POST /v1/auth/login 获取）"))
                        .addSecuritySchemes(SCHEME_HMAC, new SecurityScheme()
                                .type(SecurityScheme.Type.APIKEY)
                                .in(SecurityScheme.In.HEADER)
                                .name("X-Signature")
                                .description("开放接口 HMAC-SHA256 签名（配合 X-Access-Key / X-Timestamp / X-Nonce）")))
                .tags(List.of(
                        new Tag().name("认证鉴权").description("管理员登录与 AccessToken / RefreshToken 刷新"),
                        new Tag().name("路由管理").description("单条路由的查询、创建、更新、发布/下线、复制、分发条件与插件绑定"),
                        new Tag().name("路由批量操作").description("SCG RouteDefinition 批量建路由，以及批量发布、下线与删除"),
                        new Tag().name("路由导入导出与快照").description("路由配置包导出、校验导入、快照存档与安全回滚"),
                        new Tag().name("路由诊断与探测").description("SCG 谓词/过滤器能力清单、定义串校验、遮蔽冲突检查与上游可达性探测"),
                        new Tag().name("插件管理").description("内置/Groovy/JAR 插件定义管理、共享插件链编排、Schema 校验与数据面运行时状态"),
                        new Tag().name("监控与拓扑").description("路由流量汇总、时序指标、拓扑图、路由匹配模拟、错误/链路日志及 SSE 实时推送"),
                        new Tag().name("配置同步").description("管理端与网关数据面配置版本同步状态查询"),
                        new Tag().name("画布布局").description("路由拓扑画布节点坐标的读写与重置"),
                        new Tag().name("V2 决策树与调试").description("路由决策树聚合与影子流量回放调试"),
                        new Tag().name("开放 API（HMAC 签名）").description("面向三方系统的无登录态开放接口，采用 HMAC 签名鉴权"),
                        new Tag().name("运行时链路日志").description("framework4j-tracelog 内置链路日志查询与动态日志级别开关")
                ));
    }

    @Bean
    public OperationCustomizer gateway4jOperationCustomizer() {
        return (operation, handlerMethod) -> {
            boolean hasToken = AnnotatedElementUtils.hasAnnotation(handlerMethod.getMethod(), RequiresToken.class)
                    || AnnotatedElementUtils.hasAnnotation(handlerMethod.getBeanType(), RequiresToken.class);
            boolean hasSignature = AnnotatedElementUtils.hasAnnotation(handlerMethod.getMethod(), RequiresSignature.class)
                    || AnnotatedElementUtils.hasAnnotation(handlerMethod.getBeanType(), RequiresSignature.class);

            if (hasToken) {
                operation.addSecurityItem(new SecurityRequirement().addList(SCHEME_BEARER));
            }
            if (hasSignature) {
                operation.addSecurityItem(new SecurityRequirement().addList(SCHEME_HMAC));
            }

            RateLimit rateLimit = AnnotatedElementUtils.findMergedAnnotation(handlerMethod.getMethod(), RateLimit.class);
            if (rateLimit != null) {
                String limitNote = String.format("限流策略：%d 次 / %s（按 %s 维度）。",
                        rateLimit.limit(), rateLimit.window(), rateLimit.scope());
                String desc = operation.getDescription();
                if (desc == null || desc.isBlank()) {
                    operation.setDescription(limitNote);
                } else if (!desc.contains("限流")) {
                    operation.setDescription(desc + "\n\n" + limitNote);
                }
            }
            return operation;
        };
    }

    @Bean
    public OpenApiCustomizer gateway4jSchemaAndResponseEnricher() {
        return openApi -> {
            Set<Schema<?>> visited = Collections.newSetFromMap(new IdentityHashMap<>());
            if (openApi.getComponents() != null && openApi.getComponents().getSchemas() != null) {
                Map<String, Schema> schemas = openApi.getComponents().getSchemas();
                schemas.forEach((name, schema) -> {
                    enrichSchema(name, schema);
                    Schema<?> sanitized = sanitizeUnsafeLongSchema(schema, visited);
                    if (sanitized != schema) {
                        schemas.put(name, sanitized);
                    }
                });
            }
            if (openApi.getPaths() != null) {
                openApi.getPaths().forEach((path, pathItem) -> {
                    enrichPathItem(path, pathItem);
                    sanitizePathItemUnsafeLongs(pathItem, visited);
                });
            }
            pruneUnusedTags(openApi);
        };
    }

    @SuppressWarnings("rawtypes")
    private void enrichSchema(String name, Schema schema) {
        if (schema == null || schema.getProperties() == null) {
            return;
        }
        if (name.startsWith("ApiResponse")) {
            setDoc(schema, "code", "业务状态码（0 表示成功，非 0 为错误码，如 10100 参数错误、10200 未登录）", 0);
            setDoc(schema, "message", "人类可读的提示或错误消息", "success");
            setDoc(schema, "data", "业务返回数据体（失败时通常为 null）", null);
            setDoc(schema, "error", "字段级参数校验错误明细列表（仅参数校验失败时非空）", null);
            setDoc(schema, "trace_id", "全链路追踪 ID（可用于按 traceId 检索完整日志）", "cca86aea-8b6e-41fe-82e7-e3ca83b1384d");
            setDoc(schema, "timestamp", "服务端响应时间戳（毫秒）", 1797564000000L);
            setDoc(schema, "success", "是否成功（code == 0 时为 true）", true);
            setDoc(schema, "fail", "是否失败（code != 0 时为 true）", false);
        } else if ("ApiError".equals(name)) {
            setDoc(schema, "field", "校验未通过的请求字段名", "path");
            setDoc(schema, "code", "字段级错误标识码", "Pattern");
            setDoc(schema, "message", "该字段的具体错误原因", "路径须以 / 开头且不含空白字符");
            setDoc(schema, "rejectedValue", "被拒绝的原始输入值", "invalid-path");
        } else if (name.startsWith("Page")) {
            setDoc(schema, "records", "当前页数据记录列表", null);
            setDoc(schema, "total", "符合条件的总记录数", 9);
            setDoc(schema, "size", "每页显示条数", 20);
            setDoc(schema, "current", "当前页码（从 1 开始）", 1);
            setDoc(schema, "pages", "总页数", 1);
            setDoc(schema, "orders", "排序字段配置列表", null);
            setDoc(schema, "optimizeCountSql", "MyBatis-Plus 分页是否优化 COUNT SQL", true);
            setDoc(schema, "searchCount", "是否执行总数 COUNT 查询", true);
            setDoc(schema, "optimizeJoinOfCountSql", "是否优化 LEFT JOIN 的 COUNT SQL", true);
            setDoc(schema, "maxLimit", "单页最大条数限制", 100);
            setDoc(schema, "countId", "自定义 COUNT 查询语句 ID", null);
        } else if ("OrderItem".equals(name)) {
            setDoc(schema, "column", "排序列名", "created_at");
            setDoc(schema, "asc", "是否升序排列（true 升序 / false 降序）", false);
        } else if ("RoutePackage".equals(name)) {
            setDoc(schema, "version", "导出包格式版本号", "1.0");
            setDoc(schema, "exportedAt", "导出时间（ISO-8601）", "2026-12-18T10:30:00+08:00");
            setDoc(schema, "environment", "导出源环境标识", "default");
            setDoc(schema, "routes", "导出的路由节点清单（含条件、插件与 SCG 配置）", null);
        } else if ("RouteNode".equals(name)) {
            setDoc(schema, "routeName", "路由名称", "user_service");
            setDoc(schema, "routeType", "路由类型（DISPATCH / BACKEND）", "BACKEND");
            setDoc(schema, "host", "匹配域名（如 api.example.com 或 *）", "api.example.com");
            setDoc(schema, "path", "匹配路径模式", "/api/users/**");
            setDoc(schema, "upstreamUrl", "上游服务地址", "http://user-service:8080");
            setDoc(schema, "sortOrder", "匹配排序优先级（越小越优先）", 10);
            setDoc(schema, "remark", "备注说明", "用户中心服务");
            setDoc(schema, "conditions", "下挂分发条件列表", null);
            setDoc(schema, "plugins", "绑定的插件配置列表", null);
            setDoc(schema, "predicates", "SCG 原生准入条件（谓词）定义列表", List.of("Method=GET,POST"));
            setDoc(schema, "filters", "SCG 原生过滤器定义列表", List.of("StripPrefix=1"));
            setDoc(schema, "metadata", "扩展元数据 JSON 对象", Map.of("node_role", "SERVICE"));
        } else if ("ConditionNode".equals(name)) {
            setDoc(schema, "conditionType", "条件类型（PATH / HEADER / QUERY / WEIGHT 等）", "PATH");
            setDoc(schema, "operator", "比较操作符（EQ / CONTAINS / REGEX 等）", "CONTAINS");
            setDoc(schema, "conditionKey", "匹配键名（如 Header 名）", "Host");
            setDoc(schema, "conditionValue", "期望匹配值", "/api/users/**");
            setDoc(schema, "targetRouteKey", "目标子路由名称引用键", "user_service");
            setDoc(schema, "priority", "条件求值优先级（越小越先）", 1);
        } else if ("PluginNode".equals(name)) {
            setDoc(schema, "pluginId", "插件唯一标识键", "watermark");
            setDoc(schema, "bindingConfig", "位置级覆盖配置 JSON 字符串", "{\"org\":\"Gateway4j\"}");
            setDoc(schema, "sortOrder", "插件执行顺序（升序执行）", 1);
        } else if ("LogDto".equals(name)) {
            setDoc(schema, "ts", "日志产生时间戳（毫秒）", 1797564000000L);
            setDoc(schema, "tsIso", "日志产生时间（ISO-8601 格式）", "2026-12-18T10:30:00.123+08:00");
            setDoc(schema, "level", "日志级别（INFO / WARN / ERROR / DEBUG）", "ERROR");
            setDoc(schema, "logger", "输出该日志的 Logger 类名", "fun.commons.gateway4j.engine.FilterChain");
            setDoc(schema, "thread", "执行线程名", "reactor-http-nio-2");
            setDoc(schema, "traceId", "全链路追踪 ID", "cca86aea-8b6e-41fe-82e7-e3ca83b1384d");
            setDoc(schema, "spanId", "当前跨度 Span ID", "a1b2c3d4");
            setDoc(schema, "message", "日志正文消息", "Upstream connection refused: http://order-service:8080");
            setDoc(schema, "exception", "异常堆栈信息（无异常时为 null）", null);
            setDoc(schema, "mdc", "SLF4J MDC 上下文键值对", Map.of("routeId", "2133463966228357122"));
            setDoc(schema, "app", "来源应用名称（gateway / admin）", "gateway");
            setDoc(schema, "host", "产生日志的主机名或容器名", "gateway-01");
        } else if ("SwitchRequest".equals(name)) {
            setDoc(schema, "type", "动态日志开关维度（TRACE / USER / URI / LOGGER）", "URI");
            setDoc(schema, "value", "匹配目标值（如 traceId、用户名、路径前缀或包名）", "/api/orders");
            setDoc(schema, "level", "临时调整的目标日志级别（DEBUG / TRACE / INFO）", "DEBUG");
            setDoc(schema, "ttlSeconds", "开关自动过期时长（秒，默认 300）", 300);
        } else if ("SseEmitter".equals(name)) {
            setDoc(schema, "timeout", "SSE 长连接超时时间（毫秒，0 表示永不超时）", 0L);
        }
    }

    @SuppressWarnings("rawtypes")
    private void setDoc(Schema parent, String propName, String description, Object example) {
        Map properties = parent.getProperties();
        if (properties == null || !properties.containsKey(propName)) {
            return;
        }
        Object raw = properties.get(propName);
        if (raw instanceof Schema propSchema) {
            if (propSchema.getDescription() == null || propSchema.getDescription().isBlank()) {
                propSchema.setDescription(description);
            }
            if (example != null && propSchema.getExample() == null) {
                propSchema.setExample(example);
            }
        }
    }

    private void enrichPathItem(String path, PathItem pathItem) {
        if (pathItem == null) {
            return;
        }
        enrichTraceLogPath(path, pathItem);
        pathItem.readOperations().forEach(this::enrichStandardErrorResponses);
    }

    private void enrichTraceLogPath(String path, PathItem pathItem) {
        if (!path.startsWith("/api/logs") && !path.startsWith("/api/tracelog")) {
            return;
        }
        pathItem.readOperations().forEach(op -> {
            op.setTags(List.of("运行时链路日志"));
            boolean hasBearer = op.getSecurity() != null && op.getSecurity().stream()
                    .anyMatch(sr -> sr.containsKey(SCHEME_BEARER));
            if (!hasBearer) {
                op.addSecurityItem(new SecurityRequirement().addList(SCHEME_BEARER));
            }
            if (path.contains("/switch")) {
                if (op.getSummary() == null || op.getSummary().isBlank()) {
                    op.setSummary("管理动态日志调试开关");
                }
                if (op.getDescription() == null || op.getDescription().isBlank()) {
                    op.setDescription("免重启临时开启/查询/关闭指定 Trace、用户、URI 或 Logger 的 DEBUG/TRACE 日志采集开关，到期自动恢复。");
                }
            } else if (path.endsWith("/export")) {
                if (op.getSummary() == null || op.getSummary().isBlank()) {
                    op.setSummary("导出运行时链路日志");
                }
                if (op.getDescription() == null || op.getDescription().isBlank()) {
                    op.setDescription("按 traceId 导出完整运行时链路日志，便于离线排障与留档。");
                }
            } else if (path.contains("/trace/") || path.endsWith("/logs") || path.contains("/logs/")) {
                if (op.getSummary() == null || op.getSummary().isBlank()) {
                    op.setSummary("查询运行时链路日志");
                }
                if (op.getDescription() == null || op.getDescription().isBlank()) {
                    op.setDescription("按 traceId、级别或关键词检索 framework4j-tracelog 内存/Redis 环形缓冲中的实时链路日志。");
                }
            } else {
                if (op.getSummary() == null || op.getSummary().isBlank()) {
                    op.setSummary("运行时链路日志端点");
                }
                if (op.getDescription() == null || op.getDescription().isBlank()) {
                    op.setDescription("framework4j-tracelog 提供的运行时日志诊断端点。");
                }
            }
        });
    }

    /** DEF-15：移除没有任何接口引用的孤立 Tag，保证 spec tags 与前端可见分组 100% 一致。 */
    private void pruneUnusedTags(OpenAPI openApi) {
        if (openApi.getTags() == null || openApi.getPaths() == null) {
            return;
        }
        Set<String> usedTags = new HashSet<>();
        openApi.getPaths().values().forEach(pathItem -> {
            if (pathItem != null && pathItem.readOperations() != null) {
                pathItem.readOperations().forEach(op -> {
                    if (op.getTags() != null) {
                        usedTags.addAll(op.getTags());
                    }
                });
            }
        });
        openApi.setTags(openApi.getTags().stream()
                .filter(tag -> tag != null && usedTags.contains(tag.getName()))
                .toList());
    }

    /** DEF-29：遍历路径下所有操作的参数、请求体与响应 Schema，防止超过 JS 安全整数的雪花 ID 示例精度丢失。 */
    private void sanitizePathItemUnsafeLongs(PathItem pathItem, Set<Schema<?>> visited) {
        if (pathItem == null || pathItem.readOperations() == null) {
            return;
        }
        for (Operation op : pathItem.readOperations()) {
            if (op.getParameters() != null) {
                for (Parameter param : op.getParameters()) {
                    sanitizeParameterUnsafeLong(param, visited);
                }
            }
            if (op.getRequestBody() != null && op.getRequestBody().getContent() != null) {
                op.getRequestBody().getContent().values().forEach(media -> {
                    if (media != null && media.getSchema() != null) {
                        media.setSchema(sanitizeUnsafeLongSchema(media.getSchema(), visited));
                    }
                });
            }
            if (op.getResponses() != null) {
                op.getResponses().values().forEach(resp -> {
                    if (resp != null && resp.getContent() != null) {
                        resp.getContent().values().forEach(media -> {
                            if (media != null && media.getSchema() != null) {
                                media.setSchema(sanitizeUnsafeLongSchema(media.getSchema(), visited));
                            }
                        });
                    }
                });
            }
        }
    }

    private void sanitizeParameterUnsafeLong(Parameter param, Set<Schema<?>> visited) {
        if (param == null) {
            return;
        }
        String unsafeStr = asUnsafeIntegerString(param.getExample());
        if (unsafeStr != null) {
            param.setExample(null);
            if (param.getSchema() != null) {
                param.setSchema(convertIntegerSchemaToString(param.getSchema(), unsafeStr));
            } else {
                param.setExample(unsafeStr);
            }
        }
        if (param.getSchema() != null) {
            param.setSchema(sanitizeUnsafeLongSchema(param.getSchema(), visited));
        }
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private Schema<?> sanitizeUnsafeLongSchema(Schema<?> schema, Set<Schema<?>> visited) {
        if (schema == null || !visited.add(schema)) {
            return schema;
        }
        Schema<?> result = schema;
        Object example = result.getExample();
        if (example != null) {
            String unsafeStr = asUnsafeIntegerString(example);
            if (unsafeStr != null) {
                result = convertIntegerSchemaToString(result, unsafeStr);
                result.setExample(unsafeStr);
            } else if (example instanceof List<?> list) {
                boolean changed = false;
                List<Object> converted = new ArrayList<>(list.size());
                for (Object elem : list) {
                    String elemUnsafe = asUnsafeIntegerString(elem);
                    if (elemUnsafe != null) {
                        converted.add(elemUnsafe);
                        changed = true;
                    } else {
                        converted.add(elem);
                    }
                }
                if (changed) {
                    result.setExample(converted);
                    if (result.getItems() != null) {
                        result.setItems(convertIntegerSchemaToString(result.getItems(), null));
                    }
                }
            } else if (example instanceof String s && s.trim().startsWith("[") && s.trim().endsWith("]")) {
                List<String> parsedArray = parseUnsafeIntegerArrayString(s.trim());
                if (parsedArray != null) {
                    result.setExample(parsedArray);
                    if (result.getItems() != null) {
                        result.setItems(convertIntegerSchemaToString(result.getItems(), null));
                    }
                }
            }
        }
        if (result.getExamples() != null && !result.getExamples().isEmpty()) {
            boolean changed = false;
            List<Object> converted = new ArrayList<>(result.getExamples().size());
            for (Object ex : result.getExamples()) {
                String unsafeStr = asUnsafeIntegerString(ex);
                if (unsafeStr != null) {
                    converted.add(unsafeStr);
                    changed = true;
                } else {
                    converted.add(ex);
                }
            }
            if (changed) {
                result = convertIntegerSchemaToString(result, null);
                ((Schema) result).setExamples(converted);
            }
        }
        if (result.getProperties() != null) {
            Map<String, Schema> props = result.getProperties();
            Map<String, Schema> replacements = null;
            for (Map.Entry<String, Schema> entry : props.entrySet()) {
                Schema<?> propSchema = entry.getValue();
                if (propSchema != null) {
                    Schema<?> sanitized = sanitizeUnsafeLongSchema(propSchema, visited);
                    if (sanitized != propSchema) {
                        if (replacements == null) {
                            replacements = new LinkedHashMap<>(props);
                        }
                        replacements.put(entry.getKey(), sanitized);
                    }
                }
            }
            if (replacements != null) {
                result.setProperties(replacements);
            }
        }
        if (result.getItems() != null) {
            result.setItems(sanitizeUnsafeLongSchema(result.getItems(), visited));
        }
        if (result.getAdditionalProperties() instanceof Schema<?> addSchema) {
            result.setAdditionalProperties(sanitizeUnsafeLongSchema(addSchema, visited));
        }
        if (result.getAllOf() != null) {
            List<Schema> list = result.getAllOf();
            for (int i = 0; i < list.size(); i++) {
                list.set(i, sanitizeUnsafeLongSchema(list.get(i), visited));
            }
        }
        if (result.getOneOf() != null) {
            List<Schema> list = result.getOneOf();
            for (int i = 0; i < list.size(); i++) {
                list.set(i, sanitizeUnsafeLongSchema(list.get(i), visited));
            }
        }
        if (result.getAnyOf() != null) {
            List<Schema> list = result.getAnyOf();
            for (int i = 0; i < list.size(); i++) {
                list.set(i, sanitizeUnsafeLongSchema(list.get(i), visited));
            }
        }
        return result;
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static Schema<?> convertIntegerSchemaToString(Schema<?> schema, String stringExample) {
        if (schema == null) {
            return null;
        }
        boolean isIntegerType = "integer".equals(schema.getType())
                || (schema.getTypes() != null && schema.getTypes().contains("integer"));
        if (!isIntegerType) {
            return schema;
        }
        // IntegerSchema#cast 会把 String 示例强转回 Long，必须替换为 StringSchema 才能输出 JSON 字符串
        StringSchema copy = new StringSchema();
        copy.setName(schema.getName());
        copy.setTitle(schema.getTitle());
        copy.setDescription(schema.getDescription());
        copy.setFormat(schema.getFormat() != null && !schema.getFormat().isBlank() ? schema.getFormat() : "int64");
        copy.setNullable(schema.getNullable());
        copy.setDeprecated(schema.getDeprecated());
        copy.setReadOnly(schema.getReadOnly());
        copy.setWriteOnly(schema.getWriteOnly());
        copy.setExample(stringExample != null ? stringExample
                : (schema.getExample() != null ? String.valueOf(schema.getExample()) : null));
        if (schema.getDefault() != null) {
            copy.setDefault(String.valueOf(schema.getDefault()));
        }
        if (schema.getTypes() != null && !schema.getTypes().isEmpty()) {
            Set<String> updated = new LinkedHashSet<>(schema.getTypes());
            updated.remove("integer");
            updated.add("string");
            copy.setTypes(updated);
        }
        return copy;
    }

    private static String asUnsafeIntegerString(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof com.fasterxml.jackson.databind.JsonNode jn) {
            if (jn.isIntegralNumber()) {
                return asUnsafeIntegerString(jn.bigIntegerValue());
            }
            if (jn.isTextual()) {
                return asUnsafeIntegerString(jn.asText());
            }
            return null;
        }
        if (value instanceof BigInteger bi) {
            return bi.abs().compareTo(JS_MAX_SAFE_BIG) > 0 ? bi.toString() : null;
        }
        if (value instanceof Long || value instanceof Integer) {
            long v = ((Number) value).longValue();
            return (v > JS_MAX_SAFE_INTEGER || v < -JS_MAX_SAFE_INTEGER) ? String.valueOf(v) : null;
        }
        if (value instanceof String s) {
            String trimmed = s.trim();
            if (trimmed.matches("^-?\\d{16,}$")) {
                try {
                    BigInteger bi = new BigInteger(trimmed);
                    if (bi.abs().compareTo(JS_MAX_SAFE_BIG) > 0) {
                        return trimmed;
                    }
                } catch (NumberFormatException ignored) {
                    return null;
                }
            }
        }
        return null;
    }

    private static List<String> parseUnsafeIntegerArrayString(String raw) {
        String inner = raw.substring(1, raw.length() - 1).trim();
        if (inner.isEmpty()) {
            return null;
        }
        String[] parts = inner.split(",");
        List<String> out = new ArrayList<>(parts.length);
        boolean hasUnsafe = false;
        for (String part : parts) {
            String token = part.trim().replace("\"", "");
            String unsafe = asUnsafeIntegerString(token);
            if (unsafe != null) {
                out.add(unsafe);
                hasUnsafe = true;
            } else {
                out.add(token);
            }
        }
        return hasUnsafe ? out : null;
    }

    private void enrichStandardErrorResponses(Operation op) {
        if (op.getResponses() == null) {
            return;
        }
        ApiResponse r401 = op.getResponses().get("401");
        if (r401 != null) {
            r401.setDescription("未登录或访问令牌无效 / 已过期（业务码 10200）");
            attachErrorExample(r401, 10200, "未登录或令牌已过期");
        }
        ApiResponse r413 = op.getResponses().get("413");
        if (r413 != null) {
            r413.setDescription("请求体或上传文件体积超过服务端上限");
            attachErrorExample(r413, 10100, "请求体大小超出允许上限（2MB）");
        }
    }

    private void attachErrorExample(ApiResponse resp, int code, String message) {
        if (resp.getContent() == null) {
            return;
        }
        Map<String, Object> sample = new LinkedHashMap<>();
        sample.put("code", code);
        sample.put("message", message);
        sample.put("data", null);
        sample.put("error", null);
        sample.put("trace_id", "cca86aea-8b6e-41fe-82e7-e3ca83b1384d");
        sample.put("timestamp", 1797564000000L);
        sample.put("success", false);
        sample.put("fail", true);

        for (MediaType media : resp.getContent().values()) {
            if (media.getExamples() == null || media.getExamples().isEmpty()) {
                media.addExamples("default", new Example().value(sample));
            }
        }
    }
}
