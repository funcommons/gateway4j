# 插件开发指南

> 受众：插件作者（内置插件二次开发 / JAR 插件 / Groovy 脚本作者）。
> 本文为插件开发的**当前事实源**，依据 2026-12-18 读码提取（plugin-api / engine / builtins / admin / 迁移）；执行模型以 [ADR-022](../adr/ADR-022-single-chain-onion-plugin-model.md)、位置模型以 [ADR-023](../adr/ADR-023-plugin-placement-model.md) 为准，沙箱以 [ADR-009](../adr/ADR-009-groovy-sandbox-boundary.md) 为准，JAR ClassLoader 以 [ADR-003](../adr/ADR-003-jar-plugin-classloader.md) 为准。
> 注意：`docs/architecture/technical-design.md` §5.2、`docs/reference/api-contract.md` §12 中部分插件描述（JAR SPI 文件名、Groovy 沙箱伪类、`gw_plugin.sort_order`、Spring Bean 自动注册）已过期，以本文为准。

代码位置速查：

| 模块 | 路径 | 内容 |
|---|---|---|
| 插件 SDK | `gateway4j-plugin-api/src/main/java/fun/commons/gateway4j/plugin/api/` | `GatewayPlugin` / `PluginContext` / `PluginChain` / `PluginConfig` / `AbstractGatewayPlugin` / `ResponseDecoration` |
| 引擎执行 | `gateway4j-engine/src/main/java/fun/commons/gateway4j/engine/plugin/` | 链运行器、加载器、运行时注册表 |
| 内置插件 | `gateway4j-plugin-builtins/src/main/java/fun/commons/gateway4j/plugin/builtins/` | 30 个内置实现 |
| 管理端 | `gateway4j-admin/src/main/java/fun/commons/gateway4j/admin/` | 插件/绑定服务、上传、校验、类型目录 |

---

## 1. 执行模型

### 1.1 GatewayPlugin 接口

`gateway4j-plugin-api/.../GatewayPlugin.java`：

```java
public interface GatewayPlugin {
    String PHASE_PRE = "PRE";      // 描述性相位元数据：纯前置
    String PHASE_POST = "POST";    // 描述性相位元数据：纯后置
    String PHASE_AROUND = "AROUND";// 描述性相位元数据：前后都有

    String pluginId();
    String pluginName();
    String phase();                // 仅元数据，不参与排序（见 1.2）
    int order();                   // 不参与主链排序（见 1.2）
    default boolean skip(ServerWebExchange exchange) { return false; }

    Mono<Void> execute(ServerWebExchange exchange, PluginChain chain);   // 洋葱钩子（旧签名）
    default Mono<Void> execute(PluginContext ctx, PluginChain chain) {   // 引擎唯一调用入口（新签名）
        return execute(ctx.exchange(), chain);
    }

    default void onConfigChange(PluginConfig config) {}   // 每次 reload 推定义配置
    default void onDestroy() {}                           // 卸载/定义变更/脚本变更前回调
    default String configSchema() { return "{\"type\":\"object\"}"; }
}
```

要点：

- **新签名 `execute(PluginContext, PluginChain)` 是引擎与所有包装器的唯一调用入口**；默认实现落回旧签名 `execute(ServerWebExchange, PluginChain)`。只实现旧签名的插件行为不变，但**拿不到位置覆盖配置**（只能靠 `onConfigChange` 推来的定义配置）——这是设计内边界，不是 bug。要用 `ctx.config()` 必须覆写新签名。
- `PluginContext`（`.../PluginContext.java`）：`get(key, type)` / `set(key, value)`（属性存 `exchange.getAttributes()`）/ `exchange()` / `config()`（返回当前链位置的生效 `PluginConfig`：`pluginId()` / `config()`（JSON 串）/ `configVersion()`）。请求级 ctx 的 `config()` 为 null；每链位置的生效配置由引擎 `ConfiguredPlugin` 经 `withConfig` 以**不可变视图**绑定。
- **`configSchema()` 现状**：主代码没有任何插件覆写它（仅 `ConfiguredPlugin` / `TimeoutGuardedPlugin` 透传）；管理台的动态配置表单实际读取的是 admin 侧 `BuiltinPluginTypeRegistry` 静态目录，**不读插件实例的 `configSchema()`**。自定义插件想进管理台表单需要同步扩展目录（见 §7）。
- **`PluginResult` 不要用**：该类在主代码零使用（仅沙箱白名单字符串残留）；短路/失败的实际语义是「不调 `chain.execute`」/「抛异常」，见 1.3 / 1.4。
- `AbstractGatewayPlugin`（`pluginId, pluginName, phase, order` 四参构造）只提供默认值，**不覆写新签名**——继承它也要自己覆写 `execute(PluginContext, chain)` 才能读位置配置。

### 1.2 单链洋葱（ADR-022 / ADR-023）

- **每请求一条链**：数据面 `PluginExecutionFilter`（order = 10020，`DispatchRoutingFilter` + 10）按命中路由 `composeChainForPath` 组装，整条链包住转发终点；index 0 最外层，排前者**先处理请求、后处理响应**（洋葱）。
- **有效链组成**（`ConfigService.composeChainForPath`，位置模型 ADR-023）：共享段（`gw_route_plugin_binding.route_id IS NULL` 的位置，去掉被本路由路由段覆盖的）→ 逐层路由段（沿 `parent_route_id` / condition 反向边补齐祖先）→ 转发终点。同一插件定义内层位置覆盖外层/共享段——一条链里一个定义只出一个生效位置。
- **位置序** = `gw_route_plugin_binding.sort_order` 升序，同值按 binding id 升序（`ConfigService.buildChainEntries`）。**`gw_plugin` 表没有 `sort_order` 列**（S24 已删），接口 `phase()` javadoc 里「执行序由 `gw_plugin.sort_order` 决定」的说法已过期。
- **`phase()` 仅是描述性元数据**，不参与排序；POST 相位的观察逻辑必须写成 `chain.execute(exchange).doOnSuccess(...)`（execute 被调时转发尚未发生）。
- **`order()` 不参与主链排序**：主请求链按位置序排；按 `order()` 排序的 `PluginChainFactory` 只用于旧式/非主路径链。

