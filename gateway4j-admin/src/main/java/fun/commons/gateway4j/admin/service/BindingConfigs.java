package fun.commons.gateway4j.admin.service;

import com.fasterxml.jackson.databind.JsonNode;
import fun.commons.framework4j.api.ApiCode;
import fun.commons.framework4j.web.ApiException;
import fun.commons.gateway4j.common.util.JsonUtils;

/**
 * binding_config 入参校验（S24-B2b，契约 §16.7「共享段位置写操作」行：「binding_config
 * 非法 JSON → 10100」）：位置覆盖配置必须是 <b>JSON 对象</b>。
 *
 * <p>共享段位置（{@link SharedChainService}）与路由段绑定（{@link RouteBindingService}
 * 的 bind / update）共用同一口径——S20-B1 错误码卫生把纯入参校验统一钉在
 * PARAM_ERROR(10100)，两个端点族不许各写一套。</p>
 *
 * <p>校验规则：{@code null} = 未携带 → 缺省 {@code "{}"}（覆盖配置为空 = 全用定义配置）；
 * 其余值必须解析为 JSON object（数组 / 标量 / 非法 JSON → 10100「binding_config 必须是
 * JSON 对象」）。合法对象<b>原样返回</b>（不重排键序、不改写用户文本；落库原串）。</p>
 */
public final class BindingConfigs {

    private BindingConfigs() {
    }

    /**
     * 校验并归一 binding_config 入参：null → {@code "{}"}；合法 JSON 对象原样返回；
     * 其它（含空白串、数组、标量、非法 JSON）→ {@code ApiException(PARAM_ERROR)}。
     */
    public static String requireObject(String bindingConfig) {
        if (bindingConfig == null) {
            return "{}";
        }
        try {
            JsonNode node = JsonUtils.mapper().readTree(bindingConfig);
            if (node != null && node.isObject()) {
                return bindingConfig;
            }
        } catch (Exception e) {
            // 非法 JSON：落下方统一 10100（不泄露解析细节）
        }
        throw new ApiException(ApiCode.PARAM_ERROR, "binding_config 必须是 JSON 对象");
    }

    /**
     * 不抛错判定形态（导入包逐条校验专用，S24-B3 A2）：null = 未携带（缺省 {}）或
     * 合法 JSON 对象 → true；数组 / 标量 / 非法 JSON → false。处置（记入导入 errors
     * 并跳过该条）由调用方决定，避免「逐条宽松、整包严格」两套口径各写一份解析。
     */
    public static boolean isObjectOrNull(String bindingConfig) {
        if (bindingConfig == null) {
            return true;
        }
        try {
            JsonNode node = JsonUtils.mapper().readTree(bindingConfig);
            return node != null && node.isObject();
        } catch (Exception e) {
            return false;
        }
    }
}
