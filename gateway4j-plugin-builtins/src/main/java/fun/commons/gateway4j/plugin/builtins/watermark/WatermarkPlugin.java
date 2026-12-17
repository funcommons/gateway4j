package fun.commons.gateway4j.plugin.builtins.watermark;

import fun.commons.gateway4j.common.constant.GatewayConstants;
import fun.commons.gateway4j.common.util.JsonUtils;
import fun.commons.gateway4j.plugin.api.AbstractGatewayPlugin;
import fun.commons.gateway4j.plugin.api.DefaultPluginContext;
import fun.commons.gateway4j.plugin.api.GatewayPlugin;
import fun.commons.gateway4j.plugin.api.PluginChain;
import fun.commons.gateway4j.plugin.api.PluginConfig;
import fun.commons.gateway4j.plugin.api.PluginContext;
import fun.commons.gateway4j.plugin.api.ResponseDecoration;
import fun.commons.gateway4j.plugin.builtins.BuiltinPluginConstants;
import fun.commons.gateway4j.plugin.builtins.common.PluginConfigs;
import org.reactivestreams.Publisher;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.core.io.buffer.DefaultDataBufferFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.http.server.reactive.ServerHttpResponseDecorator;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.zip.GZIPInputStream;

/**
 * 安全水印插件。拦截 HTML 响应，在 </body> 前注入水印脚本（缺省内联 IIFE 自包含执行；
 * 显式配置 scriptUrl 时改为外链引导）。
 *
 * <p>脚本能力（契约 §9）：canvas translate/rotate 平铺双行文案（主文案 + 0.8 倍字号副文案）；
 * 读取会话 cookie（缺省 fu-gw-token，对齐钉钉插件，config.sessionCookieName 可参数化）解
 * JWT payload（base64 无验签）取 nick/mobile，命中 nick 时主文案换为「org+内部数据 严禁外泄」、
 * 副文案为「脱敏姓名(首字+*+slice(2)) + 脱敏手机(前3+****+后4) + 自 2000-01-01 天数 +
 * CRC16(0xA001 低字节 hex 大写) 校验码」，无 nick 回落静态文案；MutationObserver 监听
 * removedNodes 防删即重建；iframe 父子页 postMessage 协同（子页 2s 轮询 watermarkCheck、
 * 父页应答 hasWatermark、父页有水印则子页延迟初始化后自毁）；resize 重绘。</p>
 *
 * <p>CSP 头按需剥离：stripCsp=false（缺省）保留 Content-Security-Policy；true 时仅在
 * 注入路径删除。非 HTML（含 SSE text/event-stream）与超限响应透传路径一律不动 CSP 头。</p>
 *
 * <p><b>架构约束：响应改写类插件的响应装饰必须晚绑定（S11-4e），三层叙事：</b></p>
 * <ol>
 *   <li>① 相位元数据与执行时机解耦（S23-B5 现状口径）：phase() 自单链化起只是描述性
 *       元数据（ADR-022，不参与排序）——本插件效果在响应体上 → <b>phase = POST</b>
 *       （运行态目录 stages=["POST"]，与管理端静态目录一致）；实际执行时机仍由链上的
 *       位置决定（order=900 落在前置段：鉴权短路类先跑、装饰工厂注册早于转发）。
 *       历史结论不变：POST 段插件的响应头/状态码改写实测生效（改的是同一个 response
 *       对象），响应<b>体</b>装饰失效的真因是第 ③ 条，<b>与阶段无关</b>；</li>
 *   <li>② runner 边界 mutated 传播断裂：PRE 插件 mutate 后的 exchange 此前未传播到
 *       转发链——已修（S11-4d，FailSafePluginChainRunner 边界）；</li>
 *   <li>③ SCG 写回闭包提前绑定（响应体装饰失效的唯一根因）：NettyWriteResponseFilter
 *       （order=-1）的写回闭包 {@code chain.filter(exchange).then(Mono.defer(...))} 在
 *       插件链（order 10020）运行<b>前</b>就捕获了装配时的原始 exchange——PRE 插件
 *       mutate().response() 只向下游传播，写回用的仍是原始 response，装饰结构上不可达
 *       （真实流量实测装饰器包上了但 writeWith 零调用）——本票修复（S11-4e 晚绑定桥）。</li>
 * </ol>
 *
 * <p><b>用户化身份来源（S11-6）</b>：优先读展示 cookie {@code fu-gw-nick}（cfg.nickCookie，
 * DingTalkPlugin 登录时下发、值已服务端<b>预脱敏</b>为「nick|mobile」先拼接后整体 URLEncoder
 * UTF-8——'|'→%7C，本插件脚本 decodeURIComponent 后再 split，两端契约互为镜像，见
 * DingTalkPlugin 类头 §7）；会话 cookie（fu-gw-token）是 HttpOnly，document.cookie 读不到，
 * JWT payload 解析（parseJwtPayload + maskName/maskMobile）仅作非 HttpOnly 部署的回退路径。</p>
 *
 * <p><b>响应装饰类插件新用法（勿再 mutate().response()）</b>：execute 时经
 * {@code fun.commons.gateway4j.plugin.api.ResponseDecoration#decorate} 注册装饰工厂
 * （S23-B2 起的组合入口——直接覆盖 attribute 会丢先注册插件、且重订阅会重复注册），
 * 然后透传 exchange——order=-2 的桥（engine 的 PluginResponseDecorationBridgeFilter）
 * 持有的晚绑定装饰器会在写回时解析工厂并应用，穿透 SCG 写回闭包。</p>
 */