### 1.3 短路

**短路 = 不调用 `chain.execute`**：请求到此为止、转发不发生，但外层插件的后置段照常执行（ADR-022/023）。典型短路：认证失败直写 401/403、`mock` 有 `responseContent` 时直写响应。想短路时直接返回自己的 `Mono<Void>`（写完响应 `setComplete()`），不要调下游。

### 1.4 错误语义（`FailSafePluginChainRunner`）

三类边界，判定标记在 exchange attributes（`gw4j:continuationStarted` / `gw4j:continuationSucceeded` / `gw4j:abortedByPlugin` 前缀族）：

| 场景 | 行为 |
|---|---|
| 续体开始前（前置段）抛错 | 默认 fail-open：跳过本插件继续跑链；生效配置 `on_error: "close"` 时短路，写 **503 统一错误信封**（ADR-015）并置 aborted 标记 |
| 续体已开始但未成功（转发失败） | 错误属转发本身，原样向上传播，不记插件 ERROR |
| 转发已成功之后（后置段）抛错 | WARN 吞掉，响应照常写回（fail-open） |

- `on_error` 是**通用配置键**，从生效配置（定义 ‖ 位置覆盖）提取（`ConfiguredPlugin.extractOnError`），缺省/其他值 = `open`，只有 `"close"` 才短路。
- `skip(exchange)` 为真：本插件不执行，计量记 **SKIPPED**（不是 OK）。
- 定义行 `status=DISABLED`：所有位置都不执行（装配期整体过滤）。
- 动态插件装载失败的行：数据面每次请求记 skipped，不阻断其它插件与配置 reload。

### 1.5 响应体改写唯一路径：`ResponseDecoration.decorate`

SCG 的写回闭包（`NettyWriteResponseFilter`，order=-1）在插件链（order=10020）运行**之前**就绑定了原始 response，所以 `exchange.mutate().response(decorator)` 装的装饰器**永远不可达**（S23 前的 F3 根因，ADR-022）。

响应体改写唯一合法路径：

```java
ResponseDecoration.decorate(exchange, resp -> new MutableHttpResponseDecorator(...));
```

- 实现走 order=-2 的晚绑定桥 `PluginResponseDecorationBridgeFilter`（`NettyWriteResponseFilter.WRITE_RESPONSE_FILTER_ORDER - 1`），它无条件把 response 包成 `LateBindingResponseDecorator`；`decorate` 组合既有工厂（`existing == null ? f : resp -> f.apply(existing.apply(resp))`）。
- **后注册者先改写**（写回链最外层）：后调用 `decorate` 的插件包在最外层，其装饰器先拿到 body。
- 内置用法参考：`CachePlugin` / `CryptorResponsePlugin` / `LoggingPlugin` / `ModifyResponsePlugin` / `WatermarkPlugin`。
- 请求/响应体聚合不要自写：用 `gateway4j-engine` 的 `PluginBodySupport`（请求 L41-69、响应 L80 起），**DataBuffer 必须 release**（L74-78）。
- 响应头/状态码可以在后置段或 `beforeCommit` 改；**错误信封不可被 `modify-response` 的 `statusCode` 改写**（ADR-022 决策 4 / ADR-015）。

### 1.6 动态插件超时（GROOVY / JAR）

动态插件被 `TimeoutGuardedPlugin` 包装，**两段墙钟窗口**（委派前 ≤ T / 下游终止后收尾 ≤ T），默认 `gateway4j.engine.plugin-loader.exec-timeout-ms: 1000`。运行期**无 SecurityManager**（ADR-009 否决）：脚本/插件在调用线程内的死循环**无法被打断**，只能等到窗口结束放行失败——插件作者不得在 `execute` 调用线程里做无限循环/长阻塞。

动态插件的 `pluginId()` **强制为行 id**：脚本/类自报的 `pluginId()` 与 `gw_plugin.plugin_id` 不同时，行 id 胜出（`DynamicPluginLoader` / `TimeoutGuardedPlugin.pluginId()`）。

---

## 2. 配置模型（位置模型，ADR-023）

### 2.1 行 = 定义、位置 = 绑定

| 表 | 角色 | 关键字段 |
|---|---|---|
| `gw_plugin` | 一行 = 一个插件**定义** | `plugin_id`（类型键，全表唯一 `uk_plugin_id`）、`plugin_type`（BUILTIN/GROOVY/JAR/GROUP）、`status`（ENABLED/DISABLED 总开关）、`config JSONB`（**定义配置**） |
| `gw_route_plugin_binding` | 一行 = 一个**位置** | `route_id`（NULL = **共享段**位置，对所有路由生效；非空 = **路由段**位置）、`plugin_id`（= `gw_plugin.id` 行主键）、`sort_order`、`binding_config JSONB`（**位置覆盖配置**） |

