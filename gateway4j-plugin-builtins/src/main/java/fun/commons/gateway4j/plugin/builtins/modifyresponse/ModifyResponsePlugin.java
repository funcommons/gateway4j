package fun.commons.gateway4j.plugin.builtins.modifyresponse;

import fun.commons.gateway4j.common.util.JsonUtils;
import com.jayway.jsonpath.DocumentContext;
import com.jayway.jsonpath.JsonPath;
import com.jayway.jsonpath.Option;
import fun.commons.gateway4j.common.constant.GatewayConstants;
import fun.commons.gateway4j.plugin.api.AbstractGatewayPlugin;
import fun.commons.gateway4j.plugin.api.DefaultPluginContext;
import fun.commons.gateway4j.plugin.api.PluginChain;
import fun.commons.gateway4j.plugin.api.PluginConfig;
import fun.commons.gateway4j.plugin.api.PluginContext;
import fun.commons.gateway4j.plugin.api.ResponseDecoration;
import fun.commons.gateway4j.plugin.builtins.common.PluginBodySupport;
import fun.commons.gateway4j.plugin.builtins.common.PluginConfigs;
import fun.commons.gateway4j.plugin.builtins.BuiltinPluginConstants;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpHeaders;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.http.server.reactive.ServerHttpResponseDecorator;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.Map;

/**
 * 响应修改插件（S23-B2 单链洋葱化）：execute 时转发尚未发生——
 * <ul>
 *   <li>{@code addHeaders} → <b>立即</b>加到 response 头上（转发前加，上游头复制时会
 *       保留）；</li>
 *   <li>{@code replaceHeaders} / {@code removeHeaders} / {@code statusCode} → 注册到
 *       {@code beforeCommit}（提交前一刻才应用，那时上游头 / 状态才在场）；动作幂等且
 *       每请求只注册一次（重试重订阅不重复登记）。<b>错误响应口径</b>：上游 4xx/5xx
 *       （转发正常完成）上照常应用；网关自身错误信封（转发失败 502/504、
 *       on_error=close 503）上 {@code statusCode} 跳过——保持 ADR-015 统一错误出口
 *       （把 502 改写成 201 是错误掩盖），头动作照常；</li>
 *   <li>body 操作 → 经 {@link ResponseDecoration#decorate} 注册响应装饰工厂（晚绑定桥
 *       写回时应用，可叠加），并<b>透传原 exchange</b>——{@code mutate().response()} 在
 *       本引擎任何相位都不可达（S11-4e / 契约目标模型 5），禁止再用。</li>
 * </ul>
 * 配置键与 phase 字符串不变（S23-B3 再做行模型合并）。
 */
public class ModifyResponsePlugin extends AbstractGatewayPlugin {

    private static final Logger log = LoggerFactory.getLogger(ModifyResponsePlugin.class);

    /**
     * 每请求一次闸（exchange attribute）：重试算子重订阅下游时本插件 execute 会被再次
     * 调用——立即加头不得重复、beforeCommit 不得重复注册、体工厂不得叠加两次。同链不会
     * 出现两行同 plugin_id（S14-B4 已排除 GLOBAL 行进绑定），按插件类型命名不串行。
     */
    private static final String APPLIED_ONCE_ATTR =
            GatewayConstants.PLUGIN_CONTEXT_PREFIX + "modifyResponseApplied";

    /**
     * 转发失败标记（engine PluginExecutionFilter 在转发终点设置；字面量与 engine 常量
     * 逐字对齐——plugin-api 不能携带该键，同 {@code MetricsPlugin} 的口径）。
     */
    private static final String FORWARD_ERROR_ATTR = GatewayConstants.PLUGIN_CONTEXT_PREFIX + "forwardError";

    /**
     * on_error=close 短路标记（engine FailSafePluginChainRunner 置，值 = plugin_id；
     * 与 runner 的 ABORTED_BY_PLUGIN_ATTR 逐字对齐）。
     */
    private static final String ABORTED_BY_PLUGIN_ATTR =
            GatewayConstants.PLUGIN_CONTEXT_PREFIX + "chainAbortedByPlugin";

    private volatile ModifyResponsePluginConfig config;

