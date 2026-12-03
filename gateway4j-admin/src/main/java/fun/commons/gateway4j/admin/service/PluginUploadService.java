package fun.commons.gateway4j.admin.service;

import fun.commons.framework4j.api.ApiCode;
import fun.commons.framework4j.web.ApiException;
import fun.commons.gateway4j.admin.mapper.PluginJarMapper;
import fun.commons.gateway4j.common.constant.ErrorCode;
import fun.commons.gateway4j.common.exception.BusinessException;
import fun.commons.gateway4j.common.model.Plugin;
import fun.commons.gateway4j.common.model.PluginJar;
import fun.commons.gateway4j.engine.plugin.loader.GroovySandbox;
import org.codehaus.groovy.control.MultipleCompilationErrorsException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

@Service
public class PluginUploadService {

    private static final long MAX_JAR_SIZE = 50L * 1024 * 1024;

    private final PluginService pluginService;
    private final PluginJarMapper pluginJarMapper;

    @Value("${gateway4j.plugin.jar-dir:./plugins}")
    private String jarDir;

    public PluginUploadService(PluginService pluginService, PluginJarMapper pluginJarMapper) {
        this.pluginService = pluginService;
        this.pluginJarMapper = pluginJarMapper;
    }

    @Transactional
    public Plugin uploadJar(MultipartFile file, String pluginName, String pluginId,
                            String pluginPhase, String scope, String config, String remark) {
        if (file == null || file.isEmpty()) {
            // S20-B1 错误码卫生：纯入参校验落 PARAM_ERROR(10100)，不再借 CONFIG_SYNC_FAILED(10605)
            throw new ApiException(ApiCode.PARAM_ERROR, "JAR 文件不能为空");
        }
        if (file.getSize() > MAX_JAR_SIZE) {
            throw new ApiException(ApiCode.PARAM_ERROR, "JAR 文件大小不可超过 50MB");
        }
        String original = file.getOriginalFilename();
        String originalName = original != null ? original : "";
        if (!originalName.endsWith(".jar")) {
            throw new ApiException(ApiCode.PARAM_ERROR, "仅支持 .jar 文件");
        }
        String jarMd5;
        String mainClass;
        try {
            byte[] bytes = file.getBytes();
            jarMd5 = md5(bytes);
            mainClass = detectMainClass(bytes);
        } catch (IOException e) {
            throw new BusinessException(ErrorCode.PLUGIN_LOAD_FAILED, "读取 JAR 失败: " + e.getMessage(), e);
        }
        if (mainClass == null) {
            throw new BusinessException(ErrorCode.PLUGIN_LOAD_FAILED,
                    "JAR 中未找到实现 GatewayPlugin 接口的类");
        }

        Path targetDir = Path.of(jarDir);
        try {
            Files.createDirectories(targetDir);
            Path target = targetDir.resolve(pluginId + "-" + jarMd5.substring(0, 8) + ".jar");
            try (InputStream in = file.getInputStream()) {
                Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
            }
            Plugin plugin = Plugin.builder()
                    .pluginName(pluginName)
                    .pluginId(pluginId)
                    .pluginType("JAR")
                    .pluginPhase(pluginPhase)
                    .scope(scope != null ? scope : "ROUTE")
                    .config(config != null ? config : "{}")
                    .remark(remark)
                    .build();
            pluginService.createPlugin(plugin, null, null);

            PluginJar jar = PluginJar.builder()
                    .pluginId(plugin.getId())
                    .jarPath(target.toAbsolutePath().toString())
                    .jarMd5(jarMd5)
                    .mainClass(mainClass)
                    .build();
            pluginJarMapper.insert(jar);
            return plugin;
        } catch (IOException e) {
            throw new BusinessException(ErrorCode.PLUGIN_LOAD_FAILED, "保存 JAR 失败: " + e.getMessage(), e);
        }
    }