- 部分唯一索引：共享段每个定义至多一条位置、每路由每定义至多一条位置；同一个定义可以同时在共享段和多条路由各有一个位置。
- 段内顺序：`sort_order` 升序、同值 binding id 升序。
- `gw_plugin` 无 scope、无 sort_order、无 plugin_phase 列（S24 位置模型之后）。

### 2.2 生效配置 = 定义配置 ‖ 位置覆盖配置（浅合并）

`EffectiveConfigs`（`gateway4j-engine/.../plugin/chain/EffectiveConfigs.java`）：

- **JSON 对象浅合并**：同名键**整体覆盖**，不做深合并。例：`{"x":{"p":1}}` + `{"x":{"q":2}}` → `{"x":{"q":2}}`（嵌套对象整个被替换，不是逐键合并）。
- **fail-open 边界**：override 为 null/空白/非法 JSON/非对象 → 返回 definition 原串；definition 非法而 override 合法 → 返回 override 原串；都非法 → `"{}"`；两侧都合法才重序列化为紧凑 JSON。
- `on_error` 也从合并后的生效配置取。

### 2.3 binding_config 约束

- 必须是 **JSON 对象**：null 视为 `"{}"`；数组/标量/空白/非法 JSON → 管理端 10100（`BindingConfigs.requireObject`）。
- **键名必须是配置 POJO 的 Java 字段名**：Jackson 按字段名反序列化，全局 snake_case 策略**不适用**于插件配置。历史种子/旧文档里的 `max_requests` / `window_seconds` 对 `RateLimitPluginConfig`（字段是 `limit` / `window` / `periodMs`）无效。
- 配置解析统一走 `JsonUtils.parseObject(json, Class)`（如 `PluginConfigs`）。

### 2.4 插件怎么取配置（必须覆写新签名）

```java
@Override
public Mono<Void> execute(PluginContext ctx, PluginChain chain) {
    String json = (ctx.config() == null) ? null : ctx.config().config(); // 当前位置生效配置
    MyConfig cfg = parse(json, definitionConfig);                        // 解析失败退回定义配置兜底
    ...
}
```

- **不得把配置存实例字段**：插件实例是共享单例，且洋葱后置段在并发请求下交错执行——入口捕获局部 `cfg` 穿透闭包。
- `onConfigChange(PluginConfig)` 每次 reload 推**定义配置**，只适合做兜底/预热，不是当前位置配置。
- 资源（连接池/客户端/桶）按**生效配置串隔离**：不同位置配置串各建一份，上限 64 键 = `configHash`（SHA-256 前 16 hex，`BoundedResourcePool`）。例外：cache 本地存储仍一类型一份（`maxEntries` 按当前位置读）；sentinel 规则只取定义配置（JVM 全局静态注册表，位置覆盖对规则不生效）；GROUP 成员各取自己定义行的最近配置，组位置配置不下渗成员。

---

## 3. 内置插件清单（30 类）

内置类由 `gateway4j-gateway-boot/.../config/ServerAutoConfiguration.pluginInstanceRegistry(...)` **手工 new 并注册**（不是 Spring Bean 自动发现）。目录来源：admin `BuiltinPluginTypeRegistry`（30 项）；`plugin_id` = 类型键。「目录 stages」= 效果所在段（PRE/POST 徽章口径）。

特殊约束先行标红：

- **rate-limiter**：种子行 `-3` DISABLED 且 `config={}`；启用且 `limit>0` 才生效，`limit<=0` 直接放行；**V1.1.0 种子 binding 用的 `max_requests`/`window_seconds` 是旧死键**，与配置类不匹配。
- **dingtalk**：`enabled` 默认 **true**——空配置 `{}` 进共享段 = 无 appKey/loginServer 却开启认证 → 浏览器请求全站 302 到钉钉登录（种子行 `-20` 为 DISABLED 才安全）。
- **watermark**：`blind*` 暗水印层与 `textTemplate` 的 SpEL（`#{...}`）只在**只读** `SimpleEvaluationContext` 下求值（`WatermarkSpelEvaluator`）；order 900 在鉴权类之后。
- **cache**：`keyHeaders` 默认 `[Authorization, Cookie]`（参与凭据指纹）；只缓存 methods/statusCodes 命中的请求；`Set-Cookie` 或 `Cache-Control: no-store/no-cache/private` 不缓存；条目键带 `@<配置哈希>`。
- **sentinel**：规则只取定义配置（位置覆盖对规则不生效）。
- **tracing / sharing**：无配置类、不读配置（目录 schema 仅 `enabled`，属残留漂移）。

