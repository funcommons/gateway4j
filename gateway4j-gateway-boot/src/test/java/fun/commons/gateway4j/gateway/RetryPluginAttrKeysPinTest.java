package fun.commons.gateway4j.gateway;

import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;

import java.lang.reflect.Field;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * RetryPlugin 的 SCG 路由状态 attr 键字面量钉（S23-B2 F 步）。
 *
 * <p>builtins 无 SCG 依赖，{@code RetryPlugin.resetRoutedState} 只能用<b>字面量</b>对齐
 * SCG {@code ServerWebExchangeUtils} 的属性键（4.3 起经 {@code qualify} 加类名前缀）。
 * 字面量漂移（升级 SCG 时键名变更、或手误）是<b>静默断链</b>——重试不复位路由状态，
 * 第二次尝试被 {@code isAlreadyRouted} 守卫跳过，落成 200 + 空 body。本测试用反射把
 * 插件私有常量与真 SCG 常量逐个比对，两侧任意一侧改名即红（E2E 的行为钉见
 * PluginChainOnionHttpE2ETest 的 retry 用例）。</p>
 */
class RetryPluginAttrKeysPinTest {

    private static String pluginConstant(String fieldName) {
        try {
            Field field = Class.forName(
                    "fun.commons.gateway4j.plugin.builtins.retry.RetryPlugin").getDeclaredField(fieldName);
            field.setAccessible(true);
            return (String) field.get(null);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("读取 RetryPlugin." + fieldName + " 失败", e);
        }
    }

    @Test
    void gatewayAlreadyRoutedKeyMatchesScgConstant() {
        assertEquals(ServerWebExchangeUtils.GATEWAY_ALREADY_ROUTED_ATTR,
                pluginConstant("GATEWAY_ALREADY_ROUTED_ATTR"),
                "RetryPlugin 的 already-routed 键必须与 SCG 常量一致（改名即断链，见类 javadoc）");
    }

    @Test
    void clientResponseConnKeyMatchesScgConstant() {
        assertEquals(ServerWebExchangeUtils.CLIENT_RESPONSE_CONN_ATTR,
                pluginConstant("CLIENT_RESPONSE_CONN_ATTR"),
                "RetryPlugin 的连接属性键必须与 SCG 常量一致");
    }

    @Test
    void clientResponseKeyMatchesScgConstant() {
        assertEquals(ServerWebExchangeUtils.CLIENT_RESPONSE_ATTR,
                pluginConstant("CLIENT_RESPONSE_ATTR"),
                "RetryPlugin 的 ClientResponse 属性键必须与 SCG 常量一致");
    }

    @Test
    void clientResponseHeaderNamesKeyMatchesScgConstant() {
        assertEquals(ServerWebExchangeUtils.CLIENT_RESPONSE_HEADER_NAMES,
                pluginConstant("CLIENT_RESPONSE_HEADER_NAMES_ATTR"),
                "RetryPlugin 的响应头名单属性键必须与 SCG 常量一致");
    }
}