public class WatermarkPlugin extends AbstractGatewayPlugin {

    private static final String CSP_HEADER = "Content-Security-Policy";

    /** 水印图层 DOM id。 */
    private static final String MARK_ID = "gw-watermark";
    /** 隐藏暗水印图层 DOM id。 */
    private static final String BLIND_MARK_ID = "gw-blind-watermark";
    /** 默认暗水印 SpEL 模板（用户ID + 服务端时间）。 */
    private static final String DEFAULT_BLIND_TEMPLATE = "#{#header['X-User'] ?: #clientIp} #{#now}";
    /** 外链引导引用的全局构造器名（保持既有 scriptUrl 用户兼容）。 */
    private static final String EXTERNAL_GLOBAL_NAME = "FuSecurityWatermark";
    /** 外链引导的防重复实例化全局开关名。 */
    private static final String EXTERNAL_GUARD = "_fswm";
    /**
     * 展示专用 cookie 名（S11-6，DingTalkPlugin §7 下发）：非 HttpOnly、值已服务端预脱敏
     * 「nick|mobile」整体 URLEncoder UTF-8（'|'→%7C），脚本 decodeURIComponent 后 split('|') 直接用。
     * 名字写死进 cfg 字面量（cfg.nickCookie），与 DingTalkPlugin 常量互为镜像。
     */
    private static final String NICK_COOKIE = "fu-gw-nick";

