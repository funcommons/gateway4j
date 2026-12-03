package fun.commons.gateway4j.engine.plugin.loader;

import fun.commons.gateway4j.common.model.PluginJar;
import fun.commons.gateway4j.plugin.api.GatewayPlugin;
import fun.commons.gateway4j.plugin.api.PluginChain;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;

import java.io.IOException;
import java.io.InputStream;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.mock.http.server.reactive.MockServerHttpRequest.get;

/**
 * JAR half of ADR-003 phase 1: binary fixtures (see test resources
 * {@code fixtures/}) — a minimal legal plugin jar (with an SPI descriptor) and
 * an invalid jar without any GatewayPlugin implementation.
 */
class JarPluginLoaderTest {

    private final JarPluginLoader loader = new JarPluginLoader();

    private static Path materializeFixture(String name) throws IOException {
        try (InputStream in = JarPluginLoaderTest.class.getResourceAsStream("/fixtures/" + name)) {
            assertNotNull(in, "fixture missing: " + name);
            Path temp = Files.createTempFile("gw4j-fixture-", "-" + name);
            Files.copy(in, temp, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            return temp;
        }
    }

    private static PluginJar row(Path jar, String mainClass) throws IOException {
        return PluginJar.builder()
                .pluginId(1L)
                .jarPath(jar.toAbsolutePath().toString())
                .jarMd5(JarPluginLoader.md5Hex(Files.readAllBytes(jar)))
                .mainClass(mainClass)
                .build();
    }

    @Test
    void legalJarLoadsViaSpiDescriptorAndExecutes() throws Exception {
        Path jar = materializeFixture("demo-gateway-plugin.jar");
        try {
            // main_class empty on purpose: the SPI descriptor must win
            JarPluginHandle handle = loader.load(row(jar, ""));
            try {
                GatewayPlugin plugin = handle.instance();
                assertEquals("jar.demo", plugin.pluginId());
                assertEquals("PRE", plugin.phase());

                MockServerWebExchange exchange = MockServerWebExchange.from(get("/api/x"));
                plugin.execute(exchange, new PluginChain() {
                    @Override
                    public Mono<Void> execute(org.springframework.web.server.ServerWebExchange e) {
                        return Mono.empty();
                    }
                }).block(Duration.ofSeconds(2));
                assertEquals("loaded", exchange.getAttribute("gw4j:jarDemo"));
            } finally {
                handle.close();
            }
        } finally {
            Files.deleteIfExists(jar);
        }
    }

    @Test
    void legalJarLoadsViaMainClassWhenSpiAbsent() throws Exception {
        Path jar = materializeFixture("demo-gateway-plugin.jar");
        try {
            // the fixture class lives in the default package, so its FQCN is the bare name
            JarPluginHandle handle = loader.load(row(jar, "DemoGatewayPlugin"));
            assertEquals("jar.demo", handle.instance().pluginId());
            handle.close();
        } finally {
            Files.deleteIfExists(jar);
        }
    }

    @Test
    void spiDescriptorTakesPrecedenceOverStaleMainClass() throws Exception {
        Path jar = materializeFixture("demo-gateway-plugin.jar");
        try {
            // resolution order (class docs): META-INF/services first — a stale/bogus
            // main_class on the row must not break a jar with a valid descriptor
            JarPluginHandle handle = loader.load(row(jar, "com.example.DoesNotExist"));
            assertEquals("jar.demo", handle.instance().pluginId());
            handle.close();
        } finally {
            Files.deleteIfExists(jar);
        }
    }

    @Test
    void invalidJarIsRejected() throws Exception {
        Path jar = materializeFixture("invalid-plugin.jar");
        try {
            PluginLoadException e = assertThrows(PluginLoadException.class,
                    () -> loader.load(row(jar, null)));
            assertTrue(e.getMessage().contains("No GatewayPlugin implementation"), e.getMessage());
        } finally {
            Files.deleteIfExists(jar);
        }
    }

    @Test
    void md5MismatchIsRejected() throws Exception {
        Path jar = materializeFixture("demo-gateway-plugin.jar");
        try {
            PluginJar tampered = PluginJar.builder()
                    .pluginId(1L)
                    .jarPath(jar.toAbsolutePath().toString())
                    .jarMd5("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa")
                    .mainClass(null)
                    .build();
            PluginLoadException e = assertThrows(PluginLoadException.class, () -> loader.load(tampered));
            assertTrue(e.getMessage().contains("jar_md5 mismatch"), e.getMessage());
        } finally {
            Files.deleteIfExists(jar);
        }
    }

    @Test
    void missingFileIsRejected() {
        PluginLoadException e = assertThrows(PluginLoadException.class,
                () -> loader.load(PluginJar.builder()
                        .pluginId(1L).jarPath("/nonexistent/nope.jar").jarMd5(null).mainClass(null).build()));
        assertTrue(e.getMessage().contains("missing"), e.getMessage());
    }

    @Test
    void handleCloseClosesTheClassloaderExactlyOnce() throws Exception {
        Path jar = materializeFixture("demo-gateway-plugin.jar");
        try {
            JarPluginHandle loaded = loader.load(row(jar, ""));
            AtomicInteger closed = new AtomicInteger();
            URLClassLoader tracked = new URLClassLoader(new java.net.URL[]{jar.toUri().toURL()},
                    JarPluginLoader.class.getClassLoader()) {
                @Override
                public void close() throws IOException {
                    closed.incrementAndGet();
                    super.close();
                }
            };
            JarPluginHandle direct = new JarPluginHandle(tracked, loaded.instance(), jar, "m");
            direct.close();
            assertEquals(1, closed.get(), "classloader.close() must be called exactly once");
            loaded.close();
        } finally {
            Files.deleteIfExists(jar);
        }
    }

    @Test
    void sandboxedParentHidesEngineInternals() {
        SandboxedParentClassLoader parent = new SandboxedParentClassLoader(
                JarPluginLoader.class.getClassLoader(), null);
        assertDoesNotThrow(() -> parent.loadClass(GatewayPlugin.class.getName()));
        assertThrows(ClassNotFoundException.class,
                () -> parent.loadClass(DynamicPluginLoader.class.getName()),
                "engine internals must be invisible to JAR plugins");
        assertThrows(ClassNotFoundException.class,
                () -> parent.loadClass("org.springframework.cloud.gateway.filter.GlobalFilter"));
        assertNull(parent.getResource("fun/commons/gateway4j/engine/plugin/loader/SandboxedParentClassLoader.class"));
        assertNotNull(parent.getResource("fun/commons/gateway4j/plugin/api/GatewayPlugin.class"));
    }

    // ---------------- S20-B3 覆盖率补齐：装载错误分支（临时 jar 现造，不动 fixtures） ----------------

    private static Path emptyJar() throws IOException {
        Path jar = Files.createTempFile("gw4j-empty-", ".jar");
        try (java.util.zip.ZipOutputStream out = new java.util.zip.ZipOutputStream(
                Files.newOutputStream(jar))) {
            out.putNextEntry(new java.util.zip.ZipEntry("META-INF/MANIFEST.MF"));
            out.write("Manifest-Version: 1.0\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            out.closeEntry();
        }
        return jar;
    }

    private static Path jarWithEntries(String... entryNames) throws IOException {
        Path jar = Files.createTempFile("gw4j-scan-", ".jar");
        try (java.util.zip.ZipOutputStream out = new java.util.zip.ZipOutputStream(
                Files.newOutputStream(jar))) {
            for (String name : entryNames) {
                out.putNextEntry(new java.util.zip.ZipEntry(name));
                out.write(new byte[]{1, 2, 3}); // 假 .class 字节：forName 必失败 → 扫描逐类跳过
                out.closeEntry();
            }
        }
        return jar;
    }

    private static Path jarWithSpi(String spiBody) throws IOException {
        Path jar = Files.createTempFile("gw4j-spi-", ".jar");
        try (java.util.zip.ZipOutputStream out = new java.util.zip.ZipOutputStream(
                Files.newOutputStream(jar))) {
            out.putNextEntry(new java.util.zip.ZipEntry("META-INF/services/fun.commons.gateway4j.plugin.api.GatewayPlugin"));
            out.write(spiBody.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            out.closeEntry();
        }
        return jar;
    }

    @Test
    void blankJarPathIsRejected() {
        PluginLoadException e = assertThrows(PluginLoadException.class,
                () -> new JarPluginLoader(List.of()).load(PluginJar.builder().pluginId(2L).jarPath("  ").build()));
        assertTrue(e.getMessage().contains("jar_path is empty"));
        assertThrows(PluginLoadException.class,
                () -> new JarPluginLoader(List.of()).load(null));
    }

    @Test
    void emptyJarWithNoSpiAndNoMainClassScansToNothing() throws Exception {
        Path jar = emptyJar();
        PluginLoadException e = assertThrows(PluginLoadException.class,
                () -> new JarPluginLoader(List.of()).load(row(jar, null)));
        assertTrue(e.getMessage().contains("No GatewayPlugin implementation found"), e.getMessage());

        // 有 .class 条目但字节是假的 → forName 失败逐类跳过 → 同样找不到实现
        Path scanJar = jarWithEntries("com/x/Foo.class", "com/x/Bar$Inner.class", "META-INF/not-a-class.txt");
        assertThrows(PluginLoadException.class,
                () -> new JarPluginLoader(List.of()).load(row(scanJar, null)));
    }

    @Test
    void spiCommentsAndBlankLinesAreFilteredThenMainClassFallsBack() throws Exception {
        Path jar = jarWithSpi("# 注释行\n\n   \n");
        // SPI 只有注释/空行 → 视为无提名 → 回落 main_class=java.lang.String → 已装载但非 GatewayPlugin
        PluginLoadException e = assertThrows(PluginLoadException.class,
                () -> new JarPluginLoader(List.of()).load(row(jar, "java.lang.String")));
        assertTrue(e.getMessage().contains("does not implement GatewayPlugin"), e.getMessage());
    }

    @Test
    void mainClassThatCannotLoadIsFatalWithCause() throws Exception {
        Path jar = emptyJar();
        PluginLoadException e = assertThrows(PluginLoadException.class,
                () -> new JarPluginLoader(List.of()).load(row(jar, "com.missing.NoSuchPlugin")));
        assertTrue(e.getMessage().contains("cannot be loaded"), e.getMessage());
        assertNotNull(e.getCause());
    }

    @Test
    void spiNominatedMissingClassIsFatal() throws Exception {
        Path jar = jarWithSpi("com.missing.Nominee\n");
        PluginLoadException e = assertThrows(PluginLoadException.class,
                () -> new JarPluginLoader(List.of()).load(row(jar, null)));
        assertTrue(e.getMessage().contains("cannot be loaded"), e.getMessage());
    }

    @Test
    void scanAcceptsRealCompiledGatewayPluginImplFromJar() throws Exception {
        // S20-B3 覆盖率补齐：真编译一个 GatewayPlugin 实现（javax.tools）→ 无 SPI 无
        // main_class → 静默扫描命中 → 实例化成功。覆盖 scan 的 isCandidate 接受分支。
        javax.tools.JavaCompiler compiler = javax.tools.ToolProvider.getSystemJavaCompiler();
        org.junit.jupiter.api.Assertions.assertNotNull(compiler, "需要 JDK（含编译器）");
        Path srcDir = Files.createTempDirectory("gw4j-scan-src");
        Path outDir = Files.createTempDirectory("gw4j-scan-out");
        Path javaFile = srcDir.resolve("DemoScanPlugin.java");
        Files.writeString(javaFile, """
                import fun.commons.gateway4j.plugin.api.GatewayPlugin;
                import fun.commons.gateway4j.plugin.api.PluginChain;
                import org.springframework.web.server.ServerWebExchange;
                import reactor.core.publisher.Mono;

                public class DemoScanPlugin implements GatewayPlugin {
                    public String pluginId() { return "demo-scan"; }
                    public String pluginName() { return "demo"; }
                    public String phase() { return "PRE"; }
                    public int order() { return 1; }
                    public Mono<Void> execute(ServerWebExchange e, PluginChain c) { return Mono.empty(); }
                }
                """);
        int rc = compiler.run(null, null, null,
                "-d", outDir.toString(), "-cp", System.getProperty("java.class.path"),
                javaFile.toAbsolutePath().toString());
        org.junit.jupiter.api.Assertions.assertEquals(0, rc, "源码须编译通过");

        Path jar = Files.createTempFile("gw4j-compiled-", ".jar");
        try (java.util.zip.ZipOutputStream out = new java.util.zip.ZipOutputStream(
                Files.newOutputStream(jar))) {
            Files.walk(outDir).filter(p -> p.toString().endsWith(".class")).forEach(cls -> {
                try {
                    out.putNextEntry(new java.util.zip.ZipEntry(
                            "DemoScanPlugin.class"));
                    out.write(Files.readAllBytes(cls));
                    out.closeEntry();
                } catch (IOException e) {
                    throw new IllegalStateException(e);
                }
            });
        }

        var plugin = new JarPluginLoader(List.of())
                .load(PluginJar.builder().pluginId(3L)
                        .jarPath(jar.toAbsolutePath().toString())
                        .jarMd5(JarPluginLoader.md5Hex(Files.readAllBytes(jar)))
                        .build())
                .instance();
        assertEquals("demo-scan", plugin.pluginId());
    }

    @Test
    void spiNominatedInterfaceIsNotConcrete() throws Exception {
        Path jar = emptyJar();
        // SPI 提名 java.lang.Runnable（真实存在的接口）→ loadConcrete 判接口 → not concrete
        Path spiJar = jarWithSpi("java.lang.Runnable\n");
        PluginLoadException e = assertThrows(PluginLoadException.class,
                () -> new JarPluginLoader(List.of()).load(PluginJar.builder().pluginId(4L)
                        .jarPath(spiJar.toAbsolutePath().toString())
                        .jarMd5(JarPluginLoader.md5Hex(Files.readAllBytes(spiJar)))
                        .build()));
        assertTrue(e.getMessage().contains("not concrete") || e.getMessage().contains("does not implement"), e.getMessage());
    }

    @Test
    void blankMainClassFallsBackToScan() throws Exception {
        Path jar = emptyJar();
        PluginLoadException e = assertThrows(PluginLoadException.class,
                () -> new JarPluginLoader(List.of()).load(PluginJar.builder().pluginId(5L)
                        .jarPath(jar.toAbsolutePath().toString())
                        .jarMd5(JarPluginLoader.md5Hex(Files.readAllBytes(jar)))
                        .mainClass("   ").build()));
        assertTrue(e.getMessage().contains("No GatewayPlugin implementation found"), e.getMessage());
    }
}
