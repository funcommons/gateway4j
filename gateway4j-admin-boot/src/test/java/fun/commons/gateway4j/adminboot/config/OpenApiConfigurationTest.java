package fun.commons.gateway4j.adminboot.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import io.swagger.v3.oas.models.media.IntegerSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.tags.Tag;
import org.junit.jupiter.api.Test;
import org.springdoc.core.customizers.OpenApiCustomizer;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class OpenApiConfigurationTest {

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void customizerNormalizesTraceLogPathsPrunesUnusedTagsAndStringifiesSnowflakeExamples() {
        OpenApiConfiguration config = new OpenApiConfiguration();
        OpenAPI openApi = config.gateway4jOpenApi();

        // Add /api/logs/* endpoints with raw tag "trace-log-query-controller"
        Paths paths = new Paths();
        Operation switchOp = new Operation().tags(List.of("trace-log-query-controller"));
        Operation queryOp = new Operation().tags(List.of("trace-log-query-controller"));
        Operation exportOp = new Operation().tags(List.of("trace-log-query-controller"));
        paths.addPathItem("/api/logs/switch", new PathItem().post(switchOp));
        paths.addPathItem("/api/logs/trace/{traceId}", new PathItem().get(queryOp));
        paths.addPathItem("/api/logs/trace/{traceId}/export", new PathItem().get(exportOp));

        // Add an operation with Snowflake Long parameter example
        Schema<?> paramSchema = new IntegerSchema().format("int64");
        Parameter idParam = new Parameter().name("id").in("path").schema(paramSchema).example(2133463966228357122L);
        Operation routeGetOp = new Operation().tags(List.of("路由管理")).addParametersItem(idParam);
        paths.addPathItem("/v1/routes/{id}", new PathItem().get(routeGetOp));
        openApi.setPaths(paths);

        // Add a schema with Snowflake Long property example and a normal timestamp example
        Schema<?> routeSchema = new Schema<>();
        Schema<?> idProp = new IntegerSchema().format("int64");
        idProp.setExample(2133463966228357122L);
        Schema<?> tsProp = new IntegerSchema().format("int64");
        tsProp.setExample(1797564000000L);
        routeSchema.setProperties(Map.of("id", idProp, "timestamp", tsProp));
        openApi.setComponents(new Components().addSchemas("Route", routeSchema));

        OpenApiCustomizer customizer = config.gateway4jSchemaAndResponseEnricher();
        customizer.customise(openApi);

        // DEF-15: /api/logs/* normalized to 运行时链路日志 with Chinese summary/description & BearerAuth
        assertEquals(List.of("运行时链路日志"), switchOp.getTags());
        assertNotNull(switchOp.getSummary());
        assertNotNull(switchOp.getDescription());
        assertTrue(switchOp.getSecurity().stream().anyMatch(s -> s.containsKey(OpenApiConfiguration.SCHEME_BEARER)));

        assertEquals(List.of("运行时链路日志"), queryOp.getTags());
        assertEquals("查询运行时链路日志", queryOp.getSummary());
        assertTrue(queryOp.getSecurity().stream().anyMatch(s -> s.containsKey(OpenApiConfiguration.SCHEME_BEARER)));

        assertEquals(List.of("运行时链路日志"), exportOp.getTags());
        assertEquals("导出运行时链路日志", exportOp.getSummary());
        assertTrue(exportOp.getSecurity().stream().anyMatch(s -> s.containsKey(OpenApiConfiguration.SCHEME_BEARER)));

        // Unused tags pruned
        List<String> tagNames = openApi.getTags().stream().map(Tag::getName).toList();
        assertEquals(List.of("路由管理", "运行时链路日志"), tagNames);

        // DEF-29: Snowflake ID converted to String + schema type "string" with format "int64"
        Schema<?> sanitizedIdProp = (Schema<?>) routeSchema.getProperties().get("id");
        assertEquals("2133463966228357122", sanitizedIdProp.getExample());
        assertEquals("string", sanitizedIdProp.getType());
        assertEquals("int64", sanitizedIdProp.getFormat());

        // Safe timestamp remains integer/Long
        Schema<?> sanitizedTsProp = (Schema<?>) routeSchema.getProperties().get("timestamp");
        assertEquals(1797564000000L, sanitizedTsProp.getExample());
        assertEquals("integer", sanitizedTsProp.getType());

        // Parameter example converted to String
        assertEquals("2133463966228357122", idParam.getExample());
        assertEquals("string", idParam.getSchema().getType());
    }
}
