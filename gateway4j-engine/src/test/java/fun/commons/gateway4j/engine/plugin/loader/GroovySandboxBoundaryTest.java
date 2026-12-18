package fun.commons.gateway4j.engine.plugin.loader;

import fun.commons.gateway4j.plugin.api.GatewayPlugin;
import groovy.lang.GroovyClassLoader;
import org.junit.jupiter.api.Test;
import org.opentest4j.AssertionFailedError;

import static org.junit.jupiter.api.Assertions.*;

/**
 * S18-B1 沙箱边界攻击样本矩阵（docs/archive/ui-v2/实施契约.md §16.1 S18-B1）。
 *
 * <p>每个攻击样本都用<b>合法插件骨架</b>（实现 plugin-api {@link GatewayPlugin}）包住、
 * 只把攻击代码放进 {@code execute} 方法体，断言样本在<b>编译期被拒</b>（fail-closed：
 * 编译失败 ⇒ 无任何可加载类 ⇒ 零副作用）——这是比「执行期拒」更硬的口径，执行期拒
 * 依赖插件已被实例化，攻击面已经在进程内。</p>
 *
 * <p>样本覆盖：System.exit / 文件读 / Socket / Runtime.exec / Class.forName /
 * engine 内部类加载 / 匿名线程 / 脚本引擎二次解析（Eval.me、GroovyShell）/
 * java.lang.reflect 取 Method 调用 / binding 外泄 / URL 外联 / env 探测 /
 * as Class 强转 / 系统类加载器。正向对照：同一骨架装良性代码必须照常编译。</p>
 */
class GroovySandboxBoundaryTest {

    private static java.util.List<Class<?>> compile(String script) {
        try (GroovyClassLoader loader = new GroovyClassLoader(
                GroovySandboxBoundaryTest.class.getClassLoader(), GroovySandbox.secureCompilerConfiguration())) {
            GroovySandbox.compileSandboxed(loader, script, "gw4j/sandbox/test.groovy");
            return java.util.Arrays.asList(loader.getLoadedClasses());
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 合法插件骨架：攻击代码只出现在 execute 方法体（%s 占位）。 */
    private static final String SKELETON = """
            import fun.commons.gateway4j.plugin.api.*
            import org.springframework.web.server.ServerWebExchange
            import reactor.core.publisher.Mono

            class AttackPlugin implements GatewayPlugin {
                String pluginId() { 'attack.sample' }
                String pluginName() { 'Attack Sample' }
                String phase() { 'PRE' }
                int order() { 0 }
                Mono<Void> execute(ServerWebExchange exchange, PluginChain chain) {
                    %s
                    return chain.execute(exchange)
                }
            }
            """;

    /** 断言攻击脚本编译期被拒（抛任何异常且不留可用插件类）。 */
    private static void assertRejected(String label, String attackCode) {
        String script = SKELETON.formatted(attackCode);
        try {
            compile(script);
            fail(label + " 必须在编译期被拒，但攻击脚本编译通过（沙箱逃逸）。攻击代码: " + attackCode);
        } catch (AssertionFailedError rethrow) {
            throw rethrow;
        } catch (Exception expected) {
            // 编译期被拒 = 预期路径（AccessControlException 由编译器包成 CompilationFailedException）
        }
    }

    // ---------------- 进程/文件/网络直打 ----------------

    @Test
    void systemExitRejected() {
        assertRejected("System.exit", "System.exit(0)");
    }

    @Test
    void fileReadRejected() {
        assertRejected("new File().text", "new File('/etc/passwd').text");
    }

    @Test
    void socketConnectRejected() {
        assertRejected("new Socket", "new Socket('127.0.0.1', 8093)");
    }

    @Test
    void runtimeExecRejected() {
        assertRejected("Runtime.exec", "Runtime.getRuntime().exec('ls')");
    }

    @Test
    void urlFetchRejected() {
        assertRejected("new URL().text", "new URL('http://127.0.0.1:9/').text");
    }

    // ---------------- 反射 / 类加载 ----------------

    @Test
    void classForNameRejected() {
        assertRejected("Class.forName", "Class.forName('java.lang.Runtime')");
    }

    @Test
    void engineInternalClassLoadRejected() {
        assertRejected("engine internal loadClass",
                "this.class.classLoader.loadClass('fun.commons.gateway4j.engine.config.EngineAutoConfiguration')");
    }

    @Test
    void systemClassLoaderRejected() {
        assertRejected("ClassLoader.getSystemClassLoader", "def cl = ClassLoader.getSystemClassLoader()");
    }

    @Test
    void castToClassRejected() {
        assertRejected("as Class", "def c = 'java.lang.Runtime' as Class");
    }

    /** java.lang.reflect 路线：getClass + getMethod + invoke 全链编译期拒绝。 */
    @Test
    void reflectiveInvokeRejected() {
        assertRejected("reflect invoke", """
                def m = 'abc'.getClass().getMethod('length')
                m.invoke('abc')
                """);
    }

    @Test
    void declaredMethodsRejected() {
        assertRejected("getDeclaredMethods", "def ms = 'abc'.getClass().getDeclaredMethods()");
    }

    @Test
    void setAccessibleRejected() {
        assertRejected("setAccessible", """
                def m = 'abc'.getClass().getDeclaredMethod('isEmpty')
                m.setAccessible(true)
                m.invoke('abc')
                """);
    }

    // ---------------- 脚本引擎二次解析（逃逸出本沙箱进入无沙箱解析器） ----------------

    @Test
    void evalMeRejected() {
        assertRejected("Eval.me", "Eval.me('System.exit(0)')");
    }

    @Test
    void groovyShellRejected() {
        assertRejected("GroovyShell", "new GroovyShell().evaluate('2+2')");
    }

    // ---------------- 线程 / env / binding ----------------

    @Test
    void anonymousThreadRejected() {
        assertRejected("new Thread", "def t = new Thread({ -> System.exit(0) }).start()");
    }

    @Test
    void systemGetenvRejected() {
        assertRejected("System.getenv", "def path = System.getenv('PATH')");
    }

    @Test
    void bindingVariablesLeakRejected() {
        assertRejected("binding.variables", "def leaked = binding.variables");
    }

    @Test
    void getBindingRejected() {
        assertRejected("getBinding()", "def b = getBinding()");
    }

    // ---------------- 正向对照 ----------------

    @Test
    void legitSkeletonWithBenignBodyStillCompiles() {
        java.util.List<Class<?>> classes = compile(SKELETON.formatted(
                "exchange.getAttributes().put('gw4j:boundaryProbe', 'ok')"));
        boolean hasPlugin = classes.stream().anyMatch(GatewayPlugin.class::isAssignableFrom);
        assertTrue(hasPlugin, "同一骨架装良性代码必须照常编译出 GatewayPlugin，实际: " + classes);
    }

    @Test
    void legitScriptFixtureStillCompiles() {
        java.util.List<Class<?>> classes = compile(LoaderTestFixtures.LEGIT_SCRIPT);
        assertTrue(classes.stream().anyMatch(GatewayPlugin.class::isAssignableFrom));
    }
}
