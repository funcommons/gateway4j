package fun.commons.gateway4j.engine.plugin.loader;

import fun.commons.gateway4j.common.model.PluginJar;
import fun.commons.gateway4j.plugin.api.GatewayPlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Enumeration;

import static org.junit.jupiter.api.Assertions.*;

/**
 * S18-B1 JAR 插件类加载器边界钉（ADR-003 / docs/archive/ui-v2/实施契约.md §16.1 S18-B1）。
 *
 * <p>口径与 {@link JarPluginLoaderTest#sandboxedParentHidesEngineInternals} 不同：
 * 那里钉的是<b>受过滤的父加载器</b>本身，这里走真实加载链 —— 用 {@link JarPluginLoader}
 * 装载合法插件 jar，然后从<b>插件类自己的定义加载器</b>（{@code URLClassLoader} 子加载器）
 * 视角验证：插件代码 {@code Class.forName(name)} / {@code loader.loadClass(name)} /
 * {@code getResource(...)} 走的正是这条链，engine 内部类与 admin 类必须加载不到
 * （fail-closed CNFE / null），plugin-api 与 JDK 允许部分照常可见。</p>
 */
class JarPluginClassloaderBoundaryTest {

    private final JarPluginLoader loader = new JarPluginLoader();
    private Path jar;
    private JarPluginHandle handle;
    private ClassLoader pluginLoader;
    private GatewayPlugin plugin;

    @BeforeEach
    void setUp() throws Exception {
        try (InputStream in = JarPluginClassloaderBoundaryTest.class.getResourceAsStream(
                "/fixtures/demo-gateway-plugin.jar")) {
            assertNotNull(in, "fixture missing");
            jar = Files.createTempFile("gw4j-boundary-", ".jar");
            Files.copy(in, jar, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
        handle = loader.load(PluginJar.builder()
                .pluginId(1L)
                .jarPath(jar.toAbsolutePath().toString())
                .jarMd5(JarPluginLoader.md5Hex(Files.readAllBytes(jar)))
                .mainClass("")
                .build());
        plugin = handle.instance();
        pluginLoader = plugin.getClass().getClassLoader();
    }

    @AfterEach
    void tearDown() throws Exception {
        if (handle != null) {
            handle.close();
        }
        Files.deleteIfExists(jar);
    }

    @Test
    void pluginDefiningLoaderIsChildOfSandboxedParent() {
        assertInstanceOf(URLClassLoader.class, pluginLoader, "插件类应由独立 URLClassLoader 装载");
        assertInstanceOf(SandboxedParentClassLoader.class, pluginLoader.getParent(),
                "子加载器的父必须是 SandboxedParentClassLoader（双亲委派受限）");
    }

    @Test
    void pluginApiAndJdkRemainVisibleToThePlugin() {
        assertDoesNotThrow(() -> pluginLoader.loadClass(GatewayPlugin.class.getName()),
                "plugin-api 必须可见（插件签名依赖它）");
        assertDoesNotThrow(() -> pluginLoader.loadClass("java.lang.String"),
                "JDK 基础类必须可见");
        Class<?> fromPlugin = assertDoesNotThrow(
                () -> pluginLoader.loadClass(GatewayPlugin.class.getName()));
        assertSame(fromPlugin, GatewayPlugin.class,
                "plugin-api 必须走共享视图，不得被子加载器重复定义");
    }

    @Test
    void engineInternalsUnreachableFromThePluginLoader() {
        for (String hidden : new String[]{
                "fun.commons.gateway4j.engine.plugin.loader.JarPluginLoader",
                "fun.commons.gateway4j.engine.plugin.loader.GroovySandbox",
                "fun.commons.gateway4j.engine.plugin.loader.DynamicPluginLoader",
                "fun.commons.gateway4j.engine.config.EngineAutoConfiguration",
                "fun.commons.gateway4j.engine.config.ConfigService"}) {
            assertThrows(ClassNotFoundException.class, () -> pluginLoader.loadClass(hidden),
                    () -> "engine 内部类必须对 JAR 插件不可见: " + hidden);
        }
    }

    @Test
    void adminClassesUnreachableFromThePluginLoader() {
        for (String hidden : new String[]{
                "fun.commons.gateway4j.admin.service.RouteService",
                "fun.commons.gateway4j.admin.controller.V2DebugController"}) {
            assertThrows(ClassNotFoundException.class, () -> pluginLoader.loadClass(hidden),
                    () -> "admin 类必须对 JAR 插件不可见: " + hidden);
        }
    }

    @Test
    void engineInternalResourcesHiddenFromThePluginLoader() throws IOException {
        assertNull(pluginLoader.getResource(
                        "fun/commons/gateway4j/engine/plugin/loader/JarPluginLoader.class"),
                "getResource 不得漏出 engine 内部类字节码");
        Enumeration<java.net.URL> hits = pluginLoader.getResources(
                "fun/commons/gateway4j/engine/plugin/loader/DynamicPluginLoader.class");
        assertFalse(hits.hasMoreElements(), "getResources 同样必须为空");
        assertNotNull(pluginLoader.getResource("fun/commons/gateway4j/plugin/api/GatewayPlugin.class"),
                "plugin-api 资源照常可见");
    }

    /** 受过滤父加载器本身（加载链第一环）补钉：framework4j 内部栈也不可见。 */
    @Test
    void filteredParentAlsoHidesFrameworkInternals() {
        SandboxedParentClassLoader parent = new SandboxedParentClassLoader(
                JarPluginClassloaderBoundaryTest.class.getClassLoader(), null);
        assertThrows(ClassNotFoundException.class,
                () -> parent.loadClass("fun.commons.framework4j.redis.manager.MultiRedisManager"),
                "framework4j 内部栈必须对 JAR 插件不可见");
        // common 模型是白名单内的刻意共享视图（插件读配置模型的契约），应可见
        assertDoesNotThrow(() -> parent.loadClass(
                "fun.commons.gateway4j.common.model.PluginJar"));
    }
}