    public ModifyResponsePlugin() {
        super(BuiltinPluginConstants.MODIFY_RESPONSE, "响应修改插件", "POST", 1);
    }

    /**
     * S24 位置模型（ADR-023）：引擎调用入口——头 / 状态 / 体改写按本链位置的<b>生效配置</b>
     * 行事（无配置 / 空白退回定义配置兜底）。{@code cfg} 在 execute 入口捕获并穿透
     * beforeCommit 闭包与体改写装饰器（ADR-022：洋葱后置段不回读实例字段）。
     */
    @Override
    public Mono<Void> execute(PluginContext ctx, PluginChain chain) {
        ModifyResponsePluginConfig cfg = PluginConfigs.get(ctx, ModifyResponsePluginConfig.class, () -> config);
        ServerWebExchange exchange = ctx.exchange();
        if (cfg == null) {
            return chain.execute(exchange);
        }

        boolean hasHeaderOps = (cfg.getAddHeaders() != null && !cfg.getAddHeaders().isEmpty())
                || (cfg.getReplaceHeaders() != null && !cfg.getReplaceHeaders().isEmpty())
                || (cfg.getRemoveHeaders() != null && !cfg.getRemoveHeaders().isEmpty());
        boolean hasStatusOp = cfg.getStatusCode() != null;
        boolean hasBodyOps = (cfg.getAddBodyKeys() != null && !cfg.getAddBodyKeys().isEmpty())
                || (cfg.getRemoveBodyKeys() != null && !cfg.getRemoveBodyKeys().isEmpty())
                || (cfg.getReplaceBodyKeys() != null && !cfg.getReplaceBodyKeys().isEmpty());

        if (!hasHeaderOps && !hasStatusOp && !hasBodyOps) {
            return chain.execute(exchange);
        }

        // 重订阅闸：本插件的头/状态/体登记只做一次（重订阅再注册体工厂会让改写叠加两次）
        if (exchange.getAttributes().putIfAbsent(APPLIED_ONCE_ATTR, Boolean.TRUE) == null) {
            // addHeaders：转发前立即加——上游响应头复制进来时本头已在，得以保留
            if (cfg.getAddHeaders() != null) {
                HttpHeaders headers = exchange.getResponse().getHeaders();
                for (Map.Entry<String, String> entry : cfg.getAddHeaders().entrySet()) {
                    headers.add(entry.getKey(), entry.getValue());
                }
            }
            // replace / remove / statusCode：提交前一刻才应用——上游头/状态此刻才在场。
            // 动作本身幂等（set/remove/setStatusCode），且闸保证只注册一次。
            if ((cfg.getReplaceHeaders() != null && !cfg.getReplaceHeaders().isEmpty())
                    || (cfg.getRemoveHeaders() != null && !cfg.getRemoveHeaders().isEmpty())
                    || hasStatusOp) {
                exchange.getResponse().beforeCommit(() -> {
                    applyReplaceRemoveAndStatus(exchange, cfg);
                    return Mono.empty();
                });
            }
            if (hasBodyOps) {
                // 晚绑定桥：工厂在写回时才被解析应用（可叠加，经 ResponseDecoration 组合）
                ResponseDecoration.decorate(exchange, response -> new BodyModifyingDecorator(response, cfg));
            }
        }

        return chain.execute(exchange);
    }

    /** 旧签名：无配置 ctx → 兜底定义配置（既有单测 / 第三方调用方语义不变）。 */
    @Override
    public Mono<Void> execute(ServerWebExchange exchange, PluginChain chain) {
        return execute(new DefaultPluginContext(exchange), chain);
    }

    @Override
    public void onConfigChange(PluginConfig config) {
        this.config = JsonUtils.parseObject(config.config(), ModifyResponsePluginConfig.class);
    }

