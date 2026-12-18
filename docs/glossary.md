# 术语表（glossary.md）

> 每条 1-3 句 + 权威出处。出处一律用现行路径（ADR / 架构 / 参考 / 运维文档）。
> 路由域术语的完整叙述见 [docs/architecture/technical-design.md](architecture/technical-design.md)，
> 插件域见 [docs/reference/plugin-development.md](reference/plugin-development.md)。

## 路由域

**分发路由（DISPATCH）** —— 不指向后端服务、只做条件分发的路由节点，把命中的请求转交给后置路由，支持嵌套（最大 5 层）。是拓扑树的「域名/路径/条件」层。出处：[PRD](product/prd.md)、[ADR-001](adr/ADR-001-spring-cloud-gateway-as-base.md)。

**后置路由（BACKEND）** —— 指向真实上游服务（`upstream_url`）的节点，必须跟在分发路由之后（或作为根直连）。最终由 SCG 过滤器转发并执行转发终点前的插件链。出处：[技术设计](architecture/technical-design.md)。

**条件边（gw_route_condition）** —— 拓扑连线本体：一行 = 父分发路由（`route_id`）到目标子路由（`target_route_id`）的一条匹配规则（类型 PATH/HEADER/QUERY/METHOD/COOKIE/REMOTE_ADDR/WEIGHT + 操作符 EQ/NE/PREFIX/REGEX/IN/EXISTS）。删边 = 断开转发通路。出处：[数据库设计](architecture/database.md)。

**树嵌套（parent_route_id）** —— `gw_route.parent_route_id` 只表达树的父子嵌套（邻接表），**不表达转发通路**——能不能转发由条件边决定。新建子路由要两步：挂 parent + 在父分发上加条件。出处：[数据库设计](architecture/database.md)。

## 插件域（位置模型，S24 起）

**插件链单链洋葱** —— 一个路由树的完整插件链是一条排好序的单链，像洋葱一样：排前者先处理请求、后处理响应；链尾是转发终点。取代旧「全局链/路由链双链」模型。出处：[ADR-022](adr/ADR-022-single-chain-onion-plugin-model.md)。

**共享段 / 路由段** —— 位置模型下链的两个组成部分：`gw_route_plugin_binding` 中 `route_id` 为 NULL 的行 = 共享段（全站生效），非空 = 路由段（仅该路由生效）。有效链 = 共享段（去掉被本路由路由段覆盖的）→ 路由段 → 转发终点。出处：[ADR-023](adr/ADR-023-plugin-placement-model.md)。

**位置绑定（gw_route_plugin_binding）** —— 「一行绑定 = 插件的一个挂载位置」。插件**定义**在 `gw_plugin`，**位置**在绑定行；`binding_config` 的键必须是 Java 字段名（驼峰）。出处：[ADR-023](adr/ADR-023-plugin-placement-model.md)。

**位置覆盖（浅合并）** —— 同一插件在同一位置，位置绑定上的覆盖配置与定义配置做**浅合并**（顶层键覆盖，不做深 merge）。内置插件运行时经 `ctx.config()` 取到的就是这份合并结果。出处：[ADR-023](adr/ADR-023-plugin-placement-model.md)。

**生效配置** —— 即「定义配置 ‖ 位置覆盖配置」浅合并后的最终配置视图；插件代码不应自己再读定义行。出处：[ADR-023](adr/ADR-023-plugin-placement-model.md)。

**短路** —— 插件把响应直接写回、不再调用 `chain.execute`：跳过后续处理与转发，但外层后置段照常执行。语义细节（含错误传播）见 ADR-022 的短路与错误语义节。出处：[ADR-022](adr/ADR-022-single-chain-onion-plugin-model.md)。

**晚绑定桥** —— 引擎在请求期把数据库里的插件定义桥接为可执行插件的机制（含双委派 ClassLoader），使插件/绑定变更无需重启数据面。出处：[ADR-022](adr/ADR-022-single-chain-onion-plugin-model.md)、[ADR-003](adr/ADR-003-jar-plugin-classloader.md)。

**JAR 插件** —— 以独立 fat jar 上传的 Java 插件，跑在独立 ClassLoader（父加载器默认白名单 + `gateway4j.engine.plugin-loader.jar-parent-packages` 额外放行）；上限 50MB，SPI 文件 `META-INF/services/...GatewayPlugin`。出处：[ADR-003](adr/ADR-003-jar-plugin-classloader.md)、[插件开发](reference/plugin-development.md)。