    /**
     * 内联水印脚本主体（IIFE 内部，前置 var cfg={...} 由 buildScriptTag 注入）。
     * 禁止依赖外部资源，自包含执行。
     */
    private static final String INLINE_SCRIPT_BODY = """
            var mainText = cfg.mainText !== undefined ? cfg.mainText : (cfg.org + '内部系统');
            var subText = cfg.subText !== undefined ? cfg.subText : '未经授权 禁止外传';
            var serverTemplated = cfg.mainText !== undefined || cfg.subText !== undefined;
            var destroyed = false;
            function getCookie(name) {
              var raw = '; ' + document.cookie;
              var parts = raw.split('; ' + name + '=');
              return parts.length === 2 ? parts.pop().split(';').shift() : null;
            }
            function parseJwtPayload(token) {
              try {
                var seg = token.split('.')[1];
                if (!seg) {
                  return null;
                }
                var b64 = seg.replace(/-/g, '+').replace(/_/g, '/');
                var json = decodeURIComponent(atob(b64).split('').map(function (ch) {
                  return '%' + ('00' + ch.charCodeAt(0).toString(16)).slice(-2);
                }).join(''));
                return JSON.parse(json);
              } catch (e) {
                return null;
              }
            }
            function crc16(str) {
              var crc = 0xFFFF;
              for (var i = 0; i < str.length; i++) {
                crc ^= str.charCodeAt(i);
                for (var j = 0; j < 8; j++) {
                  crc = (crc & 1) ? (crc >>> 1) ^ 0xA001 : crc >>> 1;
                }
              }
              return (crc & 0xFF).toString(16).padStart(2, '0').toUpperCase();
            }
            function maskName(name) {
              return name.length >= 2 ? name[0] + '*' + name.slice(2) : name;
            }
            function maskMobile(mobile) {
              return mobile.length >= 11 ? mobile.slice(0, 3) + '****' + mobile.slice(-4) : mobile;
            }
            function resolveIdentity() {
              try {
                // S11-6 主路径：展示 cookie（DingTalkPlugin 下发，值已服务端预脱敏）——
                // decodeURIComponent 还原整体 encode 后按 '|' split（先拼接后 encode，'|'→%7C）
                var display = getCookie(cfg.nickCookie);
                if (display) {
                  var seg = decodeURIComponent(display).split('|');
                  if (seg[0]) {
                    mainText = cfg.org + '内部数据 严禁外泄';
                    var days = Math.floor((Date.now() - new Date('2000-01-01').getTime()) / 86400000);
                    var line = seg[0] + (seg[1] ? ' ' + seg[1] : '') + ' ' + days;
                    subText = line + ' ' + crc16(line);
                    return;
                  }
                }
                // 回退路径：会话 cookie JWT payload 解析（仅非 HttpOnly 部署可达，逻辑不动）
                var token = getCookie(cfg.cookieName);
                if (!token) {
                  return;
                }
                var payload = parseJwtPayload(token);
                if (!payload || !payload.nick) {
                  return;
                }
                mainText = cfg.org + '内部数据 严禁外泄';
                var days = Math.floor((Date.now() - new Date('2000-01-01').getTime()) / 86400000);
                var line = maskName(String(payload.nick)) + ' ' + maskMobile(String(payload.mobile || '')) + ' ' + days;
                subText = line + ' ' + crc16(line);
              } catch (e) {
              }
            }
            function createPattern() {
              var canvas = document.createElement('canvas');
              canvas.width = cfg.width;
              canvas.height = cfg.height;
              var ctx = canvas.getContext('2d');
              ctx.font = cfg.fontSize + 'px sans-serif';
              ctx.fillStyle = cfg.color;
              ctx.textAlign = 'center';
              ctx.textBaseline = 'middle';
              ctx.translate(canvas.width / 2, canvas.height / 2);
              ctx.rotate(cfg.rotate * Math.PI / 180);
              ctx.translate(-canvas.width / 2, -canvas.height / 2);
              ctx.fillText(mainText, canvas.width / 2, canvas.height / 2 - cfg.fontSize / 1.8);
              ctx.font = (cfg.fontSize * 0.8) + 'px sans-serif';
              ctx.fillText(subText, canvas.width / 2, canvas.height / 2 + cfg.fontSize / 1.8);
              return canvas.toDataURL();
            }
            function blindRgba(hex, alpha) {
              var a = Math.max(0.005, Math.min(0.15, Number(alpha) || 0.015));
              if (hex && hex.indexOf('rgb') === 0) {
                return hex;
              }
              var h = String(hex || '#0000ff').replace('#', '');
              if (h.length === 3) {
                h = h[0] + h[0] + h[1] + h[1] + h[2] + h[2];
              }
              var r = parseInt(h.slice(0, 2), 16) || 0;
              var g = parseInt(h.slice(2, 4), 16) || 0;
              var b = parseInt(h.slice(4, 6), 16);
              if (isNaN(b)) b = 255;
              return 'rgba(' + r + ',' + g + ',' + b + ',' + a + ')';
            }
            function createBlindPattern() {
              var bw = Math.max(80, Number(cfg.blindWidth) || 180);
              var bh = Math.max(40, Number(cfg.blindHeight) || 80);
              var canvas = document.createElement('canvas');
              canvas.width = bw;
              canvas.height = bh;
              var ctx = canvas.getContext('2d');
              ctx.font = (Number(cfg.blindFontSize) || 11) + 'px monospace';
              ctx.fillStyle = blindRgba(cfg.blindColor, cfg.blindAlpha);
              ctx.textAlign = 'center';
              ctx.textBaseline = 'middle';
              ctx.translate(bw / 2, bh / 2);
              ctx.rotate((Number(cfg.blindRotate) || 0) * Math.PI / 180);
              ctx.translate(-bw / 2, -bh / 2);
              ctx.fillText(cfg.blindText, bw / 2, bh / 2);
              return canvas.toDataURL();
            }
            function ensureLayer(id, zIndex) {
              var layer = document.getElementById(id);
              if (!layer) {
                layer = document.createElement('div');
                layer.id = id;
                var s = layer.style;
                s.position = 'fixed';
                s.top = '0';
                s.left = '0';
                s.width = '100%';
                s.height = '100%';
                s.pointerEvents = 'none';
                s.zIndex = zIndex;
                s.backgroundRepeat = 'repeat';
                document.body.appendChild(layer);
              }
              return layer;
            }
            function render() {
              if (destroyed) {
                return null;
              }
              var layer = ensureLayer(cfg.markId, '99999');
              layer.style.backgroundImage = 'url(' + createPattern() + ')';
              if (cfg.blindText && cfg.blindMarkId) {
                var blind = ensureLayer(cfg.blindMarkId, '99998');
                blind.style.backgroundImage = 'url(' + createBlindPattern() + ')';
              }
              return layer;
            }
            function observeDOM() {
              new MutationObserver(function (mutations) {
                if (destroyed) {
                  return;
                }
                for (var i = 0; i < mutations.length; i++) {
                  var removed = mutations[i].removedNodes;
                  for (var j = 0; j < removed.length; j++) {
                    var node = removed[j];
                    if (node && (node.id === cfg.markId || (cfg.blindMarkId && node.id === cfg.blindMarkId))) {
                      render();
                      return;
                    }
                  }
                }
              }).observe(document.body, { childList: true, subtree: true });
            }
            function destroy() {
              destroyed = true;
              var layer = document.getElementById(cfg.markId);
              if (layer) {
                layer.remove();
              }
              if (cfg.blindMarkId) {
                var blind = document.getElementById(cfg.blindMarkId);
                if (blind) {
                  blind.remove();
                }
              }
            }
            function inTopWindow() {
              try {
                return window.self === window.top;
              } catch (e) {
                return false;
              }
            }
            if (!serverTemplated) {
              resolveIdentity();
            }
            if (inTopWindow()) {
              window.addEventListener('message', function (e) {
                if (e.data && e.data.type === 'watermarkCheck') {
                  e.source.postMessage({ type: 'hasWatermark', value: !!document.getElementById(cfg.markId) }, '*');
                }
              });
              render();
              observeDOM();
              window.addEventListener('resize', function () {
                render();
              });
            } else {
              var parentKnown = false;
              try {
                if (window.parent && window.parent.document.getElementById(cfg.markId)) {
                  parentKnown = true;
                }
              } catch (e) {
              }
              if (!parentKnown) {
                var parentTimer = setInterval(function () {
                  window.parent.postMessage({ type: 'watermarkCheck' }, '*');
                }, 2000);
                window.addEventListener('message', function (e) {
                  if (e.data && e.data.type === 'hasWatermark' && e.data.value) {
                    clearInterval(parentTimer);
                    destroy();
                  }
                });
                setTimeout(function () {
                  if (!destroyed) {
                    render();
                    observeDOM();
                  }
                }, 1000);
                window.addEventListener('resize', function () {
                  if (!destroyed) {
                    render();
                  }
                });
              }
            }
            """;