| plugin_id | 名称 | 主类（builtins 包） | 段 | 关键配置项（默认值） | 行为 / 特殊约束 |
|---|---|---|---|---|---|
| security | 安全插件 | `security/SecurityPlugin` | PRE | ipWhitelist、ipBlacklist、requiredHeaders（Map） | IP 黑白名单/必需 Header 值匹配；不匹配 403 |
| basic-auth | Basic认证插件 | `basicauth/BasicAuthPlugin` | PRE | accounts（Map<user,pwd>） | HTTP Basic，失败 401 |
| key-auth | Key认证插件 | `keyauth/KeyAuthPlugin` | PRE | keyName、key | API Key 校验 |
| jwt | JWT插件 | `jwt/JwtPlugin` | PRE | secretKey、publicKey、algorithm、tokenHeader、converter | HS/RS/ES 校验；每位置配置生效 |
| oauth2 | OAuth2插件 | `oauth2/OAuth2Plugin` | PRE | clientId、clientSecret、authorizationUri、tokenUri、redirectUri、tokenHeader、tokenQuery、userInfoUri | 令牌校验+用户信息；WebClient 有界池 |
| sign | 签名验证插件 | `sign/SignPlugin` | PRE | appKey、appSecret、delayMinutes、signRequestBody、algorithm、appKeyHeader、timestampHeader、signHeader | HMAC 请求签名 |
| rate-limiter | 限流插件 | `ratelimit/RateLimitPlugin` | PRE | limit、window（旧字段兼容）、dimension（IP/ROUTE/GLOBAL）、periodMs（缺省 1000）、mode（LOCAL/DISTRIBUTED） | 超限 429；桶键=dimension 键+`@limit:periodMs`，池上限 64；**见上方标红** |
| circuit-breaker | 熔断插件 | `circuitbreaker/CircuitBreakerPlugin` | PRE,POST | circuitEnable、failureRateThreshold、waitDurationMs、permittedCallsInHalfOpen、slidingWindowSize、minimumNumberOfCalls、timeoutDurationMs、limitForPeriod、limitRefreshPeriodMs、fallbackUri | Resilience4j；池键 routeId#配置哈希上限 64 |
| sentinel | Sentinel插件 | `sentinel/SentinelPlugin` | PRE | resourceMode（ROUTE/IP/兜底）、flowRules[]、degradeRules[] | **规则只取定义配置**；onDestroy 清空全局规则 |
| rewrite | 路径重写插件 | `rewrite/RewritePlugin` | PRE | regex、replace（空串合法=删前缀；null 禁用）、percentage（缺省 100） | 设 `gw4j:rewrite_uri`；Pattern 有界 LRU(256)，非法正则告警一次并停用 |
| redirect | 重定向插件 | `redirect/RedirectPlugin` | PRE | redirectURI、httpStatusCode（缺省 302） | `//` 开头防开放重定向 403；`/` 开头内部转发；其他外跳 302 |
| param-mapping | 参数映射插件 | `parammapping/ParamMappingPlugin` | PRE | removeParameterKeys、replaceParameterKeys、addParameterKeys | 请求参数增删改 |
| context-path | 上下文路径插件 | `contextpath/ContextPathPlugin` | PRE | addPrefix、stripPrefix、rewriteContextPath | 路径前缀剥离/添加/改写 |
| request | 请求改写插件 | `request/RequestPlugin` | PRE | addHeaders、replaceHeaders、removeHeaders、addQueryParams、removeQueryParams、addCookies、removeCookies | 请求 Header/Query/Cookie |
| logging | 日志插件 | `logging/LoggingPlugin` | PRE,POST | logRequestBody（false）、logResponseBody（false）、maxBodySize（4096）、desensitizeRules[] | 响应体经晚绑定桥捕获 |
| logging-kafka | 日志-Kafka插件 | `logging/kafka/LoggingKafkaPlugin` | PRE,POST | enabled、sampleRate、maxBodySize、bootstrapServer、topic、producerGroup、compressAlg | 生产者有界池（`max.block.ms=2000`） |
| logging-es | 日志-ES插件 | `logging/elasticsearch/LoggingElasticsearchPlugin` | PRE,POST | enabled、sampleRate、maxBodySize、host、port、indexName、username、password、desensitizeRules[] | 管道懒建、停运不可复活 |
| tracing | 链路追踪插件 | `tracing/TracingPlugin` | PRE | （无配置类） | 继承/生成 trace-id 入 exchange；不读配置 |
| metrics | 指标采集插件 | `metrics/MetricsPlugin` | PRE,POST | enabled（true）、metricsPrefix（gateway4j）、logRequestCount（true）、logLatency（true）、logErrorCount（true） | 影子请求统计豁免 |
| cache | 缓存插件 | `cache/CachePlugin` | PRE,POST | ttlSeconds（300）、maxBodySize（1MB）、cacheKeyTemplate（保留未用）、mode、methods（缺省 [GET]）、statusCodes（缺省 [200]）、keyHeaders（缺省 [Authorization,Cookie]）、respectCacheHeaders（true）、maxEntries（10000） | 见上方标红；键带凭据指纹与 `@<配置哈希>` |
| retry | 重试插件 | `retry/RetryPlugin` | PRE,POST | retryCount（3）、strategy（FIXED/EXPONENTIAL/FAILOVER）、waitDurationMs（100）、multiplier、maxWaitDurationMs、retryStatusCodes、failoverUpstream | **仅无体请求**（Content-Length>0 或 chunked 不武装）；每次尝试复位 SCG 路由状态 |
| websocket | WebSocket插件 | `websocket/WebSocketPlugin` | PRE | upstreamUrl、maxFrameSize（65536）、proxyHeaders（true） | WebSocket 代理 |
| waf | WAF插件 | `waf/WafPlugin` | PRE | model（black/mixed）、permission（reject/allow）、statusCode | WAF |
| modify-response | 响应改写插件 | `modifyresponse/ModifyResponsePlugin` | POST | addHeaders、replaceHeaders、removeHeaders、statusCode、addBodyKeys、replaceBodyKeys、removeBodyKeys | 体改写走晚绑定桥；**错误信封不被 statusCode 改写** |
| cryptor-request | 请求加密插件 | `cryptor/CryptorRequestPlugin` | PRE | algorithm、secretKey（敏感键，加密存储）、decryptFields | AES 字段解密 |
| cryptor-response | 响应加密插件 | `cryptor/CryptorResponsePlugin` | POST | algorithm、secretKey、encryptFields | 体加密走晚绑定桥 |
| sharing | 共享插件 | `sharing/SharingPlugin` | PRE | （无配置类） | 把 `gw4j:shared:*` attributes 转成 `X-Gw4j-<key>` 请求头上行；须排在数据写入者之后 |
| mock | Mock插件 | `mock/MockPlugin` | PRE | statusCode、responseContent、contentType、responseHeaders | 有 responseContent 才短路直写 |
| dingtalk | 钉钉认证插件 | `dingtalk/DingTalkPlugin` | PRE | enabled（**默认 true**）、corpId、appKey、appSecret、loginServer、cookieName（fu-gw-token）、excludePaths、excludeFileExt、stateSecret、stateTimeout（300）、jwtSecret、tokenTimeout（43200）、basePath、logoutRedirect、apiBaseUrl（https://api.dingtalk.com）、stripGatewayCookies（true） | **空配置 `{}` → 全站 302 雷（见上方标红）**；跨域名 SSO 端点 `/_dingtalk/login|local-login|callback|logout`；WebClient 按配置哈希进有界池 |
| watermark | 安全水印插件 | `watermark/WatermarkPlugin` | POST | enabled（true）、org、textTemplate、subTextTemplate、color、width（360）、height（180）、fontSize（24）、rotate（-20）、maxBodyLength（1MB）、scriptUrl、sessionCookieName（fu-gw-token）、stripCsp（false）、blindEnabled（false）、blindTemplate、blindAlpha（0.015）、blindColor（#0000ff）、blindFontSize（11）、blindWidth（180）、blindHeight（80）、blindRotate（-10） | HTML 注入；gzip 解压；SpEL 只读上下文；见上方标红 |