**Groovy 沙箱** —— Groovy 脚本插件的编译期双层裁判：import 白名单 + 危险语法/方法拒绝，运行于受限沙箱；违规在保存/预检阶段即拒。出处：[ADR-009](adr/ADR-009-groovy-sandbox-boundary.md)、[插件开发](reference/plugin-development.md)。

**PluginContext** —— 插件间传递数据的唯一通道：对 `ServerWebExchange` attributes 的封装（含 `ctx.config()` 取生效配置）。插件禁止互相直接引用或共享可变状态。出处：[ADR-023](adr/ADR-023-plugin-placement-model.md)、[插件开发](reference/plugin-development.md)。

**内置插件（30 类）** —— 引擎内置的插件类型全集（安全/认证/限流/熔断/日志/跟踪/缓存/重试/WAF/改写/加解密/水印/钉钉 SSO 等 30 个注册类型），随 V1.0.0 迁移落库。清单与逐类说明见：[插件开发](reference/plugin-development.md)。

## 配置同步域

**配置指纹** —— 引擎对装载的六类配置表计算的指纹，用于 60s 轮询比对「配置是否变了」；指纹变化即触发重装载。出处：[ADR-020](adr/ADR-020-config-watermark-semantics.md)、[ADR-004](adr/ADR-004-redis-pubsub-config-push.md)。

**水位** —— 配置同步监控指标的时间锚，语义是「最近一次成功同步检查」而非「最近一次装载」——空闲时不再单调增长，避免误报。出处：[ADR-020](adr/ADR-020-config-watermark-semantics.md)。

**巡检自愈** —— 每 5min（`gateway4j.config.consistency-patrol.interval-ms`）比对缓存条目数与 DB 计数，漂移则 WARN 并全量 reload；fail-open（巡检本身失败不阻断服务）。出处：[ADR-021](adr/ADR-021-config-cache-no-ttl.md)、[configuration.md](reference/configuration.md)。

**Caffeine 快照无 TTL** —— 引擎配置缓存不设过期时间，只由装载显式刷新——根治「空闲 5 分钟插件链静默消失」的根因；改动靠推送/轮询/巡检三通道显式刷新。出处：[ADR-021](adr/ADR-021-config-cache-no-ttl.md)。

## 执行语义域

**fail-open** —— 出错时放行/降级、不影响主体服务：如路由 metadata 解析失败只丢 metadata、未知名的 SCG 过滤器定义跳过、巡检失败不阻断。出处：引擎代码（`DynamicRouteLocator`、`ConfigService`）与 [技术设计](architecture/technical-design.md)。

**fail-close（fail-closed）** —— 出错时拒绝/不装载，绝不带病服务：如 SCG 谓词/过滤器定义串非法 → 整条路由不注册、永不匹配；禁止 SpEL 求值等安全边界一律 fail-closed。出处：引擎代码（`ScgRoutePredicateSupport`、`ScgRouteFilterSupport`）与 [技术设计](architecture/technical-design.md)。

## 平台与规范域

**ApiResponse 信封** —— 全端点统一响应格式（`success` / `data` / `code` / `message` / `trace_id`），来自 framework4j-web + framework4j-api；失败请求也走统一信封并计入数据面错误计量。出处：[ADR-015](adr/ADR-015-failed-request-metrics-and-error-envelope.md)、[API 契约](reference/api-contract.md)。

**ApiCode 106xx** —— 领域错误码段：路由/插件等业务领域码用 106xx，纯入参校验用 10100，不批量转通用信封码。出处：[ADR-018](adr/ADR-018-error-code-hygiene-and-envelope-policy.md)、[API 契约](reference/api-contract.md)。

**雪花 ASSIGN_ID** —— 业务主键用 MyBatis-Plus `ASSIGN_ID` 生成雪花 ID（`SnowflakeDistributor`，Redis 租约支撑 workerId）；JSON 中以**字符串**传输，前端勿转 Number（16 位超出 JS 安全整数）。出处：[数据库设计](architecture/database.md)。

**启动密钥守卫（StartupSecretGuard）** —— EnvironmentPostProcessor 级启动检查：严格态检出开发缺省/弱密钥（6 个被检键）或 DB 用户名=admin 时，在建连前直接拒启；三态开关 `auto|strict|off` 与 `GATEWAY4J_ENV` 解耦。出处：[ADR-011](adr/ADR-011-startup-secret-fail-fast.md)、[configuration.md](reference/configuration.md)。

**出站地址守卫** —— 三处统一拦截数据面出站地址（黑名单 CIDR：link-local/云元数据等；私网/回环不拦）：数据面转发、管理台写路径、回放探测各有一道。出处：[ADR-008](adr/ADR-008-outbound-address-guard.md)。