    private volatile WatermarkPluginConfig config;

    public WatermarkPlugin() {
        // phase = POST（描述性元数据，S23-B5）：效果在响应体上，如实标 POST——执行时机
        // 仍由链上的位置决定；order 900（前置段末尾）保证鉴权短路类（dingtalk=2/security
        // 等）先跑，放行者才被装饰转发（见类 javadoc ①）。
        super(BuiltinPluginConstants.WATERMARK, "安全水印插件", GatewayPlugin.PHASE_POST, 900);
    }

    /**
     * 每请求一次闸（exchange attribute）：重试算子重订阅下游时本插件 execute 会被再次
     * 调用——再注册一次工厂会让水印脚本被<b>注入两次</b>（两层装饰器各注入一遍）。
     * 同链不会出现两行同 plugin_id（S14-B4 已排除 GLOBAL 行进绑定），按插件类型命名不串行。
     */
    private static final String REGISTERED_ONCE_ATTR =
            GatewayConstants.PLUGIN_CONTEXT_PREFIX + "watermarkRegistered";

    /**
     * S24 位置模型（ADR-023）：引擎调用入口——开关与脚本内容（org / cookie 名 / 尺寸 /
     * CSP 剥离 / 注入上限）按本链位置的<b>生效配置</b>行事（无配置 / 空白退回定义配置
     * 兜底）。{@code cfg} 在 execute 入口捕获进装饰器——写回时不再回读实例字段（ADR-022
     * 洋葱后置段语义）。
     */
    @Override
    public Mono<Void> execute(PluginContext ctx, PluginChain chain) {
        WatermarkPluginConfig cfg = PluginConfigs.get(ctx, WatermarkPluginConfig.class, () -> config);
        ServerWebExchange exchange = ctx.exchange();
        if (cfg == null || !cfg.isEnabled()) {
            return chain.execute(exchange);
        }
        // S11-4e 晚绑定装饰 + S23-B2 可叠加注册：不再 mutate().response()（SCG
        // NettyWriteResponseFilter（order=-1）的写回闭包在本插件链（order 10020）运行
        // 前已绑定原始 exchange，mutate 结构上不可达），也不直接覆盖工厂 attribute——
        // 经 ResponseDecoration.decorate 组合注册，与 modify-response 等其他响应改写
        // 插件同链时叠加生效（先注册者后改写），由 order=-2 桥的晚绑定装饰器在写回时
        // 解析应用（详见 GatewayConstants 契约）；重试重订阅经 REGISTERED_ONCE_ATTR
        // 收口（只注册一次，水印不注入两次）。
        if (exchange.getAttributes().putIfAbsent(REGISTERED_ONCE_ATTR, Boolean.TRUE) == null) {
            boolean hasMainTpl = cfg.getTextTemplate() != null && !cfg.getTextTemplate().isBlank();
            boolean hasSubTpl = cfg.getSubTextTemplate() != null && !cfg.getSubTextTemplate().isBlank();
            String resolvedMain = hasMainTpl
                    ? WatermarkSpelEvaluator.evaluate(cfg.getTextTemplate(), exchange, cfg, cfg.getOrg() + "内部系统")
                    : null;
            String resolvedSub = hasSubTpl
                    ? WatermarkSpelEvaluator.evaluate(cfg.getSubTextTemplate(), exchange, cfg, "未经授权 禁止外传")
                    : null;
            String resolvedBlind = null;
            if (cfg.isBlindEnabled()) {
                String blindTpl = (cfg.getBlindTemplate() != null && !cfg.getBlindTemplate().isBlank())
                        ? cfg.getBlindTemplate()
                        : DEFAULT_BLIND_TEMPLATE;
                resolvedBlind = WatermarkSpelEvaluator.evaluate(blindTpl, exchange, cfg, "");
            }
            String finalBlind = resolvedBlind;
            ResponseDecoration.decorate(exchange,
                    response -> new WatermarkDecorator(response, cfg, resolvedMain, resolvedSub, finalBlind));
        }
        return chain.execute(exchange);
    }

