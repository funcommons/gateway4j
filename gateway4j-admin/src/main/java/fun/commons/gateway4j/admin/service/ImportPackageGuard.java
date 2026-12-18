package fun.commons.gateway4j.admin.service;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import fun.commons.gateway4j.common.constant.ErrorCode;
import fun.commons.gateway4j.common.exception.BusinessException;
import fun.commons.framework4j.api.ApiCode;
import fun.commons.framework4j.web.ApiException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * S18-B4 导入包安全门（docs/archive/ui-v2/实施契约.md §16.1 S18-B4）：管理台
 * {@code /v1/routes/import(/validate)} 与开放 API {@code /v1/open/routes/import(/validate)}
 * 共用的三道前置检查——
 *
 * <ol>
 *   <li><b>体积上限</b>：原始 body UTF-8 字节 &gt; {@link #MAX_PACKAGE_BYTES}（2MB）
 *       → 10100「导入包超过体积上限（2MB）」，在解析前拒绝；</li>
 *   <li><b>严格解析</b>：注入的 Spring 全局 {@link ObjectMapper} 的 {@code copy()}
 *       只重新收紧 {@code FAIL_ON_UNKNOWN_PROPERTIES}（Boot 默认关闭）——全局契约
 *       （<b>SNAKE_CASE</b> 命名、Long→String 等）原样跟随，平台自己导出的包
 *       （{@code route_name}/{@code upstream_url}/{@code exported_at}…）必须能过
 *       平台自己的守卫；包内任何层级的未知字段（版本漂移 / 手工注入）整单拒收
 *       10100，不再静默丢弃；</li>
 *   <li><b>可选 HMAC 签名</b>：头 {@code X-Package-Signature: sha256=<hex>}，
 *       HMAC-SHA256 over 原始 body 字节，密钥 {@code gateway4j.import.signing-key}。
 *       <b>配置了就强制</b>（缺失/格式错/不匹配一律
 *       {@link ErrorCode#IMPORT_PACKAGE_SIGNATURE_DENIED}「导入包签名校验失败」——
 *       S20-B1 起独立码值，不再与 PARAM_ERROR(10100) 同码异义；常数时间比对，message
 *       保持含「签名」关键字）；未配置则 WARN 一次不强制（诚实降级：记日志，不假装校验过）。</li>
 * </ol>
 *
 * <p>签名校验在解析之前（先验完整性再碰内容）；结构校验（名称/路径/深度/数量）
 * 在 {@link RouteTransferService#checkPackageStructure}——解析出模型后同一入口。</p>
 */
@Slf4j
@Service
public class ImportPackageGuard {

    /** 导入包原始 body 体积上限（2MB）。 */
    public static final int MAX_PACKAGE_BYTES = 2 * 1024 * 1024;

    /** 签名头名称（S18-B4 契约）。 */
    public static final String SIGNATURE_HEADER = "X-Package-Signature";

    private final ObjectMapper strictMapper;
    private final String signingKey;
    private final AtomicBoolean warnedNoKey = new AtomicBoolean();

    /**
     * Spring 生产构造：严格解析器 = 注入的全局 mapper 的 {@code copy()} + 未知字段收紧。
     * copy() 带走命名策略/模块/序列化约定，所以 S18 打回 1 的「导出包过不了预检」
     * （裸 {@code new ObjectMapper()} 是 camelCase、撞上全局 SNAKE_CASE 导出）从根上消除；
     * 契约钉 {@code ImportPackageGuardTest#guardMapperMustFollowSpringGlobalNaming}
     * 防止未来又被改回裸 new。
     */
    @org.springframework.beans.factory.annotation.Autowired
    public ImportPackageGuard(@Value("${gateway4j.import.signing-key:}") String signingKey,
                              ObjectMapper springMapper) {
        this.signingKey = signingKey == null ? "" : signingKey.trim();
        this.strictMapper = springMapper == null
                ? new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, true)
                : springMapper.copy()
                        .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, true);
    }

    /**
     * @deprecated 仅测试/手工构造控制器的 null 兜底分支使用（生产 bean 一律走双参构造）。
     *             裸 mapper 是 camelCase，解析不了全局 snake_case 的导出包。
     */
    @Deprecated(since = "S18", forRemoval = true)
    public ImportPackageGuard(String signingKey) {
        this(signingKey, null);
    }

    /** 解析请求（严格模式）：data 内部同样受 FAIL_ON_UNKNOWN_PROPERTIES 约束。 */
    public record ParsedImportRequest(RoutePackage data, String strategy, String targetEnvironment) {}

    /**
     * 守卫实际使用的严格 mapper（供契约钉测试只读取证：命名策略必须与 Spring 全局
     * mapper 相同，防止未来又被改回裸 {@code new ObjectMapper()}）。
     */
    ObjectMapper strictMapper() {
        return strictMapper;
    }

    /** 第 1 道：体积上限（解析前）。 */
    public void checkSize(String rawBody) {
        int bytes = rawBody == null ? 0 : rawBody.getBytes(StandardCharsets.UTF_8).length;
        if (rawBody == null || rawBody.isBlank() || bytes > MAX_PACKAGE_BYTES) {
            throw new ApiException(ApiCode.PARAM_ERROR,
                    bytes > MAX_PACKAGE_BYTES ? "导入包超过体积上限（2MB）" : "导入包 body 不能为空");
        }
    }

    /** 第 2 道：严格解析 {@code /import} 的整体 body（data/strategy/target_environment）。 */
    public ParsedImportRequest parseImportRequest(String rawBody) {
        try {
            return strictMapper.readValue(rawBody, ParsedImportRequest.class);
        } catch (Exception e) {
            // S20-B3 PreserveStackTrace：ApiException 无 cause 构造器，initCause 保链
            throw (ApiException) new ApiException(ApiCode.PARAM_ERROR, "导入包解析失败（未知字段或格式非法）: "
                    + firstLine(e.getMessage())).initCause(e);
        }
    }

    /** 第 2 道：严格解析 {@code /import/validate} 的 RoutePackage body。 */
    public RoutePackage parsePackage(String rawBody) {
        try {
            return strictMapper.readValue(rawBody, RoutePackage.class);
        } catch (Exception e) {
            // S20-B3 PreserveStackTrace：initCause 保链（ApiException 无 cause 构造器）
            throw (ApiException) new ApiException(ApiCode.PARAM_ERROR, "导入包解析失败（未知字段或格式非法）: "
                    + firstLine(e.getMessage())).initCause(e);
        }
    }

    /** 第 3 道：可选 HMAC 签名（解析前；密钥未配置 = WARN 一次放行）。 */
    public void verifySignature(String rawBody, String signatureHeader) {
        if (signingKey.isEmpty()) {
            if (warnedNoKey.compareAndSet(false, true)) {
                log.warn("[导入包] gateway4j.import.signing-key 未配置，X-Package-Signature "
                        + "签名校验不强制（诚实降级：导入包未验签）");
            }
            return;
        }
        if (signatureHeader == null || !signatureHeader.startsWith("sha256=")
                || signatureHeader.length() <= 7) {
            // S20-B1 错误码卫生：签名拒绝落 IMPORT_PACKAGE_SIGNATURE_DENIED(10610)，
            // 不再借 PARAM_ERROR(10100)「同码异义 + 前端按 message 分流」；message 保持含「签名」
            throw new BusinessException(ErrorCode.IMPORT_PACKAGE_SIGNATURE_DENIED,
                    "缺少 X-Package-Signature 头");
        }
        String given = signatureHeader.substring(7).trim().toLowerCase(java.util.Locale.ROOT);
        String expected = hmacSha256Hex(rawBody);
        if (given.length() != expected.length()
                || !MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                        given.getBytes(StandardCharsets.UTF_8))) {
            throw new BusinessException(ErrorCode.IMPORT_PACKAGE_SIGNATURE_DENIED,
                    "body 与签名不匹配或已被篡改");
        }
    }

    private String hmacSha256Hex(String rawBody) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(
                    signingKey.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(
                    mac.doFinal((rawBody == null ? "" : rawBody).getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("HMAC-SHA256 不可用", e);
        }
    }

    private static String firstLine(String message) {
        if (message == null || message.isBlank()) {
            return "格式非法";
        }
        return message.lines().findFirst().orElse(message).trim();
    }
}