    /**
     * S18-B1补：语法+沙箱双重预检——用与引擎 {@link GroovySandbox} 完全同一套
     * customizer <b>编译</b>（不执行，编译产物即弃）。此前是裸
     * {@code new GroovyShell().parse}（纯语法），对反射逃逸样本误报 is_valid:true
     * 亮绿灯、引擎侧加载时才拒绝。返回
     * {@code is_valid / error_line / error_message / violations}——violations 为
     * 沙箱/编译拒绝原因逐行列表（通过时为空列表）。
     */
    public Map<String, Object> validateGroovy(String scriptContent) {
        if (scriptContent == null || scriptContent.isBlank()) {
            return Map.of("is_valid", false, "error_line", 0, "error_message", "脚本内容不能为空",
                    "violations", List.of("脚本内容不能为空"));
        }
        try (groovy.lang.GroovyClassLoader loader = new groovy.lang.GroovyClassLoader(
                PluginUploadService.class.getClassLoader(), GroovySandbox.secureCompilerConfiguration())) {
            GroovySandbox.compileSandboxed(loader, scriptContent,
                    GroovySandbox.SANDBOX_SOURCE_PREFIX + "_validate.groovy");
            return Map.of("is_valid", true, "error_line", 0, "error_message", "",
                    "violations", List.of());
        } catch (MultipleCompilationErrorsException e) {
            int line = extractErrorLine(e);
            return result(false, line, firstNonEmpty(e.getMessage(), "编译失败"),
                    linesOf(e.getMessage()));
        } catch (Exception e) {
            // 沙箱拒绝（AccessControlException 被编译器包成 CompilationFailedException）走这里
            return result(false, 0, firstNonEmpty(e.getMessage(), "编译失败"), linesOf(e.getMessage()));
        }
    }

    private static String firstNonEmpty(String a, String b) {
        return a != null && !a.isBlank() ? a : b;
    }

    /** 拒绝原因逐行列表（去空行，保留沙箱 violation 全文，前端 violations[] 直接展示）。 */
    private static List<String> linesOf(String message) {
        if (message == null || message.isBlank()) {
            return List.of("编译失败");
        }
        return message.lines()
                .map(String::trim)
                .filter(l -> !l.isEmpty())
                .limit(50)
                .toList();
    }

    private static Map<String, Object> result(boolean valid, int line, String message, List<String> violations) {
        Map<String, Object> map = new java.util.LinkedHashMap<>();
        map.put("is_valid", valid);
        map.put("error_line", line);
        map.put("error_message", message);
        map.put("violations", violations);
        return map;
    }

    private String md5(byte[] bytes) {
        try {
            MessageDigest digest = MessageDigest.getInstance("MD5");
            return HexFormat.of().formatHex(digest.digest(bytes));
        } catch (Exception e) {
            throw new BusinessException(ErrorCode.PLUGIN_LOAD_FAILED, "MD5 计算失败", e);
        }
    }

    private int extractErrorLine(MultipleCompilationErrorsException e) {
        try {
            var messages = e.getErrorCollector().getErrors();
            if (messages != null && !messages.isEmpty()) {
                Object first = messages.get(0);
                if (first instanceof org.codehaus.groovy.control.messages.SyntaxErrorMessage sem) {
                    return sem.getCause().getStartLine();
                }
            }
        } catch (Exception ignored) {
            // fall through to default
        }
        return 0;
    }

    private String detectMainClass(byte[] jarBytes) throws IOException {
        Path temp = Files.createTempFile("plugin", ".jar");
        try {
            Files.write(temp, jarBytes);
            try (JarFile jarFile = new JarFile(temp.toFile())) {
                List<String> classNames = jarFile.stream()
                        .map(JarEntry::getName)
                        .filter(n -> n.endsWith(".class") && !n.contains("$"))
                        .map(n -> n.replace('/', '.').substring(0, n.length() - 6))
                        .toList();
                for (String className : classNames) {
                    if (implementsGatewayPlugin(temp, className)) {
                        return className;
                    }
                }
            }
            return null;
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private boolean implementsGatewayPlugin(Path jarPath, String className) {
        try (java.net.URLClassLoader loader = new java.net.URLClassLoader(
                new java.net.URL[]{jarPath.toUri().toURL()},
                this.getClass().getClassLoader())) {
            Class<?> clazz = Class.forName(className, false, loader);
            return fun.commons.gateway4j.plugin.api.GatewayPlugin.class.isAssignableFrom(clazz)
                    && !clazz.isInterface() && !java.lang.reflect.Modifier.isAbstract(clazz.getModifiers());
        } catch (Throwable e) { // NOPMD AvoidCatchingThrowable 上传 JAR 类探测：依赖不齐的类抛 NoDefFound/LinkageError → 视为非插件类
            return false;
        }
    }
}