> 漂移提示：管理端 `validate-config` **只校验 JSON 是否可解析为 Map，不按 schema 校验字段**（`BuiltinPluginTypeService.validateConfig`）；字段拼写错误不会在保存时被发现，只会在运行时表现为「配置不生效」。

---

## 4. JAR 插件

### 4.1 打包契约

- 普通 JAR；主类实现 `GatewayPlugin`（或继承 `AbstractGatewayPlugin`），**public 类 + public 无参构造**。
- **强烈建议**写 SPI 描述符 `META-INF/services/fun.commons.gateway4j.plugin.api.GatewayPlugin`（第一行为主类 FQCN）；没有描述符则依赖上传时探测到的 `main_class` 或全 jar 扫描。
- **第三方依赖必须打进插件 JAR**（Jackson/OkHttp 等）：父加载器白名单不含它们（`fun.commons.gateway4j.common.` 可见，但 engine/admin/framework4j 不可见）。

### 4.2 上传与落盘（admin）

- 端点 `POST /v1/plugins/upload-jar`（multipart：`file`、`plugin_name`、`plugin_id`，可选 `config`、`remark`）；限流 30/min/IP + `@Auditable("UPLOAD_JAR")`。
- 约束：非空、`.jar` 后缀、**≤ 50MB**（`PluginUploadService.MAX_JAR_SIZE`）；否则 10100。
- 服务端计算**整包 MD5** 并探测主类：扫描 jar 内所有 `.class`（排除 `$` 内部类），用临时 `URLClassLoader` 试 `Class.forName` 找第一个具体 `GatewayPlugin` 实现；找不到 → `PLUGIN_LOAD_FAILED`。
- 落盘：`${gateway4j.plugin.jar-dir:./plugins}/{pluginId}-{md5前8位}.jar`；建 `gw_plugin` 行（JAR，默认 **DISABLED**）+ `gw_plugin_jar` 行（`jar_path` 绝对路径、`jar_md5`、`main_class`）。
- **无签名/证书校验、无字节码白名单**：只有 MD5 完整性约定 + 运行时 ClassLoader 可见性隔离（ADR-003）。上传 = 授予在网关数据面执行代码的能力，请管控管理员凭据。

### 4.3 加载（engine，`JarPluginLoader`）

- 触发：`ConfigLoadedEvent` → `sync`，仅 `status=ENABLED` 且 `plugin_type=JAR/GROOVY` 的行；指纹 `"jar:" + jar_md5 + ":" + main_class`，未变复用。
- 校验顺序：① `jar_path` 文件存在 → ② `jar_md5` 与文件字节 MD5 比对（不符拒载）→ ③ **三级类解析**：SPI 描述符第一条非空行 → 行 `main_class` → 全 jar `.class` 扫描 → ④ 类可加载、非接口/抽象、实现 `GatewayPlugin`、有 public 无参构造并实例化。
- 装载失败：log.error 后**跳过该行**（数据面每次请求计 skipped），不阻断其它插件/配置 reload。
- **ClassLoader 隔离**：每行一个独立 `URLClassLoader`，父 = `SandboxedParentClassLoader`，父可见白名单：
  - `fun.commons.gateway4j.plugin.api.`、`fun.commons.gateway4j.common.`
  - `org.springframework.lang./core./util./http./web.`、`reactor.core./util.`、`org.reactivestreams.`、`org.slf4j.`
  - JDK 前缀：`java. javax. jdk. sun. com.sun. org.ietf. org.w3c. org.xml.` 等
  - 其余类 → `ClassNotFoundException("Plugin sandbox: ... not visible to JAR plugins (ADR-003)")`；`getResource/getResources` 同样过滤。
- 扩包配置 `gateway4j.engine.plugin-loader.jar-parent-packages`（缺省空）：往父白名单加前缀。**扩包削弱隔离，优先把依赖打进插件 jar**。
- 生命周期：定义变更/文件变更/停用 → 先 `onDestroy()` 再 `classLoader.close()` 关旧 loader，再建新（`JarPluginHandle.close`）。`onDestroy` 必须清理线程/连接等外部资源。
- 超时：`TimeoutGuardedPlugin` 两段窗口（§1.6）。