    /** 旧签名：无配置 ctx → 兜底定义配置（既有单测 / 第三方调用方语义不变）。 */
    @Override
    public Mono<Void> execute(ServerWebExchange exchange, PluginChain chain) {
        return execute(new DefaultPluginContext(exchange), chain);
    }

    @Override
    public void onConfigChange(PluginConfig pluginConfig) {
        this.config = JsonUtils.parseObject(pluginConfig.config(), WatermarkPluginConfig.class);
    }

    /** 定义配置兜底形态（既有测试直接调用）：按 onConfigChange 推来的定义配置生成脚本。 */
    String buildScriptTag() {
        return buildScriptTag(config);
    }

    String buildScriptTag(WatermarkPluginConfig cfg) {
        return buildScriptTag(cfg, null, null);
    }

    String buildScriptTag(WatermarkPluginConfig cfg, String resolvedMainText, String resolvedSubText) {
        return buildScriptTag(cfg, resolvedMainText, resolvedSubText, null);
    }

    String buildScriptTag(WatermarkPluginConfig cfg, String resolvedMainText,
                          String resolvedSubText, String resolvedBlindText) {
        String scriptUrl = cfg.getScriptUrl();
        if (scriptUrl != null && !scriptUrl.isEmpty()) {
            return buildExternalBootstrap(scriptUrl, cfg);
        }
        return "<script>(function(){"
                + inlineConfigLiteral(cfg, resolvedMainText, resolvedSubText, resolvedBlindText)
                + INLINE_SCRIPT_BODY + "})();</script>";
    }