    /**
     * beforeCommit 动作：replace/remove 头 + 状态码（此刻上游头已在 response 上）。
     *
     * <p><b>错误响应口径（S23-B2 F 步复核结论）</b>：beforeCommit 在<b>任何</b>提交前
     * 运行——上游 4xx/5xx（正常转发完成）上照常应用（改写上游状态本就是本插件的用途）；
     * 但<b>网关自身错误信封</b>（转发失败 → 502/504、on_error=close → 503）上跳过
     * {@code statusCode}——引擎标记（{@code gw4j:forwardError} / on_error=close 置的
     * abort 属性）在场即视为信封请求，改写会把统一错误出口（ADR-015）改写成假成功。
     * 头动作（replace/remove）不受此限（用户显式配置，只动头不动语义）。</p>
     */
    private void applyReplaceRemoveAndStatus(ServerWebExchange exchange, ModifyResponsePluginConfig cfg) {
        ServerHttpResponse response = exchange.getResponse();
        HttpHeaders headers = response.getHeaders();
        if (cfg.getReplaceHeaders() != null) {
            for (Map.Entry<String, String> entry : cfg.getReplaceHeaders().entrySet()) {
                headers.set(entry.getKey(), entry.getValue());
            }
        }
        if (cfg.getRemoveHeaders() != null) {
            for (String key : cfg.getRemoveHeaders()) {
                headers.remove(key);
            }
        }
        if (cfg.getStatusCode() != null) {
            // 网关错误信封保持引擎语义（见方法 javadoc 的错误响应口径）：
            // 转发失败（engine 在转发终点置 gw4j:forwardError）→ 502/504 信封；
            // on_error=close（runner 置 abort 属性，值 = plugin_id）→ 503 信封。
            Object forwardError = exchange.getAttribute(FORWARD_ERROR_ATTR);
            Object aborted = exchange.getAttribute(ABORTED_BY_PLUGIN_ATTR);
            if (forwardError != null || aborted != null) {
                log.debug("Gateway error envelope in flight (forwardError={}, aborted={}) — keeping engine status",
                        forwardError, aborted);
                return;
            }
            try {
                // S23-B3：HttpStatusCode.valueOf 接受任意合法三位码（含非 HttpStatus 枚举项，
                // 如 209）——HttpStatus.valueOf 会把非标准码误判为非法 WARN 丢弃
                response.setStatusCode(org.springframework.http.HttpStatusCode.valueOf(cfg.getStatusCode()));
            } catch (IllegalArgumentException e) {
                log.warn("Invalid status code: {}", cfg.getStatusCode());
            }
        }
    }

    private String applyBodyMappings(String jsonBody, ModifyResponsePluginConfig cfg) {
        try {
            com.jayway.jsonpath.Configuration conf = com.jayway.jsonpath.Configuration.builder()
                    .options(Option.SUPPRESS_EXCEPTIONS)
                    .build();
            DocumentContext context = JsonPath.using(conf).parse(jsonBody);

            if (cfg.getAddBodyKeys() != null) {
                for (Map.Entry<String, Object> entry : cfg.getAddBodyKeys().entrySet()) {
                    context.put("$", entry.getKey(), entry.getValue());
                }
            }
            if (cfg.getReplaceBodyKeys() != null) {
                for (Map.Entry<String, String> entry : cfg.getReplaceBodyKeys().entrySet()) {
                    context.renameKey("$", entry.getKey(), entry.getValue());
                }
            }
            if (cfg.getRemoveBodyKeys() != null) {
                for (String path : cfg.getRemoveBodyKeys()) {
                    context.delete(path);
                }
            }
            return context.jsonString();
        } catch (Exception e) {
            log.warn("Body mapping failed: {}", e.getMessage());
            return jsonBody;
        }
    }

    /** 晚绑定桥的体改写装饰器：工厂形态（被装饰对象 = 桥装饰器自身）。 */
    private class BodyModifyingDecorator extends ServerHttpResponseDecorator {

        private final ModifyResponsePluginConfig cfg;

        BodyModifyingDecorator(ServerHttpResponse delegate, ModifyResponsePluginConfig cfg) {
            super(delegate);
            this.cfg = cfg;
        }

        @Override
        public Mono<Void> writeWith(org.reactivestreams.Publisher<? extends DataBuffer> body) {
            // S20-B3 CPD 提取：响应体装饰骨架入 PluginBodySupport（S23-B2 起含 JSON 内容类型闸）
            return super.writeWith(PluginBodySupport.transformedBodyOrSame(body,
                    jsonBody -> applyBodyMappings(jsonBody, cfg), getHeaders()));
        }
    }
}