### 4.4 最小骨架（按真实 API，可直接编译）

```java
package com.example.gateway.plugin;

import fun.commons.gateway4j.plugin.api.AbstractGatewayPlugin;
import fun.commons.gateway4j.plugin.api.PluginChain;
import fun.commons.gateway4j.plugin.api.PluginConfig;
import fun.commons.gateway4j.plugin.api.PluginContext;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

public class DemoPlugin extends AbstractGatewayPlugin {

    /** 仅作定义配置兜底（onConfigChange 推来）；不得当作「当前位置配置」缓存 */
    private volatile DemoPluginConfig definitionConfig;

    public DemoPlugin() {
        // phase 只是描述性元数据（PRE/POST/AROUND）；真实顺序 = gw_route_plugin_binding.sort_order
        super("demo-plugin", "示例插件", "PRE", 100);
    }

    @Override
    public Mono<Void> execute(PluginContext ctx, PluginChain chain) {
        ServerWebExchange exchange = ctx.exchange();
        // 当前链位置生效配置：定义配置 ‖ binding_config（JSON 浅合并）
        String json = (ctx.config() == null) ? null : ctx.config().config();
        DemoPluginConfig cfg = parse(json, definitionConfig); // 解析失败退回定义配置兜底
        if (cfg == null || !cfg.isEnabled()) {
            return chain.execute(exchange);
        }
        // 前置段：可读/改 exchange attributes、mutate request；写响应体需走 ResponseDecoration.decorate
        exchange.getAttributes().put("gw4j:demoSeen", Boolean.TRUE);
        // return exchange.getResponse().setComplete();  // 不调 chain.execute = 短路（外层后置段仍执行）
        return chain.execute(exchange).doOnSuccess(v -> {
            // 后置段（洋葱回程）：此处配置必须用入口捕获的 cfg，不回读实例字段
        });
    }

    @Override
    public void onConfigChange(PluginConfig config) {
        this.definitionConfig = parse(config.config(), null);
    }

    @Override
    public void onDestroy() {
        // 释放外部资源（WebClient/生产者/线程等）
    }
}
```

真实样板（内置实现）：`gateway4j-plugin-builtins/.../rewrite/RewritePlugin`、`mock/MockPlugin`、`sharing/SharingPlugin`。

---

## 5. Groovy 插件

### 5.1 存储与加载

- 表 `gw_plugin_groovy`：`script_content TEXT`、`script_md5`、`compile_status`、`compile_error`（`plugin_id` = `gw_plugin.id`）。
- 装载（`GroovyPluginLoader`）：空脚本拒；`script_md5` 非空时校验；每脚本独立 `GroovyClassLoader`（父 = 应用类加载器 + 沙箱 compiler config）；取脚本中第一个具体 `GatewayPlugin` 实现类并 public 无参构造实例化；失败关 classloader、跳过该行。
- 脚本 MD5 变更 → 先 `onDestroy()` + 关旧 classloader，再编译新。
- 超时同 JAR（§1.6）。

### 5.2 脚本形态硬约束

- **类声明式脚本**：必须声明至少一个具体 `GatewayPlugin` 实现类（建议直接 `implements GatewayPlugin` 或继承 `AbstractGatewayPlugin`）+ **public 无参构造**（implicit 即可）。
- **顶层语句脚本被拒**（`def x=1; return x` 这类）：`InvokerHelper.runScript` 不在白名单，编译期 fail-closed。
- 禁 `package` 声明；允许方法定义与闭包；强制沙箱包名 `gw4j.sandbox`（提交的脚本无需自己写）。

### 5.3 沙箱双层规则（编译期 fail-closed，ADR-009）

第一层 `SecureASTCustomizer`：

- **import 白名单 + 间接 import 检查**：每个被使用/构造的类必须可 import（`new File` / `new URL` / `Runtime.getRuntime` 编译期失败）。可用：`java.lang` 基础类型（**不含** System/Runtime/Thread/ProcessBuilder/Class/ClassLoader）、`java.math`、`java.util` 常用集合/Optional/Objects/UUID/Regex、`java.time`、`groovy.lang.Closure`、Reactor `Mono/Flux`、Spring `ServerWebExchange`/`HttpHeaders`/`HttpStatus`/`MediaType`/`HttpMethod`/`ResponseCookie`/`ServerHttpRequest`/`ServerHttpResponse`/`StringUtils`/`AntPathMatcher`、SDK `GatewayPlugin`/`AbstractGatewayPlugin`/`PluginChain`/`PluginConfig`/`PluginContext`/`PluginResult`。
- 星号导入仅 `gw4j.sandbox.*` 与 `fun.commons.gateway4j.plugin.api.*`；**`ResponseDecoration` 不在白名单 → Groovy 脚本不能做响应体改写**（如实边界，不是疏漏）。

第二层 `SandboxGuardCustomizer`（黑名单摘要）：