    /** 内联脚本的 cfg 字面量：org/cookieName/nickCookie/color/width/height/fontSize/rotate/markId (+ 可选服务端求值文案与暗水印)。 */
    private String inlineConfigLiteral(WatermarkPluginConfig cfg, String resolvedMainText,
                                       String resolvedSubText, String resolvedBlindText) {
        StringBuilder sb = new StringBuilder();
        sb.append("var cfg={")
                .append("org:'").append(escape(cfg.getOrg())).append("',");
        if (resolvedMainText != null) {
            sb.append("mainText:'").append(escape(resolvedMainText)).append("',");
        }
        if (resolvedSubText != null) {
            sb.append("subText:'").append(escape(resolvedSubText)).append("',");
        }
        if (resolvedBlindText != null && !resolvedBlindText.isEmpty()) {
            double clampedAlpha = Math.max(0.005, Math.min(0.15, cfg.getBlindAlpha()));
            sb.append("blindText:'").append(escape(resolvedBlindText)).append("',")
                    .append("blindAlpha:").append(clampedAlpha).append(",")
                    .append("blindColor:'").append(escape(cfg.getBlindColor() != null ? cfg.getBlindColor() : "#0000ff")).append("',")
                    .append("blindFontSize:").append(cfg.getBlindFontSize()).append(",")
                    .append("blindWidth:").append(cfg.getBlindWidth()).append(",")
                    .append("blindHeight:").append(cfg.getBlindHeight()).append(",")
                    .append("blindRotate:").append(cfg.getBlindRotate()).append(",")
                    .append("blindMarkId:'").append(BLIND_MARK_ID).append("',");
        }
        sb.append("cookieName:'").append(escape(cfg.getSessionCookieName())).append("',")
                .append("nickCookie:'").append(escape(NICK_COOKIE)).append("',")
                .append("color:'").append(escape(cfg.getColor())).append("',")
                .append("width:").append(cfg.getWidth()).append(",")
                .append("height:").append(cfg.getHeight()).append(",")
                .append("fontSize:").append(cfg.getFontSize()).append(",")
                .append("rotate:").append(cfg.getRotate()).append(",")
                .append("markId:'").append(MARK_ID).append("'")
                .append("};");
        return sb.toString();
    }

    /**
     * scriptUrl 外链引导（仅显式配置 scriptUrl 时启用）：保留既有 options 键
     * （org/color/width/height/fontSize/rotate）并附带 sessionCookieName 传导参数化 cookie 名、
     * nickCookie 传导展示 cookie 名（S11-6，与内联 cfg 同键）。
     */
    private String buildExternalBootstrap(String scriptUrl, WatermarkPluginConfig cfg) {
        return "<script src='" + escape(scriptUrl) + "'></script>"
                + "<script>if(!window." + EXTERNAL_GUARD + "){window." + EXTERNAL_GUARD + "=new "
                + EXTERNAL_GLOBAL_NAME + "({"
                + "org:'" + escape(cfg.getOrg()) + "',"
                + "color:'" + escape(cfg.getColor()) + "',"
                + "width:" + cfg.getWidth() + ","
                + "height:" + cfg.getHeight() + ","
                + "fontSize:" + cfg.getFontSize() + ","
                + "rotate:" + cfg.getRotate() + ","
                + "sessionCookieName:'" + escape(cfg.getSessionCookieName()) + "',"
                + "nickCookie:'" + escape(NICK_COOKIE) + "'"
                + "})}</script>";
    }

    private String escape(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\")
                .replace("'", "\\'")
                .replace("\r", "")
                .replace("\n", " ")
                .replace("</", "<\\/");
    }

    private class WatermarkDecorator extends ServerHttpResponseDecorator {

        /** 生效配置（S24 位置模型：execute 入口捕获，写回时不再回读实例字段）。 */
        private final WatermarkPluginConfig cfg;
        private final String resolvedMainText;
        private final String resolvedSubText;
        private final String resolvedBlindText;

        WatermarkDecorator(ServerHttpResponse response, WatermarkPluginConfig cfg,
                           String resolvedMainText, String resolvedSubText, String resolvedBlindText) {
            super(response);
            this.cfg = cfg;
            this.resolvedMainText = resolvedMainText;
            this.resolvedSubText = resolvedSubText;
            this.resolvedBlindText = resolvedBlindText;
        }

