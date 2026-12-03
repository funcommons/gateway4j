package fun.commons.gateway4j.admin.service;

import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class PluginUploadServiceTest {

    private final PluginUploadService service = new PluginUploadService(null, null);

    @Test
    void validateGroovyValid() {
        // S18-B1补：沙箱口径下脚本必须是类声明式（loader 契约：须声明 GatewayPlugin
        // 实现类；顶层语句脚本会生成 InvokerHelper.runScript 合成调用，引擎本就拒绝）
        Map<String, Object> result = service.validateGroovy("""
                import fun.commons.gateway4j.plugin.api.*
                import org.springframework.web.server.ServerWebExchange
                import reactor.core.publisher.Mono

                class OkPlugin implements GatewayPlugin {
                    String pluginId() { 'ok' }
                    String pluginName() { 'ok' }
                    String phase() { 'PRE' }
                    int order() { 0 }
                    Mono<Void> execute(ServerWebExchange exchange, PluginChain chain) {
                        return chain.execute(exchange)
                    }
                }
                """);
        assertEquals(true, result.get("is_valid"));
    }

    @Test
    void validateGroovyInvalid() {
        Map<String, Object> result = service.validateGroovy("def x = {");
        assertEquals(false, result.get("is_valid"));
    }

    @Test
    void validateGroovyStatementOnlyScriptIsRejectedBySandbox() {
        // 顶层语句脚本：沙箱拒绝（InvokerHelper.runScript 非白名单）——与引擎加载口径一致
        Map<String, Object> result = service.validateGroovy("def x = 1\nreturn x");
        assertEquals(false, result.get("is_valid"));
        assertTrue(result.get("violations") instanceof List<?> list && !list.isEmpty());
    }

    @Test
    void validateGroovyBlank() {
        Map<String, Object> result = service.validateGroovy("  ");
        assertEquals(false, result.get("is_valid"));
        assertEquals("脚本内容不能为空", result.get("error_message"));
    }

    @Test
    void validateGroovyNull() {
        Map<String, Object> result = service.validateGroovy(null);
        assertEquals(false, result.get("is_valid"));
    }

    // ------------------------------------------------------------------
    // S18-B1补：validate-groovy 必须过与引擎同一套沙箱编译器（不再是裸
    // GroovyShell().parse 纯语法检查）——反射逃逸/进程执行样本必须回
    // is_valid:false + violations，编辑器不能再给引擎会拒绝的脚本亮绿灯。
    // ------------------------------------------------------------------

    private static final String SKELETON = """
            import fun.commons.gateway4j.plugin.api.*
            import org.springframework.web.server.ServerWebExchange
            import reactor.core.publisher.Mono

            class AttackPlugin implements GatewayPlugin {
                String pluginId() { 'attack' }
                String pluginName() { 'attack' }
                String phase() { 'PRE' }
                int order() { 0 }
                Mono<Void> execute(ServerWebExchange exchange, PluginChain chain) {
                    %s
                    return chain.execute(exchange)
                }
            }
            """;

    @Test
    void validateGroovyReflectEscapeIsRejectedWithViolations() {
        Map<String, Object> result = service.validateGroovy(SKELETON.formatted(
                """
                def m = 'abc'.getClass().getMethod('length')
                m.invoke('abc')
                """));
        assertEquals(false, result.get("is_valid"),
                "反射逃逸样本必须被沙箱拒绝（裸 parse 会误报 is_valid:true）");
        Object violations = result.get("violations");
        assertNotNull(violations, "结果必须带 violations 键");
        assertTrue(violations instanceof List<?> list && !list.isEmpty(),
                "violations 必须非空且说明拒绝原因，实际: " + violations);
        assertTrue(String.valueOf(result.get("error_message")).contains("sandbox")
                        || String.valueOf(result.get("error_message")).contains("not allowed")
                        || String.valueOf(result.get("error_message")).contains("Method"),
                "error_message 应带沙箱拒绝原因，实际: " + result.get("error_message"));
    }

    @Test
    void validateGroovySystemExitIsRejectedWithViolations() {
        Map<String, Object> result = service.validateGroovy(
                SKELETON.formatted("System.exit(0)"));
        assertEquals(false, result.get("is_valid"), "System.exit 必须被沙箱拒绝");
        assertTrue(result.get("violations") instanceof List<?> list && !list.isEmpty());
    }

    @Test
    void validateGroovyBenignPluginScriptStillValidWithEmptyViolations() {
        Map<String, Object> result = service.validateGroovy("""
                import fun.commons.gateway4j.plugin.api.*
                import org.springframework.web.server.ServerWebExchange
                import reactor.core.publisher.Mono

                class EchoPlugin implements GatewayPlugin {
                    String pluginId() { 'groovy.echo' }
                    String pluginName() { 'Echo' }
                    String phase() { 'PRE' }
                    int order() { 0 }
                    Mono<Void> execute(ServerWebExchange exchange, PluginChain chain) {
                        exchange.getAttributes().put('gw4j:echo', 'ok')
                        return chain.execute(exchange)
                    }
                }
                """);
        assertEquals(true, result.get("is_valid"), "良性插件脚本必须照常过检");
        assertTrue(result.get("violations") instanceof List<?> list && list.isEmpty(),
                "通过时 violations 应为空列表，实际: " + result.get("violations"));
    }

    // ------------------------------------------------------------------
    // S20-B1 错误码卫生：上传三分项校验（空文件 / 超 50MB / 非 .jar）属纯入参
    // 校验 → PARAM_ERROR(10100)，不再借 CONFIG_SYNC_FAILED(10605)「配置同步失败」。
    // ------------------------------------------------------------------

    @Test
    void uploadJarEmptyFileIsRejectedAsParamError() {
        var empty = new org.springframework.mock.web.MockMultipartFile(
                "file", "plugin.jar", "application/java-archive", new byte[0]);
        fun.commons.framework4j.web.ApiException e = assertThrows(
                fun.commons.framework4j.web.ApiException.class,
                () -> service.uploadJar(empty, "n", "p.id", "PRE", "ROUTE", "{}", null));
        assertEquals(10100, e.getCode());
        assertTrue(e.getMessage().contains("JAR 文件不能为空"), e.getMessage());
    }

    @Test
    void uploadJarOversizedFileIsRejectedAsParamError() {
        var big = new org.springframework.mock.web.MockMultipartFile(
                "file", "plugin.jar", "application/java-archive",
                new byte[(int) (50L * 1024 * 1024 + 1)]);
        fun.commons.framework4j.web.ApiException e = assertThrows(
                fun.commons.framework4j.web.ApiException.class,
                () -> service.uploadJar(big, "n", "p.id", "PRE", "ROUTE", "{}", null));
        assertEquals(10100, e.getCode());
        assertTrue(e.getMessage().contains("50MB"), e.getMessage());
    }

    @Test
    void uploadJarNonJarExtensionIsRejectedAsParamError() {
        var txt = new org.springframework.mock.web.MockMultipartFile(
                "file", "plugin.txt", "text/plain", new byte[]{1, 2, 3});
        fun.commons.framework4j.web.ApiException e = assertThrows(
                fun.commons.framework4j.web.ApiException.class,
                () -> service.uploadJar(txt, "n", "p.id", "PRE", "ROUTE", "{}", null));
        assertEquals(10100, e.getCode());
        assertTrue(e.getMessage().contains("仅支持 .jar"), e.getMessage());
    }
}