- 动态方法名/属性名（GString、变量形态）拒绝；构造/类型转换/接收者/静态 owner 必须在允许类内。
- 拒方法：`exit`、`halt`、`getRuntime`、`forName`、`newInstance`、`invokeMethod`、`evaluate`、`parse`、`parseClass`、`loadClass`、`defineClass`、`getMetaClass`/`setMetaClass`、`sleep`、`getProperty`/`setProperty`、`print`/`println`、`getClass`、`getMethod(s)`/`getDeclaredMethod(s)`、`getField(s)`/`getDeclaredField(s)`、`getConstructor(s)`/`getDeclaredConstructor`、`setAccessible`、`invoke`、`getBinding`、`getSystemClassLoader`、`getContextClassLoader`/`setContextClassLoader` 等。
- 拒属性：`metaClass`、`out`、`err`、`in`、`classLoader`、`protectionDomain`、`runtime`、`properties`、`class`、`binding`（未声明的 `binding` 标识符拒绝；脚本自定义 `def binding = ...` 合法）。
- `execute` 仅允许在 SDK 接收者上（`PluginChain`/`GatewayPlugin`/`AbstractGatewayPlugin`/`PluginContext`）——`"ls".execute()` 编译期拒。
- **无运行时 SecurityManager**：只有 `TimeoutGuardedPlugin` 墙钟超时兜底；调用线程死循环不可打断（§1.6）。

攻击面矩阵见 `GroovySandboxBoundaryTest`（System.exit / new File / new Socket / Runtime.exec / new URL / Class.forName / classLoader / 反射 / Eval.me / new GroovyShell / new Thread / System.getenv / binding 篡改等，全部编译期拒绝）。

### 5.4 校验端点（与引擎同源）

`POST /v1/plugins/validate-groovy`，body `{"scriptContent": "..."}`：使用与引擎**完全相同**的 `GroovySandbox.secureCompilerConfiguration()` + `compileSandboxed`，**只编译不执行**；返回 `{is_valid, error_line, error_message, violations[]}`；空白输入 `is_valid=false`。提交前先过校验端点可提前拿到 violations。

### 5.5 真实可用示例

来自 `gateway4j-engine/src/test/java/.../plugin/loader/LoaderTestFixtures.java` 的 `LEGIT_SCRIPT`（被 `GroovyPluginLoaderTest` 实测执行并断言效果）：

```groovy
import fun.commons.gateway4j.plugin.api.*
import org.springframework.web.server.ServerWebExchange
import reactor.core.publisher.Mono

class HeaderEchoPlugin implements GatewayPlugin {
    String pluginId() { 'groovy.echo' }
    String pluginName() { 'Header Echo' }
    String phase() { 'PRE' }
    int order() { 0 }
    Mono<Void> execute(ServerWebExchange exchange, PluginChain chain) {
        def value = exchange.getRequest().getHeaders().getFirst('X-Demo')
        if (value != null) {
            exchange.getAttributes().put('gw4j:groovyEcho', value.toUpperCase())
        }
        return chain.execute(exchange)
    }
}
```

> 此示例用旧签名；要用位置覆盖配置，改写 `Mono<Void> execute(PluginContext ctx, PluginChain chain)` 并读 `ctx.config().config()`（`PluginContext` 在白名单内）。

---

## 6. 测试指引

| 场景 | 模式 | 参考文件 |
|---|---|---|
| 插件单测（定义配置路径） | 直接 `new XxxPlugin()` → `plugin.onConfigChange(new PluginConfig("id", JsonUtils.toCompactJson(cfg), 1L))` → `MockServerWebExchange` + lambda `PluginChain` 断言属性/响应 | `gateway4j-plugin-builtins/src/test/java/.../watermark/WatermarkPluginTest.java` 等 |
| 插件单测（位置配置路径） | `new DefaultPluginContext(exchange, new PluginConfig("p", effectiveJson, 2L))` 构造带配置 ctx，双路径（定义 vs 位置）成对断言 | `gateway4j-plugin-builtins/src/test/java/.../PluginPositionConfigTest.java` |
| 链语义 | lambda `PluginChain`：`Mono<Void> ok(PluginChain chain)` 直接透传，或抛错/短路模拟 | `gateway4j-engine/src/test/java/...`（`FailSafePluginChainRunner` 相关测试） |
| Groovy 加载/沙箱 | 真实脚本常量 `LoaderTestFixtures.LEGIT_SCRIPT`；fixtures 目录 `gateway4j-engine/src/test/resources/fixtures/` | `GroovyPluginLoaderTest`、`GroovySandboxBoundaryTest`、`GroovySandboxTest` |
| JAR 加载/隔离 | fixtures jar：`demo-gateway-plugin.jar` / `invalid-plugin.jar`；SPI 优先于 main_class、md5 不符、句柄关闭计数、父加载器边界 | `JarPluginLoaderTest`、`JarPluginClassloaderBoundaryTest`、`DynamicPluginLoaderTest`、`TimeoutGuardedPluginTest` |
| admin 服务/控制器 | Mockito `@ExtendWith(MockitoExtension.class)` + `@InjectMocks` | `gateway4j-admin/src/test/java/.../PluginControllerTest.java`、`PluginUploadServiceTest.java`（validate-groovy 正反样本）、`SharedChainServiceTest`、`RouteBindingServiceTest` |
| 装配 | loader 默认 1000ms、共享同一 registry | `gateway4j-gateway-boot/src/test/java/.../config/DynamicPluginAssemblyTest.java` |

外部依赖替身：builtins 的 pom test scope 提供 `mockito-core`、`spring-test`、`reactor-netty-http`；请求/响应用 `MockServerHttpRequest` / `MockServerWebExchange`，响应用 `StepVerifier`。

---

## 7. 安全与边界