        @Override
        public Mono<Void> writeWith(Publisher<? extends DataBuffer> body) {
            if (!shouldInject()) {
                return super.writeWith(body);
            }
            stripCspIfNeeded();
            boolean gzipped = isGzipEncoded();
            return super.writeWith(DataBufferUtils.join(Flux.from(body))
                    .map(joined -> {
                        byte[] raw = new byte[joined.readableByteCount()];
                        joined.read(raw);
                        DataBufferUtils.release(joined);
                        return raw;
                    })
                    .flatMap(raw -> injectIntoBytes(raw, gzipped)));
        }

        @Override
        public Mono<Void> writeAndFlushWith(Publisher<? extends Publisher<? extends DataBuffer>> body) {
            if (!shouldInject()) {
                // 非 HTML（含 SSE text/event-stream）与超限响应原样透传，保持逐窗口 flush 语义
                return super.writeAndFlushWith(body);
            }
            stripCspIfNeeded();
            // 与 writeWith 同一缓冲注入语义：跨 flush 窗口按序缓冲拼接后统一写回，
            // 保证 </body> 被切在窗口边界时仍能命中插入点
            return writeWith(Flux.from(body).concatMap(window -> window));
        }

        /**
         * 注入条件：text/html、编码为空/identity/gzip，且（未声明长度或不超过 maxBodyLength）。
         * SSE/JSON 以及 br/deflate/zstd 等非 gzip 压缩流一律原样透传，避免破坏压缩字节流。
         */
        private boolean shouldInject() {
            MediaType contentType = getHeaders().getContentType();
            if (contentType == null || !MediaType.TEXT_HTML.isCompatibleWith(contentType)) {
                return false;
            }
            String encoding = contentEncoding();
            if (!encoding.isEmpty() && !"identity".equals(encoding) && !"gzip".equals(encoding)) {
                return false;
            }
            long length = getHeaders().getContentLength();
            return length < 0 || length <= cfg.getMaxBodyLength();
        }

        private String contentEncoding() {
            String value = getHeaders().getFirst(HttpHeaders.CONTENT_ENCODING);
            return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
        }

        private boolean isGzipEncoded() {
            return "gzip".equals(contentEncoding());
        }

        /** stripCsp=true（且仅注入路径）才删除 CSP 头，缺省保留。 */
        private void stripCspIfNeeded() {
            if (cfg.isStripCsp()) {
                getHeaders().remove(CSP_HEADER);
            }
        }

        private Mono<DataBuffer> injectIntoBytes(byte[] raw, boolean gzipped) {
            String html;
            if (gzipped) {
                try (GZIPInputStream gis = new GZIPInputStream(new ByteArrayInputStream(raw))) {
                    byte[] decoded = gis.readAllBytes();
                    if (decoded.length > cfg.getMaxBodyLength()) {
                        // 解压后超出上限 → 透传原始 gzip 字节，不破坏响应
                        return Mono.just(new DefaultDataBufferFactory().wrap(raw));
                    }
                    html = new String(decoded, StandardCharsets.UTF_8);
                    getHeaders().remove(HttpHeaders.CONTENT_ENCODING);
                } catch (IOException e) {
                    // 非合法 gzip 数据 → 原样透传
                    return Mono.just(new DefaultDataBufferFactory().wrap(raw));
                }
            } else {
                html = new String(raw, StandardCharsets.UTF_8);
            }
            String modified = injectScript(html);
            byte[] bytes = modified.getBytes(StandardCharsets.UTF_8);
            getHeaders().remove(HttpHeaders.TRANSFER_ENCODING);
            getHeaders().setContentLength(bytes.length);
            return Mono.just(new DefaultDataBufferFactory().wrap(bytes));
        }

        private String injectScript(String html) {
            String scriptTag = buildScriptTag(cfg, resolvedMainText, resolvedSubText, resolvedBlindText);
            String trimmed = html.trim();
            int index = trimmed.toLowerCase(Locale.ROOT).lastIndexOf("</body>");
            if (index > 0) {
                return trimmed.substring(0, index) + scriptTag + "\n" + trimmed.substring(index);
            }
            return trimmed + scriptTag;
        }
    }
}
