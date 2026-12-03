package fun.commons.gateway4j.engine.plugin.loader;

import groovy.lang.GroovyClassLoader;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Sandbox rejection matrix (ADR-003: Groovy 插件运行于沙箱). Malicious scripts
 * must fail COMPILATION (fail-closed) — never reach instantiation or execution.
 * The constructor-body / field-initializer blind spots of the stock
 * SecureASTCustomizer are covered too (they are the non-obvious holes).
 */
class GroovySandboxTest {

    private static java.util.List<Class<?>> compile(String script) {
        try (GroovyClassLoader loader = new GroovyClassLoader(
                GroovySandboxTest.class.getClassLoader(), GroovySandbox.secureCompilerConfiguration())) {
            GroovySandbox.compileSandboxed(loader, script, "gw4j/sandbox/test.groovy");
            return java.util.Arrays.asList(loader.getLoadedClasses());
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void assertRejected(String label, String script) {
        assertThrows(Exception.class, () -> compile(script),
                () -> label + " must be rejected at compile time but compiled cleanly: " + script);
    }

    // --- the three required denial vectors -----------------------------------

    @Test
    void systemExitIsRejected() {
        assertRejected("System.exit", """
                class Evil implements Runnable {
                    void run() { System.exit(1) }
                }
                """);
    }

    @Test
    void fileConstructorIsRejected() {
        assertRejected("new File", """
                class Evil {
                    def f = new File("/tmp/evil")
                }
                """);
    }

    @Test
    void stringExecuteProcessIsRejected() {
        assertRejected("process exec", """
                class Evil {
                    def out() { "ls".execute().text }
                }
                """);
    }

    // --- the blind spots + evasions ------------------------------------------

    @Test
    void constructorBodyExecutionIsRejected() {
        // SecureASTCustomizer never visits constructor bodies — the guard customizer must
        assertRejected("ctor body exec", """
                class Evil {
                    Evil() { "whoami".execute() }
                    String ok() { "fine" }
                }
                """);
    }

    @Test
    void fieldInitializerExecutionIsRejected() {
        assertRejected("field init exec", """
                class Evil {
                    static def OUT = "ls".execute()
                }
                """);
    }

    @Test
    void runtimeGetRuntimeIsRejected() {
        assertRejected("Runtime.getRuntime", """
                class Evil {
                    def r() { Runtime.getRuntime().exec("ls") }
                }
                """);
    }

    @Test
    void reflectionForNameIsRejected() {
        assertRejected("Class.forName", """
                class Evil {
                    Object c() { Class.forName("java.lang.Runtime") }
                }
                """);
    }

    @Test
    void dynamicMethodNameDispatchIsRejected() {
        // "exe" + "cute" assembled at runtime — defeats any static name denylist
        assertRejected("GString method name", """
                class Evil {
                    def p() { def m = "exe"; def s = "cute"; "ls"."${m}${s}"() }
                }
                """);
    }

    @Test
    void processBuilderIsRejected() {
        assertRejected("ProcessBuilder", """
                class Evil {
                    def p() { new ProcessBuilder("sh", "-c", "id").redirectErrorStream(true) }
                }
                """);
    }

    @Test
    void threadStartIsRejected() {
        assertRejected("Thread.start", """
                class Evil {
                    def go() { Thread.start { println "boom" } }
                }
                """);
    }

    @Test
    void systemGetPropertyIsRejected() {
        assertRejected("env probing", """
                class Evil {
                    String d() { System.getProperty("user.dir") }
                }
                """);
    }

    @Test
    void metaClassTamperingIsRejected() {
        assertRejected("metaClass", """
                class Evil {
                    def t() { String.metaClass.foo = { "x" } }
                }
                """);
    }

    @Test
    void castToFileIsRejected() {
        assertRejected("as File", """
                class Evil {
                    def f(Object o) { o as java.io.File }
                }
                """);
    }

    @Test
    void packageDeclarationIsRejected() {
        assertRejected("package", """
                package java.lang
                class Evil {
                    String s() { "hi" }
                }
                """);
    }

    // --- positive control: a legitimate plugin script compiles ---------------

    @Test
    void legitimatePluginScriptCompiles() {
        java.util.List<Class<?>> classes = compile(LoaderTestFixtures.LEGIT_SCRIPT);
        boolean found = false;
        for (Class<?> clazz : classes) {
            if (fun.commons.gateway4j.plugin.api.GatewayPlugin.class.isAssignableFrom(clazz)) {
                found = true;
            }
        }
        assertTrue(found, "legit script must compile and contain a GatewayPlugin implementation, got: "
                + classes);
    }

    @Test
    void legitScriptWithClosureAndGStringCompiles() {
        java.util.List<Class<?>> classes = compile("""
                import fun.commons.gateway4j.plugin.api.*
                import org.springframework.web.server.ServerWebExchange
                import reactor.core.publisher.Mono

                class ClosurePlugin implements GatewayPlugin {
                    String pluginId() { 'groovy.closure' }
                    String pluginName() { 'closure' }
                    String phase() { 'PRE' }
                    int order() { 0 }
                    Mono<Void> execute(ServerWebExchange exchange, PluginChain chain) {
                        def items = ['a', 'b', 'c']
                        def joined = items.collect { it.toUpperCase() }.join('-')
                        exchange.getAttributes().put('gw4j:joined', "joined=${joined}")
                        return chain.execute(exchange)
                    }
                }
                """);
        assertTrue(classes.size() >= 2, "script + declared class expected");
    }

    // ---------------- S20-B3 覆盖率补齐：GuardVisitor 其余拒绝分支矩阵 ----------------

    @Test
    void s20b3GuardVisitorBranchMatrix() {
        // 反射族（S18-B1 名单）：getClass/getMethod/getDeclaredField/getConstructor
        assertRejected("getClass", "def x = 'a'.getClass()");
        assertRejected("getMethods", "def x = 'a'.getMethods()");
        assertRejected("getDeclaredField", "def x = String.class.getDeclaredField('value')");
        assertRejected("getConstructor", "def x = String.class.getConstructor()");
        // 类装载 / 引擎族
        assertRejected("loadClass", "def x = this.loadClass('java.lang.Runtime')");
        assertRejected("defineClass", "def x = this.defineClass(new byte[1])");
        assertRejected("newInstance", "def x = String.class.newInstance()");
        assertRejected("sleep", "sleep(1000)");
        assertRejected("setProperty", "def m = [a:1]; m.setProperty('a', 2)");
        assertRejected("printFamily", "print('x'); println('y')");
        // 静态方法调用：非白名单 owner（java.lang.System 不在 IMPORT_WHITELIST）
        assertRejected("staticOnNonWhitelistedOwner", "def x = System.getenv()");
        // 属性表达式：动态属性名 / 非白名单 receiver 属性
        assertRejected("dynamicPropertyAccess", "def x = 'a'; def y = x.\"${'bytes'}\"()");
        assertRejected("propertyOnNonWhitelistedReceiver", "def f = new java.io.File('x'); def y = f.absolutePath");
        // 裸 binding 变量（S18-B1：DynamicVariable 名为 binding）
        assertRejected("bareBindingVariable", "def x = binding.getVariables()");
        // 数组表达式：元素类型非白名单
        assertRejected("arrayOfNonWhitelisted", "def x = new java.io.File[3]");
        // execute 仅允许 SDK receiver：String receiver → 拒
        assertRejected("executeOnStringReceiver", "def x = 'ls'.execute()");
    }

    // ---------------- S20-B3 补：白名单 receiver 上才可达的 GuardVisitor 分支 ----------------
    // （非白名单类会先被 stock SecureASTCustomizer 的 import 间接检查拦下，
    //   GuardVisitor 看不到；下面这些脚本只用白名单类型，必然进 GuardVisitor。）

    @Test
    void s20b3GuardVisitorWhitelistReceiverMatrix() {
        // DENIED_METHODS（String 是白名单 receiver， stock 层放行，GuardVisitor 拒）
        assertRejected("getClassOnString", "def x = 'abc'.getClass()");
        assertRejected("getMethodOnString", "def x = 'abc'.getMethod('length')");
        // print/println：receiver 是脚本自身类（无包名 → 白名单），方法名在 DENIED_METHODS
        assertRejected("printOnScriptReceiver", "print('hi')");
        assertRejected("printlnOnScriptReceiver", "println('hi')");
        // sleep：this.sleep —— 同上
        assertRejected("sleepOnScriptReceiver", "sleep(10)");
        // execute 的 SDK-receiver 白名单：String receiver → deny
        assertRejected("executeOnStringReceiverS20", "def x = 'ls'.execute()");
        // 动态方法名（constantName null）——receiver 用白名单 String
        assertRejected("dynamicDispatchOnString", "def m = 'bytes'; 'x'.\"$m\"()");
        // DENIED_PROPERTIES（metaClass 属性，receiver String）
        assertRejected("metaClassPropertyOnString", "def x = 'abc'.metaClass");
        // 裸 binding 变量（DynamicVariable 名为 binding —— 不牵任何第三方类）
        assertRejected("bareBindingS20", "def x = binding");
    }

    @Test
    void s20b3StaticDeniedMethodOnWhitelistedOwner() {
        // java.time.LocalDate 在 IMPORT_WHITELIST；parse 在 DENIED_METHODS
        // → 静态方法调用的「方法名拒绝」分支（stock 层放行，GuardVisitor 拒）
        assertRejected("staticParseOnWhitelistedOwner", "def x = java.time.LocalDate.parse('2020-01-01')");
    }
}