- **管理面鉴权**：插件/绑定全部端点在 `@RequiresToken("BEARER")` 之下；管理员账号来自 `gateway4j.admin.username/password`（env `GATEWAY4J_ADMIN_USERNAME/PASSWORD`，明文或 BCrypt），无 DB 用户/角色表。
- **限流双钉**（ADR-005）：写端点注解 `@RateLimit(limit=30, window="1m", scope="ip")` **且** admin yml `framework4j.rate-limit.path-patterns` 含 `/v1/plugins/**`、`/v1/routes/**`——注解只有在 patterns 内才生效（`WriteEndpointRateLimitCoverageTest` 钉住覆盖）。
- **审计**：插件/绑定写端点均 `@Auditable`（CREATE_PLUGIN / UPDATE_PLUGIN / DELETE_PLUGIN / ENABLE_PLUGIN / DISABLE_PLUGIN / PLACE_PLUGIN_SHARED / UPDATE_PLUGIN_PLACEMENT / REMOVE_PLUGIN_PLACEMENT / SORT_* / UPLOAD_JAR / BIND_PLUGIN / UPDATE_BINDING / UNBIND_PLUGIN / SORT_ROUTE_PLUGINS）。
- **出站地址守卫（ADR-008）范围**：数据面 `OutboundGuardFilter` 只检查**最终上游转发 URL**（`GATEWAY_REQUEST_URL_ATTR`）的 CIDR 黑名单（`gateway4j.security.blocked-cidrs`）；admin 侧上游探测/回放用 `OutboundAddressGuard`。**插件自带的出站客户端（DingTalk/OAuth2/ES/Kafka/WebSocket 的 WebClient 等）不经过该守卫**——插件作者自行承担其出站目标安全。
- 敏感配置键（如 dingtalk `stateSecret`/`jwtSecret`、cryptor `secretKey`）按敏感字段加密存储约定（`EncryptedFieldTypeHandler`，framework4j-sensitive）。
- 响应形态例外：`GET /v1/plugins/builtin-types`、`.../schema`、`POST /v1/plugins/validate-config`、`POST /v1/plugins/validate-groovy`、`POST /v1/plugins/upload-jar` 为**裸返回**（非 ApiResponse 信封，见 `docs/reference/api-contract.md`）。

---

## 8. 常见坑（以代码为证）

1. **binding_config 键名必须是配置 POJO 的 Java 字段名**：Jackson 按字段名反序列化，无 snake_case 转换。历史种子/旧文档的 `max_requests`/`window_seconds` 对 `RateLimitPluginConfig`（`limit`/`window`/`periodMs`）无效。
2. **只实现旧签名 `execute(exchange, chain)` → 位置覆盖不生效**：继续拿 `onConfigChange` 的定义配置；要用 `ctx.config()` 必须覆写 `execute(PluginContext, PluginChain)`（ADR-023 后果）。
3. **不要把当前配置存实例字段**：共享单例 + 洋葱后置段并发交错会串味；入口捕获局部 cfg 传入闭包/装饰器。
4. **共享 POJO 别改**：内置插件间共享的配置 POJO 与公共模型按只读对待；解析结果要变形先拷贝。
5. **浅合并是整体覆盖**：覆盖嵌套对象时整个对象替换，不是逐键合并（`EffectiveConfigs`）。
6. **响应体改写只有一条路**：`ResponseDecoration.decorate`；`mutate().response()` 不可达；后注册者先改写。
7. **DataBuffer 必须 release**：请求/响应体聚合用 `PluginBodySupport`，不要自写且忘记释放。
8. **`configSchema()` 不进管理台表单**：管理台读 `BuiltinPluginTypeRegistry` 静态目录；自定义 BUILTIN 类型要同步扩目录。
9. **`PluginResult` 别用**：主代码零使用；短路/失败的语义是「不调 chain.execute」/「抛异常 + `on_error`」。
10. **dingtalk 空配置 `{}` = 全站 302**：`enabled` 默认 true；种子行 DISABLED 才安全；往共享段放钉钉插件前先显式配置。
11. **rate-limiter 种子行别启用**：行 `-3` DISABLED 且 V1.1.0 的 binding_config 是旧死键；启用前先改配置为 `limit`/`periodMs`/`dimension`/`mode`。
12. **定义行 DISABLED → 所有位置都不执行**；`plugin_id`（类型键）全表唯一；binding 表的 `plugin_id` 是行主键不是类型键。
13. **动态插件两段超时 1000ms**：调用线程内死循环不可打断（无 SecurityManager）；不要在 execute 调用线程做无限循环/长阻塞。
14. **动态插件 plugin_id 以行 id 为准**：脚本/类自报不同时行 id 胜出。
15. **JAR 第三方依赖打进插件 jar**：父加载器白名单不含第三方库；扩 `jar-parent-packages` 削弱隔离。
16. **错误信封不被 modify-response 改写**：`statusCode` 对错误信封无效（ADR-015）。

---

## 相关文档

- 执行模型：`docs/adr/ADR-022-single-chain-onion-plugin-model.md`
- 位置模型：`docs/adr/ADR-023-plugin-placement-model.md`（取代 ADR-014 的 scope 表述）
- JAR ClassLoader：`docs/adr/ADR-003-jar-plugin-classloader.md`（父白名单以本文 §4.3 为准，已比 ADR 正文扩展）
- Groovy 沙箱：`docs/adr/ADR-009-groovy-sandbox-boundary.md`
- 配置推送/缓存：`docs/adr/ADR-004-redis-pubsub-config-push.md`、`docs/adr/ADR-021-config-cache-no-ttl.md`
- 错误信封：`docs/adr/ADR-015-failed-request-metrics-and-error-envelope.md`
- API 契约（插件/绑定端点明细）：`docs/reference/api-contract.md`
- 数据库表结构：`docs/architecture/database.md`
